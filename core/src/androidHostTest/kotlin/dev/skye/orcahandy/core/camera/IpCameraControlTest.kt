package dev.skye.orcahandy.core.camera

import java.io.Closeable
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IpCameraControlTest {
    private val closeables = mutableListOf<Closeable>()

    @After
    fun cleanUp() {
        closeables.reversed().forEach { runCatching { it.close() } }
    }

    /** A fake camera app on loopback: answers control/status, and records every other request. */
    private inner class FakeApp(
        private val statusBody: String = STATUS,
        private val statusCode: Int = 200,
        /** The height of the frames its MJPEG stream sends (1076: the ultrawide, 1080: the main lens). */
        private val mjpegRows: Int = 1080,
    ) : Closeable {
        private val socket = ServerSocket(0, 20, InetAddress.getLoopbackAddress())
        val port: Int get() = socket.localPort
        val targets = CopyOnWriteArrayList<String>()
        val auth = CopyOnWriteArrayList<String?>()

        init {
            closeables += this
            Thread({
                while (true) {
                    val client = try {
                        socket.accept()
                    } catch (closed: Exception) {
                        break
                    }
                    Thread({ serve(client) }).apply { isDaemon = true }.start()
                }
            }).apply { isDaemon = true }.start()
        }

        private fun serve(client: Socket) {
            try {
                val input = client.getInputStream()
                val first = readLine(input) ?: return
                var authorization: String? = null
                while (true) {
                    val line = readLine(input) ?: return
                    if (line.isEmpty()) break
                    if (line.lowercase().startsWith("authorization:")) authorization = line.substringAfter(':').trim()
                }
                val target = first.split(' ')[1]
                targets += target
                auth += authorization
                val out = client.getOutputStream()
                if (target.startsWith("/video/mjpeg")) {
                    val frame = jpegHeader(mjpegRows)
                    out.write("HTTP/1.1 200 OK\r\nContent-Type: multipart/x-mixed-replace; boundary=frame\r\n\r\n".toByteArray())
                    out.write("--frame\r\nContent-Type: image/jpeg\r\nContent-Length: ${frame.size}\r\n\r\n".toByteArray())
                    out.write(frame)
                    out.flush()
                    return
                }
                val body = if (target.startsWith("/control/status")) statusBody else "<html>ok</html>"
                val code = if (target.startsWith("/control/status")) statusCode else 200
                out.write("HTTP/1.1 $code X\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body".toByteArray())
                out.flush()
            } catch (ignored: Exception) {
                // The client went away.
            } finally {
                runCatching { client.close() }
            }
        }

        override fun close() {
            runCatching { socket.close() }
        }

        private fun readLine(input: InputStream): String? {
            val sb = StringBuilder()
            while (true) {
                val b = input.read()
                if (b < 0) return null
                if (b == '\n'.code) return sb.toString().trimEnd('\r')
                sb.append(b.toChar())
            }
        }
    }

    /** The start of a JPEG: SOI, a JFIF segment, and a baseline frame header of [rows] x 1440. */
    private fun jpegHeader(rows: Int): ByteArray {
        val bytes = intArrayOf(
            0xFF, 0xD8,
            0xFF, 0xE0, 0x00, 0x10, 0x4A, 0x46, 0x49, 0x46, 0x00, 0x01, 0x01, 0x00, 0x00, 0x01, 0x00, 0x01, 0x00, 0x00,
            0xFF, 0xC0, 0x00, 0x11, 0x08, rows shr 8, rows and 0xFF, 0x05, 0xA0,
            0x03, 0x01, 0x22, 0x00, 0x02, 0x11, 0x01, 0x03, 0x11, 0x01,
            0xFF, 0xD9,
        )
        return ByteArray(bytes.size) { bytes[it].toByte() }
    }

    @Test
    fun theLensOnShowIsReadFromTheMjpegFramesHeight() {
        assertEquals(IpCameraControl.Lens.ULTRAWIDE, detect(FakeApp(mjpegRows = 1076)).lensOnShow())
        assertEquals(IpCameraControl.Lens.MAIN, detect(FakeApp(mjpegRows = 1080)).lensOnShow())
        assertNull(detect(FakeApp(mjpegRows = 1078)).lensOnShow())
    }

    @Test
    fun theFramesHeightIsFoundAfterOtherSegmentsAndNotPastTheScan() {
        val header = jpegHeader(1076)
        val noise = ByteArray(500) { 0x11 }
        assertEquals(1076, IpCameraControl.firstFrameRows((noise + header).inputStream()))
        // No frame header before the scan starts: nothing.
        val scanFirst = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xDA.toByte(), 0x00, 0x02)
        assertNull(IpCameraControl.firstFrameRows(scanFirst.inputStream()))
        assertNull(IpCameraControl.firstFrameRows("not a jpeg".toByteArray().inputStream()))
        assertNull(IpCameraControl.firstFrameRows((ByteArray(2_000) + header).inputStream(), limit = 1_000))
    }

    @Test
    fun rowsSayTheLensAsThePageReadsThem() {
        assertEquals(IpCameraControl.Lens.ULTRAWIDE, IpCameraControl.lensOfRows(1076))
        assertEquals(IpCameraControl.Lens.MAIN, IpCameraControl.lensOfRows(1080))
        assertNull(IpCameraControl.lensOfRows(1074)) // camera 3: not one the app offers
        assertNull(IpCameraControl.lensOfRows(0))
    }

    private fun camera(url: String, kind: CameraKind = CameraKind.MJPEG, user: String = "", password: String = "") =
        CustomCamera("c", "Cam", kind, url, username = user, password = password)

    private fun detect(app: FakeApp) =
        IpCameraControl.detect(camera("http://127.0.0.1:${app.port}/video/mjpeg"), timeoutMs = 2_000)!!

    @Test
    fun parsesTheStatusTheAppGives() {
        val status = IpCameraControl.parseStatus(STATUS)!!
        assertTrue(status.streaming)
        assertEquals(0, status.viewers)
        assertEquals(-1L, status.frameAgeMs)
        assertEquals(3, IpCameraControl.parseStatus("""{"streaming":false,"viewers":3,"frame_age_ms":120}""")!!.viewers)
    }

    @Test
    fun readsEveryCamLensTelephotoIncluded() {
        // As OrcaHandy Cam sends it on a Samsung Galaxy S10: the ultrawide, the main lens, and the telephoto
        // inside the main camera.
        val body = """{"streaming":true,"viewers":1,"frame_age_ms":40,"app":"orcahandy-cam","version":1,"lens":"0@2.0",""" +
            """"lenses":[{"id":"2","label":"0.5x","relative_zoom":0.5,"can_focus":false},""" +
            """{"id":"0","label":"1x","relative_zoom":1.0,"can_focus":true},""" +
            """{"id":"0@2.0","label":"2x","relative_zoom":2.0,"can_focus":true}],"zoom":2.0}"""
        val status = IpCameraControl.parseStatus(body)!!
        assertEquals("0@2.0", status.lens)
        assertEquals(listOf("0.5x", "1x", "2x"), status.lensList.map { it.label })
        assertEquals(listOf(false, true, true), status.lensList.map { it.canFocus })
        assertEquals(2f, status.lensList.last().relativeZoom)
    }

    @Test
    fun aCamSaysWhetherItsTorchIsOn() {
        // 17 Dec: the torch button only knew what it last sent; Cam's status has it ("has_torch" is another thing).
        val on = """{"streaming":true,"viewers":1,"frame_age_ms":40,"app":"orcahandy-cam","battery":84,"charging":true,""" +
            """"has_torch":true,"torch":true}"""
        assertEquals(true, IpCameraControl.parseStatus(on)!!.health!!.torch)
        val off = """{"streaming":true,"viewers":1,"frame_age_ms":40,"app":"orcahandy-cam","battery":84,"has_torch":true,"torch":false}"""
        assertEquals(false, IpCameraControl.parseStatus(off)!!.health!!.torch)
        // A camera that doesn't say: unknown, the button keeps what it last sent.
        assertNull(IpCameraControl.parseStatus("""{"streaming":true,"viewers":1,"frame_age_ms":40,"battery":50}""")!!.health!!.torch)
    }

    @Test
    fun aSleepingCamSaysSo() {
        assertTrue(IpCameraControl.parseStatus("""{"streaming":false,"viewers":0,"frame_age_ms":90000,"app":"orcahandy-cam","sleeping":true}""")!!.sleeping)
        assertEquals(false, IpCameraControl.parseStatus(STATUS)!!.sleeping)
    }

    @Test
    fun otherAnswersAreNotTheCameraApp() {
        assertNull(IpCameraControl.parseStatus("<html>hello</html>"))
        assertNull(IpCameraControl.parseStatus("""{"ok":true}"""))
        assertNull(IpCameraControl.parseStatus(""))
    }

    @Test
    fun anRtspAddressLooksOnTheAppsPort() {
        val parsed = (CameraUrl.parse("rtsp://127.0.0.1:8554/orcahandy", CameraKind.RTSP) as CameraUrl.Result.Ok).url
        assertEquals(listOf("http://127.0.0.1:4444"), IpCameraControl.candidates(parsed))
    }

    @Test
    fun anHttpAddressAlsoTriesItsOwnPort() {
        val parsed = (CameraUrl.parse("http://127.0.0.1:8080/video/mjpeg", CameraKind.MJPEG) as CameraUrl.Result.Ok).url
        assertEquals(listOf("http://127.0.0.1:4444", "http://127.0.0.1:8080"), IpCameraControl.candidates(parsed))
        val same = (CameraUrl.parse("http://127.0.0.1:4444/video/mjpeg", CameraKind.MJPEG) as CameraUrl.Result.Ok).url
        assertEquals(listOf("http://127.0.0.1:4444"), IpCameraControl.candidates(same))
    }

    @Test
    fun anRtspCameraIsFoundOnTheControlPort() {
        val app = FakeApp()
        val control = IpCameraControl.detect(camera("rtsp://127.0.0.1:8554/orcahandy", CameraKind.RTSP), 2_000, controlPort = app.port)
        assertNotNull(control)
        assertEquals("/control/status", app.targets.single())
    }

    @Test
    fun aCameraThatIsNotTheAppIsNotSupported() {
        assertNull(IpCameraControl.detect(camera("http://127.0.0.1:${FakeApp("<html>router</html>").port}/x"), 2_000))
        assertNull(IpCameraControl.detect(camera("http://127.0.0.1:${FakeApp(STATUS, 404).port}/x"), 2_000))
        // Nothing listening at all.
        val closedPort = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }
        assertNull(IpCameraControl.detect(camera("rtsp://127.0.0.1:8554/x", CameraKind.RTSP), 1_000, controlPort = closedPort))
    }

    @Test
    fun statusIsRead() {
        val app = FakeApp()
        val status = detect(app).status()!!
        assertTrue(status.streaming)
    }

    @Test
    fun sendsTheLensTheWayThePageDoes() {
        val app = FakeApp()
        val control = detect(app)
        control.setLens(IpCameraControl.Lens.MAIN)
        control.setLens(IpCameraControl.Lens.ULTRAWIDE)
        val sent = app.targets.filter { it.startsWith("/?camera=") }
        assertEquals(2, sent.size)
        assertTrue(sent[0].matches(Regex("/\\?camera=0&ts=\\d+")))
        assertTrue(sent[1].matches(Regex("/\\?camera=2&ts=\\d+")))
    }

    @Test
    fun sendsExposureAndKeepsItInRange() {
        val app = FakeApp()
        val control = detect(app)
        control.setExposure(-3)
        control.setExposure(40)
        val sent = app.targets.filter { it.startsWith("/?exposure=") }
        assertTrue(sent[0].startsWith("/?exposure=-3&ts="))
        assertTrue(sent[1].startsWith("/?exposure=10&ts="))
    }

    @Test
    fun sendsFocusPointAsEncodedFractions() {
        val app = FakeApp()
        val control = detect(app)
        control.focusAt(0.5f, 0.25f)
        control.focusAt(1.4f, -2f)
        control.refocus()
        val sent = app.targets.filter { !it.startsWith("/control") }
        assertTrue(sent[0].startsWith("/?focus_point=0.5000%2C0.2500&ts="))
        assertTrue(sent[1].startsWith("/?focus_point=1.0000%2C0.0000&ts="))
        assertTrue(sent[2].startsWith("/?focus_refocus=1&ts="))
    }

    @Test
    fun zoomIsSentWithOneDecimalWithinTheRange() {
        val app = FakeApp()
        val control = detect(app)
        control.setZoom(1.96f)
        control.setZoom(9f)
        control.setZoom(0.2f)
        val sent = app.targets.filter { it.startsWith("/?zoom=") }
        assertTrue(sent[0].startsWith("/?zoom=2.0&ts="))
        assertTrue(sent[1].startsWith("/?zoom=4.0&ts="))
        assertTrue(sent[2].startsWith("/?zoom=1.0&ts="))
        assertEquals(2.0f, IpCameraControl.roundZoom(1.96f), 0f)
    }

    @Test
    fun mainLensFocusesAndUltrawideDoesNot() {
        assertTrue(IpCameraControl.Lens.MAIN.canFocus)
        assertFalse(IpCameraControl.Lens.ULTRAWIDE.canFocus)
    }

    @Test
    fun theFakeAppNeverSeesCredentialsUnlessAsked() {
        val app = FakeApp()
        val control = IpCameraControl.detect(camera("http://127.0.0.1:${app.port}/x", user = "u", password = "p"), 2_000)!!
        control.setExposure(1)
        assertTrue(app.auth.all { it == null })
    }

    private companion object {
        const val STATUS = """{"streaming":true,"viewers":0,"frame_age_ms":-1}"""
    }

    @Test
    fun aCamsHealthIsReadAndSaidShortly() {
        val body = """{"streaming":true,"viewers":1,"frame_age_ms":40,"app":"orcahandy-cam","battery":18,"charging":false,""" +
            """"thermal":3,"quality":50,"quality_reason":"battery 18 %"}"""
        val health = IpCameraControl.parseStatus(body)!!.health!!
        assertEquals(IpCameraControl.CamHealth(18, false, 3, 50, "battery 18 %"), health)
        assertEquals("Battery 18 % · hot · softer picture", health.words())
        assertEquals("Battery 100 %, charging", IpCameraControl.CamHealth(100, true, 0, 100, null).words())
        // On a charger that can't keep up (a phone on a computer's USB port): said as it is, not "charging".
        val falling = IpCameraControl.parseStatus(
            """{"streaming":true,"viewers":0,"frame_age_ms":40,"battery":61,"charging":false,"falling":true,"thermal":0,"quality":100}""",
        )!!.health!!
        assertEquals(true, falling.falling)
        assertEquals("Battery 61 %, plugged in but falling", falling.words())
        // Android IP Camera and older Cams say none of it.
        assertNull(IpCameraControl.parseStatus("""{"streaming":false,"viewers":3,"frame_age_ms":120}""")!!.health)
    }
}
