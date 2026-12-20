package dev.skye.orcahandy.core.lan.camera

import java.io.ByteArrayInputStream
import java.io.InputStream
import java.net.SocketTimeoutException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** RTSP message framing, its limits, and RTCP reports. */
class RtspWireTest {
    private fun reader(text: String) = RtspReader(ByteArrayInputStream(text.toByteArray(Charsets.ISO_8859_1)))

    private fun far() = System.nanoTime() + 5_000_000_000L

    private fun read(text: String): RtspMessage {
        val r = reader(text)
        return r.readMessage(r.readByte(), far())
    }

    private fun assertRejected(text: String) {
        try {
            read(text)
            fail("accepted: ${text.take(40)}")
        } catch (expected: RtspProtocolException) {
            // Refused.
        }
    }

    @Test
    fun responsesWithBodies() {
        val message = read("RTSP/1.0 200 OK\r\nCSeq: 3\r\nContent-Type: application/sdp\r\ncontent-length: 5\r\n\r\nv=0\r\nextra")
        assertTrue(message.isResponse)
        assertEquals(200, message.statusCode)
        assertEquals(3, message.cseq)
        assertEquals("application/sdp", message.header("content-type"))
        assertArrayEquals("v=0\r\n".toByteArray(), message.body)
    }

    @Test
    fun foldedHeadersAndServerRequests() {
        val message = read("ANNOUNCE rtsp://x RTSP/1.0\nCSeq: 9\nX-Long: a\n  b\n\n")
        assertFalse(message.isResponse)
        assertEquals(-1, message.statusCode)
        assertEquals("a b", message.header("X-Long"))
        assertEquals("RTSP/1.0 501 Not Implemented\r\nCSeq: 9\r\n\r\n", String(RtspRequests.notImplemented(message.cseq)))
    }

    @Test
    fun limitsAreEnforced() {
        assertRejected("RTSP/1.0 200 OK\r\nX: " + "a".repeat(RtspReader.MAX_LINE_BYTES) + "\r\n\r\n")
        assertRejected("RTSP/1.0 200 OK\r\n" + (1..RtspReader.MAX_HEADERS + 1).joinToString("") { "X-$it: 1\r\n" } + "\r\n")
        assertRejected("RTSP/1.0 200 OK\r\n" + (1..40).joinToString("") { "X-$it: ${"b".repeat(500)}\r\n" } + "\r\n")
        assertRejected("RTSP/1.0 200 OK\r\nContent-Length: ${RtspReader.MAX_BODY_BYTES + 1}\r\n\r\n")
        assertRejected("RTSP/1.0 200 OK\r\nContent-Length: -1\r\n\r\n")
        assertRejected("RTSP/1.0 200 OK\r\nContent-Length: lots\r\n\r\n")
        assertRejected("RTSP/1.0 200 OK\r\nno colon here\r\n\r\n")
    }

    @Test
    fun aTricklingServerHitsTheDeadline() {
        // One byte at a time, each read taking 30 ms: the 100 ms deadline must end it well before the line does.
        val slow = object : InputStream() {
            override fun read(): Int {
                Thread.sleep(30)
                return 'a'.code
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                b[off] = read().toByte()
                return 1
            }
        }
        val r = RtspReader(slow)
        val started = System.nanoTime()
        try {
            r.readFully(ByteArray(1000), 0, 1000, System.nanoTime() + 100_000_000L)
            fail("no timeout")
        } catch (expected: SocketTimeoutException) {
            assertTrue((System.nanoTime() - started) / 1_000_000 < 1_000)
        }
    }

    @Test
    fun requestsRefuseLineBreaksInFields() {
        val bytes = RtspRequests.encode("OPTIONS", "rtsps://192.0.2.10:322/streaming/live/1", 1, listOf("User-Agent" to "OrcaHandy"))
        assertEquals(
            "OPTIONS rtsps://192.0.2.10:322/streaming/live/1 RTSP/1.0\r\nCSeq: 1\r\nUser-Agent: OrcaHandy\r\n\r\n",
            String(bytes),
        )
        try {
            RtspRequests.encode("PLAY", "rtsps://h/x", 2, listOf("Session" to "abc\r\nX-Injected: 1"))
            fail("accepted a line break")
        } catch (expected: IllegalArgumentException) {
            assertFalse(expected.message.orEmpty().contains("abc"))
        }
    }

