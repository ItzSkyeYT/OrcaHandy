package dev.skye.orcahandy.core.lan

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.IOException
import java.io.OutputStream
import java.net.Socket
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Minimal MQTT 3.1.1 client for one printer on the local network.
 *
 * The scope is deliberately small: a clean session, QoS 0 subscribe and
 * publish (QoS 1 deliveries from the broker are acknowledged), keep-alive
 * pings, and a dead-peer timeout. Each connection uses one reader thread and
 * one keep-alive thread; callbacks arrive on the reader thread.
 *
 * The password is only held for the CONNECT packet and is never logged or
 * included in an exception message.
 */
class MqttConnection(
    private val openSocket: () -> Socket,
    private val clientId: String,
    private val username: String?,
    private val password: ByteArray?,
    private val keepAliveSeconds: Int = DEFAULT_KEEP_ALIVE_SECONDS,
    private val maxPacketBytes: Int = DEFAULT_MAX_PACKET_BYTES,
    private val connectTimeoutMs: Int = DEFAULT_CONNECT_TIMEOUT_MS,
) : Closeable {
    fun interface MessageHandler {
        fun onMessage(topic: String, payload: ByteArray)
    }

    fun interface CloseHandler {
        /** The connection ended without [close] being called. */
        fun onClosed(cause: Throwable?)
    }

    private class Packet(val header: Int, val body: ByteArray) {
        val type: Int get() = header ushr 4
    }

    @Volatile
    private var socket: Socket? = null
    private var input: DataInputStream? = null
    private var output: OutputStream? = null
    private val writeLock = Any()
    private val packetIds = AtomicInteger(0)
    private val pendingSubscriptions = ConcurrentHashMap<Int, CompletableFuture<Int>>()
    private val closed = AtomicBoolean(false)
    private val connected = AtomicBoolean(false)
    private var keepAlive: ScheduledExecutorService? = null

    val isConnected: Boolean get() = connected.get() && !closed.get()

    /** Wall-clock time of the last packet from the broker (reports and ping replies alike). */
    @Volatile
    var lastActivityMillis: Long = 0L
        private set

    /**
     * Opens the socket, sends CONNECT, and waits for CONNACK. On success a
     * reader thread starts delivering messages to [onMessage].
     *
     * @throws MqttException when the broker refuses or the connection fails.
     */
    fun connect(onMessage: MessageHandler, onClosed: CloseHandler) {
        check(!closed.get()) { "connection already closed" }
        check(connected.compareAndSet(false, true)) { "already connected" }
        try {
            val s = openSocket()
            socket = s
            // CONNACK must arrive promptly; a host that accepts TCP but never answers fails fast.
            s.soTimeout = connectTimeoutMs
            input = DataInputStream(BufferedInputStream(s.getInputStream()))
            output = BufferedOutputStream(s.getOutputStream())
            write(encodeConnect())
            val reply = readPacket()
            if (reply.type != CONNACK || reply.body.size < 2) throw MqttException("The printer sent an unexpected reply.")
            val code = reply.body[1].toInt() and 0xFF
            if (code != 0) throw MqttException(connectRefusal(code), connectReturnCode = code)
            // From now on a silent peer is declared dead after 1.5 keep-alive periods.
            s.soTimeout = (keepAliveSeconds * 1_500).coerceAtLeast(MIN_READ_TIMEOUT_MS)
        } catch (error: Exception) {
            closed.set(true)
            closeSocketQuietly()
            throw error as? MqttException ?: MqttException(describeIoFailure(error), cause = error)
        }

        val reader = Thread({ readLoop(onMessage, onClosed) }, "mqtt-reader")
        reader.isDaemon = true
        reader.start()
        val pingEvery = (keepAliveSeconds * 1_000L / 2).coerceAtLeast(MIN_PING_INTERVAL_MS)
        keepAlive = Executors.newSingleThreadScheduledExecutor { task ->
            Thread(task, "mqtt-keepalive").apply { isDaemon = true }
        }.also { executor ->
            executor.scheduleWithFixedDelay({ ping() }, pingEvery, pingEvery, TimeUnit.MILLISECONDS)
        }
    }

    /** Subscribes at QoS 0 and waits for SUBACK. Returns the granted QoS. */
    fun subscribe(topic: String, timeoutMs: Long = DEFAULT_ACK_TIMEOUT_MS): Int {
        val id = nextPacketId()
        val ack = CompletableFuture<Int>()
        pendingSubscriptions[id] = ack
        try {
            write(MqttPackets.subscribe(id, topic))
            val granted = try {
                ack.get(timeoutMs, TimeUnit.MILLISECONDS)
            } catch (timeout: TimeoutException) {
                throw MqttException("The printer did not confirm the subscription.", cause = timeout)
            }
            if (granted == SUBACK_FAILURE) throw MqttException("The printer refused the subscription.")
            return granted
        } catch (error: java.util.concurrent.ExecutionException) {
            throw MqttException("The connection closed while subscribing.", cause = error.cause)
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
        keepAlive?.shutdownNow()
        try {
            if (connected.get()) write(MqttPackets.disconnect())
        } catch (ignored: IOException) {
            // Closing anyway.
        }
        closeSocketQuietly()
        failPendingSubscriptions(MqttException("Connection closed."))
    }

    private fun readLoop(onMessage: MessageHandler, onClosed: CloseHandler) {
        var cause: Throwable? = null
        try {
            while (!closed.get()) {
                val packet = readPacket()
                when (packet.type) {
                    PUBLISH -> handlePublish(packet, onMessage)
                    SUBACK -> handleSuback(packet)
                    PINGRESP, PUBACK, UNSUBACK -> Unit
                    else -> Unit // Not expected from a broker at QoS 0; ignore.
                }
            }
        } catch (error: Throwable) {
            cause = error
        }
        if (closed.compareAndSet(false, true)) {
            keepAlive?.shutdownNow()
            closeSocketQuietly()
            failPendingSubscriptions(MqttException("The printer closed the connection.", cause = cause))
            onClosed.onClosed(cause)
        }
    }

    private fun handlePublish(packet: Packet, onMessage: MessageHandler) {
        val publish = MqttPackets.readPublish(packet.header, packet.body)
        // QoS 1: acknowledge. QoS 2 is never requested by this client.
        if (publish.qos == 1) write(MqttPackets.pubAck(publish.packetId!!))
        onMessage.onMessage(publish.topic, publish.payload)
    }

    private fun handleSuback(packet: Packet) {
        val (id, granted) = MqttPackets.readSuback(packet.body) ?: return
        pendingSubscriptions[id]?.complete(granted)
    }

    private fun ping() {
        try {
            write(MqttPackets.pingReq())
        } catch (ignored: IOException) {
            // The reader notices the dead socket and reports it.
        }
    }

    private fun readPacket(): Packet {
        val stream = input ?: throw MqttException("Not connected.")
        val header = stream.readUnsignedByte()
        val length = MqttPackets.readRemainingLength { stream.readUnsignedByte() }
        if (length > maxPacketBytes) throw MqttException("Packet too large")
        val body = ByteArray(length)
        stream.readFully(body)
        lastActivityMillis = System.currentTimeMillis()
        return Packet(header, body)
    }

    private fun write(bytes: ByteArray) {
        val stream = output ?: throw MqttException("Not connected.")
        synchronized(writeLock) {
            stream.write(bytes)
            stream.flush()
        }
    }

    private fun encodeConnect(): ByteArray = MqttPackets.connect(clientId, username, password, keepAliveSeconds)

    private fun nextPacketId(): Int = (packetIds.incrementAndGet() and 0xFFFF).let { if (it == 0) nextPacketId() else it }

    private fun failPendingSubscriptions(error: Throwable) {
        pendingSubscriptions.values.forEach { it.completeExceptionally(error) }
    }

    private fun closeSocketQuietly() {
        try {
            socket?.close()
        } catch (ignored: IOException) {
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

        // The packets themselves are shared (MqttPackets); these names stay for the tests' broker.
        internal const val CONNECT = MqttPackets.CONNECT
        internal const val CONNACK = MqttPackets.CONNACK
        internal const val PUBLISH = MqttPackets.PUBLISH
        internal const val PUBACK = MqttPackets.PUBACK
        internal const val SUBSCRIBE = MqttPackets.SUBSCRIBE
        internal const val SUBACK = MqttPackets.SUBACK
        internal const val UNSUBACK = MqttPackets.UNSUBACK
        internal const val PINGREQ = MqttPackets.PINGREQ
        internal const val PINGRESP = MqttPackets.PINGRESP
        internal const val DISCONNECT = MqttPackets.DISCONNECT
        private const val SUBACK_FAILURE = MqttPackets.SUBACK_FAILURE

        internal fun packet(header: Int, body: ByteArray): ByteArray = MqttPackets.packet(header, body)

        internal fun writeString(out: ByteArrayOutputStream, value: String) = writeBytes(out, value.encodeToByteArray())

        internal fun writeBytes(out: ByteArrayOutputStream, value: ByteArray) {
            require(value.size <= 0xFFFF) { "field too long" }
            out.write(value.size ushr 8)
            out.write(value.size and 0xFF)
            out.write(value)
        }

        fun connectRefusal(code: Int): String = MqttPackets.connectRefusal(code)

        /** User-facing text for a failed connection attempt. Never includes credentials. */
        fun describeIoFailure(error: Throwable): String {
            val messages = generateSequence(error) { it.cause }.mapNotNull { it.message }.toList()
            if (messages.any { it.contains(PrinterTls.IDENTITY_CHANGED) }) {
                return "${PrinterTls.IDENTITY_CHANGED}. Its certificate is new."
            }
            if (messages.any { it.contains(PrinterTls.SERIAL_MISMATCH) }) {
                return "Certificate is for another serial. Check the serial number."
            }
            return when (error) {
                is java.net.SocketTimeoutException -> "The printer didn't answer. Is it switched on?"
                is java.net.ConnectException -> "Could not reach the printer. Check its IP address."
                is java.net.UnknownHostException -> "That address could not be found."
                // The usual reason at home is a printer that is switched off, not a phone on another network.
                is java.net.NoRouteToHostException -> "The printer isn't answering. Switched off?"
                is javax.net.ssl.SSLException -> "The secure connection to the printer failed."
                is java.io.EOFException -> "The printer closed the connection."
                else -> "Could not connect to the printer."
            }
        }
    }
}
