package dev.skye.orcahandy.core.lan

import dev.skye.orcahandy.core.net.SocketConnection
import kotlinx.coroutines.runBlocking
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** MqttConnectionTest's cases against MqttClient, the shared successor, over java.net sockets. */
class MqttClientTest {
    private val closeables = mutableListOf<AutoCloseable>()

    @After
    fun cleanUp() {
        closeables.reversed().forEach { runCatching { it.close() } }
    }

    private fun <T : AutoCloseable> track(value: T): T = value.also { closeables += it }

    private fun plain(port: Int): () -> SocketConnection = { SocketConnection(Socket(InetAddress.getLoopbackAddress(), port)) }

    private fun client(port: Int, password: String? = "test-code", keepAliveSeconds: Int = 30, connectTimeoutMs: Int = 10_000) = track(
        MqttClient(plain(port), "orca-mobile-test", "bblp", password?.toByteArray(), keepAliveSeconds, connectTimeoutMs = connectTimeoutMs,
            describeFailure = MqttConnection::describeIoFailure),
    )

    private fun connected(
        broker: FakeMqttBroker,
        keepAliveSeconds: Int = 30,
        onClosed: (Throwable?) -> Unit = { },
        messages: LinkedBlockingQueue<Pair<String, String>> = LinkedBlockingQueue(),
    ): MqttClient = client(broker.port, keepAliveSeconds = keepAliveSeconds)
        .also { it.connect({ topic, payload -> messages.put(topic to String(payload)) }, onClosed) }

    @Test
    fun connectsSubscribesAndReceivesMessages() {
        val broker = track(FakeMqttBroker(expectedUsername = "bblp", expectedPassword = "test-code"))
        val messages = LinkedBlockingQueue<Pair<String, String>>()
        val mqtt = connected(broker, messages = messages)

        assertEquals(0, runBlocking { mqtt.subscribe("device/SERIAL/report") })
        broker.publishToClient("device/SERIAL/report", """{"print":{"mc_percent":42}}""")

        assertEquals("device/SERIAL/report" to """{"print":{"mc_percent":42}}""", messages.poll(5, TimeUnit.SECONDS))
        assertEquals(listOf("device/SERIAL/report"), broker.subscriptions)
        assertEquals("orca-mobile-test", broker.lastClientId.get())
        assertTrue(mqtt.isConnected)
    }

    @Test
    fun publishesAtQos0And1() {
        val broker = track(FakeMqttBroker())
        val mqtt = connected(broker)

        mqtt.publish("device/SERIAL/request", "{\"print\":{\"command\":\"pause\"}}".toByteArray(), qos = 1)
        mqtt.publish("device/SERIAL/request", "{\"print\":{\"command\":\"gcode_line\"}}".toByteArray())

        val first = checkNotNull(broker.published.poll(5, TimeUnit.SECONDS))
        assertEquals("device/SERIAL/request", first.first)
        assertEquals("{\"print\":{\"command\":\"pause\"}}", String(first.second))
        assertEquals("{\"print\":{\"command\":\"gcode_line\"}}", String(checkNotNull(broker.published.poll(5, TimeUnit.SECONDS)).second))
        assertEquals(listOf(1, 0), broker.publishedQos.toList())
        assertTrue(mqtt.isConnected)
    }

    @Test
    fun aWrongAccessCodeIsReportedPlainlyAndNeverEchoed() {
        val broker = track(FakeMqttBroker(expectedUsername = "bblp", expectedPassword = "right-code"))
        val mqtt = client(broker.port, password = "wrong-code-123")
        try {
            mqtt.connect({ _, _ -> }, { })
            fail("expected a refusal")
        } catch (refused: MqttException) {
            assertEquals(4, refused.connectReturnCode)
            assertEquals("Wrong access code.", refused.message)
            assertFalse(generateSequence<Throwable>(refused) { it.cause }.any { it.message?.contains("wrong-code-123") == true })
        }
        assertFalse(mqtt.isConnected)
    }

    @Test
    fun idleConnectionsSendKeepAlivePings() {
        val broker = track(FakeMqttBroker())
        connected(broker, keepAliveSeconds = 1)
        val deadline = System.currentTimeMillis() + 4_000
        while (broker.pings.get() == 0 && System.currentTimeMillis() < deadline) Thread.sleep(50)
        assertTrue("expected at least one PINGREQ", broker.pings.get() > 0)
    }

    @Test
    fun aDroppedConnectionIsReportedToTheCloseHandler() {
        val broker = track(FakeMqttBroker())
        val closed = CountDownLatch(1)
        val cause = AtomicReference<Throwable?>()
        val mqtt = connected(broker, onClosed = { cause.set(it); closed.countDown() })

        broker.dropClient()

        assertTrue("close handler not called", closed.await(5, TimeUnit.SECONDS))
        assertNotNull(cause.get())
        assertFalse(mqtt.isConnected)
    }

    @Test
    fun closeSaysGoodbyeAndDoesNotCallTheCloseHandler() {
        val broker = track(FakeMqttBroker())
        val closed = CountDownLatch(1)
        val mqtt = connected(broker, onClosed = { closed.countDown() })

        mqtt.close()
        mqtt.close()

        val deadline = System.currentTimeMillis() + 3_000
        while (broker.disconnects.get() == 0 && System.currentTimeMillis() < deadline) Thread.sleep(20)
        assertEquals(1, broker.disconnects.get())
        assertFalse("close handler must not run on a requested close", closed.await(300, TimeUnit.MILLISECONDS))
    }

    @Test
    fun qos1DeliveriesAreAcknowledged() {
        val broker = track(FakeMqttBroker())
        val messages = LinkedBlockingQueue<Pair<String, String>>()
        connected(broker, messages = messages)

        broker.publishToClient("t", "hello".toByteArray(), qos = 1, packetId = 7)

        assertEquals("t" to "hello", messages.poll(5, TimeUnit.SECONDS))
        assertEquals(7, broker.pubacks.poll(5, TimeUnit.SECONDS))
    }

    @Test
    fun aRefusedSubscriptionThrows() {
        val broker = track(FakeMqttBroker(deniedTopics = setOf("device/OTHER/report")))
        val mqtt = connected(broker)
        try {
            runBlocking { mqtt.subscribe("device/OTHER/report") }
            fail("expected a refusal")
        } catch (refused: MqttException) {
            assertEquals("The printer refused the subscription.", refused.message)
        }
    }

    @Test
    fun aHostThatNeverAnswersFailsFast() {
        val silent = track(ServerSocket(0, 5, InetAddress.getLoopbackAddress()))
        val accepted = mutableListOf<Socket>()
        Thread { runCatching { accepted += silent.accept() } }.apply { isDaemon = true }.start()
        val mqtt = client(silent.localPort, password = "x", connectTimeoutMs = 400)

        val started = System.nanoTime()
        try {
            mqtt.connect({ _, _ -> }, { })
            fail("expected a timeout")
        } catch (timeout: MqttException) {
            assertEquals("The printer didn't answer. Is it switched on?", timeout.message)
        }
        assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) < 3_000)
        accepted.forEach { it.close() }
    }

    @Test
    fun anUnreachablePortSaysSo() {
        val port = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort } // now closed
        val mqtt = client(port, password = "x")
        try {
            mqtt.connect({ _, _ -> }, { })
            fail("expected a failure")
        } catch (unreachable: MqttException) {
            assertEquals("Could not reach the printer. Check its IP address.", unreachable.message)
        }
    }
}
