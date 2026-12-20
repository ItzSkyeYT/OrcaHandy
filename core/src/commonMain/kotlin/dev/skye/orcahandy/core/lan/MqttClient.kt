@file:OptIn(kotlin.concurrent.atomics.ExperimentalAtomicApi::class)

package dev.skye.orcahandy.core.lan

import dev.skye.orcahandy.core.LockedMap
import dev.skye.orcahandy.core.epochMillisNow
import dev.skye.orcahandy.core.net.ByteConnection
import dev.skye.orcahandy.core.net.ConnectionReader
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.io.IOException
import kotlin.concurrent.Volatile
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.incrementAndFetch

/**
 * MqttConnection's shared successor (shared core): the same small
 * MQTT 3.1.1 client (a clean session, QoS 0 subscribe, QoS 0 or 1 publish, QoS 1 deliveries acknowledged,
 * keep-alive pings, a dead-peer timeout), over a [ByteConnection] and on coroutines, so iOS can use it too.
 * The reader and the pings run on [dispatcher]; messages arrive on the reader. Android keeps MqttConnection
 * until this one has run against a real printer; MqttClientTest runs MqttConnectionTest's cases against it.
 *
 * The password is only held for the CONNECT packet and is never logged or put in an exception message.
 */
class MqttClient(
    private val open: () -> ByteConnection,
    private val clientId: String,
    private val username: String?,
    private val password: ByteArray?,
    private val keepAliveSeconds: Int = DEFAULT_KEEP_ALIVE_SECONDS,
    private val maxPacketBytes: Int = DEFAULT_MAX_PACKET_BYTES,
    private val connectTimeoutMs: Int = DEFAULT_CONNECT_TIMEOUT_MS,
    /** The user-facing reason a connection failed, from the platform's own errors. */
    private val describeFailure: (Throwable) -> String = { "Could not connect to the printer." },
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) : AutoCloseable {
    private class Packet(val header: Int, val body: ByteArray) {
        val type: Int get() = header ushr 4
    }

    @Volatile
    private var connection: ByteConnection? = null

    @Volatile
    private var reader: ConnectionReader? = null

    @Volatile
    private var work: Job? = null
    private val writeLock = SynchronizedObject()
    private val packetIds = AtomicInt(0)
    private val pendingSubscriptions = LockedMap<Int, CompletableDeferred<Int>>()
    private val closed = AtomicBoolean(false)
    private val connected = AtomicBoolean(false)

    val isConnected: Boolean get() = connected.load() && !closed.load()

    /** Wall-clock time of the last packet from the broker (reports and ping replies alike). */
    @Volatile
    var lastActivityMillis: Long = 0L
        private set

    /**
     * Opens the connection, sends CONNECT and waits for CONNACK (blocking, as MqttConnection did). On success
     * the reader starts delivering messages to [onMessage]; [onClosed] hears when the connection ends without
     * [close] being called.
     *
     * @throws MqttException when the broker refuses or the connection fails.
     */
    fun connect(onMessage: (topic: String, payload: ByteArray) -> Unit, onClosed: (cause: Throwable?) -> Unit) {
        check(!closed.load()) { "connection already closed" }
        check(connected.compareAndSet(false, true)) { "already connected" }
        try {
            val c = open()
            connection = c
            // CONNACK must arrive promptly; a host that accepts TCP but never answers fails fast.
            c.readTimeoutMs = connectTimeoutMs
            reader = ConnectionReader(c)
            write(MqttPackets.connect(clientId, username, password, keepAliveSeconds))
            val reply = readPacket()
            if (reply.type != MqttPackets.CONNACK || reply.body.size < 2) throw MqttException("The printer sent an unexpected reply.")
            val code = reply.body[1].toInt() and 0xFF
            if (code != 0) throw MqttException(MqttPackets.connectRefusal(code), connectReturnCode = code)
            // From now on a silent peer is declared dead after 1.5 keep-alive periods.
            c.readTimeoutMs = (keepAliveSeconds * 1_500).coerceAtLeast(MIN_READ_TIMEOUT_MS)
        } catch (error: Exception) {
            closed.store(true)
            closeQuietly()
            throw error as? MqttException ?: MqttException(describeFailure(error), cause = error)
        }
        val job = Job()
        work = job
        val scope = CoroutineScope(dispatcher + job)
        scope.launch { readLoop(onMessage, onClosed) }
        val pingEvery = (keepAliveSeconds * 1_000L / 2).coerceAtLeast(MIN_PING_INTERVAL_MS)
        scope.launch {
            while (isActive) {
                delay(pingEvery)
                ping()
            }
        }
    }

    /** Subscribes at QoS 0 and waits for SUBACK. Returns the granted QoS. */
    suspend fun subscribe(topic: String, timeoutMs: Long = DEFAULT_ACK_TIMEOUT_MS): Int {
        val id = nextPacketId()
        val ack = CompletableDeferred<Int>()
        pendingSubscriptions[id] = ack
        try {
            write(MqttPackets.subscribe(id, topic))
            val granted = try {
                withTimeout(timeoutMs) { ack.await() }
            } catch (timeout: TimeoutCancellationException) {
                throw MqttException("The printer did not confirm the subscription.", cause = timeout)
            } catch (ended: MqttException) {
                throw MqttException("The connection closed while subscribing.", cause = ended)
            }
            if (granted == MqttPackets.SUBACK_FAILURE) throw MqttException("The printer refused the subscription.")
            return granted
        } finally {
            pendingSubscriptions.remove(id)
        }
    }

    /**
     * Publishes at QoS 0, or at QoS 1 when [qos] is 1: Bambu's software sends pause, resume and stop
     * that way, and the printer can ignore them otherwise. The broker's PUBACK is not waited for:
     * the printer's own answer to the command is what counts.
     */
    fun publish(topic: String, payload: ByteArray, qos: Int = 0) {
        require(qos == 0 || qos == 1) { "QoS 0 or 1 only" }
        write(MqttPackets.publish(topic, payload, qos, if (qos == 1) nextPacketId() else null))
    }

    /** Sends DISCONNECT and closes. Does not invoke the close handler. Safe to call more than once. */
    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        work?.cancel()
        try {
            if (connected.load()) write(MqttPackets.disconnect())
        } catch (ignored: IOException) {
            // Closing anyway.
        }
        closeQuietly()
        failPendingSubscriptions(MqttException("Connection closed."))
    }

    private fun readLoop(onMessage: (String, ByteArray) -> Unit, onClosed: (Throwable?) -> Unit) {
        var cause: Throwable? = null
        try {
            while (!closed.load()) {
                val packet = readPacket()
                when (packet.type) {
                    MqttPackets.PUBLISH -> {
                        val publish = MqttPackets.readPublish(packet.header, packet.body)
                        // QoS 1: acknowledge. QoS 2 is never requested by this client.
                        if (publish.qos == 1) write(MqttPackets.pubAck(publish.packetId!!))
                        onMessage(publish.topic, publish.payload)
                    }
                    MqttPackets.SUBACK -> MqttPackets.readSuback(packet.body)?.let { (id, granted) -> pendingSubscriptions[id]?.complete(granted) }
                    else -> Unit // PINGRESP, PUBACK, UNSUBACK; nothing else is expected at QoS 0.
                }
            }
        } catch (error: Throwable) {
            cause = error
        }
        if (closed.compareAndSet(false, true)) {
            work?.cancel()
            closeQuietly()
            failPendingSubscriptions(MqttException("The printer closed the connection.", cause = cause))
            onClosed(cause)
        }
    }

    private fun ping() {
        try {
            write(MqttPackets.pingReq())
        } catch (ignored: IOException) {
            // The reader notices the dead connection and reports it.
        }
    }

    private fun readPacket(): Packet {
        val input = reader ?: throw MqttException("Not connected.")
        val header = input.readUnsignedByte()
        val length = MqttPackets.readRemainingLength { input.readUnsignedByte() }
        if (length > maxPacketBytes) throw MqttException("Packet too large")
        val body = ByteArray(length)
        input.readFully(body)
        lastActivityMillis = epochMillisNow()
        return Packet(header, body)
    }

    private fun write(bytes: ByteArray) {
        val c = connection ?: throw MqttException("Not connected.")
        synchronized(writeLock) {
            c.write(bytes)
            c.flush()
        }
    }

    private fun nextPacketId(): Int = (packetIds.incrementAndFetch() and 0xFFFF).let { if (it == 0) nextPacketId() else it }

    private fun failPendingSubscriptions(error: Throwable) {
        pendingSubscriptions.values.forEach { it.completeExceptionally(error) }
    }

    private fun closeQuietly() {
        try {
            connection?.close()
        } catch (ignored: Exception) {
            // Nothing left to do.
        }
    }

    companion object {
        const val DEFAULT_KEEP_ALIVE_SECONDS = 30
        const val DEFAULT_MAX_PACKET_BYTES = 8 * 1024 * 1024
        const val DEFAULT_ACK_TIMEOUT_MS = 10_000L
        const val DEFAULT_CONNECT_TIMEOUT_MS = 10_000
        private const val MIN_READ_TIMEOUT_MS = 3_000
        private const val MIN_PING_INTERVAL_MS = 500L
    }
}
