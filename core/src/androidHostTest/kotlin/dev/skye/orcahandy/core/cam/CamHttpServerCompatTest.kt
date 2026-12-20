package dev.skye.orcahandy.core.cam

import dev.skye.orcahandy.camcore.CAM_USERNAME
import dev.skye.orcahandy.camcore.CamAccess
import dev.skye.orcahandy.camcore.CamControls
import dev.skye.orcahandy.camcore.CamHttpServer
import dev.skye.orcahandy.camcore.CamLens
import dev.skye.orcahandy.camcore.CamStatus
import dev.skye.orcahandy.core.camera.CameraKind
import dev.skye.orcahandy.core.camera.CustomCamera
import dev.skye.orcahandy.core.camera.HttpCameraClient
import dev.skye.orcahandy.core.camera.IpCameraControl
import dev.skye.orcahandy.core.camera.MjpegStream
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** OrcaHandy's existing IP camera controls and MJPEG reader, unchanged, against OrcaHandy Cam. */
class CamHttpServerCompatTest {
    private val password = "pair-1234-ABCD-wxyz"
    private val calls = CopyOnWriteArrayList<String>()
    private val controls = object : CamControls {
        // Another phone's lens ids (ultrawide 5): OrcaHandy must use Cam's own ids.
        override fun status() = CamStatus(true, 1, 40, "0", listOf(CamLens("5", "0.6x", 0.6f, false), CamLens("0", "1x", 1f, true), CamLens("3", "3x", 3f, true)), 1f, 0, false, 1920, 1080, 30)
        override fun setLens(id: String) = true.also { calls += "lens $id" }
        override fun setZoom(ratio: Float) = true.also { calls += "zoom $ratio" }
        override fun setExposure(ev: Int) = true.also { calls += "exposure $ev" }
        override fun focusAt(x: Float, y: Float) = true.also { calls += "focus $x,$y" }
        override fun refocus() = true.also { calls += "refocus" }
        override fun setTorch(on: Boolean) = true
        override fun setWhiteBalance(mode: String) = true
    }
    private val server = CamHttpServer(CamAccess(password), controls, port = 0, bind = InetAddress.getLoopbackAddress())
    private val port = server.start()
    private val camera = CustomCamera("cam", "Cam", CameraKind.MJPEG, "http://127.0.0.1:$port/video/mjpeg", username = CAM_USERNAME, password = password)

    @After
    fun cleanUp() = server.close()

    @Test
    fun orcaHandysIpCameraControlsDriveCam() {
        val control = assertNotNullAndGet(IpCameraControl.detect(camera, timeoutMs = 3_000, controlPort = port))
        assertTrue(checkNotNull(control.status()).streaming)
        assertEquals(IpCameraControl.Lens.MAIN, control.lensOnShow())
        control.setLens(IpCameraControl.Lens.ULTRAWIDE)
        control.setZoom(1.5f)
        control.setExposure(-3)
        control.focusAt(0.5f, 0.4f)
        control.refocus()
        assertEquals(listOf("lens 5", "zoom 1.5", "exposure -3", "focus 0.5,0.4", "refocus"), calls.toList())
    }

    @Test
    fun orcaHandysMjpegReaderReadsCam() {
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 9, 8, 7, 0xFF.toByte(), 0xD9.toByte())
        val feeder = Thread { repeat(30) { server.publishJpeg(jpeg, it * 100_000L); Thread.sleep(50) } }.apply { start() }
        HttpCameraClient(camera).use { client ->
            client.get().use { response ->
                val frame = MjpegStream(response.body, boundaryHint = MjpegStream.boundaryFrom(response.header("content-type"))).nextFrame()
                assertArrayEquals(jpeg, frame)
            }
        }
        feeder.join()
    }

    private fun <T> assertNotNullAndGet(value: T?): T {
        assertNotNull("OrcaHandy did not find Cam's control API", value)
        return value!!
    }
}
