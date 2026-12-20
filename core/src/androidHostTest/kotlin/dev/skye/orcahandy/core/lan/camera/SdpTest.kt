@file:OptIn(kotlin.io.encoding.ExperimentalEncodingApi::class)

package dev.skye.orcahandy.core.lan.camera

import dev.skye.orcahandy.core.lan.camera.H264Samples.PPS
import dev.skye.orcahandy.core.lan.camera.H264Samples.SPS
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SdpTest {
    @Test
    fun live555StyleDescription() {
        val description = Sdp.parse(FakeRtspsServer.DEFAULT_SDP)
        assertEquals("*", description.sessionControl)
        val video = description.video!!
        assertEquals(96, video.payloadType)
        assertEquals(90_000, video.clockRate)
        assertEquals("track1", video.control)
        assertEquals(1, video.packetizationMode)
        assertEquals("640028", video.profileLevelId)
        assertArrayEquals(SPS, video.sps)
        assertArrayEquals(PPS, video.pps)
    }

    @Test
    fun picksTheH264TrackAmongOthers() {
        val description = Sdp.parse(
            """
            v=0
            o=- 0 0 IN IP4 192.0.2.10
            s=camera
            t=0 0
            m=audio 0 RTP/AVP 97
            a=rtpmap:97 MPEG4-GENERIC/16000/1
            a=control:trackID=0
            m=video 0 RTP/AVP 98 99
            a=rtpmap:98 H265/90000
            a=rtpmap:99 h264/90000
            a=fmtp:99 packetization-mode=1;sprop-parameter-sets=not-base64!,${kotlin.io.encoding.Base64.Default.encode(PPS)}
            a=framerate:30
            a=control:rtsps://192.0.2.10:322/streaming/live/1/trackID=2
            """.trimIndent(),
        )
        val video = description.video!!
        assertNull(description.sessionControl)
        assertEquals(99, video.payloadType)
        assertEquals("rtsps://192.0.2.10:322/streaming/live/1/trackID=2", video.control)
        assertNull("the bad SPS is ignored", video.sps)
        assertArrayEquals(PPS, video.pps)
        assertEquals(30.0, video.frameRate!!, 0.0)
    }

    @Test
    fun noH264MeansNoVideo() {
        assertNull(Sdp.parse("v=0\r\nm=video 0 RTP/AVP 96\r\na=rtpmap:96 H265/90000\r\n").video)
        assertNull(Sdp.parse("not sdp at all").video)
        // Attributes after a malformed m= line do not leak to the session level.
        assertNull(Sdp.parse("v=0\r\nm=broken\r\na=control:track9\r\n").sessionControl)
    }

    @Test
    fun withoutSpropTheParameterSetsComeInBand() {
        val video = Sdp.parse("m=video 0 RTP/AVP 96\na=rtpmap:96 H264/90000\na=fmtp:96 packetization-mode=1\n").video!!
        assertNull(video.sps)
        assertNull(video.pps)
        assertNull(video.control)
    }

    @Test
    fun controlUrlsResolveAgainstTheBase() {
        val base = "rtsps://192.0.2.10:322/streaming/live/1/"
        assertEquals("rtsps://192.0.2.10:322/streaming/live/1/track1", Sdp.resolveControl(base, "track1"))
        assertEquals("rtsps://192.0.2.10:322/streaming/live/1/track1", Sdp.resolveControl(base.trimEnd('/'), "track1"))
        assertEquals(base, Sdp.resolveControl(base, "*"))
        assertEquals(base, Sdp.resolveControl(base, null))
        assertEquals("rtsp://192.0.2.10/other", Sdp.resolveControl(base, "rtsp://192.0.2.10/other"))
    }
}
