package dev.skye.orcahandy.core.camera


/** The kinds of camera a user can add besides a printer's built-in one. */
enum class CameraKind(val label: String, val schemes: List<String>) {
    /** RTSP or RTSPS, H.264 (most IP cameras, go2rtc, Frigate). */
    RTSP("RTSP / RTSPS", listOf("rtsp", "rtsps")),

    /** A multipart/x-mixed-replace stream of JPEGs over HTTP. */
    MJPEG("MJPEG over HTTP", listOf("http", "https")),

    /** One JPEG per request, fetched every second or two. */
    SNAPSHOT("Snapshot URL", listOf("http", "https")),

    /** An HLS playlist (.m3u8). */
    HLS("HLS (.m3u8)", listOf("http", "https")),
    ;

    val defaultScheme: String get() = schemes.first()
}

/** A camera address taken apart. The user name and password are only what was typed in the URL; they are never part of [withoutUserInfo]. */
class CameraUrl(
    val scheme: String,
    val host: String,
    /** Null when the URL names no port. */
    val port: Int?,
    /** Path and query, starting with "/" (or "" when there is none). */
    val pathAndQuery: String,
    val username: String?,
    val password: String?,
) {
    val isSecure: Boolean get() = scheme == "https" || scheme == "rtsps"

    /** [port] or the scheme's usual one. */
    val effectivePort: Int
        get() = port ?: when (scheme) {
            "rtsp" -> 554
            "rtsps" -> 322
            "https" -> 443
            else -> 80
        }

    /** The `host` or `[v6]` part for a URL or a Host header. */
    val hostForUrl: String get() = if (host.contains(':')) "[$host]" else host

    /** `host` or `host:port` for a Host header. */
    val hostHeader: String
        get() {
            val usual = (scheme == "http" && port == 80) || (scheme == "https" && port == 443)
            return if (port == null || usual) hostForUrl else "$hostForUrl:$port"
        }

    /** The address without a user name or password, safe to send as a request target. */
    fun withoutUserInfo(): String = "$scheme://$hostForUrl${port?.let { ":$it" }.orEmpty()}$pathAndQuery"

    /** Where the camera is, without its path (paths can carry tokens): fit to show on a card. */
    fun displayHost(): String = "$hostForUrl${port?.let { ":$it" }.orEmpty()}"

    /** Never prints the user name, password or path. */
    override fun toString(): String = "CameraUrl($scheme://${displayHost()}/...)"

    companion object {
        const val MAX_LENGTH = 2048

        /**
         * Reads what the user typed. A missing scheme gets the kind's usual one.
         * A problem comes back as plain words for the editor.
         */
        fun parse(input: String, kind: CameraKind): Result {
            var text = input.trim()
            if (text.isEmpty()) return Result.Problem("Enter the camera's address.")
            if (text.length > MAX_LENGTH) return Result.Problem("That address is too long.")
            if (text.any { it <= ' ' || it.code == 127 }) return Result.Problem("The address can't contain spaces.")
            if (!text.contains("://")) text = "${kind.defaultScheme}://$text"
            val scheme = text.substringBefore("://").lowercase()
            if (scheme !in kind.schemes) {
                return Result.Problem("This kind of camera uses ${kind.schemes.joinToString(" or ") { "$it://" }} addresses.")
            }
            val rest = text.substringAfter("://").substringBefore('#')
            val authorityEnd = rest.indexOfFirst { it == '/' || it == '?' }.let { if (it < 0) rest.length else it }
            val authority = rest.substring(0, authorityEnd)
            var pathAndQuery = rest.substring(authorityEnd)
            if (pathAndQuery.startsWith("?")) pathAndQuery = "/$pathAndQuery"
            val at = authority.lastIndexOf('@')
            val userInfo = if (at >= 0) authority.substring(0, at) else null
            val hostPort = if (at >= 0) authority.substring(at + 1) else authority
            val host: String
            val portText: String?
            if (hostPort.startsWith("[")) {
                val close = hostPort.indexOf(']')
                if (close < 0) return Result.Problem("That address has a '[' without a ']'.")
                host = hostPort.substring(1, close)
                val after = hostPort.substring(close + 1)
                if (after.isNotEmpty() && !after.startsWith(":")) return Result.Problem("That address doesn't look right.")
                portText = after.removePrefix(":").ifEmpty { null }
                if (host.isEmpty() || !host.all { it.isLetterOrDigit() || it == ':' || it == '.' || it == '%' }) {
                    return Result.Problem("That IPv6 address doesn't look right.")
                }
            } else {
                host = hostPort.substringBefore(':')
                portText = if (hostPort.contains(':')) hostPort.substringAfter(':') else null
                if (!HOST.matches(host)) return Result.Problem("That doesn't look like a camera address, for example 192.0.2.10.")
            }
            val port = if (portText == null) {
                null
            } else {
                portText.toIntOrNull()?.takeIf { portText.all(Char::isDigit) && it in 1..65535 }
                    ?: return Result.Problem("The port must be a number from 1 to 65535.")
            }
            var user: String? = null
            var password: String? = null
            if (userInfo != null) {
                user = percentDecode(userInfo.substringBefore(':')).ifEmpty { null }
                password = if (userInfo.contains(':')) percentDecode(userInfo.substringAfter(':')) else null
            }
            return Result.Ok(CameraUrl(scheme, host.lowercase(), port, pathAndQuery, user, password))
        }

        private val HOST = Regex("^[A-Za-z0-9](?:[A-Za-z0-9._-]{0,251}[A-Za-z0-9])?$")

        private fun percentDecode(text: String): String {
            if (!text.contains('%')) return text
            val bytes = text.encodeToByteArray()
            val out = ArrayList<Byte>(bytes.size)
            var i = 0
            while (i < bytes.size) {
                val b = bytes[i].toInt() and 0xFF
                if (b == '%'.code && i + 2 < bytes.size) {
                    val value = bytes.decodeToString(i + 1, i + 3).toIntOrNull(16)
                    if (value != null) {
                        out.add(value.toByte())
                        i += 3
                        continue
                    }
                }
                out.add(b.toByte())
                i++
            }
            return out.toByteArray().decodeToString()
        }
    }

    sealed interface Result {
        data class Ok(val url: CameraUrl) : Result
        data class Problem(val message: String) : Result
    }
}
