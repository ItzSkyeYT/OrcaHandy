package dev.skye.orcahandy.camcore

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * OrcaHandy Cam's HTTP server: the web page, MJPEG at /video/mjpeg, a snapshot at /snapshot.jpg,
 * and Android IP Camera's control API (GET /control/status, GET /?camera=, ?zoom=, ?exposure=,
 * ?focus_point=x,y, ?focus_refocus=1, plus Cam's ?torch= and ?white_balance=), driving [controls].
 * Being Android IP Camera's API, OrcaHandy's IP camera controls drive Cam as they are.
 *
 * Unless [CamAccess.open], everything needs the pairing password: Digest is offered first and
 * Basic too (browsers and OrcaHandy pick Digest). The password is never logged or sent back.
 *
 * The public signatures here are the contract the Cam app codes against; keep them as they are.
 */
class CamHttpServer(
    private val access: CamAccess,
    private val controls: CamControls,
    private val port: Int = CAM_HTTP_PORT,
    private val bind: InetAddress? = null,
    /**
     * Who pulls pictures (MJPEG or snapshots), at most once a minute per address and page. On 9 Dec
     * something pulled JPEGs about twice a second for hours and could not be found afterwards.
     */
    private val log: (String) -> Unit = {},
    /** Cam's own timelapses ([CamTimelapse]), or null when this Cam makes none. */
    private val timelapse: CamTimelapse? = null,
    /**
     * OrcaHandy hands over the printer this Cam films, to watch it itself (its address, serial, access code, the
     * certificate's SHA-256, its name): true when kept. Null: this Cam doesn't watch printers.
     */
    private val watchPrinter: ((host: String, serial: String, code: String, sha: String?, name: String) -> Boolean)? = null,
) : Closeable {
    private val lastPullLogged = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val closed = AtomicBoolean(false)
    private val random = SecureRandom()
    private val nonce = CamRtspServer.hex(ByteArray(16).also(random::nextBytes))
    private val connections = AtomicInteger(0)
    private val mjpegViewers = AtomicInteger(0)
    private val frameLock = Object()
    private var server: ServerSocket? = null

    @Volatile private var latest: ByteArray? = null
    @Volatile private var latestNumber = 0L
    @Volatile private var snapshotWantedUntil = 0L

    /** Starts listening; returns the port (the one picked when [port] is 0). */
    fun start(): Int {
        check(!closed.get()) { "closed" }
        val socket = ServerSocket()
        socket.reuseAddress = true
        socket.bind(InetSocketAddress(bind, port), BACKLOG)
        server = socket
        Thread({ acceptLoop(socket) }, "cam-http-accept").apply { isDaemon = true }.start()
        return socket.localPort
    }

    /** The newest JPEG frame, for MJPEG viewers and snapshots; time in microseconds. */
    fun publishJpeg(jpeg: ByteArray, presentationTimeUs: Long) {
        synchronized(frameLock) {
            latest = jpeg
            latestNumber++
            frameLock.notifyAll()
        }
    }

    /** MJPEG viewers now. The Cam app makes JPEG frames only while this is above 0 or a snapshot is asked for. */
    val viewers: Int get() = mjpegViewers.get()

    /** True for a moment after a snapshot request, so the Cam app makes a JPEG even with no MJPEG viewer. */
    val wantsFrame: Boolean get() = System.nanoTime() < snapshotWantedUntil

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching { server?.close() }
        synchronized(frameLock) { frameLock.notifyAll() }
    }

    override fun toString(): String = "CamHttpServer(port=$port, access=$access)"

    private fun acceptLoop(socket: ServerSocket) {
        while (!closed.get()) {
            val client = try {
                socket.accept()
            } catch (error: IOException) {
                break
            }
            if (!CamPeers.allowed(client.inetAddress, client.localAddress)) {
                runCatching { client.close() }
                continue
            }
            if (connections.incrementAndGet() > MAX_CONNECTIONS) {
                connections.decrementAndGet()
                runCatching { client.close() }
                continue
            }
            Thread({
                try {
                    serve(client)
                } catch (ignored: Exception) {
                    // A broken or slow client: drop it.
                } finally {
                    connections.decrementAndGet()
                    runCatching { client.close() }
                }
            }, "cam-http").apply { isDaemon = true }.start()
        }
    }

    private class Request(val method: String, val path: String, val query: List<Pair<String, String>>, val target: String, val headers: Map<String, String>) {
        fun header(name: String): String? = headers[name.lowercase(Locale.ROOT)]
        fun param(name: String): String? = query.lastOrNull { it.first == name }?.second
    }

    private fun notePull(socket: Socket, path: String) {
        val who = "${socket.inetAddress?.hostAddress} $path"
        val now = System.nanoTime()
        val last = lastPullLogged[who]
        if (last != null && now - last < 60_000_000_000L) return
        lastPullLogged[who] = now
        runCatching { log("pictures pulled: $who") }
    }

    private fun serve(socket: Socket) {
        socket.soTimeout = READ_TIMEOUT_MS
        socket.tcpNoDelay = true
        val input = BufferedInputStream(socket.getInputStream())
        val output = BufferedOutputStream(socket.getOutputStream(), 32 * 1024)
        val request = readRequest(input) ?: return
        if (request.method != "GET" && request.method != "HEAD") {
            respond(output, "405 Method Not Allowed", "text/plain", "Only GET.\n".toByteArray())
            return
        }
        // Open at home is for watching and steering; the TURN relay setting always needs the password.
        // The printer's access code comes with /printer/watch: never without the password, even open at home.
        val changesSettings = request.query.any { it.first == "turn" } || request.path.startsWith("/timelapse/") || request.path.startsWith("/printer/")
        if ((!access.open || changesSettings) && !authorized(request)) {
            respond(
                output,
                "401 Unauthorized",
                "text/plain",
                "This camera needs its pairing password.\n".toByteArray(),
                listOf(
                    "WWW-Authenticate" to "Digest realm=\"$REALM\", qop=\"auth\", nonce=\"$nonce\", algorithm=MD5",
                    "WWW-Authenticate" to "Basic realm=\"$REALM\", charset=\"UTF-8\"",
                ),
            )
            return
        }
        when (request.path) {
            "/control/status" -> respond(output, "200 OK", "application/json", statusJson().toByteArray(Charsets.UTF_8), noCache = true)
            "/video/mjpeg" -> {
                notePull(socket, request.path)
                streamMjpeg(output)
            }
            "/snapshot.jpg", "/shot.jpg" -> {
                notePull(socket, request.path)
                snapshot(output)
            }
            "/" -> if (request.query.any { it.first in CONTROL_KEYS }) control(request, output) else page(output)
            "/printer/watch" -> {
                val host = request.param("host").orEmpty()
                val serial = request.param("serial").orEmpty()
                val code = request.param("code").orEmpty()
                val sha = request.param("sha")?.takeIf { it.isNotBlank() }
                val name = request.param("name").orEmpty().take(64)
                val fine = host.length in 1..64 && host.all { it.isLetterOrDigit() || it in ".:-" } &&
                    serial.length in 4..32 && serial.all(Char::isLetterOrDigit) && code.length in 4..32 && code.none(Char::isISOControl) &&
                    (sha == null || (sha.length in 32..128 && sha.all { it.isLetterOrDigit() || it == ':' }))
                when {
                    watchPrinter == null -> respond(output, "404 Not Found", "text/plain", "This Cam doesn't watch printers.\n".toByteArray(), noCache = true)
                    !fine -> respond(output, "400 Bad Request", "text/plain", "host, serial and code, please.\n".toByteArray(), noCache = true)
                    watchPrinter.invoke(host, serial, code, sha, name) -> respond(output, "200 OK", "text/plain", "OK\n".toByteArray(), noCache = true)
                    else -> respond(output, "500 Internal Server Error", "text/plain", "Not kept.\n".toByteArray(), noCache = true)
                }
            }
            else -> if (request.path.startsWith("/timelapse/") && timelapse != null) {
                timelapse(request, output, timelapse)
            } else {
                respond(output, "404 Not Found", "text/plain", "Not here.\n".toByteArray())
            }
        }
    }

    /** OrcaHandy's side of [CamTimelapse] ([CamTimelapseRoutes], the same answers as over the remote link). */
    private fun timelapse(request: Request, output: OutputStream, store: CamTimelapse) {
        when (val answer = CamTimelapseRoutes.answer(request.path, request::param, store)) {
            is CamTimelapseRoutes.Answer.Text ->
                respond(output, CamTimelapseRoutes.statusLine(answer.code), "text/plain", "${answer.words}\n".toByteArray(), noCache = true)
            is CamTimelapseRoutes.Answer.Json -> respond(output, "200 OK", "application/json", answer.text.toByteArray(), noCache = true)
            is CamTimelapseRoutes.Answer.Video -> sendFile(output, answer.file, "video/mp4", head = request.method == "HEAD")
        }
    }

    private fun sendFile(output: OutputStream, file: java.io.File, type: String, head: Boolean) {
        val length = file.length()
        val header = "HTTP/1.1 200 OK\r\nContent-Type: $type\r\nContent-Length: $length\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n"
        output.write(header.toByteArray(Charsets.ISO_8859_1))
        if (!head) file.inputStream().use { it.copyTo(output, 64 * 1024) }
        output.flush()
    }

    private fun page(output: OutputStream) {
        val html = CamHttpServer::class.java.classLoader?.getResourceAsStream(PAGE_RESOURCE)?.use { it.readBytes() }
            ?: FALLBACK_PAGE.toByteArray(Charsets.UTF_8)
        respond(output, "200 OK", "text/html; charset=utf-8", html, noCache = true)
    }

    /** Android IP Camera's control API: one setting per request; 400 with a short reason when it is refused. */
    private fun control(request: Request, output: OutputStream) {
        val problem = run {
            request.param("camera")?.let { id ->
                if (id.isEmpty() || id.length > 16 || !controls.setLens(id)) return@run "No such lens."
            }
            request.param("zoom")?.let { value ->
                val ratio = value.toFloatOrNull()
                if (ratio == null || ratio.isNaN() || ratio <= 0f || ratio > 100f || !controls.setZoom(ratio)) return@run "Zoom refused."
            }
            request.param("exposure")?.let { value ->
                val ev = value.toIntOrNull()
                if (ev == null || ev !in -10..10 || !controls.setExposure(ev)) return@run "Exposure must be -10 to 10."
            }
            request.param("focus_point")?.let { value ->
                val parts = value.split(',').mapNotNull { it.trim().toFloatOrNull() }
                if (parts.size != 2 || parts.any { it.isNaN() || it < 0f || it > 1f } || !controls.focusAt(parts[0], parts[1])) return@run "Focus refused."
            }
            request.param("focus_refocus")?.let { if (!controls.refocus()) return@run "Focus refused." }
            request.param("torch")?.let { value ->
                val on = when (value.lowercase(Locale.ROOT)) {
                    "on", "1", "true" -> true
                    "off", "0", "false" -> false
                    else -> return@run "Torch: on or off."
                }
                if (!controls.setTorch(on)) return@run "No torch."
            }
            request.param("white_balance")?.let { value ->
                if (value !in WHITE_BALANCES || !controls.setWhiteBalance(value)) return@run "Unknown white balance."
            }
            request.param("turn")?.let { url ->
                val user = request.param("turn_user").orEmpty()
                val password = request.param("turn_password").orEmpty()
                val fine = (url.isEmpty() || CamPairing.validTurn(url)) &&
                    listOf(user, password).all { it.length <= 128 && it.none(Char::isISOControl) }
                if (!fine || !controls.setTurnRelay(url, if (url.isEmpty()) "" else user, if (url.isEmpty()) "" else password)) {
                    return@run "TURN relay refused: turn:host:port or turns:host:port, or empty for none."
                }
            }
            null
        }
        if (problem == null) {
            respond(output, "200 OK", "text/plain", "OK\n".toByteArray(), noCache = true)
        } else {
            respond(output, "400 Bad Request", "text/plain", "$problem\n".toByteArray(), noCache = true)
        }
    }

    private fun snapshot(output: OutputStream) {
        snapshotWantedUntil = System.nanoTime() + SNAPSHOT_WANT_NANOS
        val frame = latest ?: synchronized(frameLock) {
            // The camera makes one now: wait a moment for it.
            val deadline = System.nanoTime() + SNAPSHOT_WAIT_NANOS
            while (latest == null && !closed.get()) {
                val left = (deadline - System.nanoTime()) / 1_000_000
                if (left <= 0) break
                frameLock.wait(left)
            }
            latest
        }
        if (frame == null) {
            respond(output, "503 Service Unavailable", "text/plain", "No picture yet.\n".toByteArray(), listOf("Retry-After" to "1"), noCache = true)
        } else {
            respond(output, "200 OK", "image/jpeg", frame, noCache = true)
        }
    }

    /** Always the newest frame: a slow viewer skips frames, it never builds up a backlog. */
    private fun streamMjpeg(output: OutputStream) {
        mjpegViewers.incrementAndGet()
        try {
            val head = StringBuilder("HTTP/1.1 200 OK\r\n")
                .append("Content-Type: multipart/x-mixed-replace; boundary=$BOUNDARY\r\n")
                .append("Cache-Control: no-store\r\nConnection: close\r\n\r\n")
            output.write(head.toString().toByteArray(Charsets.ISO_8859_1))
            output.flush()
            var sent = -1L
            while (!closed.get()) {
                val (frame, number) = synchronized(frameLock) {
                    val deadline = System.nanoTime() + MJPEG_IDLE_NANOS
                    while (latestNumber == sent && !closed.get()) {
                        val left = (deadline - System.nanoTime()) / 1_000_000
                        if (left <= 0) break
                        frameLock.wait(left)
                    }
                    latest to latestNumber
                }
                if (closed.get()) break
                if (frame == null || number == sent) continue
                sent = number
                output.write("--$BOUNDARY\r\nContent-Type: image/jpeg\r\nContent-Length: ${frame.size}\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
                output.write(frame)
                output.write("\r\n".toByteArray())
                output.flush()
            }
        } finally {
            mjpegViewers.decrementAndGet()
        }
    }

    private fun respond(
        output: OutputStream,
        status: String,
        type: String,
        body: ByteArray,
        headers: List<Pair<String, String>> = emptyList(),
        noCache: Boolean = false,
    ) {
        val head = StringBuilder("HTTP/1.1 ").append(status).append("\r\n")
        head.append("Content-Type: ").append(type).append("\r\n")
        head.append("Content-Length: ").append(body.size).append("\r\n")
        head.append("Access-Control-Allow-Origin: *\r\n")
        if (noCache) head.append("Cache-Control: no-store\r\n")
        headers.forEach { (name, value) -> head.append(name).append(": ").append(value).append("\r\n") }
        head.append("Connection: close\r\n\r\n")
        output.write(head.toString().toByteArray(Charsets.ISO_8859_1))
        output.write(body)
        output.flush()
    }

    private fun readRequest(input: InputStream): Request? {
        val first = readLine(input) ?: return null
        val parts = first.split(' ')
        if (parts.size < 3 || !parts[2].startsWith("HTTP/")) return null
        val headers = HashMap<String, String>()
        while (true) {
            val line = readLine(input) ?: return null
            if (line.isEmpty()) break
            val colon = line.indexOf(':')
            if (colon > 0 && headers.size < MAX_HEADERS) headers[line.substring(0, colon).trim().lowercase(Locale.ROOT)] = line.substring(colon + 1).trim()
        }
        val target = parts[1]
        val path = target.substringBefore('?')
        val query = target.substringAfter('?', "").split('&').filter { it.isNotEmpty() }.mapNotNull { pair ->
            val key = pair.substringBefore('=')
            val value = pair.substringAfter('=', "")
            runCatching { URLDecoder.decode(key, "UTF-8") to URLDecoder.decode(value, "UTF-8") }.getOrNull()
        }
        return Request(parts[0].uppercase(Locale.ROOT), path, query, target, headers)
    }

    private fun readLine(input: InputStream): String? {
        val line = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b < 0) return null
            if (b == '\n'.code) break
            if (line.size() > MAX_LINE) return null
            line.write(b)
        }
        return line.toString(Charsets.ISO_8859_1.name()).trimEnd('\r')
    }

    private fun authorized(request: Request): Boolean {
        val header = request.header("Authorization") ?: return false
        return when {
            header.startsWith("Basic ", ignoreCase = true) -> {
                val decoded = base64Decode(header.substring(6).trim())?.toString(Charsets.UTF_8) ?: return false
                val user = decoded.substringBefore(':')
                val pass = decoded.substringAfter(':', "")
                constantTimeEquals(user, access.username) and constantTimeEquals(pass, access.password)
            }
            header.startsWith("Digest ", ignoreCase = true) -> {
                val fields = HashMap<String, String>()
                Regex("(\\w+)=(?:\"([^\"]*)\"|([^,\\s]+))").findAll(header.substring(7)).forEach { m ->
                    fields[m.groupValues[1].lowercase(Locale.ROOT)] = m.groupValues[2].ifEmpty { m.groupValues[3] }
                }
                if (fields["username"] != access.username || fields["realm"] != REALM || fields["nonce"] != nonce) return false
                val uri = fields["uri"] ?: return false
                val ha1 = CamRtspServer.md5("${access.username}:$REALM:${access.password}")
                val ha2 = CamRtspServer.md5("${request.method}:$uri")
                val qop = fields["qop"]
                val expected = if (qop != null) {
                    CamRtspServer.md5("$ha1:$nonce:${fields["nc"].orEmpty()}:${fields["cnonce"].orEmpty()}:$qop:$ha2")
                } else {
                    CamRtspServer.md5("$ha1:$nonce:$ha2")
                }
                constantTimeEquals(expected, fields["response"].orEmpty().lowercase(Locale.ROOT))
            }
            else -> false
        }
    }

    private fun statusJson(): String {
        val s = controls.status()
        val lenses = s.lenses.joinToString(",") { lens ->
            "{\"id\":${json(lens.id)},\"label\":${json(lens.label)},\"relative_zoom\":${lens.relativeZoom},\"can_focus\":${lens.canFocus}}"
        }
        return "{\"streaming\":${s.streaming},\"viewers\":${s.viewers},\"frame_age_ms\":${s.frameAgeMs}," +
            "\"app\":\"orcahandy-cam\",\"version\":1,\"lens\":${s.lens?.let(::json) ?: "null"},\"lenses\":[$lenses]," +
            "\"zoom\":${s.zoom},\"exposure\":${s.exposure},\"torch\":${s.torch},\"width\":${s.width},\"height\":${s.height},\"fps\":${s.fps}," +
            "\"zoom_min\":${s.zoomMin},\"zoom_max\":${s.zoomMax},\"can_focus\":${s.canFocus},\"has_torch\":${s.hasTorch}" +
            (s.battery?.let { ",\"battery\":$it" } ?: "") + (s.charging?.let { ",\"charging\":$it" } ?: "") +
            (s.falling?.let { ",\"falling\":$it" } ?: "") +
            (s.thermal?.let { ",\"thermal\":$it" } ?: "") + (s.quality?.let { ",\"quality\":$it" } ?: "") +
            (s.qualityReason?.let { ",\"quality_reason\":${json(it)}" } ?: "") +
            (if (s.sleeping) ",\"sleeping\":true" else "") + (if (s.rotation != 0) ",\"rotation\":${s.rotation}" else "") + "}"
    }

    internal companion object {
        const val REALM = "OrcaHandy Cam"
        const val BOUNDARY = "orcahandycamframe"
        const val PAGE_RESOURCE = "camcore/index.html"
        const val BACKLOG = 16
        const val MAX_CONNECTIONS = 16
        const val READ_TIMEOUT_MS = 10_000
        const val MAX_LINE = 8_192
        const val MAX_HEADERS = 64
        val CONTROL_KEYS = setOf("camera", "zoom", "exposure", "focus_point", "focus_refocus", "torch", "white_balance", "turn")
        val WHITE_BALANCES = setOf("auto", "daylight", "cloudy", "incandescent", "fluorescent")
        const val SNAPSHOT_WANT_NANOS = 2_000_000_000L
        // A sleeping camera takes about a second to open and give its first picture.
        const val SNAPSHOT_WAIT_NANOS = 4_000_000_000L
        const val MJPEG_IDLE_NANOS = 1_000_000_000L

        const val FALLBACK_PAGE = "<!doctype html><title>OrcaHandy Cam</title><body style=\"margin:0;background:#000\">" +
            "<img src=\"/video/mjpeg\" style=\"width:100%;height:100vh;object-fit:contain\" alt=\"Camera\"></body>"

        fun json(value: String): String = buildString {
            append('"')
            value.forEach { c ->
                when {
                    c == '"' -> append("\\\"")
                    c == '\\' -> append("\\\\")
                    c < ' ' -> append("\\u%04x".format(Locale.ROOT, c.code))
                    else -> append(c)
                }
            }
            append('"')
        }

        fun constantTimeEquals(a: String, b: String): Boolean = MessageDigest.isEqual(a.toByteArray(Charsets.UTF_8), b.toByteArray(Charsets.UTF_8))

        /** Standard Base64 decoding (java.util.Base64 needs Android 8), or null for anything else. */
        fun base64Decode(text: String): ByteArray? {
            val table = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
            val clean = text.trimEnd('=')
            if (clean.any { table.indexOf(it) < 0 } || text.length % 4 == 1) return null
            val out = ByteArrayOutputStream()
            var buffer = 0
            var bits = 0
            for (c in clean) {
                buffer = (buffer shl 6) or table.indexOf(c)
                bits += 6
                if (bits >= 8) {
                    bits -= 8
                    out.write((buffer ushr bits) and 0xFF)
                }
            }
            return out.toByteArray()
        }
    }
}
