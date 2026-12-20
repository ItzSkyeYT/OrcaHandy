package dev.skye.orcahandy.core.camera

import dev.skye.orcahandy.core.log.OrcaLog
import dev.skye.orcahandy.core.log.Redact
import dev.skye.orcahandy.core.lan.camera.CameraException
import java.io.IOException
import java.io.InputStream
import java.util.Locale

/**
 * Works out what kind of camera an address is, so the editor can pick the type
 * for the user. [guessFromAddress] needs no network; [probe] asks the camera.
 */
object CameraProbe {
    /** Well-known stream and picture paths, tried in this order when an address gives a web page. */
    val WELL_KNOWN_PATHS: List<String> = listOf(
        "/video/mjpeg",
        "/video",
        "/mjpeg",
        "/stream",
        "/?action=stream",
        "/mjpg/video.mjpg",
        "/videostream.cgi",
        "/shot.jpg",
        "/snapshot.jpg",
        "/?action=snapshot",
        "/jpg/image.jpg",
        "/snapshot.cgi",
    )

    private const val TAG = "OrcaCamera"
    private const val REQUEST_TIMEOUT_MS = 3_500
    private const val PAGE_BUDGET_MS = 10_000L
    private const val HEAD_BYTES = 2_048

    /**
     * What the outcome of a probe was. [address] is what to save: the typed text,
     * or the full address of the stream found on another path ([foundElsewhere]).
     * [note] is plain words for the user and never holds the password.
     */
    class Result(
        val kind: CameraKind?,
        val address: String,
        val foundElsewhere: Boolean,
        val note: String,
        val needsLogin: Boolean = false,
    ) {
        /** The path of [address] when [foundElsewhere], for a button label. */
        val foundPath: String?
            get() = if (foundElsewhere) address.substringAfter("://").let { rest -> rest.indexOf('/').let { if (it < 0) "/" else rest.substring(it) } } else null

        override fun toString(): String = "CameraProbe.Result(kind=$kind, foundElsewhere=$foundElsewhere, needsLogin=$needsLogin, address=<redacted>)"
    }

    /** RTSP and HLS addresses say what they are; an http address needs [probe] (null). */
    fun guessFromAddress(text: String): CameraKind? {
        val trimmed = text.trim()
        val lower = trimmed.lowercase(Locale.ROOT)
        if (lower.startsWith("rtsp://") || lower.startsWith("rtsps://")) return CameraKind.RTSP
        val path = lower.substringBefore('#').substringBefore('?')
        if (path.endsWith(".m3u8")) return CameraKind.HLS
        return null
    }

    /**
     * Asks the camera at [address] what it gives. Blocks for up to about 10 seconds,
     * so call it off the main thread. [isCancelled] is checked between requests.
     */
    fun probe(
        address: String,
        username: String = "",
        password: String = "",
        trustSelfSigned: Boolean = false,
        isCancelled: () -> Boolean = { false },
    ): Result {
        val typed = address.trim()
        guessFromAddress(typed)?.let { return found(it, typed, false) }
        val url = (CameraUrl.parse(typed, CameraKind.MJPEG) as? CameraUrl.Result.Ok)?.url
            ?: return Result(null, typed, false, "That doesn't look like a camera address.")
        if (url.scheme != "http" && url.scheme != "https") return Result(null, typed, false, "Use an http, https or rtsp address.")
        val user = username.ifEmpty { url.username.orEmpty() }
        val pass = if (username.isNotEmpty()) password else url.password ?: password
        val started = System.nanoTime()
        fun cancelled() = isCancelled() || Thread.currentThread().isInterrupted

        val first = fetchClass(CustomCamera("probe", "probe", CameraKind.MJPEG, typed, user, pass, trustSelfSigned))
        when (first) {
            is Outcome.Is -> return found(first.kind, typed, false)
            is Outcome.Login -> {
                OrcaLog.i(TAG, "camera probe ${Redact.path(typed)}: needs a login (credentials ${if (user.isNotEmpty()) "given, refused" else "not given"})")
                return needsLogin(typed, user.isNotEmpty())
            }
            is Outcome.Failed -> {
                OrcaLog.w(TAG, "camera probe ${Redact.path(typed)}: ${first.message}")
                return Result(null, typed, false, first.message)
            }
            Outcome.Page -> Unit
            Outcome.Nothing -> {
                OrcaLog.i(TAG, "camera probe ${Redact.path(typed)}: no picture or stream there")
                return Result(null, typed, false, "No picture or stream found at that address.")
            }
        }

        // A web page: look for the camera's stream on the usual paths.
        val base = "${url.scheme}://${url.hostForUrl}${url.port?.let { ":$it" }.orEmpty()}"
        var snapshot: String? = null
        for (path in WELL_KNOWN_PATHS) {
            if (cancelled() || (System.nanoTime() - started) / 1_000_000 > PAGE_BUDGET_MS) break
            val full = base + path
            if (url.pathAndQuery == path) continue
            val outcome = fetchClass(CustomCamera("probe", "probe", CameraKind.MJPEG, full, user, pass, trustSelfSigned))
            if (outcome is Outcome.Is) {
                if (outcome.kind == CameraKind.MJPEG) return found(CameraKind.MJPEG, full, true)
                if (outcome.kind == CameraKind.SNAPSHOT && snapshot == null) snapshot = full
            }
        }
        snapshot?.let { return found(CameraKind.SNAPSHOT, it, true) }
        OrcaLog.i(TAG, "camera probe ${Redact.path(typed)}: a web page, no stream found on ${WELL_KNOWN_PATHS.size} usual paths (${(System.nanoTime() - started) / 1_000_000} ms)")
        return Result(null, typed, false, "A web page with no camera stream. Enter the stream's address.")
    }

