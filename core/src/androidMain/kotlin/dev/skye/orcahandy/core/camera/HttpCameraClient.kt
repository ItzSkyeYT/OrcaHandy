package dev.skye.orcahandy.core.camera

import dev.skye.orcahandy.core.log.OrcaLog
import dev.skye.orcahandy.core.log.Redact
import dev.skye.orcahandy.core.lan.camera.CameraException
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.Locale
import javax.net.ssl.SSLException

/**
 * A small HTTP/1.1 client for MJPEG and snapshot cameras: GET, Basic and Digest
 * sign-in (answered only after the camera asks, never sent first), a few
 * same-host redirects, chunked bodies, and HTTPS with the system's trust or the
 * camera's own certificate when the user accepted it.
 *
 * Each [get] opens its own connection and closes the previous response, so one
 * client serves a snapshot camera polled every second or two, and [abort]
 * unblocks a read that is waiting on a stalled camera from any thread.
 * The password is only used to answer a challenge; it never appears in an
 * exception or in [toString].
 */
class HttpCameraClient(
    private val camera: CustomCamera,
    private val timeoutMs: Int = 10_000,
    private val userAgent: String = "OrcaHandy",
) : Closeable {
    private val url: CameraUrl = (CameraUrl.parse(camera.url, camera.kind) as? CameraUrl.Result.Ok)?.url
        ?: throw IllegalArgumentException("not a usable camera address")
    private val username: String = camera.username.ifEmpty { url.username.orEmpty() }
    private val password: String = if (camera.username.isNotEmpty()) camera.password else url.password ?: camera.password
    private val auth = HttpAuth(username, password)

    @Volatile private var socket: Socket? = null
    @Volatile private var aborted = false

    /** One answer. [body] reads the content (decoding chunks); closing the response closes the connection. */
    class Response(val status: Int, private val headers: Map<String, List<String>>, val body: InputStream, private val connection: Closeable) : Closeable {
        fun header(name: String): String? = headers[name.lowercase(Locale.ROOT)]?.firstOrNull()
        override fun close() = connection.close()
    }

    /** Fetches the camera's address. Throws [CameraException] with a message fit for the user. */
    fun get(): Response {
        try {
            return fetch()
        } catch (error: CameraException) {
            OrcaLog.w("OrcaCamera", "camera http ${Redact.path(camera.url)}: ${error.message} (${error.reason})")
            throw error
        } catch (error: Exception) {
            OrcaLog.w("OrcaCamera", "camera http ${Redact.path(camera.url)}: ${error.javaClass.simpleName}")
            throw describe(error)
        }
    }

    /** One JPEG from a snapshot address. */
    fun snapshot(): ByteArray {
        get().use { response ->
            val type = response.header("content-type").orEmpty().lowercase(Locale.ROOT)
            if (type.startsWith("multipart/")) {
                // Some "snapshot" addresses are really streams: take the first picture.
                return MjpegStream(response.body, boundaryHint = MjpegStream.boundaryFrom(response.header("content-type"))).nextFrame()
                    ?: throw CameraException("The camera sent no picture.", CameraException.Reason.NOT_AVAILABLE)
            }
            val data = try {
                readAll(response.body, MjpegStream.DEFAULT_MAX_FRAME_BYTES)
            } catch (error: Exception) {
                throw describe(error)
            }
            if (!MjpegStream.isJpeg(data)) {
                throw CameraException("The address did not give a JPEG picture.", CameraException.Reason.PROTOCOL)
            }
            return data
        }
    }

    /** Stops whatever is blocked in this client, from any thread. */
    fun abort() {
        aborted = true
        socket?.let {
            try {
                it.close()
            } catch (ignored: IOException) {
                // Nothing left to do.
            }
        }
    }

    override fun close() = abort()

    override fun toString(): String = "HttpCameraClient(url=$url)"

    private fun fetch(): Response {
        var target = url
        var redirects = 0
        var signedIn = false
        while (true) {
            if (aborted) throw IOException("closed")
            val response = request(target)
            when {
                response.status == 401 -> {
                    val challenges = response.headers("www-authenticate")
                    response.close()
                    if (signedIn || username.isEmpty() && password.isEmpty() || !auth.adopt(challenges)) {
                        throw CameraException(
                            if (username.isEmpty()) "The camera asks for a user name and password." else "The camera refused the user name or password.",
                            CameraException.Reason.WRONG_ACCESS_CODE,
                        )
                    }
                    signedIn = true
                }
                response.status in 300..399 && response.header("location") != null && redirects++ < MAX_REDIRECTS -> {
                    val next = resolve(target, response.header("location").orEmpty())
                    response.close()
                    target = next ?: throw CameraException("The camera redirected somewhere unsafe.", CameraException.Reason.PROTOCOL)
                }
                response.status in 200..299 -> return response.toPublic()
                else -> {
                    val code = response.status
                    response.close()
                    throw statusFailure(code)
                }
            }
        }
    }

    private class Raw(val status: Int, private val map: Map<String, List<String>>, val body: InputStream, private val connection: Closeable) : Closeable {
        fun header(name: String): String? = map[name]?.firstOrNull()
        fun headers(name: String): List<String> = map[name].orEmpty()
        fun toPublic() = Response(status, map, body, connection)
        override fun close() = connection.close()
    }

    private fun request(target: CameraUrl): Raw {
        val factory = GenericSockets.forUrl(target, timeoutMs, camera.trustSelfSigned)
        val s = factory.open({ raw ->
            socket = raw
            if (aborted) raw.close()
        }, {})
        socket = s
        try {
            if (aborted) throw IOException("closed")
            s.soTimeout = timeoutMs
            val requestTarget = target.pathAndQuery.ifEmpty { "/" }
            val head = StringBuilder()
            head.append("GET ").append(requestTarget).append(" HTTP/1.1\r\n")
            head.append("Host: ").append(target.hostHeader).append("\r\n")
            head.append("User-Agent: ").append(userAgent).append("\r\n")
            head.append("Accept: */*\r\n")
            head.append("Connection: close\r\n")
            // Credentials go only to the camera the user typed (redirects never leave its host, see resolve,
            // though one may move to its https port), and only once it has asked for them.
            if (target.host == url.host) {
                auth.authorization("GET", requestTarget)?.let { head.append("Authorization: ").append(it).append("\r\n") }
            }
            head.append("\r\n")
            s.getOutputStream().apply {
                write(head.toString().toByteArray(Charsets.ISO_8859_1))
                flush()
            }
            val input = BufferedInputStream(s.getInputStream(), 64 * 1024)
            val statusLine = readLine(input) ?: throw EOFException("no answer")
            val parts = statusLine.split(' ', limit = 3)
            if (parts.size < 2 || !parts[0].startsWith("HTTP/")) throw CameraException("That address did not answer like a camera.", CameraException.Reason.PROTOCOL)
            val status = parts[1].toIntOrNull() ?: throw CameraException("That address did not answer like a camera.", CameraException.Reason.PROTOCOL)
            val headers = LinkedHashMap<String, MutableList<String>>()
            while (true) {
                val line = readLine(input) ?: throw EOFException("headers cut off")
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) headers.getOrPut(line.substring(0, colon).trim().lowercase(Locale.ROOT)) { ArrayList() }.add(line.substring(colon + 1).trim())
                if (headers.size > 100) throw IOException("too many headers")
            }
            val chunked = headers["transfer-encoding"]?.any { it.contains("chunked", ignoreCase = true) } == true
            val length = headers["content-length"]?.firstOrNull()?.toLongOrNull()
            val body: InputStream = when {
                chunked -> ChunkedInputStream(input)
                length != null -> LimitedInputStream(input, length)
                else -> input
            }
            return Raw(status, headers, body, s)
        } catch (error: Throwable) {
            try {
                s.close()
            } catch (ignored: IOException) {
                // Already failing.
            }
            throw error
        }
    }

    private fun resolve(from: CameraUrl, location: String): CameraUrl? {
        val absolute = when {
            location.contains("://") -> location
            location.startsWith("/") -> "${from.scheme}://${from.hostHeader}$location"
            else -> "${from.scheme}://${from.hostHeader}/$location"
        }
        val next = (CameraUrl.parse(absolute, camera.kind) as? CameraUrl.Result.Ok)?.url ?: return null
        // Only the same camera, and never from a secure address down to a plain one.
        if (next.host != url.host || (url.isSecure && !next.isSecure)) return null
        return next
    }

    private fun statusFailure(code: Int): CameraException = when (code) {
        403 -> CameraException("The camera refused to share its picture.", CameraException.Reason.NOT_AVAILABLE)
        404 -> CameraException("The camera has nothing at that address.", CameraException.Reason.NOT_AVAILABLE)
        503, 429 -> CameraException("The camera is busy. Try again in a moment.", CameraException.Reason.BUSY)
        else -> CameraException("The camera answered with an error (HTTP $code).", CameraException.Reason.PROTOCOL)
    }

    companion object {
        private const val MAX_REDIRECTS = 3

        fun describe(error: Throwable): CameraException {
            if (error is CameraException) return error
            return when (error) {
                is SocketTimeoutException -> CameraException("The camera did not answer in time.", CameraException.Reason.TIMEOUT, error)
                is ConnectException ->
                    if (error.message.orEmpty().contains("refused", ignoreCase = true)) {
                        CameraException("The camera refused the connection. Check the port.", CameraException.Reason.REFUSED, error)
                    } else {
                        CameraException("Could not reach the camera. Is it on, on this network?", CameraException.Reason.UNREACHABLE, error)
                    }
                is NoRouteToHostException -> CameraException("No route to the camera. Is the phone on the same network?", CameraException.Reason.UNREACHABLE, error)
                is UnknownHostException -> CameraException("That camera address could not be found.", CameraException.Reason.UNREACHABLE, error)
                is SSLException -> CameraException(
                    "Secure connection failed. Own certificate? Accept it in the camera's settings.",
                    CameraException.Reason.PROTOCOL,
                    error,
                )
                is EOFException, is java.net.SocketException -> CameraException("The camera stopped sending.", CameraException.Reason.STREAM_ENDED, error)
                else -> CameraException("Could not open the camera.", CameraException.Reason.PROTOCOL, error)
            }
        }

        private fun readLine(input: InputStream): String? {
            val line = StringBuilder()
            while (true) {
                val b = input.read()
                if (b < 0) return if (line.isEmpty()) null else line.toString()
                if (b == '\n'.code) return line.toString().trimEnd('\r')
                line.append(b.toChar())
                if (line.length > 8 * 1024) throw IOException("line too long")
            }
        }

        private fun readAll(input: InputStream, max: Int): ByteArray {
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) return out.toByteArray()
                out.write(buffer, 0, n)
                if (out.size() > max) throw IOException("too large")
            }
        }
    }
}

