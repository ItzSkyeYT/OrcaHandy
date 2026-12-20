package dev.skye.orcahandy.app.ui

import dev.skye.orcahandy.core.camera.CameraKind
import dev.skye.orcahandy.core.camera.CustomCamera
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class CamAtHostTest {
    private val cam = CustomCamera("c", "Cam", CameraKind.RTSP, "rtsp://192.0.2.50:8554/live", username = "orcahandy", password = "x".repeat(16))

    @Test
    fun movesOnlyTheHost() {
        assertEquals("rtsp://100.101.102.103:8554/live", cam.atHost("100.101.102.103").url)
        assertEquals("rtsp://[fd7a:115c:a1e0::1]:8554/live", cam.atHost("fd7a:115c:a1e0::1").url)
        assertSame(cam, cam.atHost("192.0.2.50"))
        // Everything else about the camera stays.
        assertEquals(cam.copy(url = "rtsp://100.101.102.103:8554/live"), cam.atHost("100.101.102.103"))
    }

    @Test
    fun escapedPartsStayAsTheyWere() {
        val odd = cam.copy(url = "rtsp://192.0.2.50:8554/my%20cam/live")
        assertEquals("rtsp://100.101.102.103:8554/my%20cam/live", odd.atHost("100.101.102.103").url)
    }
}
