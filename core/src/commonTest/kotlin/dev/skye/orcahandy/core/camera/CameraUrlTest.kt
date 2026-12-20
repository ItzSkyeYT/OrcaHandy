package dev.skye.orcahandy.core.camera

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CameraUrlTest {
    private fun ok(text: String, kind: CameraKind = CameraKind.RTSP): CameraUrl =
        (CameraUrl.parse(text, kind) as CameraUrl.Result.Ok).url

    private fun problem(text: String, kind: CameraKind = CameraKind.RTSP): String =
        (CameraUrl.parse(text, kind) as CameraUrl.Result.Problem).message

    @Test
    fun readsAnRtspAddress() {
        val url = ok("rtsp://192.0.2.10:8554/cam/stream?x=1")
        assertEquals("rtsp", url.scheme)
        assertEquals("192.0.2.10", url.host)
        assertEquals(8554, url.port)
        assertEquals("/cam/stream?x=1", url.pathAndQuery)
        assertNull(url.username)
        assertEquals("rtsp://192.0.2.10:8554/cam/stream?x=1", url.withoutUserInfo())
        assertFalse(url.isSecure)
    }

    @Test
    fun aMissingSchemeGetsTheKindsUsualOne() {
        assertEquals("rtsp://192.0.2.10:554/live", ok("192.0.2.10:554/live").withoutUserInfo())
        assertEquals("http://cam.local/snap.jpg", ok("cam.local/snap.jpg", CameraKind.SNAPSHOT).withoutUserInfo())
    }

    @Test
    fun usualPortsFollowTheScheme() {
        assertEquals(554, ok("rtsp://192.0.2.10/a").effectivePort)
        assertEquals(322, ok("rtsps://192.0.2.10/a").effectivePort)
        assertEquals(80, ok("http://192.0.2.10/a", CameraKind.MJPEG).effectivePort)
        assertEquals(443, ok("https://192.0.2.10/a", CameraKind.MJPEG).effectivePort)
        assertTrue(ok("rtsps://192.0.2.10/a").isSecure)
    }

    @Test
    fun userInfoIsTakenOutAndNeverKept() {
        val url = ok("rtsp://admin:p%40ss%3Aword@192.0.2.10/stream")
        assertEquals("admin", url.username)
        assertEquals("p@ss:word", url.password)
        assertEquals("rtsp://192.0.2.10/stream", url.withoutUserInfo())
        assertFalse(url.toString().contains("p@ss"))
        assertFalse(url.toString().contains("stream"))
    }

    @Test
    fun anAtSignInThePasswordIsHandled() {
        val url = ok("rtsp://admin:a@b@192.0.2.10/s")
        assertEquals("admin", url.username)
        assertEquals("a@b", url.password)
        assertEquals("192.0.2.10", url.host)
    }

    @Test
    fun ipv6LiteralsKeepTheirBrackets() {
        val url = ok("rtsp://[2001:db8::10]:8554/s")
        assertEquals("2001:db8::10", url.host)
        assertEquals("rtsp://[2001:db8::10]:8554/s", url.withoutUserInfo())
        assertEquals("[2001:db8::10]:8554", url.displayHost())
    }

    @Test
    fun aQueryWithoutAPathGetsASlash() {
        assertEquals("/?token=1", ok("http://192.0.2.10?token=1", CameraKind.SNAPSHOT).pathAndQuery)
    }

    @Test
    fun rejectsTheWrongSchemeForTheKind() {
        assertTrue(problem("http://192.0.2.10/x").contains("rtsp://"))
        assertTrue(problem("rtsp://192.0.2.10/x", CameraKind.MJPEG).contains("http://"))
    }

    @Test
    fun rejectsJunk() {
        assertTrue(problem("").isNotEmpty())
        assertTrue(problem("rtsp://bad host/x").contains("spaces"))
        assertTrue(problem("rtsp://192.0.2.10:99999/x").contains("port"))
        assertTrue(problem("rtsp://192.0.2.10:abc/x").contains("port"))
        assertTrue(problem("rtsp://[::1/x").contains("]"))
        assertTrue(problem("rtsp://-bad-/x").isNotEmpty())
        assertTrue(problem("rtsp://" + "a".repeat(3000)).contains("long"))
    }

    @Test
    fun theHostIsLowerCased() {
        assertEquals("cam.example", ok("RTSP://CAM.Example/S").host)
    }
}