/** Reads exactly [remaining] bytes, then reports the end. */
private class LimitedInputStream(private val source: InputStream, private var remaining: Long) : InputStream() {
    override fun read(): Int {
        if (remaining <= 0) return -1
        val b = source.read()
        if (b >= 0) remaining--
        return b
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (remaining <= 0) return -1
        val n = source.read(buffer, offset, minOf(length.toLong(), remaining).toInt())
        if (n > 0) remaining -= n
        return n
    }
}

/** Decodes `Transfer-Encoding: chunked`. */
internal class ChunkedInputStream(private val source: InputStream) : InputStream() {
    private var left = 0L
    private var finished = false

    override fun read(): Int {
        val one = ByteArray(1)
        return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xFF
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (finished) return -1
        if (left == 0L) {
            val size = readChunkSize()
            if (size == 0L) {
                finished = true
                return -1
            }
            left = size
        }
        val n = source.read(buffer, offset, minOf(length.toLong(), left).toInt())
        if (n < 0) throw EOFException("chunk cut off")
        left -= n
        if (left == 0L) {
            // The line break after the chunk's data.
            if (source.read() == '\r'.code) source.read()
        }
        return n
    }

    private fun readChunkSize(): Long {
        val line = StringBuilder()
        while (true) {
            val b = source.read()
            if (b < 0) throw EOFException("chunk header cut off")
            if (b == '\n'.code) break
            if (b != '\r'.code) line.append(b.toChar())
            if (line.length > 64) throw IOException("bad chunk header")
        }
        if (line.isEmpty()) return readChunkSize()
        return line.toString().substringBefore(';').trim().toLongOrNull(16)?.takeIf { it >= 0 } ?: throw IOException("bad chunk size")
    }
}
