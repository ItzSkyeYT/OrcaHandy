package dev.skye.orcahandy.app.ui

import dev.skye.orcahandy.camcore.CamPairing
import dev.skye.orcahandy.camcore.Pairing
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class CamPairingPrefillTest {
    private val password = CamPairing.newPassword()

    @Test
    fun aPairingLinkBecomesAnRtspCameraOnTheFirstAddress() {
        val link = CamPairing.link(Pairing("Printer cam", listOf("192.0.2.7", "100.64.0.9"), password = password))
        val prefill = camPrefill(link)!!
        assertEquals("Printer cam", prefill.name)
        assertEquals("rtsp://192.0.2.7:8554/live", prefill.address)
        assertEquals("orcahandy", prefill.username)
        assertEquals(password, prefill.password)
        assertFalse(prefill.toString().contains(password))
    }

    @Test
    fun ipv6GetsBrackets() {
        val link = CamPairing.link(Pairing("Cam", listOf("fd7a:115c:a1e0::5"), rtspPort = 9554, password = password))
        assertEquals("rtsp://[fd7a:115c:a1e0::5]:9554/live", camPrefill(link)!!.address)
    }

    @Test
    fun anythingElseIsLeftAlone() {
        assertNull(camPrefill("rtsp://192.0.2.7:8554/live"))
        assertNull(camPrefill("orcahandy-cam://pair?v=1"))
    }

    @Test
    fun aCamIsTriedAtEveryAddressItsCodeListsItsOwnFirst() {
        val link = CamPairing.link(Pairing("Printer cam", listOf("192.0.2.7", "100.64.0.9", "fd7a:115c:a1e0::5"), password = password))
        val cam = dev.skye.orcahandy.core.camera.CustomCamera(
            "c1", "Printer cam", dev.skye.orcahandy.core.camera.CameraKind.RTSP, "rtsp://192.0.2.7:8554/live", "orcahandy", password, pairing = link,
        )
        assertEquals(listOf("192.0.2.7", "100.64.0.9", "fd7a:115c:a1e0::5"), camHosts(cam))
        // Added before pairing codes were kept: its own address only.
        assertEquals(listOf("192.0.2.7"), camHosts(cam.copy(pairing = "")))
        // Moved by hand to another address: that one first, then the code's.
        assertEquals("192.0.2.99", camHosts(cam.copy(url = "rtsp://192.0.2.99:8554/live")).first())
    }
}
