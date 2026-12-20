package dev.skye.orcahandy.core.lan

import dev.skye.orcahandy.core.hexString
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

/** The MQTT bytes, worked out by hand from MQTT 3.1.1; MqttConnectionTest runs them against a broker on Android. */
class MqttPacketsTest {
    private fun hex(text: String) = text.replace(" ", "").chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test
    fun connectAsThePrintersExpectIt() {
        val bytes = MqttPackets.connect("c1", "bblp", "1234".encodeToByteArray(), 30)
        // CONNECT, length 26: "MQTT", level 4, flags clean+user+password, keep-alive 30, client id, user, password.
        assertEquals("101a00044d515454" + "04" + "c2" + "001e" + "00026331" + "000462626c70" + "000431323334", bytes.hexString())
        assertEquals("100c00044d51545404020000" + "0000", MqttPackets.connect("", null, null, 0).hexString())
    }

    @Test
    fun remainingLengthsBothWays() {
        for ((size, encoded) in listOf(0 to "00", 127 to "7f", 128 to "8001", 16_383 to "ff7f", 16_384 to "808001", 2_097_152 to "80808001")) {
            val packet = MqttPackets.packet(0x30, ByteArray(size))
            assertEquals("30$encoded", packet.copyOfRange(0, 1 + encoded.length / 2).hexString(), "length $size")
            var at = 1
            assertEquals(size, MqttPackets.readRemainingLength { packet[at++].toInt() and 0xFF })
        }
        val tooLong = hex("ff ff ff ff 01")
        var at = 0
        assertFailsWith<MqttException> { MqttPackets.readRemainingLength { tooLong[at++].toInt() and 0xFF } }
    }

    @Test
    fun subscribePublishAndTheSmallOnes() {
        assertEquals("82080007" + "0003612f62" + "00", MqttPackets.subscribe(7, "a/b").hexString())
        assertEquals("3006" + "0001" + "74" + "786a6b", MqttPackets.publish("t", "xjk".encodeToByteArray(), 0, null).hexString())
        assertEquals("3208" + "0001" + "74" + "0102" + "786a6b", MqttPackets.publish("t", "xjk".encodeToByteArray(), 1, 0x0102).hexString())
        assertEquals("40020102", MqttPackets.pubAck(0x0102).hexString())
        assertEquals("c000", MqttPackets.pingReq().hexString())
        assertEquals("e000", MqttPackets.disconnect().hexString())
    }

    @Test
    fun readingPublishesAndSubacks() {
        val plain = MqttPackets.readPublish(0x30, hex("0003 612f62 7b7d"))
        assertEquals("a/b", plain.topic)
        assertNull(plain.packetId)
        assertContentEquals("{}".encodeToByteArray(), plain.payload)
        val acked = MqttPackets.readPublish(0x32, hex("0001 74 0009 7a"))
        assertEquals(9, acked.packetId)
        assertContentEquals(byteArrayOf(0x7a), acked.payload)
        for (bad in listOf("", "00", "0005 6162", "0001 74 00")) {
            assertFailsWith<MqttException>(bad) { MqttPackets.readPublish(0x32, hex(bad)) }
        }
        assertEquals(7 to 0, MqttPackets.readSuback(hex("0007 00")))
        assertEquals(7 to 0x80, MqttPackets.readSuback(hex("0007 80")))
        assertNull(MqttPackets.readSuback(hex("0007")))
    }
}
