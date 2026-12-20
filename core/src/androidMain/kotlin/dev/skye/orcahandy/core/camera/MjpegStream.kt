package dev.skye.orcahandy.core.camera

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream

/**
 * Reads JPEG pictures out of a `multipart/x-mixed-replace` body, the way IP
 * cameras serve MJPEG: parts separated by a boundary line, each with its own
 * headers and one JPEG.
 *
 * The boundary is taken from the first boundary line in the stream, so the odd
 * ways cameras write it in their Content-Type (extra dashes, quotes, none at
 * all) do not matter. A part's Content-Length is used when it is there;
 * without it the picture runs to the next boundary line. Parts that are not
 * JPEGs are skipped. Every line, header block and picture has a size cap.
 *
 * [boundaryHint] (from the response's Content-Type, see [boundaryFrom]) is
 * only a fallback, for the rare camera that starts the body with the first
 * part's headers instead of a boundary line.
 */
class MjpegStream(
    source: InputStream,
    private val maxFrameBytes: Int = DEFAULT_MAX_FRAME_BYTES,
    private val boundaryHint: String? = null,
) {
    private val input: InputStream = if (source is java.io.BufferedInputStream) source else java.io.BufferedInputStream(source, 64 * 1024)

    private var delimiter: ByteArray? = null

    /** A header line read while looking for the first boundary, handed to [readHeaders]. */
    private var pendingHeaderLine: String? = null
    private var restOfBoundaryLinePending = false
    private var skipToBoundaryPending = false

    /** The next JPEG, or null at the end of the stream. Blocks; throws [IOException] when the stream breaks or breaks the rules. */
    fun nextFrame(): ByteArray? {
        while (true) {
            if (!prepareForHeaders()) return null
            val headers = readHeaders() ?: return null
            val length = headers["content-length"]?.trim()?.toIntOrNull()
            val body = if (length != null && length in 1..maxFrameBytes) {
                val data = ByteArray(length)
                var done = 0
                while (done < length) {
                    val n = input.read(data, done, length - done)
                    if (n < 0) throw IOException("The stream ended in the middle of a picture.")
                    done += n
                }
                // The boundary line follows. It is read by the next call, so this picture is not held back until the next one starts.
                restOfBoundaryLinePending = false
                skipToBoundaryPending = true
                data
            } else {
                readUntilBoundary() ?: return null
            }
            if (isJpeg(body)) return body
            if (atEnd) return null
        }
    }

    private var atEnd = false

    /** Positions the reader just after a boundary line (first call: finds it). False at the end. */
    private fun prepareForHeaders(): Boolean {
        if (atEnd) return false
        if (delimiter == null) {
            while (true) {
                val line = readLine() ?: return false
                if (line.startsWith("--") && line.length > 2) {
                    delimiter = line.trim().toByteArray(Charsets.ISO_8859_1)
                    return true
                }
                // No boundary line before the first part's headers: use the one the Content-Type named.
                if (boundaryHint != null && HEADER_LINE.matches(line)) {
                    delimiter = "--$boundaryHint".toByteArray(Charsets.ISO_8859_1)
                    pendingHeaderLine = line
                    return true
                }
            }
        }
        if (skipToBoundaryPending) {
            skipToBoundaryPending = false
            if (!skipToBoundaryLine()) return false
        }
        if (restOfBoundaryLinePending) {
            restOfBoundaryLinePending = false
            val rest = readLine() ?: return false
            if (rest.trim().startsWith("--")) {
                atEnd = true
                return false
            }
        }
        return true
    }

    /** After a Content-Length body: reads lines up to the next boundary line. False when the stream ends (or its closing boundary). */
    private fun skipToBoundaryLine(): Boolean {
        val marker = String(delimiter ?: return false, Charsets.ISO_8859_1)
        while (true) {
            val line = readLine() ?: run {
                atEnd = true
                return false
            }
            if (line.startsWith(marker)) {
                if (line.trim() == "$marker--") {
                    atEnd = true
                    return false
                }
                return true
            }
        }
    }

    private fun readHeaders(): Map<String, String>? {
        val headers = HashMap<String, String>()
        while (true) {
            val line = pendingHeaderLine?.also { pendingHeaderLine = null } ?: readLine() ?: return null
            if (line.isEmpty()) return headers
            val colon = line.indexOf(':')
            if (colon > 0) headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
            if (headers.size > MAX_HEADERS) throw IOException("The camera sent too many headers.")
        }
    }

    /** Reads a picture of unknown length: everything up to the next boundary line. Null at the end of the stream. */
    private fun readUntilBoundary(): ByteArray? {
        val marker = delimiter ?: return null
        val out = ByteArrayOutputStream(64 * 1024)
        var matched = 0
        while (true) {
            val b = input.read()
            if (b < 0) {
                atEnd = true
                return out.toByteArray().takeIf { it.size > 2 && isJpeg(it) }
            }
            out.write(b)
            if (out.size() > maxFrameBytes) throw IOException("A picture from the camera is too large.")
            matched = if (b == (marker[matched].toInt() and 0xFF)) matched + 1 else if (b == (marker[0].toInt() and 0xFF)) 1 else 0
            if (matched == marker.size) {
                val bytes = out.toByteArray()
                var end = bytes.size - marker.size
                if (end > 0 && bytes[end - 1] == '\n'.code.toByte()) end--
                if (end > 0 && bytes[end - 1] == '\r'.code.toByte()) end--
                restOfBoundaryLinePending = true
                return bytes.copyOf(end)
            }
        }
    }

    private fun readLine(): String? {
        val line = StringBuilder()
        while (true) {
            val b = input.read()
            if (b < 0) return if (line.isEmpty()) null else line.toString()
            if (b == '\n'.code) return line.toString().trimEnd('\r')
            line.append(b.toChar())
            if (line.length > MAX_LINE) throw IOException("The camera sent a line that is too long.")
        }
    }

    companion object {
        const val DEFAULT_MAX_FRAME_BYTES = 8 * 1024 * 1024
        private const val MAX_LINE = 8 * 1024
        private const val MAX_HEADERS = 64

        fun isJpeg(data: ByteArray): Boolean = data.size > 4 && data[0] == 0xFF.toByte() && data[1] == 0xD8.toByte()

        private val HEADER_LINE = Regex("""^[A-Za-z][A-Za-z0-9-]*:.*""")

        /** The boundary named in a multipart Content-Type, without quotes or leading dashes; null if none. */
        fun boundaryFrom(contentType: String?): String? {
            val raw = contentType?.split(';')?.map { it.trim() }
                ?.firstOrNull { it.startsWith("boundary=", ignoreCase = true) }
                ?.substringAfter('=')?.trim()?.trim('"') ?: return null
            return raw.trimStart('-').takeIf { it.isNotEmpty() && it.length <= 200 }
        }
    }
}
