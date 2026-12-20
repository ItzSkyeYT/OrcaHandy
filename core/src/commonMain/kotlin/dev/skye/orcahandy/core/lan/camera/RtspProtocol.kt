package dev.skye.orcahandy.core.lan.camera

import kotlinx.io.IOException

// RTSP's messages, requests, sessions and transports, shared (12 Dec); RtspReader, which reads them off a
// socket, stays with each platform's connection (RtspMessages.kt on Android).

/**
 * One RTSP message from the server: a response (`RTSP/1.0 200 OK`) or, rarely,
 * a request the server sends to the client. Header names keep their case;
 * lookups ignore it.
 */
internal class RtspMessage(
    val startLine: String,
    val headers: List<Pair<String, String>>,
    val body: ByteArray,
) {
    val isResponse: Boolean get() = startLine.startsWith("RTSP/")

    /** The status code of a response, or -1 for a request. */
    val statusCode: Int
        get() = if (isResponse) startLine.substringAfter(' ', "").take(3).toIntOrNull() ?: -1 else -1

    val cseq: Int? get() = header("CSeq")?.trim()?.toIntOrNull()

    fun header(name: String): String? = headers.firstOrNull { it.first.equals(name, ignoreCase = true) }?.second

    fun headers(name: String): List<String> = headers.filter { it.first.equals(name, ignoreCase = true) }.map { it.second }

    /** Only the status line: headers can hold nonces and session ids. */
    override fun toString(): String = "RtspMessage($startLine, ${body.size} body bytes)"
}

/** Builds RTSP requests. Values must not contain line breaks; [encode] refuses them. */
internal object RtspRequests {
    fun encode(method: String, uri: String, cseq: Int, headers: List<Pair<String, String>>): ByteArray {
        val text = StringBuilder(256)
        requireSafe(method)
        requireSafe(uri)
        text.append(method).append(' ').append(uri).append(" RTSP/1.0\r\n")
        text.append("CSeq: ").append(cseq).append("\r\n")
        for ((name, value) in headers) {
            requireSafe(name)
            requireSafe(value)
            text.append(name).append(": ").append(value).append("\r\n")
        }
        text.append("\r\n")
        return text.toString().encodeToByteArray()
    }

    /** A response to a request the server sent us (we implement none). */
    fun notImplemented(cseq: Int?): ByteArray =
        ("RTSP/1.0 501 Not Implemented\r\n" + (cseq?.let { "CSeq: $it\r\n" } ?: "") + "\r\n").encodeToByteArray()

    private fun requireSafe(value: String) {
        // The exception text says nothing about the value: it may be a credential.
        if (value.any { it == '\r' || it == '\n' || it == '\u0000' }) throw IllegalArgumentException("line break in an RTSP request field")
    }
}

/** The server broke the protocol. The message is for diagnostics only and holds no server-supplied text. */
internal class RtspProtocolException(message: String) : IOException(message)

/** `Session: <id>[;timeout=<seconds>]` (RFC 2326 section 12.37). */
internal class RtspSession(val id: String, val timeoutSeconds: Int) {
    companion object {
        const val DEFAULT_TIMEOUT_SECONDS = 60

        fun parse(value: String): RtspSession {
            val parts = value.split(';')
            val id = parts[0].trim()
            if (id.isEmpty() || id.length > 256 || id.any { it <= ' ' || it.code > 126 }) throw RtspProtocolException("bad session id")
            val timeout = parts.drop(1).map { it.trim() }
                .firstOrNull { it.startsWith("timeout=", ignoreCase = true) }
                ?.substringAfter('=')?.trim()?.toIntOrNull()
                ?.takeIf { it > 0 }
                ?: DEFAULT_TIMEOUT_SECONDS
            return RtspSession(id, timeout)
        }
    }

    /** Never prints the id. */
    override fun toString(): String = "RtspSession(timeout=${timeoutSeconds}s)"
}

/** The interleaved channels from a SETUP answer's Transport header, or the requested 0-1 when it names none. */
internal fun interleavedChannels(transport: String?): Pair<Int, Int> {
    val parameter = transport?.split(';')?.map { it.trim() }?.firstOrNull { it.startsWith("interleaved=", ignoreCase = true) }
        ?: return 0 to 1
    val range = parameter.substringAfter('=').split('-').map { it.trim().toIntOrNull() }
    val rtp = range.getOrNull(0)?.takeIf { it in 0..255 } ?: throw RtspProtocolException("bad interleaved channel")
    val rtcp = range.getOrNull(1)?.takeIf { it in 0..255 } ?: (rtp + 1).takeIf { it <= 255 } ?: throw RtspProtocolException("bad interleaved channel")
    return rtp to rtcp
}