    @Test
    fun sessionAndTransportHeaders() {
        val session = RtspSession.parse("5E551077;timeout=65")
        assertEquals("5E551077", session.id)
        assertEquals(65, session.timeoutSeconds)
        assertEquals(RtspSession.DEFAULT_TIMEOUT_SECONDS, RtspSession.parse("abc").timeoutSeconds)
        assertFalse(session.toString().contains("5E551077"))
        try {
            RtspSession.parse("bad id")
            fail("accepted a session id with a space")
        } catch (expected: RtspProtocolException) {
            // Refused.
        }
        assertEquals(0 to 1, interleavedChannels("RTP/AVP/TCP;unicast;interleaved=0-1"))
        assertEquals(4 to 5, interleavedChannels("RTP/AVP/TCP;unicast;interleaved=4"))
        assertEquals(2 to 3, interleavedChannels("RTP/AVP/TCP;interleaved=2-3;ssrc=1234"))
        assertEquals(0 to 1, interleavedChannels(null))
    }

    @Test
    fun receiverReportsCountLossAndEchoTheSenderReport() {
        val stats = RtpReceiverStats(90_000, originNanos = 0)
        assertEquals(null, stats.receiverReport(1, "x", 0))
        // Sequence 100..109 with 103 and 104 missing.
        for (sequence in 100..109) {
            if (sequence == 103 || sequence == 104) continue
            stats.onRtp(sequence, sequence * 3000L, 0xCAFEL, sequence * 33_333_333L)
        }
        stats.onSenderReport(0xABCD1234L, 1_000_000_000L)
        val report = stats.receiverReport(0x11223344L, "orca-mobile", 1_500_000_000L)!!

        assertEquals(0x81, report[0].toInt() and 0xFF)
        assertEquals(RtpReceiverStats.PT_RR, report[1].toInt() and 0xFF)
        assertEquals(7, RtpPacket.u16(report, 2))
        assertEquals(0x11223344L, RtpPacket.u32(report, 4))
        assertEquals(0xCAFEL, RtpPacket.u32(report, 8))
        assertEquals(2L * 256 / 10, (report[12].toInt() and 0xFF).toLong()) // fraction lost
        assertEquals(2L, RtpPacket.u32(report, 12) and 0xFFFFFF) // cumulative lost
        assertEquals(109L, RtpPacket.u32(report, 16)) // extended highest sequence
        assertEquals(0xABCD1234L, RtpPacket.u32(report, 24)) // LSR
        assertEquals(32768L, RtpPacket.u32(report, 28)) // DLSR: 0.5 s in 1/65536 s
        // SDES with the CNAME, padded to 32 bits.
        assertEquals(RtpReceiverStats.PT_SDES, report[33].toInt() and 0xFF)
        assertEquals(0, report.size % 4)
        assertEquals((report.size - 32) / 4 - 1, RtpPacket.u16(report, 34))
        assertEquals("orca-mobile", String(report, 42, report[41].toInt()))

        // The next interval saw no loss.
        stats.onRtp(110, 330_000, 0xCAFEL, 3_666_666_630L)
        val next = stats.receiverReport(0x11223344L, "orca-mobile", 4_000_000_000L)!!
        assertEquals(0, next[12].toInt())
    }

    @Test
    fun sequenceWrapsCountCycles() {
        val stats = RtpReceiverStats(90_000, originNanos = 0)
        for (sequence in listOf(65534, 65535, 0, 1)) stats.onRtp(sequence, 0, 1, 0)
        val report = stats.receiverReport(2, "x", 0)!!
        assertEquals(65536L + 1, RtpPacket.u32(report, 16))
        assertEquals(0L, RtpPacket.u32(report, 12) and 0xFFFFFF)
    }

    @Test
    fun rtcpFromThePrinterIsRead() {
        val sr = FakeRtspsServer.senderReport(0x0000ABCDL, 0x12340000L)
        val compound = sr + FakeRtspsServer.bye()
        val summary = RtcpReader.read(compound, compound.size)
        assertEquals(0xABCD1234L, summary.senderReportNtpMiddle)
        assertTrue(summary.bye)
        val truncated = RtcpReader.read(sr, 10)
        assertEquals(null, truncated.senderReportNtpMiddle)
        assertFalse(truncated.bye)
    }
}
