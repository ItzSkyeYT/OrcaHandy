package dev.skye.orcahandy.core.lan

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Just enough of an MQTT 3.1.1 broker to test [MqttConnection] and the
 * printer adapter: one client at a time, CONNECT with optional credential
 * check, SUBSCRIBE (with optional refusals), PUBLISH both ways, PING, and the
 * ability to drop the client abruptly. Runs on loopback only.
 */
class FakeMqttBroker(
    private val expectedUsername: String? = null,
    private val expectedPassword: String? = null,
    private val deniedTopics: Set<String> = emptySet(),
    private val serverSocket: ServerSocket = ServerSocket(0, 50, InetAddress.getLoopbackAddress()),
) : Closeable {
    val port: Int get() = serverSocket.localPort
    val published = LinkedBlockingQueue<Pair<String, ByteArray>>()

    /** The QoS of each PUBLISH from the client, in order. */
    val publishedQos = java.util.concurrent.CopyOnWriteArrayList<Int>()
    val subscriptions = CopyOnWriteArrayList<String>()
    val pubacks = LinkedBlockingQueue<Int>()
    val pings = AtomicInteger()
    val connects = AtomicInteger()
    val disconnects = AtomicInteger()
    val lastClientId = java.util.concurrent.atomic.AtomicReference<String?>()

    /** Called for every PUBLISH from the client, on the broker's thread. */
    @Volatile
    var onPublish: FakeMqttBroker.(topic: String, payload: ByteArray) -> Unit = { _, _ -> }

    @Volatile
    private var client: Socket? = null

    @Volatile
    private var out: OutputStream? = null
    private val writeLock = Any()
    private val stopped = AtomicBoolean(false)

    init {
        Thread({ acceptLoop() }, "fake-broker").apply { isDaemon = true }.start()
    }

    private fun acceptLoop() {
        while (!stopped.get()) {
            val socket = try {
                serverSocket.accept()
            } catch (closed: Exception) {
                return
            }
            client = socket
            Thread({ serve(socket) }, "fake-broker-client").apply { isDaemon = true }.start()
        }
    }

    private fun serve(socket: Socket) {
        try {
            val input = DataInputStream(BufferedInputStream(socket.getInputStream()))
            out = socket.getOutputStream()
            while (!socket.isClosed) {
                val header = input.readUnsignedByte()
                var length = 0
                var multiplier = 1
                while (true) {
                    val digit = input.readUnsignedByte()
                    length += (digit and 0x7F) * multiplier
                    if (digit and 0x80 == 0) break
                    multiplier *= 128
                }
                val body = ByteArray(length).also { input.readFully(it) }
                when (header ushr 4) {
                    MqttConnection.CONNECT -> handleConnect(socket, body)
                    MqttConnection.SUBSCRIBE -> handleSubscribe(body)
                    MqttConnection.PUBLISH -> {
                        val qos = (header ushr 1) and 0x03
                        val topicLength = ((body[0].toInt() and 0xFF) shl 8) or (body[1].toInt() and 0xFF)
                        val topic = String(body, 2, topicLength, Charsets.UTF_8)
                        // QoS 1 carries a packet id after the topic, which a broker answers with PUBACK.
                        val idAt = 2 + topicLength
                        val payloadAt = if (qos > 0) idAt + 2 else idAt
                        val payload = body.copyOfRange(payloadAt, body.size)
                        publishedQos.add(qos)
                        published.put(topic to payload)
                        if (qos == 1) send(byteArrayOf((MqttConnection.PUBACK shl 4).toByte(), 2, body[idAt], body[idAt + 1]))
                        onPublish(topic, payload)
                    }
                    MqttConnection.PUBACK -> pubacks.put(((body[0].toInt() and 0xFF) shl 8) or (body[1].toInt() and 0xFF))
                    MqttConnection.PINGREQ -> {
                        pings.incrementAndGet()
                        send(byteArrayOf((MqttConnection.PINGRESP shl 4).toByte(), 0))
                    }
                    MqttConnection.DISCONNECT -> {
                        disconnects.incrementAndGet()
                        socket.close()
                    }
                }
            }
        } catch (ended: Exception) {
            // Client went away or the test dropped it.
        }
    }

    private fun handleConnect(socket: Socket, body: ByteArray) {
        connects.incrementAndGet()
        var offset = 0
        fun readField(): ByteArray {
            val length = ((body[offset].toInt() and 0xFF) shl 8) or (body[offset + 1].toInt() and 0xFF)
            val value = body.copyOfRange(offset + 2, offset + 2 + length)
            offset += 2 + length
            return value
        }
        readField() // "MQTT"
        offset += 1 // level
        val flags = body[offset].toInt() and 0xFF
        offset += 1 + 2 // flags, keep-alive
        lastClientId.set(String(readField(), Charsets.UTF_8))
        val username = if (flags and 0x80 != 0) String(readField(), Charsets.UTF_8) else null
        val password = if (flags and 0x40 != 0) String(readField(), Charsets.UTF_8) else null
        val accepted = (expectedUsername == null || expectedUsername == username) &&
            (expectedPassword == null || expectedPassword == password)
        send(byteArrayOf((MqttConnection.CONNACK shl 4).toByte(), 2, 0, if (accepted) 0 else 4))
        if (!accepted) socket.close()
    }

    private fun handleSubscribe(body: ByteArray) {
        val id = ((body[0].toInt() and 0xFF) shl 8) or (body[1].toInt() and 0xFF)
        val topicLength = ((body[2].toInt() and 0xFF) shl 8) or (body[3].toInt() and 0xFF)
        val topic = String(body, 4, topicLength, Charsets.UTF_8)
        val granted = if (topic in deniedTopics) 0x80 else 0
        if (granted == 0) subscriptions += topic
        send(byteArrayOf((MqttConnection.SUBACK shl 4).toByte(), 3, (id ushr 8).toByte(), (id and 0xFF).toByte(), granted.toByte()))
    }

    /** Sends a PUBLISH to the connected client. */
    fun publishToClient(topic: String, payload: ByteArray, qos: Int = 0, packetId: Int = 1) {
        val body = ByteArrayOutputStream()
        MqttConnection.writeString(body, topic)
        if (qos > 0) {
            body.write(packetId ushr 8)
            body.write(packetId and 0xFF)
        }
        body.write(payload)
        send(MqttConnection.packet((MqttConnection.PUBLISH shl 4) or (qos shl 1), body.toByteArray()))
    }

    fun publishToClient(topic: String, json: String) = publishToClient(topic, json.toByteArray(Charsets.UTF_8))

    /** Closes the client's socket without any MQTT goodbye, like a printer losing power. */
    fun dropClient() {
        client?.close()
    }

    private fun send(bytes: ByteArray) {
        synchronized(writeLock) {
            out?.write(bytes)
            out?.flush()
        }
    }

    override fun close() {
        stopped.set(true)
        client?.close()
        serverSocket.close()
    }
}
