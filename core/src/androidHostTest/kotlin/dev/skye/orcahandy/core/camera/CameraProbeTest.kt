package dev.skye.orcahandy.core.camera

import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraProbeTest {
    private val closeables = mutableListOf<Closeable>()

    @After
    fun cleanUp() {
        closeables.reversed().forEach { runCatching { it.close() } }
    }

    private inner class Server(private val handler: (String, Map<String, String>, OutputStream) -> Unit) : Closeable {
        private val socket = ServerSocket(0, 20, InetAddress.getLoopbackAddress())
        val port: Int get() = socket.localPort
        val targets = CopyOnWriteArrayList<String>()
        private val open = CopyOnWriteArrayList<Socket>()
        val base: String get() = "http://127.0.0.1:$port"

        init {
            closeables += this
            Thread({
                while (true) {
                    val client = try {
                        socket.accept()
                    } catch (closed: Exception) {
                        break
                    }
                    open += client
                    Thread({ serve(client) }).apply { isDaemon = true }.start()
                }
            }).apply { isDaemon = true }.start()
        }

        private fun serve(client: Socket) {
            try {
                val input = client.getInputStream()
                val first = readLine(input) ?: return
                val headers = HashMap<String, String>()
                while (true) {
                    val line = readLine(input) ?: return
                    if (line.isEmpty()) break
                    headers[line.substringBefore(':').trim().lowercase()] = line.substringAfter(':').trim()
                }
                val target = first.split(' ')[1]
                targets += target
                handler(target, headers, client.getOutputStream())
                client.getOutputStream().flush()
            } catch (ignored: Exception) {
                // The client went away.
            } finally {
                runCatching { client.close() }
            }
        }

        override fun close() {
            runCatching { socket.close() }
            open.forEach { runCatching { it.close() } }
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

    private fun OutputStream.send(status: String, headers: List<String>, body: ByteArray = ByteArray(0)) {
        write(("HTTP/1.1 $status\r\n" + headers.joinToString("") { "$it\r\n" } + "Content-Length: ${body.size}\r\nConnection: close\r\n\r\n").toByteArray())
        write(body)
    }

    private fun OutputStream.ok(type: String, body: String = "") = send("200 OK", listOf("Content-Type: $type"), body.toByteArray())

    private val jpeg = ByteArray(200) { it.toByte() }.also {
        it[0] = 0xFF.toByte()
        it[1] = 0xD8.toByte()
    }

    @Test
    fun guessesRtspAndHlsFromTheAddress() {
        assertEquals(CameraKind.RTSP, CameraProbe.guessFromAddress("rtsp://192.0.2.10/stream1"))
        assertEquals(CameraKind.RTSP, CameraProbe.guessFromAddress("  RTSPS://192.0.2.10:322/x"))
        assertEquals(CameraKind.HLS, CameraProbe.guessFromAddress("http://192.0.2.10:8888/cam/index.m3u8"))
        assertEquals(CameraKind.HLS, CameraProbe.guessFromAddress("https://192.0.2.10/live.M3U8?token=abc"))
    }

    @Test
    fun anHttpAddressNeedsAProbe() {
        assertNull(CameraProbe.guessFromAddress("http://192.0.2.10/video"))
        assertNull(CameraProbe.guessFromAddress("192.0.2.10:8080"))
        assertNull(CameraProbe.guessFromAddress("http://192.0.2.10/play?file=a.m3u8x"))
        assertNull(CameraProbe.guessFromAddress(""))
    }

    @Test
    fun multipartIsMjpeg() {
        val server = Server { _, _, out -> out.ok("multipart/x-mixed-replace; boundary=frame") }
        val result = CameraProbe.probe("${server.base}/video")
        assertEquals(CameraKind.MJPEG, result.kind)
        assertFalse(result.foundElsewhere)
        assertEquals("Found an MJPEG stream", result.note)
    }

    @Test
    fun anImageIsASnapshot() {
        val server = Server { _, _, out -> out.send("200 OK", listOf("Content-Type: image/jpeg"), jpeg) }
        val result = CameraProbe.probe("${server.base}/snap")
        assertEquals(CameraKind.SNAPSHOT, result.kind)
        assertEquals(1, server.targets.size)
    }

    @Test
    fun aPlaylistTypeOrBodyIsHls() {
        val typed = Server { _, _, out -> out.ok("application/vnd.apple.mpegurl", "#EXTM3U\n") }
        assertEquals(CameraKind.HLS, CameraProbe.probe("${typed.base}/live").kind)
        val bodyOnly = Server { _, _, out -> out.ok("text/plain", "#EXTM3U\n#EXT-X-VERSION:3\n") }
        assertEquals(CameraKind.HLS, CameraProbe.probe("${bodyOnly.base}/live").kind)
    }

    @Test
    fun aWebPageLeadsToTheMjpegPath() {
        val server = Server { target, _, out ->
            when (target) {
                "/" -> out.ok("text/html", "<html>Camera</html>")
                "/video/mjpeg" -> out.ok("multipart/x-mixed-replace; boundary=x")
                else -> out.send("404 Not Found", emptyList())
            }
        }
        val result = CameraProbe.probe(server.base + "/")
        assertEquals(CameraKind.MJPEG, result.kind)
        assertTrue(result.foundElsewhere)
        assertEquals("${server.base}/video/mjpeg", result.address)
        assertEquals("/video/mjpeg", result.foundPath)
    }

    @Test
    fun aWebPagePrefersAStreamOverAnEarlierSnapshot() {
        val server = Server { target, _, out ->
            when (target) {
                "/" -> out.ok("text/html", "<html></html>")
                "/video" -> out.send("200 OK", listOf("Content-Type: image/jpeg"), jpeg)
                "/mjpeg" -> out.ok("multipart/x-mixed-replace; boundary=x")
                else -> out.send("404 Not Found", emptyList())
            }
        }
        val result = CameraProbe.probe(server.base)
        assertEquals(CameraKind.MJPEG, result.kind)
        assertEquals("${server.base}/mjpeg", result.address)
    }

    @Test
    fun aWebPageWithOnlyASnapshotGivesTheSnapshot() {
        val server = Server { target, _, out ->
            when (target) {
                "/" -> out.ok("text/html", "<html></html>")
                "/snapshot.jpg" -> out.send("200 OK", listOf("Content-Type: image/jpeg"), jpeg)
                else -> out.send("404 Not Found", emptyList())
            }
        }
        val result = CameraProbe.probe(server.base)
        assertEquals(CameraKind.SNAPSHOT, result.kind)
        assertTrue(result.foundElsewhere)
        assertEquals("/snapshot.jpg", result.foundPath)
    }

    @Test
    fun aWebPageWithNothingElseIsUnknown() {
        val server = Server { target, _, out ->
            if (target == "/") out.ok("text/html", "<html></html>") else out.send("404 Not Found", emptyList())
        }
        val result = CameraProbe.probe(server.base)
        assertNull(result.kind)
        assertFalse(result.foundElsewhere)
        assertTrue(result.note.contains("web page"))
    }

    @Test
    fun aSignInIsAskedForWhenNoneIsGiven() {
        val server = Server { _, _, out -> out.send("401 Unauthorized", listOf("WWW-Authenticate: Basic realm=\"cam\"")) }
        val result = CameraProbe.probe("${server.base}/video")
        assertNull(result.kind)
        assertTrue(result.needsLogin)
        assertEquals("Needs a user name and password", result.note)
    }

    @Test
    fun wrongCredentialsAreRefusedWithoutEchoingThePassword() {
        val server = Server { _, _, out -> out.send("401 Unauthorized", listOf("WWW-Authenticate: Basic realm=\"cam\"")) }
        val result = CameraProbe.probe("${server.base}/video", "viewer", "hunter2-secret")
        assertTrue(result.needsLogin)
        assertFalse(result.note.contains("hunter2"))
        assertFalse(result.toString().contains("hunter2"))
    }

    @Test
    fun rightCredentialsGetThroughAChallenge() {
        val expected = "Basic " + java.util.Base64.getEncoder().encodeToString("viewer:s3cret".toByteArray())
        val server = Server { _, headers, out ->
            if (headers["authorization"] == expected) {
                out.ok("multipart/x-mixed-replace; boundary=x")
            } else {
                out.send("401 Unauthorized", listOf("WWW-Authenticate: Basic realm=\"cam\""))
            }
        }
        assertEquals(CameraKind.MJPEG, CameraProbe.probe("${server.base}/video", "viewer", "s3cret").kind)
    }

    @Test
    fun aDeadPortIsUnknownWithAReason() {
        val port = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }
        val result = CameraProbe.probe("http://127.0.0.1:$port/video")
        assertNull(result.kind)
        assertFalse(result.needsLogin)
        assertTrue(result.note.isNotEmpty())
    }

    @Test
    fun rtspAndHlsAddressesNeedNoNetwork() {
        assertEquals(CameraKind.RTSP, CameraProbe.probe("rtsp://192.0.2.10/stream1").kind)
        assertEquals(CameraKind.HLS, CameraProbe.probe("http://192.0.2.10/live.m3u8").kind)
    }
}
