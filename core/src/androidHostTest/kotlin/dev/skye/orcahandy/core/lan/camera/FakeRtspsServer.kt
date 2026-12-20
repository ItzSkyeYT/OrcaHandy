package dev.skye.orcahandy.core.lan.camera

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.security.KeyStore
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext

/** A throwaway printer certificate (CN = a placeholder serial), made once per test run with keytool. */
object TestCertificate {
    const val SERIAL = "22E00TEST000001"

    val serverContext: SSLContext by lazy {
        val dir = Files.createTempDirectory("orca-camera-tls").toFile()
        try {
            val keystore = File(dir, "printer.p12")
            val keytool = File(System.getProperty("java.home"), "bin/keytool").path
            val process = ProcessBuilder(
                keytool, "-genkeypair", "-alias", "printer", "-keyalg", "RSA", "-keysize", "2048",
                "-dname", "CN=$SERIAL", "-validity", "2", "-storetype", "PKCS12",
                "-keystore", keystore.path, "-storepass", "test-only", "-keypass", "test-only", "-noprompt",
            ).redirectErrorStream(true).start()
            check(process.waitFor(60, TimeUnit.SECONDS) && process.exitValue() == 0) { "keytool failed" }
            val store = KeyStore.getInstance("PKCS12").apply { keystore.inputStream().use { load(it, "test-only".toCharArray()) } }
            val keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(store, "test-only".toCharArray()) }
            SSLContext.getInstance("TLS").apply { init(keys.keyManagers, null, null) }
        } finally {
            dir.deleteRecursively()
        }
    }
}

/**
 * Just enough of a live555-style RTSPS camera to test [RtspCameraClient]:
 * OPTIONS without auth, Digest (RFC 2069 form, realm "LIVE555 Streaming
 * Media") on everything else, an SDP with sprop-parameter-sets, SETUP with
 * TCP interleaving, PLAY, keep-alives, TEARDOWN, and the client's RTCP
 * receiver reports on channel 1. One client at a time, loopback only.
 *
 * The digest check here is computed independently of the code under test.
 */
