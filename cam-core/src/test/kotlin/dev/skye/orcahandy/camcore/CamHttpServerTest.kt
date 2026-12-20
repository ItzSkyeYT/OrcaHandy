package dev.skye.orcahandy.camcore

import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CamHttpServerTest {
    private val password = "pair-1234-ABCD-wxyz"
    private val closeables = mutableListOf<Closeable>()

    @After
    fun cleanUp() {
        closeables.reversed().forEach { runCatching { it.close() } }
    }

    class FakeControls : CamControls {
        val calls = CopyOnWriteArrayList<String>()
        override fun status() = CamStatus(
            streaming = true, viewers = 1, frameAgeMs = 40, lens = "0",
            lenses = listOf(CamLens("2", "0.5x", 0.5f, false), CamLens("0", "1x", 1f, true)),
            zoom = 1.5f, exposure = -2, torch = false, width = 1920, height = 1080, fps = 30,
        )
        override fun setLens(id: String) = (id == "0" || id == "2").also { calls += "lens $id" }
        override fun setZoom(ratio: Float) = true.also { calls += "zoom $ratio" }
        override fun setExposure(ev: Int) = true.also { calls += "exposure $ev" }
        override fun focusAt(x: Float, y: Float) = true.also { calls += "focus $x,$y" }
        override fun refocus() = true.also { calls += "refocus" }
        override fun setTorch(on: Boolean) = true.also { calls += "torch $on" }
        override fun setWhiteBalance(mode: String) = true.also { calls += "wb $mode" }
        override fun setTurnRelay(url: String, user: String, password: String) = true.also { calls += "turn $url $user ${password.length}" }
    }

    private val controls = FakeControls()

    private fun server(open: Boolean = false): Pair<CamHttpServer, Int> {
        val server = CamHttpServer(CamAccess(password, open = open), controls, port = 0, bind = InetAddress.getLoopbackAddress())
        closeables += server
        return server to server.start()
    }

    private val basic = "Basic " + java.util.Base64.getEncoder().encodeToString("$CAM_USERNAME:$password".toByteArray())

    /** One request; the whole answer (the server closes the connection after it). */
    private fun get(port: Int, target: String, authorization: String? = basic): Pair<String, ByteArray> {
        Socket(InetAddress.getLoopbackAddress(), port).use { socket ->
            socket.soTimeout = 5_000
            val auth = authorization?.let { "Authorization: $it\r\n" }.orEmpty()
            socket.getOutputStream().write("GET $target HTTP/1.1\r\nHost: cam\r\n$auth\r\n".toByteArray())
            val all = socket.getInputStream().readBytes()
            val split = String(all, Charsets.ISO_8859_1).indexOf("\r\n\r\n")
            return String(all, 0, split, Charsets.ISO_8859_1) to all.copyOfRange(split + 4, all.size)
        }
    }

    @Test
    fun statusIsAndroidIpCamerasPlusCamsOwn() {
        val (_, port) = server()
        val (head, body) = get(port, "/control/status")
        assertTrue(head, head.startsWith("HTTP/1.1 200"))
        val json = String(body)
        listOf("\"streaming\":true", "\"viewers\":1", "\"frame_age_ms\":40", "\"app\":\"orcahandy-cam\"", "\"lens\":\"0\"",
            "{\"id\":\"2\",\"label\":\"0.5x\",\"relative_zoom\":0.5,\"can_focus\":false}", "\"exposure\":-2", "\"width\":1920")
            .forEach { assertTrue("missing $it in $json", json.contains(it)) }
    }

    @Test
    fun everyControlReachesTheCamera() {
        val (_, port) = server()
        listOf("/?camera=2&ts=1", "/?zoom=1.5", "/?exposure=-3", "/?focus_point=0.5000,0.4000", "/?focus_refocus=1", "/?torch=on", "/?white_balance=daylight")
            .forEach { target -> assertTrue(target, get(port, target).first.startsWith("HTTP/1.1 200")) }
        assertEquals(listOf("lens 2", "zoom 1.5", "exposure -3", "focus 0.5,0.4", "refocus", "torch true", "wb daylight"), controls.calls.toList())
    }

    @Test
    fun badValuesAreRefusedWithAReason() {
        val (_, port) = server()
        listOf("/?camera=7", "/?exposure=11", "/?exposure=x", "/?zoom=-1", "/?focus_point=2,0", "/?torch=maybe", "/?white_balance=purple")
            .forEach { target ->
                val (head, body) = get(port, target)
                assertTrue("$target: $head", head.startsWith("HTTP/1.1 400"))
                assertTrue(String(body).isNotBlank())
            }
    }

    @Test
    fun thePasswordIsNeededAndNeverSentBack() {
        val (_, port) = server()
        val (head, body) = get(port, "/control/status", authorization = null)
        assertTrue(head.startsWith("HTTP/1.1 401"))
        assertTrue(head.contains("WWW-Authenticate: Digest realm=\"OrcaHandy Cam\""))
        assertTrue(head.contains("WWW-Authenticate: Basic"))
        assertFalse((head + String(body)).contains(password))
        val wrong = "Basic " + java.util.Base64.getEncoder().encodeToString("$CAM_USERNAME:nope".toByteArray())
        assertTrue(get(port, "/control/status", wrong).first.startsWith("HTTP/1.1 401"))
        assertTrue(get(port, "/", authorization = null).first.startsWith("HTTP/1.1 401"))
    }

    @Test
    fun digestIsAccepted() {
        val (_, port) = server()
        val challenge = get(port, "/control/status", authorization = null).first
        val nonce = Regex("nonce=\"([^\"]+)\"").find(challenge)!!.groupValues[1]
        val ha1 = CamRtspServer.md5("$CAM_USERNAME:OrcaHandy Cam:$password")
        val ha2 = CamRtspServer.md5("GET:/control/status")
        val response = CamRtspServer.md5("$ha1:$nonce:00000001:abc:auth:$ha2")
        val digest = "Digest username=\"$CAM_USERNAME\", realm=\"OrcaHandy Cam\", nonce=\"$nonce\", uri=\"/control/status\", qop=auth, nc=00000001, cnonce=\"abc\", response=\"$response\""
        assertTrue(get(port, "/control/status", digest).first.startsWith("HTTP/1.1 200"))
    }

    @Test
    fun openOnTheHomeNetworkNeedsNoPassword() {
        val (_, port) = server(open = true)
        assertTrue(get(port, "/control/status", authorization = null).first.startsWith("HTTP/1.1 200"))
    }

    @Test
    fun snapshotsWaitBrieflyForAPictureAndAskTheCameraForOne() {
        val (server, port) = server()
        val started = System.nanoTime()
        // The camera is asked for a picture while the request waits (checked during the wait: right after the
        // 503 the 2 s want window has run out too, and checking then failed whenever the machine was busy).
        var answer = ""
        val request = Thread { answer = get(port, "/snapshot.jpg").first }.apply { start() }
        val askedDuringWait = (1..40).any { Thread.sleep(25); server.wantsFrame }
        request.join(10_000)
        assertTrue(askedDuringWait)
        assertTrue(answer.startsWith("HTTP/1.1 503"))
        assertTrue((System.nanoTime() - started) / 1_000_000 >= 1_500)
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1, 2, 3, 0xFF.toByte(), 0xD9.toByte())
        server.publishJpeg(jpeg, 0)
        val (head, body) = get(port, "/snapshot.jpg")
        assertTrue(head.contains("Content-Type: image/jpeg"))
        assertArrayEquals(jpeg, body)
    }

    @Test
    fun mjpegViewersGetEachNewFrame() {
        val (server, port) = server()
        Socket(InetAddress.getLoopbackAddress(), port).use { socket ->
            socket.soTimeout = 5_000
            socket.getOutputStream().write("GET /video/mjpeg HTTP/1.1\r\nAuthorization: $basic\r\n\r\n".toByteArray())
            val input = socket.getInputStream()
            val seen = ByteArrayOutputStream()
            val feeder = Thread {
                repeat(20) { n ->
                    server.publishJpeg(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), n.toByte(), 0xFF.toByte(), 0xD9.toByte()), n * 100_000L)
                    Thread.sleep(50)
                }
            }.apply { start() }
            val buffer = ByteArray(4096)
            while (String(seen.toByteArray(), Charsets.ISO_8859_1).split("--orcahandycamframe").size < 4) {
                val n = input.read(buffer)
                if (n < 0) break
                seen.write(buffer, 0, n)
            }
            assertEquals(1, server.viewers)
            feeder.join()
            val text = String(seen.toByteArray(), Charsets.ISO_8859_1)
            assertTrue(text.startsWith("HTTP/1.1 200"))
            assertTrue(text.contains("multipart/x-mixed-replace; boundary=orcahandycamframe"))
            assertTrue(text.contains("Content-Type: image/jpeg\r\nContent-Length: 5"))
        }
    }

    @Test
    fun thePageIsServed() {
        val (_, port) = server()
        val (head, body) = get(port, "/")
        assertTrue(head.contains("text/html"))
        assertTrue(String(body).contains("/video/mjpeg"))
    }

    @Test
    fun theTurnRelayIsSetOnlyWithThePairingPassword() {
        val (_, port) = server(open = true)
        val target = "/?turn=turn:turn.example.test:3478&turn_user=cam&turn_password=secret-123"
        // Open at home is for watching; a setting still needs the password.
        assertTrue(get(port, target, authorization = null).first.startsWith("HTTP/1.1 401"))
        assertTrue(controls.calls.none { it.startsWith("turn") })
        assertTrue(get(port, target).first.startsWith("HTTP/1.1 200"))
        assertEquals("turn turn:turn.example.test:3478 cam 10", controls.calls.last())
        // Empty clears it; anything that isn't a TURN address is refused.
        assertTrue(get(port, "/?turn=").first.startsWith("HTTP/1.1 200"))
        assertEquals("turn   0", controls.calls.last())
        assertTrue(get(port, "/?turn=http://evil.example.test/").first.startsWith("HTTP/1.1 400"))
        assertTrue(get(port, "/?turn=turn:a%20b:3478").first.startsWith("HTTP/1.1 400"))
    }
}