    private fun found(kind: CameraKind, address: String, elsewhere: Boolean): Result {
        val note = when (kind) {
            CameraKind.RTSP -> "Found an RTSP address"
            CameraKind.MJPEG -> "Found an MJPEG stream"
            CameraKind.SNAPSHOT -> "This address gives one picture at a time (snapshot)"
            CameraKind.HLS -> "Found an HLS playlist"
        }
        OrcaLog.i(TAG, "camera probe ${Redact.path(address)}: ${kind.name.lowercase()}${if (elsewhere) " (found on another path)" else ""}")
        return Result(kind, address, elsewhere, note)
    }

    private fun needsLogin(address: String, gaveCredentials: Boolean) = Result(
        null,
        address,
        false,
        if (gaveCredentials) "The user name or password was refused" else "Needs a user name and password",
        needsLogin = true,
    )

    private sealed interface Outcome {
        class Is(val kind: CameraKind) : Outcome
        data object Page : Outcome
        data object Login : Outcome
        data object Nothing : Outcome
        class Failed(val message: String) : Outcome
    }

    private fun fetchClass(camera: CustomCamera): Outcome {
        val client = try {
            HttpCameraClient(camera, timeoutMs = REQUEST_TIMEOUT_MS)
        } catch (error: IllegalArgumentException) {
            return Outcome.Failed("That doesn't look like a camera address.")
        }
        try {
            val response = try {
                client.get()
            } catch (error: CameraException) {
                return if (error.reason == CameraException.Reason.WRONG_ACCESS_CODE) {
                    Outcome.Login
                } else {
                    Outcome.Failed(error.message ?: "Could not reach the camera.")
                }
            }
            response.use { r ->
                val type = r.header("content-type").orEmpty().substringBefore(';').trim().lowercase(Locale.ROOT)
                when {
                    type == "multipart/x-mixed-replace" -> return Outcome.Is(CameraKind.MJPEG)
                    type in HLS_TYPES -> return Outcome.Is(CameraKind.HLS)
                    type.startsWith("image/") -> return Outcome.Is(CameraKind.SNAPSHOT)
                    type == "text/html" || type == "application/xhtml+xml" -> return Outcome.Page
                }
                // No helpful type: look at the first bytes.
                val head = readHead(r.body)
                val text = String(head, Charsets.ISO_8859_1).trimStart()
                return when {
                    text.startsWith("#EXTM3U") -> Outcome.Is(CameraKind.HLS)
                    head.size >= 2 && head[0] == 0xFF.toByte() && head[1] == 0xD8.toByte() -> Outcome.Is(CameraKind.SNAPSHOT)
                    text.startsWith("<!doctype html", ignoreCase = true) || text.startsWith("<html", ignoreCase = true) -> Outcome.Page
                    else -> Outcome.Nothing
                }
            }
        } catch (error: Exception) {
            return Outcome.Failed(HttpCameraClient.describe(error).message ?: "Could not reach the camera.")
        } finally {
            client.close()
        }
    }

    private val HLS_TYPES = setOf("application/vnd.apple.mpegurl", "application/x-mpegurl", "audio/mpegurl", "audio/x-mpegurl")

    /** Up to a few KB, whatever arrives; a stalled or cut-off body just ends it. */
    private fun readHead(input: InputStream): ByteArray {
        val buffer = ByteArray(HEAD_BYTES)
        var total = 0
        try {
            while (total < 16) {
                val n = input.read(buffer, total, buffer.size - total)
                if (n < 0) break
                total += n
            }
        } catch (ignored: IOException) {
            // Use what arrived.
        }
        return buffer.copyOf(total)
    }
}