class FakeRtspsServer(
    private val password: String = "testcode1",
    private val sdp: String = DEFAULT_SDP,
    tls: Boolean = true,
) : Closeable {
    class Request(val method: String, val uri: String, val headers: Map<String, String>) {
        fun header(name: String): String? = headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
    }

    private val serverSocket: ServerSocket = if (tls) {
        TestCertificate.serverContext.serverSocketFactory.createServerSocket(0, 50, InetAddress.getLoopbackAddress())
    } else {
        ServerSocket(0, 50, InetAddress.getLoopbackAddress())
    }
    val port: Int get() = serverSocket.localPort

    val requests = LinkedBlockingQueue<Request>()
    val clientRtcp = LinkedBlockingQueue<ByteArray>()

    /** Everything the client sent, byte for byte, to check that no secret travels in the clear. */
    val rawFromClient = ByteArrayOutputStream()
    val accepted = CountDownLatch(1)
    val authFailures = AtomicInteger()
    val teardowns = AtomicInteger()

    /** Answer nothing at all after the TLS handshake. */
    @Volatile var silent = false

    /** Send one interleaved frame (this one) before the PLAY answer, as live555 can. */
    @Volatile var frameBeforePlayAnswer: ByteArray? = null

    /** Called (on the server's thread) right after the PLAY answer. */
    @Volatile var onPlay: (FakeRtspsServer) -> Unit = {}

    /** Overrides the answer to a request: return the full response text, or null for the normal one. */
    @Volatile var override: (Request) -> String? = { null }

    /** Do not answer TEARDOWN (and stop answering anything after it). */
    @Volatile var ignoreTeardown = false

    private val nonce = "0123456789abcdef0123456789abcdef"
    private val sessionId = "5E551077"
    private val stopped = AtomicBoolean(false)
    private val clients = CopyOnWriteArrayList<Socket>()
    private val writeLock = Any()
    @Volatile private var out: OutputStream? = null

    init {
        Thread({ acceptLoop() }, "fake-rtsps").apply { isDaemon = true }.start()
    }

    private fun acceptLoop() {
        while (!stopped.get()) {
            val socket = try {
                serverSocket.accept()
            } catch (closed: Exception) {
                return
            }
            clients += socket
            Thread({ serve(socket) }, "fake-rtsps-client").apply { isDaemon = true }.start()
        }
    }

    private fun serve(socket: Socket) {
        try {
            val input = BufferedInputStream(socket.getInputStream())
            out = socket.getOutputStream()
            // Force the TLS handshake now so tests can wait for it.
            (socket as? javax.net.ssl.SSLSocket)?.startHandshake()
            accepted.countDown()
            while (!socket.isClosed) {
                val first = input.read()
                if (first < 0) return
                record(first)
                if (silent) continue
                if (first == '$'.code) {
                    val channel = readRecorded(input)
                    val length = (readRecorded(input) shl 8) or readRecorded(input)
                    val data = ByteArray(length) { readRecorded(input).toByte() }
                    if (channel == 1) clientRtcp.put(data)
                    continue
                }
                val request = readRequest(first, input)
                requests.put(request)
                if (!answer(request)) return
            }
        } catch (ended: Exception) {
            // Client went away or the test closed us.
        } finally {
            runCatching { socket.close() }
        }
    }

    private fun answer(request: Request): Boolean {
        val cseq = request.header("CSeq") ?: "0"
        override(request)?.let {
            send(it.toByteArray(Charsets.UTF_8))
            return true
        }
        if (request.method != "OPTIONS" && !authorized(request)) {
            authFailures.incrementAndGet()
            send(
                "RTSP/1.0 401 Unauthorized\r\nCSeq: $cseq\r\n" +
                    "WWW-Authenticate: Digest realm=\"$REALM\", nonce=\"$nonce\"\r\n\r\n",
            )
            return true
        }
        when (request.method) {
            "OPTIONS" -> send(
                "RTSP/1.0 200 OK\r\nCSeq: $cseq\r\n" +
                    "Public: OPTIONS, DESCRIBE, SETUP, TEARDOWN, PLAY, PAUSE, GET_PARAMETER, SET_PARAMETER\r\n\r\n",
            )
            "DESCRIBE" -> {
                val body = sdp.toByteArray(Charsets.UTF_8)
                send(
                    "RTSP/1.0 200 OK\r\nCSeq: $cseq\r\nContent-Base: ${request.uri}/\r\n" +
                        "Content-Type: application/sdp\r\nContent-Length: ${body.size}\r\n\r\n",
                )
                send(body)
            }
            "SETUP" -> send(
                "RTSP/1.0 200 OK\r\nCSeq: $cseq\r\n" +
                    "Transport: RTP/AVP/TCP;unicast;destination=127.0.0.1;source=127.0.0.1;interleaved=0-1\r\n" +
                    "Session: $sessionId;timeout=65\r\n\r\n",
            )
            "PLAY" -> {
                frameBeforePlayAnswer?.let { send(it) }
                send("RTSP/1.0 200 OK\r\nCSeq: $cseq\r\nRange: npt=0.000-\r\nSession: $sessionId\r\n\r\n")
                onPlay(this)
            }
            "GET_PARAMETER" -> send("RTSP/1.0 200 OK\r\nCSeq: $cseq\r\nSession: $sessionId\r\nContent-Length: 2\r\n\r\n\r\n")
            "PAUSE" -> send("RTSP/1.0 200 OK\r\nCSeq: $cseq\r\nSession: $sessionId\r\n\r\n")
            "TEARDOWN" -> {
                teardowns.incrementAndGet()
                if (ignoreTeardown) {
                    silent = true
                    return true
                }
                send("RTSP/1.0 200 OK\r\nCSeq: $cseq\r\n\r\n")
                return false
            }
            else -> send("RTSP/1.0 405 Method Not Allowed\r\nCSeq: $cseq\r\n\r\n")
        }
        return true
    }

    /** Digest per RFC 2069 with MD5, computed here without the client's helpers. */
    private fun authorized(request: Request): Boolean {
        val header = request.header("Authorization") ?: return false
        if (!header.startsWith("Digest ")) return false
        val fields = Regex("""(\w+)="([^"]*)"""").findAll(header).associate { it.groupValues[1] to it.groupValues[2] }
        if (fields["realm"] != REALM || fields["nonce"] != nonce || fields["username"] != "bblp") return false
        val uri = fields["uri"] ?: return false
        if (uri != request.uri) return false
        val ha1 = md5("bblp:$REALM:$password")
        val ha2 = md5("${request.method}:$uri")
        return fields["response"] == md5("$ha1:$nonce:$ha2")
    }

    /** Sends a whole interleaved frame. */
    fun sendInterleaved(channel: Int, packet: ByteArray) = send(interleaved(channel, packet))

    fun send(text: String) = send(text.toByteArray(Charsets.UTF_8))

    fun send(bytes: ByteArray) {
        synchronized(writeLock) {
            out?.write(bytes)
            out?.flush()
        }
    }

    /** Closes the client's connection without a goodbye. */
    fun dropClient() {
        clients.forEach { runCatching { it.close() } }
    }

    private fun readRequest(first: Int, input: InputStream): Request {
        val lines = ArrayList<String>()
        val line = StringBuilder().append(first.toChar())
        while (true) {
            val b = readRecorded(input)
            if (b == '\n'.code) {
                val text = line.toString().trimEnd('\r')
                if (text.isEmpty()) break
                lines += text
                line.setLength(0)
            } else {
                line.append(b.toChar())
            }
        }
        val (method, uri) = lines[0].split(' ').let { it[0] to it[1] }
        val headers = lines.drop(1).associate { it.substringBefore(':').trim() to it.substringAfter(':').trim() }
        return Request(method, uri, headers)
    }

    private fun readRecorded(input: InputStream): Int {
        val b = input.read()
        if (b < 0) throw java.io.EOFException()
        record(b)
        return b
    }

    private fun record(b: Int) {
        synchronized(rawFromClient) { rawFromClient.write(b) }
    }

    override fun close() {
        stopped.set(true)
        dropClient()
        serverSocket.close()
    }

    companion object {
        const val REALM = "LIVE555 Streaming Media"
        const val SSRC = H264Samples.SSRC

        /** Real SPS and PPS (1920x1080, 30 fps, High profile) as produced by an H.264 encoder. */
        val SPS: ByteArray = H264Samples.SPS
        val PPS: ByteArray = H264Samples.PPS

        val DEFAULT_SDP: String = listOf(
            "v=0",
            "o=- 1 1 IN IP4 0.0.0.0",
            "s=Session streamed by \"preview\"",
            "t=0 0",
            "a=tool:LIVE555 Streaming Media",
            "a=type:broadcast",
            "a=control:*",
            "a=range:npt=0-",
            "m=video 0 RTP/AVP 96",
            "c=IN IP4 0.0.0.0",
            "b=AS:5000",
            "a=rtpmap:96 H264/90000",
            "a=fmtp:96 packetization-mode=1;profile-level-id=640028;sprop-parameter-sets=" +
                java.util.Base64.getEncoder().encodeToString(SPS) + "," + java.util.Base64.getEncoder().encodeToString(PPS),
            "a=control:track1",
            "",
        ).joinToString("\r\n")

        fun md5(text: String): String = MessageDigest.getInstance("MD5").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

        fun hex(text: String): ByteArray = H264Samples.hex(text)

        fun interleaved(channel: Int, packet: ByteArray): ByteArray =
            byteArrayOf('$'.code.toByte(), channel.toByte(), (packet.size ushr 8).toByte(), packet.size.toByte()) + packet

        /** An RTP packet with payload type 96. */
        fun rtp(sequence: Int, timestamp: Long, marker: Boolean, payload: ByteArray, payloadType: Int = 96, ssrc: Long = SSRC): ByteArray =
            H264Samples.rtp(sequence, timestamp, marker, payload, payloadType, ssrc)

        /** An RTCP sender report whose NTP timestamp is [ntpSeconds].[ntpFraction]. */
        fun senderReport(ntpSeconds: Long, ntpFraction: Long, ssrc: Long = SSRC): ByteArray {
            val packet = ByteArray(28)
            packet[0] = 0x80.toByte()
            packet[1] = 200.toByte()
            packet[3] = 6 // 7 words - 1
            fun put32(at: Int, v: Long) {
                for (i in 0 until 4) packet[at + i] = (v ushr (24 - 8 * i)).toByte()
            }
            put32(4, ssrc)
            put32(8, ntpSeconds)
            put32(12, ntpFraction)
            return packet
        }

        fun bye(ssrc: Long = SSRC): ByteArray {
            val packet = ByteArray(8)
            packet[0] = 0x81.toByte()
            packet[1] = 203.toByte()
            packet[3] = 1
            for (i in 0 until 4) packet[4 + i] = (ssrc ushr (24 - 8 * i)).toByte()
            return packet
        }
    }
}
