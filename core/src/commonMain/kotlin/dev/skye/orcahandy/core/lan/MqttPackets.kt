package dev.skye.orcahandy.core.lan

import dev.skye.orcahandy.core.ByteSink
import kotlinx.io.IOException

/** An MQTT failure. [connectReturnCode] is set when the broker refused CONNECT. Messages are user-facing. */
class MqttException(message: String, val connectReturnCode: Int? = null, cause: Throwable? = null) :
    IOException(message, cause)

/**
 * MQTT 3.1.1 packets as bytes, for every platform's connection (shared core, 12 Dec: the first networking piece;
 * the sockets and threads stay in each platform's MqttConnection). The bytes are the ones MqttConnection always
 * wrote and read; MqttConnectionTest's broker and MqttPacketsTest check them.
 */
object MqttPackets {
    const val CONNECT = 1
    const val CONNACK = 2
    const val PUBLISH = 3
    const val PUBACK = 4
    const val SUBSCRIBE = 8
    const val SUBACK = 9
    const val UNSUBACK = 11
    const val PINGREQ = 12
    const val PINGRESP = 13
    const val DISCONNECT = 14
    const val SUBACK_FAILURE = 0x80
    private const val PROTOCOL_LEVEL_311 = 4
    private const val CLEAN_SESSION = 0x02
    private const val PASSWORD_FLAG = 0x40
    private const val USERNAME_FLAG = 0x80

    /** A fixed header byte, the remaining length, and the body. */
    fun packet(header: Int, body: ByteArray): ByteArray {
        val out = ByteSink(body.size + 5)
        out.write(header)
        var remaining = body.size
        do {
            var digit = remaining % 128
            remaining /= 128
            if (remaining > 0) digit = digit or 0x80
            out.write(digit)
        } while (remaining > 0)
        out.write(body)
        return out.toByteArray()
    }

    /** A clean-session CONNECT; the password goes in as bytes and nowhere else. */
    fun connect(clientId: String, username: String?, password: ByteArray?, keepAliveSeconds: Int): ByteArray {
        val body = ByteSink()
        writeString(body, "MQTT")
        body.write(PROTOCOL_LEVEL_311)
        var flags = CLEAN_SESSION
        if (username != null) flags = flags or USERNAME_FLAG
        if (password != null) flags = flags or PASSWORD_FLAG
        body.write(flags)
        body.write(keepAliveSeconds ushr 8)
        body.write(keepAliveSeconds and 0xFF)
        writeString(body, clientId)
        username?.let { writeString(body, it) }
        password?.let { writeBytes(body, it) }
        return packet(CONNECT shl 4, body.toByteArray())
    }

    /** SUBSCRIBE to one topic at QoS 0. */
    fun subscribe(packetId: Int, topic: String): ByteArray {
        val body = ByteSink()
        body.write(packetId ushr 8)
        body.write(packetId and 0xFF)
        writeString(body, topic)
        body.write(0) // requested QoS 0
        return packet(SUBSCRIBE shl 4 or 0x02, body.toByteArray())
    }

    /** PUBLISH at QoS 0, or at QoS 1 with [packetId]. */
    fun publish(topic: String, payload: ByteArray, qos: Int, packetId: Int?): ByteArray {
        require(qos == 0 || qos == 1) { "QoS 0 or 1 only" }
        val body = ByteSink()
        writeString(body, topic)
        if (qos == 1) {
            val id = requireNotNull(packetId) { "QoS 1 needs a packet id" }
            body.write(id ushr 8)
            body.write(id and 0xFF)
        }
        body.write(payload)
        return packet((PUBLISH shl 4) or (qos shl 1), body.toByteArray())
    }

    fun pubAck(packetId: Int): ByteArray = byteArrayOf((PUBACK shl 4).toByte(), 2, (packetId ushr 8).toByte(), (packetId and 0xFF).toByte())

    fun pingReq(): ByteArray = byteArrayOf((PINGREQ shl 4).toByte(), 0)

    fun disconnect(): ByteArray = byteArrayOf((DISCONNECT shl 4).toByte(), 0)

    /**
     * The remaining length that follows a fixed header, read a byte at a time from [nextByte] (0 to 255; it throws
     * when the stream ends). At most four bytes, as MQTT allows.
     */
    fun readRemainingLength(nextByte: () -> Int): Int {
        var length = 0
        var multiplier = 1
        var digits = 0
        while (true) {
            val digit = nextByte()
            length += (digit and 0x7F) * multiplier
            if (digit and 0x80 == 0) return length
            multiplier *= 128
            if (++digits >= 4) throw MqttException("Malformed packet length")
        }
    }

    /** A PUBLISH from the broker: its topic, its packet id when QoS > 0 (to acknowledge at QoS 1), and the payload. */
    class Publish(val topic: String, val qos: Int, val packetId: Int?, val payload: ByteArray)

    fun readPublish(header: Int, body: ByteArray): Publish {
        val qos = (header ushr 1) and 0x03
        if (body.size < 2) throw MqttException("Malformed PUBLISH")
        val topicLength = ((body[0].toInt() and 0xFF) shl 8) or (body[1].toInt() and 0xFF)
        var offset = 2 + topicLength
        if (offset > body.size) throw MqttException("Malformed PUBLISH")
        val topic = body.decodeToString(2, 2 + topicLength)
        var id: Int? = null
        if (qos > 0) {
            if (offset + 2 > body.size) throw MqttException("Malformed PUBLISH")
            id = ((body[offset].toInt() and 0xFF) shl 8) or (body[offset + 1].toInt() and 0xFF)
            offset += 2
        }
        return Publish(topic, qos, id, body.copyOfRange(offset, body.size))
    }

    /** A SUBACK's packet id and granted QoS (or [SUBACK_FAILURE]); null when too short to say. */
    fun readSuback(body: ByteArray): Pair<Int, Int>? {
        if (body.size < 3) return null
        val id = ((body[0].toInt() and 0xFF) shl 8) or (body[1].toInt() and 0xFF)
        return id to (body[2].toInt() and 0xFF)
    }

    /**
     * User-facing reasons for CONNACK return codes. Printers answer a wrong
     * access code with 4 or 5, so both say so.
     */
    fun connectRefusal(code: Int): String = when (code) {
        1 -> "The printer does not accept this MQTT version."
        2 -> "The printer rejected this app's client id."
        3 -> "The printer's connection service is not available right now."
        4, 5 -> "Wrong access code."
        else -> "The printer refused the connection (code $code)."
    }

    fun writeString(out: ByteSink, value: String) = writeBytes(out, value.encodeToByteArray())

    fun writeBytes(out: ByteSink, value: ByteArray) {
        require(value.size <= 0xFFFF) { "field too long" }
        out.write(value.size ushr 8)
        out.write(value.size and 0xFF)
        out.write(value)
    }
}
