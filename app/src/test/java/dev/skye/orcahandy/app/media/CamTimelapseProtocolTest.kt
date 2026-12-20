package dev.skye.orcahandy.app.media

import dev.skye.orcahandy.camcore.CAM_USERNAME
import dev.skye.orcahandy.camcore.CamAccess
import dev.skye.orcahandy.camcore.CamControls
import dev.skye.orcahandy.camcore.CamHttpServer
import dev.skye.orcahandy.camcore.CamStatus
import dev.skye.orcahandy.camcore.CamTimelapseStore
import dev.skye.orcahandy.core.camera.CameraKind
import dev.skye.orcahandy.core.camera.CustomCamera
import dev.skye.orcahandy.core.camera.HttpCameraClient
import java.io.File
import java.net.InetAddress
import java.nio.file.Files
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * OrcaHandy's side of the Cam's timelapse (#45) against the Cam's own web server and store: the same
 * client and addresses TimelapseRecorder uses (camGet: a SNAPSHOT camera at http://host:port/timelapse/...),
 * signed in with Digest as the Cam asks, query strings and all.
 */
class CamTimelapseProtocolTest {
    private val password = "test-pair-QWERTY-9876"
    private val root: File = Files.createTempDirectory("cam-protocol").toFile()
    private var shots = 0
    private val video = ByteArray(200_000) { (it * 31 % 251).toByte() }

    private object Inline : AbstractExecutorService() {
        override fun execute(command: Runnable) = command.run()
        override fun shutdown() = Unit
        override fun shutdownNow(): MutableList<Runnable> = mutableListOf()
        override fun isShutdown() = false
        override fun isTerminated() = false
        override fun awaitTermination(timeout: Long, unit: TimeUnit) = true
    }

    private val store = CamTimelapseStore(
        root,
        takePicture = { byteArrayOf(-1, -40, (shots++).toByte()) },
        makeVideo = { _, out -> out.writeBytes(video); true },
        worker = Inline,
    )

    private object NoControls : CamControls {
        override fun status() = CamStatus(true, 0, 0, null, emptyList(), 1f, 0, false, 1280, 720, 30)
        override fun setLens(id: String) = false
        override fun setZoom(ratio: Float) = false
        override fun setExposure(ev: Int) = false
        override fun focusAt(x: Float, y: Float) = false
        override fun refocus() = false
        override fun setTorch(on: Boolean) = false
        override fun setWhiteBalance(mode: String) = false
    }

    // Open at home, as a Cam may be: the timelapse must still ask for the password.
    private val server = CamHttpServer(CamAccess(password, open = true), NoControls, port = 0, bind = InetAddress.getLoopbackAddress(), timelapse = store)
    private val port = server.start()

    @After
    fun cleanUp() {
        server.close()
        root.deleteRecursively()
    }

    /** As camGet builds it. */
    private fun get(path: String, pw: String = password): HttpCameraClient.Response {
        val camera = CustomCamera("cam", "Cam", CameraKind.SNAPSHOT, "http://127.0.0.1:$port$path", username = CAM_USERNAME, password = pw)
        return HttpCameraClient(camera, timeoutMs = 5_000).get()
    }

    private fun text(path: String) = get(path).use { String(it.body.readBytes(), Charsets.UTF_8) }

    @Test
    fun aWholePrint() {
        val key = "oh1abc-lz9x2k"
        val counts = List(3) { get("/timelapse/frame?job=$key").use { String(it.body.readBytes()).trim() } }
        assertEquals(listOf("OK 1", "OK 2", "OK 3"), counts)
        assertEquals(3, camPictureCount("OK 3\n"))
        assertEquals("taking" to 0L, camStatusEntry(text("/timelapse/status"), key))

        get("/timelapse/finish?job=$key").use { assertEquals(200, it.status) }
        val (state, bytes) = camStatusEntry(text("/timelapse/status"), key)!!
        assertEquals("ready", state)
        assertEquals(video.size.toLong(), bytes)

        val fetched = get("/timelapse/video?job=$key").use { it.body.readBytes() }
        assertArrayEquals(video, fetched)

        get("/timelapse/delete?job=$key").use { assertEquals(200, it.status) }
        assertNull(camStatusEntry(text("/timelapse/status"), key))
    }

    @Test
    fun aWrongPasswordAndAPictureRefusedSaySo() {
        try {
            get("/timelapse/status", pw = "not-the-password-123").close()
            fail("signed in with the wrong password")
        } catch (expected: dev.skye.orcahandy.core.lan.camera.CameraException) {
            assertTrue(expected.message!!.contains("refused", ignoreCase = true))
        }
        get("/timelapse/frame?job=done1").close()
        get("/timelapse/frame?job=done1").close()
        get("/timelapse/finish?job=done1").close()
        // A finished print takes no more pictures: OrcaHandy sees an error, not a silent success.
        try {
            get("/timelapse/frame?job=done1").close()
            fail("a picture for a finished print was taken")
        } catch (expected: dev.skye.orcahandy.core.lan.camera.CameraException) {
            assertTrue(expected.message!!.contains("409"))
        }
    }

    @Test
    fun thePrintersVideoNameIsReadFromItsJobOnly() {
        // Since 20 Dec a Cam names the printer's own video it copied, before the job's videos.
        val json = """{"jobs":[{"id":"pw1-0_a","pictures":0,"state":"ready","bytes":5,"name":"Hex","printer_video":"video_2026-12-19_12-40-48.mp4","videos":[{"lens":"0","label":"normal","bytes":5}]},""" +
            """{"id":"pw1-0_b","pictures":0,"state":"ready","bytes":5,"videos":[{"lens":"0","label":"normal","bytes":5}]}]}"""
        org.junit.Assert.assertEquals("video_2026-12-19_12-40-48.mp4", camStatusPrinterVideo(json, "pw1-0_a"))
        org.junit.Assert.assertNull(camStatusPrinterVideo(json, "pw1-0_b"))
        org.junit.Assert.assertNull(camStatusPrinterVideo(json, "pw1-0_c"))
        // The videos still read as before (an older OrcaHandy reads them the same way).
        org.junit.Assert.assertEquals(listOf(CamVideo("0", "normal", 5)), camStatusVideos(json, "pw1-0_a"))
    }
}
