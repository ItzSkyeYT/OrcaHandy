@file:OptIn(kotlin.concurrent.atomics.ExperimentalAtomicApi::class)

package dev.skye.orcahandy.core.lan

import dev.skye.orcahandy.core.ByteSink
import dev.skye.orcahandy.core.net.ByteConnection
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.io.IOException
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.TimeSource

/**
 * MqttClient on every platform (natively too), against a printer that lives in memory: it answers CONNECT,
 * SUBSCRIBE (with one report on that topic) and pings, and records what the client sent.
 */
class MqttClientSharedTest {
    private class MemoryPrinter : ByteConnection {
        private val lock = SynchronizedObject()
        private val toClient = ArrayDeque<Byte>()
        private val fromClient = ByteSink()
        private var parsedUpTo = 0
        val closed = AtomicBoolean(false)
        val sent = ArrayList<Pair<Int, ByteArray>>() // packet type and body, as the client sent them

        override var readTimeoutMs: Int = 0

        fun drop() = closed.store(true)

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            val started = TimeSource.Monotonic.markNow()
            while (true) {
                synchronized(lock) {
                    if (toClient.isNotEmpty()) {
                        var n = 0
                        while (n < length && toClient.isNotEmpty()) buffer[offset + n++] = toClient.removeFirst()
                        return n
                    }
                }
                if (closed.load()) throw IOException("closed")
                if (readTimeoutMs > 0 && started.elapsedNow().inWholeMilliseconds > readTimeoutMs) throw IOException("read timed out")
                runBlocking { delay(2) }
            }
        }

        override fun write(bytes: ByteArray) {
            if (closed.load()) throw IOException("closed")
            synchronized(lock) { fromClient.write(bytes) }
        }

        override fun flush() {
            synchronized(lock) {
                val all = fromClient.toByteArray()
                while (all.size - parsedUpTo >= 2) {
                    var at = parsedUpTo + 1
                    val length = MqttPackets.readRemainingLength { all[at++].toInt() and 0xFF }
                    if (all.size - at < length) break
                    val header = all[parsedUpTo].toInt() and 0xFF
                    val body = all.copyOfRange(at, at + length)
                    parsedUpTo = at + length
                    sent += (header ushr 4) to body
                    answer(header ushr 4, body)
                }
            }
        }

        private fun answer(type: Int, body: ByteArray) {
            when (type) {
                MqttPackets.CONNECT -> send(byteArrayOf(0x20, 2, 0, 0))
                MqttPackets.SUBSCRIBE -> {
                    send(MqttPackets.packet(MqttPackets.SUBACK shl 4, byteArrayOf(body[0], body[1], 0)))
                    val topicLength = ((body[2].toInt() and 0xFF) shl 8) or (body[3].toInt() and 0xFF)
                    val topic = body.decodeToString(4, 4 + topicLength)
                    send(MqttPackets.publish(topic, """{"print":{"mc_percent":42}}""".encodeToByteArray(), 0, null))
                }
                MqttPackets.PINGREQ -> send(byteArrayOf((MqttPackets.PINGRESP shl 4).toByte(), 0))
            }
        }

        private fun send(bytes: ByteArray) = bytes.forEach { toClient.addLast(it) }

        override fun close() = closed.store(true)
    }

    @Test
    fun connectSubscribeReceivePublishAndSayGoodbye() = runBlocking {
        val printer = MemoryPrinter()
        val report = CompletableDeferred<Pair<String, String>>()
        val closedByPrinter = CompletableDeferred<Throwable?>()
        val client = MqttClient({ printer }, "orca-test", "bblp", "12345678".encodeToByteArray(), keepAliveSeconds = 1)
        client.connect({ topic, payload -> report.complete(topic to payload.decodeToString()) }, { closedByPrinter.complete(it) })

        assertEquals(0, client.subscribe("device/SERIAL/report"))
        assertEquals("device/SERIAL/report" to """{"print":{"mc_percent":42}}""", withTimeout(5_000) { report.await() })
        client.publish("device/SERIAL/request", """{"print":{"command":"pause"}}""".encodeToByteArray(), qos = 1)
        // The keep-alive ping comes within half a keep-alive period.
        withTimeout(5_000) { while (printer.sent.none { it.first == MqttPackets.PINGREQ }) delay(20) }
        assertTrue(client.isConnected)

        client.close()
        val types = printer.sent.map { it.first }
        assertEquals(MqttPackets.CONNECT, types.first())
        assertTrue(MqttPackets.PUBLISH in types)
        assertEquals(MqttPackets.DISCONNECT, types.last())
        assertFalse(closedByPrinter.isCompleted, "a requested close is not reported")
        assertFalse(client.isConnected)
    }

    @Test
    fun aDroppedConnectionIsReported() = runBlocking {
        val printer = MemoryPrinter()
        val closedByPrinter = CompletableDeferred<Throwable?>()
        val client = MqttClient({ printer }, "orca-test", "bblp", null)
        client.connect({ _, _ -> }, { closedByPrinter.complete(it) })

        printer.drop()

        assertNotNull(withTimeout(5_000) { closedByPrinter.await() })
        assertFalse(client.isConnected)
        client.close()
    }
}
