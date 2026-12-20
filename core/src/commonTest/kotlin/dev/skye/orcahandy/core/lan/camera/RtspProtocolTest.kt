package dev.skye.orcahandy.core.lan.camera

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull

/** RTSP's shared pieces on every platform; RtspWireTest reads them off a stream on Android. */
class RtspProtocolTest {
    @Test
    fun requestsAndTheirRefusals() {
        val bytes = RtspRequests.encode("OPTIONS", "rtsps://192.0.2.10:322/streaming/live/1", 1, listOf("User-Agent" to "OrcaHandy"))
        assertEquals("OPTIONS rtsps://192.0.2.10:322/streaming/live/1 RTSP/1.0\r\nCSeq: 1\r\nUser-Agent: OrcaHandy\r\n\r\n", bytes.decodeToString())
        val refused = assertFailsWith<IllegalArgumentException> {
            RtspRequests.encode("PLAY", "rtsps://h/x", 2, listOf("Session" to "abc\r\nX-Injected: 1"))
        }
        assertFalse(refused.message.orEmpty().contains("abc"))
        assertEquals("RTSP/1.0 501 Not Implemented\r\nCSeq: 9\r\n\r\n", RtspRequests.notImplemented(9).decodeToString())
        assertEquals("RTSP/1.0 501 Not Implemented\r\n\r\n", RtspRequests.notImplemented(null).decodeToString())
    }

    @Test
    fun messagesSessionsAndTransports() {
        val message = RtspMessage("RTSP/1.0 401 Unauthorized", listOf("CSeq" to " 4", "WWW-Authenticate" to "Basic", "www-authenticate" to "Digest"), ByteArray(0))
        assertEquals(401, message.statusCode)
        assertEquals(4, message.cseq)
        assertEquals(listOf("Basic", "Digest"), message.headers("WWW-Authenticate"))
        assertNull(message.header("Session"))
        assertEquals(-1, RtspMessage("ANNOUNCE rtsp://x RTSP/1.0", emptyList(), ByteArray(0)).statusCode)
        val session = RtspSession.parse("5E551077;timeout=65")
        assertEquals("5E551077", session.id)
        assertEquals(65, session.timeoutSeconds)
        assertEquals(RtspSession.DEFAULT_TIMEOUT_SECONDS, RtspSession.parse("abc").timeoutSeconds)
        assertFalse(session.toString().contains("5E551077"))
        assertFailsWith<RtspProtocolException> { RtspSession.parse("bad id") }
        assertEquals(0 to 1, interleavedChannels("RTP/AVP/TCP;unicast;interleaved=0-1"))
        assertEquals(4 to 5, interleavedChannels("RTP/AVP/TCP;unicast;interleaved=4"))
        assertEquals(2 to 3, interleavedChannels("RTP/AVP/TCP;interleaved=2-3;ssrc=1234"))
        assertEquals(0 to 1, interleavedChannels(null))
        assertFailsWith<RtspProtocolException> { interleavedChannels("RTP/AVP/TCP;interleaved=300") }
    }
}
