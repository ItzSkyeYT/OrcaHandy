package dev.skye.orcahandy.core.lan.camera

import java.io.EOFException
import java.io.InputStream
import java.net.SocketTimeoutException

/**
 * Reads RTSP messages and interleaved frames from the connection with hard
 * limits: lines, header count, header bytes and body size are capped, and
 * every message or frame must arrive within its deadline even if the server
 * trickles bytes.
 */
internal class RtspReader(
    private val input: InputStream,
    private val maxLineBytes: Int = MAX_LINE_BYTES,
    private val maxHeaderBytes: Int = MAX_HEADER_BYTES,
    private val maxHeaders: Int = MAX_HEADERS,
    private val maxBodyBytes: Int = MAX_BODY_BYTES,
) {
    private val line = ByteArray(maxLineBytes)

    /** The next byte, or -1 at the end of the stream. */
    fun readByte(): Int = input.read()

    /**
     * Reads the rest of a message whose first byte ([firstByte]) the caller
     * already consumed. [deadlineNanos] is a [System.nanoTime] value.
     */
    fun readMessage(firstByte: Int, deadlineNanos: Long): RtspMessage {
        val startLine = readLine(firstByte, deadlineNanos)
        if (startLine.isEmpty()) throw RtspProtocolException("empty start line")
        val headers = ArrayList<Pair<String, String>>()
        var headerBytes = startLine.length
        while (true) {
            val text = readLine(-1, deadlineNanos)
            if (text.isEmpty()) break
            headerBytes += text.length
            if (headerBytes > maxHeaderBytes || headers.size >= maxHeaders) throw RtspProtocolException("headers too large")
            if ((text[0] == ' ' || text[0] == '\t') && headers.isNotEmpty()) {
                // Obsolete line folding: continue the previous header.
                val (name, value) = headers.removeAt(headers.size - 1)
                headers += name to (value + " " + text.trim())
                continue
            }
            val colon = text.indexOf(':')
            if (colon <= 0) throw RtspProtocolException("malformed header")
            headers += text.substring(0, colon).trim() to text.substring(colon + 1).trim()
        }
        val lengthHeader = headers.firstOrNull { it.first.equals("Content-Length", ignoreCase = true) }?.second
        val length = when {
            lengthHeader == null -> 0
            else -> lengthHeader.toIntOrNull() ?: throw RtspProtocolException("bad Content-Length")
        }
        if (length < 0 || length > maxBodyBytes) throw RtspProtocolException("body too large")
        val body = ByteArray(length)
        readFully(body, 0, length, deadlineNanos)
        return RtspMessage(startLine, headers, body)
    }

    /** Reads exactly [length] bytes, failing at end of stream or after [deadlineNanos]. */
    fun readFully(buffer: ByteArray, offset: Int, length: Int, deadlineNanos: Long) {
        var done = 0
        while (done < length) {
            checkDeadline(deadlineNanos)
            // A short socket timeout (the client polls while paused) is not the end: the deadline is.
            val read = try {
                input.read(buffer, offset + done, length - done)
            } catch (tick: SocketTimeoutException) {
                continue
            }
            if (read < 0) throw EOFException("stream ended")
            done += read
        }
    }

    private fun readOne(deadlineNanos: Long): Int {
        while (true) {
            checkDeadline(deadlineNanos)
            try {
                return input.read()
            } catch (tick: SocketTimeoutException) {
                // Polling tick; keep waiting until the deadline.
            }
        }
    }

    private fun readLine(firstByte: Int, deadlineNanos: Long): String {
        var size = 0
        var next = if (firstByte >= 0) firstByte else readOne(deadlineNanos)
        while (true) {
            if (next < 0) throw EOFException("stream ended")
            if (next == '\n'.code) break
            if (size >= maxLineBytes) throw RtspProtocolException("line too long")
            line[size++] = next.toByte()
            // Every byte: a server trickling one byte per read timeout must still hit the deadline.
            checkDeadline(deadlineNanos)
            next = readOne(deadlineNanos)
        }
        if (size > 0 && line[size - 1] == '\r'.code.toByte()) size--
        return String(line, 0, size, Charsets.UTF_8)
    }

    private fun checkDeadline(deadlineNanos: Long) {
        if (System.nanoTime() - deadlineNanos > 0) throw SocketTimeoutException("deadline passed")
    }

    companion object {
        const val MAX_LINE_BYTES = 4096
        const val MAX_HEADER_BYTES = 16 * 1024
        const val MAX_HEADERS = 64

        /** SDP answers from printers are well under 4 KB. */
        const val MAX_BODY_BYTES = 64 * 1024
    }
}
