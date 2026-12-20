package dev.skye.orcahandy.core.guest

import dev.skye.orcahandy.core.log.OrcaLog
import java.net.URI
import java.net.URLDecoder

/**
 * Pure helpers for signing in through Bambu's own sign-in page, the way
 * OrcaSlicer does: Google/Apple sign-in runs in the real browser and Bambu
 * redirects to a loopback address with a one-time `ticket`.
 */
object SignIn {
    /** OrcaSlicer's LOCALHOST_PORT; Bambu's page builds loopback URLs with it. */
    const val DEFAULT_LOOPBACK_PORT = 13618

    data class Request(val path: String, val params: Map<String, String>)

    /** Parses "GET /path?query HTTP/1.1". Anything but GET is refused. */
    fun parseRequestLine(line: String): Request? {
        val parts = line.trim().split(' ')
        if (parts.size != 3 || parts[0] != "GET" || !parts[2].startsWith("HTTP/")) return null
        val target = parts[1]
        val path = target.substringBefore('?')
        val query = target.substringAfter('?', "")
        val params = query.split('&').filter { it.isNotEmpty() }.associate { pair ->
            val key = URLDecoder.decode(pair.substringBefore('='), "UTF-8")
            val value = URLDecoder.decode(pair.substringAfter('=', ""), "UTF-8")
            key to value
        }
        return Request(path, params)
    }

    /** Only https URLs on bambulab.com or its subdomains are followed. */
    fun isAllowedRedirect(url: String): Boolean {
        val uri = runCatching { URI(url) }
            .onFailure { OrcaLog.w("OrcaGuest", "sign-in: a redirect that isn't a valid URI (${it::class.simpleName}, ${url.length} chars)") }
            .getOrNull() ?: return false
        val host = uri.host?.lowercase() ?: return false
        val allowed = uri.scheme == "https" && (host == "bambulab.com" || host.endsWith(".bambulab.com"))
        if (!allowed) OrcaLog.w("OrcaGuest", "sign-in: a redirect to $host (${uri.scheme}) was refused")
        return allowed
    }

    fun withResult(redirect: String, error: String?): String {
        val separator = if (redirect.contains('?')) "&" else "?"
        return if (error == null) "${redirect}${separator}result=success"
        else "${redirect}${separator}result=fail&error=$error"
    }

    /** OrcaSlicer's rewrite_loopback_url: point Bambu's loopback URLs at our port. */
    fun rewriteLoopbackPort(url: String, port: Int): String {
        if (port == DEFAULT_LOOPBACK_PORT) return url
        val old = DEFAULT_LOOPBACK_PORT.toString()
        return url
            .replace("localhost:$old", "localhost:$port")
            .replace("127.0.0.1:$old", "127.0.0.1:$port")
            .replace("localhost%3A$old", "localhost%3A$port")
            .replace("127.0.0.1%3A$old", "127.0.0.1%3A$port")
    }

    /** Printer serials are shown and logged only as their last four characters. */
    fun redact(serial: String): String = "…" + if (serial.length > 4) serial.takeLast(4) else ""
}
