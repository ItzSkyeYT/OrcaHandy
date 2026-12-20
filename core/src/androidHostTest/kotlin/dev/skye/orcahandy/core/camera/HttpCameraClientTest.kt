package dev.skye.orcahandy.core.camera

import dev.skye.orcahandy.core.lan.camera.CameraException
import java.io.Closeable
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class HttpCameraClientTest {
    private val closeables = mutableListOf<Closeable>()

    @After
    fun cleanUp() {
        closeables.reversed().forEach { runCatching { it.close() } }
    }

    private class Request(val target: String, val headers: Map<String, String>) {
        fun header(name: String) = headers[name.lowercase()]
    }

    /** One-connection-per-request HTTP server on loopback; [handler] writes the whole answer to the socket. */
    private inner class Server(private val handler: (Request, java.io.OutputStream) -> Unit) : Closeable {
        private val socket = ServerSocket(0, 20, InetAddress.getLoopbackAddress())
        val port: Int get() = socket.localPort
        val requests = CopyOnWriteArrayList<Request>()
        private val open = CopyOnWriteArrayList<Socket>()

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
                val request = Request(first.split(' ')[1], headers)
                requests += request
                handler(request, client.getOutputStream())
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

    private fun jpeg(seed: Int, size: Int = 400): ByteArray = ByteArray(size) { ((it * 17 + seed) and 0xFF).toByte() }.also {
        it[0] = 0xFF.toByte()
        it[1] = 0xD8.toByte()
        it[size - 2] = 0xFF.toByte()
        it[size - 1] = 0xD9.toByte()
    }

    private fun java.io.OutputStream.send(status: String, headers: List<String>, body: ByteArray = ByteArray(0)) {
        write(("HTTP/1.1 $status\r\n" + headers.joinToString("") { "$it\r\n" } + "Content-Length: ${body.size}\r\nConnection: close\r\n\r\n").toByteArray())
        write(body)
    }

    private fun camera(server: Server, kind: CameraKind = CameraKind.SNAPSHOT, path: String = "/snap.jpg", user: String = "", password: String = "", url: String? = null) =
        CustomCamera("c", "Cam", kind, url ?: "http://127.0.0.1:${server.port}$path", username = user, password = password)

    private fun client(camera: CustomCamera) = HttpCameraClient(camera, timeoutMs = 3_000).also { closeables += it }

    private fun md5(text: String) = MessageDigest.getInstance("MD5").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

    @Test
    fun fetchesASnapshotWithoutSignIn() {
        val picture = jpeg(1)
        val server = Server { _, out -> out.send("200 OK", listOf("Content-Type: image/jpeg"), picture) }
        assertArrayEquals(picture, client(camera(server)).snapshot())
        assertNull(server.requests.single().header("authorization"))
        assertEquals("/snap.jpg", server.requests.single().target)
    }

    @Test
    fun answersABasicChallengeButNeverSendsCredentialsFirst() {
        val picture = jpeg(2)
        val expected = "Basic " + Base64.getEncoder().encodeToString("viewer:s3cret".toByteArray())
        val server = Server { request, out ->
            if (request.header("authorization") == expected) {
                out.send("200 OK", listOf("Content-Type: image/jpeg"), picture)
            } else {
                out.send("401 Unauthorized", listOf("WWW-Authenticate: Basic realm=\"cam\""))
            }
        }
        assertArrayEquals(picture, client(camera(server, user = "viewer", password = "s3cret")).snapshot())
        assertEquals(2, server.requests.size)
        assertNull(server.requests[0].header("authorization"))
    }

    @Test
    fun answersADigestChallengeComputedIndependently() {
        val picture = jpeg(3)
        val nonce = "abcdef0123456789"
        val server = Server { request, out ->
            val header = request.header("authorization").orEmpty()
            fun field(name: String) = Regex("$name=\"?([^\",]*)\"?").find(header)?.groupValues?.get(1).orEmpty()
            val ok = header.startsWith("Digest ") && field("username") == "admin" && field("uri") == "/snap.jpg?ch=1" && run {
                val ha1 = md5("admin:cam realm:pw!")
                val ha2 = md5("GET:/snap.jpg?ch=1")
                field("response") == md5("$ha1:$nonce:${field("nc")}:${field("cnonce")}:auth:$ha2") && field("nonce") == nonce
            }
            if (ok) {
                out.send("200 OK", listOf("Content-Type: image/jpeg"), picture)
            } else {
                out.send("401 Unauthorized", listOf("WWW-Authenticate: Digest realm=\"cam realm\", qop=\"auth\", nonce=\"$nonce\", opaque=\"op\""))
            }
        }
        val c = client(camera(server, path = "/snap.jpg?ch=1", user = "admin", password = "pw!"))
        assertArrayEquals(picture, c.snapshot())
        // The next picture signs straight away with the remembered challenge.
        assertArrayEquals(picture, c.snapshot())
        assertEquals(3, server.requests.size)
        assertTrue(server.requests[2].header("authorization").orEmpty().startsWith("Digest "))
    }

    @Test
    fun aWrongPasswordIsReportedAsSuch() {
        val server = Server { _, out -> out.send("401 Unauthorized", listOf("WWW-Authenticate: Basic realm=\"cam\"")) }
        val error = try {
            client(camera(server, user = "viewer", password = "wrong")).snapshot()
            null
        } catch (e: CameraException) {
            e
        }
        assertNotNull(error)
        assertEquals(CameraException.Reason.WRONG_ACCESS_CODE, error!!.reason)
        assertFalse(error.message.orEmpty().contains("wrong"))
        assertEquals(2, server.requests.size)
    }

    @Test
    fun aCameraThatNeedsASignInWithNoneSetSaysSo() {
        val server = Server { _, out -> out.send("401 Unauthorized", listOf("WWW-Authenticate: Basic realm=\"cam\"")) }
        try {
            client(camera(server)).snapshot()
            fail()
        } catch (e: CameraException) {
            assertTrue(e.message.orEmpty().contains("user name"))
        }
        assertEquals(1, server.requests.size)
    }

    @Test
    fun credentialsTypedInTheAddressAreUsedAndNotSentInTheRequestLine() {
        val picture = jpeg(4)
        val server = Server { request, out ->
            if (request.header("authorization") != null) {
                out.send("200 OK", listOf("Content-Type: image/jpeg"), picture)
            } else {
                out.send("401 Unauthorized", listOf("WWW-Authenticate: Basic realm=\"cam\""))
            }
        }
        val c = camera(server, url = "http://user:pass@127.0.0.1:${server.port}/snap.jpg")
        assertArrayEquals(picture, client(c).snapshot())
        assertTrue(server.requests.none { it.target.contains("pass") || it.header("host").orEmpty().contains("pass") })
        assertEquals("Basic " + Base64.getEncoder().encodeToString("user:pass".toByteArray()), server.requests[1].header("authorization"))
    }

    @Test
    fun readsAChunkedBody() {
        val picture = jpeg(5, 1000)
        val server = Server { _, out ->
            out.write("HTTP/1.1 200 OK\r\nContent-Type: image/jpeg\r\nTransfer-Encoding: chunked\r\nConnection: close\r\n\r\n".toByteArray())
            picture.toList().chunked(300).forEach { piece ->
                out.write("${piece.size.toString(16)}\r\n".toByteArray())
                out.write(piece.toByteArray())
                out.write("\r\n".toByteArray())
            }
            out.write("0\r\n\r\n".toByteArray())
        }
        assertArrayEquals(picture, client(camera(server)).snapshot())
    }

    @Test
    fun followsARedirectOnTheSameCamera() {
        val picture = jpeg(6)
        val server = Server { request, out ->
            if (request.target == "/old") {
                out.send("302 Found", listOf("Location: /new.jpg"))
            } else {
                out.send("200 OK", listOf("Content-Type: image/jpeg"), picture)
            }
        }
        assertArrayEquals(picture, client(camera(server, path = "/old")).snapshot())
        assertEquals(listOf("/old", "/new.jpg"), server.requests.map { it.target })
    }

    @Test
    fun doesNotFollowARedirectToAnotherHost() {
        val server = Server { _, out -> out.send("302 Found", listOf("Location: http://198.51.100.7/x.jpg")) }
        try {
            client(camera(server)).snapshot()
            fail()
        } catch (e: CameraException) {
            assertEquals(CameraException.Reason.PROTOCOL, e.reason)
        }
    }

    @Test
    fun somethingThatIsNotAPictureIsRefused() {
        val server = Server { _, out -> out.send("200 OK", listOf("Content-Type: text/html"), "<html>hi</html>".toByteArray()) }
        try {
            client(camera(server)).snapshot()
            fail()
        } catch (e: CameraException) {
            assertEquals(CameraException.Reason.PROTOCOL, e.reason)
        }
    }

    @Test
    fun aMissingPageSaysWhat() {
        val server = Server { _, out -> out.send("404 Not Found", emptyList()) }
        try {
            client(camera(server)).snapshot()
            fail()
        } catch (e: CameraException) {
            assertEquals(CameraException.Reason.NOT_AVAILABLE, e.reason)
        }
    }

    @Test
    fun anUnreachableCameraIsReportedPlainly() {
        val free = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }
        val c = CustomCamera("c", "Cam", CameraKind.SNAPSHOT, "http://127.0.0.1:$free/x.jpg")
        try {
            client(c).snapshot()
            fail()
        } catch (e: CameraException) {
            assertEquals(CameraException.Reason.REFUSED, e.reason)
        }
    }

    @Test
    fun streamsMjpegFramesOverOneConnection() {
        val pictures = (1..3).map { jpeg(10 + it) }
        val sentAll = CountDownLatch(1)
        val server = Server { _, out ->
            out.write("HTTP/1.1 200 OK\r\nContent-Type: multipart/x-mixed-replace; boundary=frame\r\nConnection: close\r\n\r\n".toByteArray())
            pictures.forEach { p ->
                out.write("--frame\r\nContent-Type: image/jpeg\r\nContent-Length: ${p.size}\r\n\r\n".toByteArray())
                out.write(p)
                out.write("\r\n".toByteArray())
                out.flush()
            }
            sentAll.await(2, TimeUnit.SECONDS)
        }
        val response = client(camera(server, kind = CameraKind.MJPEG, path = "/video")).get()
        response.use {
            val reader = MjpegStream(it.body)
            pictures.forEach { p -> assertArrayEquals(p, reader.nextFrame()) }
        }
        sentAll.countDown()
        assertEquals(1, server.requests.size)
    }

    @Test
    fun abortUnblocksAStalledRead() {
        val server = Server { _, out ->
            out.write("HTTP/1.1 200 OK\r\nContent-Type: multipart/x-mixed-replace; boundary=f\r\n\r\n".toByteArray())
            out.flush()
            Thread.sleep(5_000)
        }
        val c = HttpCameraClient(camera(server, kind = CameraKind.MJPEG, path = "/video"), timeoutMs = 20_000)
        val response = c.get()
        val finished = CountDownLatch(1)
        Thread {
            runCatching { MjpegStream(response.body).nextFrame() }
            finished.countDown()
        }.apply { isDaemon = true }.start()
        Thread.sleep(200)
        c.abort()
        assertTrue(finished.await(2, TimeUnit.SECONDS))
    }

    @Test
    fun theTextFormNeverShowsTheAddressOrPassword() {
        val server = Server { _, out -> out.send("200 OK", emptyList()) }
        val c = client(camera(server, user = "viewer", password = "s3cret", path = "/secret-token.jpg"))
        assertFalse(c.toString().contains("s3cret"))
        assertFalse(c.toString().contains("secret-token"))
    }
}
