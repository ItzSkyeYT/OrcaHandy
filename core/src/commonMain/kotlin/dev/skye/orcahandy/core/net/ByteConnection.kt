package dev.skye.orcahandy.core.net

import kotlinx.io.EOFException

/**
 * A connected byte stream (TCP, or TLS over it), blocking, for shared protocol code. Each platform makes them: Android from java.net sockets (SocketConnection),
 * iOS from Apple's Network framework. Reads wait at most [readTimeoutMs] and then throw the platform's timeout
 * (an IOException); closing from another thread ends a waiting read with an IOException too.
 */
interface ByteConnection : AutoCloseable {
    /** How long one read may wait, in milliseconds; 0 waits for ever. */
    var readTimeoutMs: Int

    /** Up to [length] bytes into [buffer] at [offset]; -1 at the end of the stream. */
    fun read(buffer: ByteArray, offset: Int, length: Int): Int

    /** Writes all of [bytes]; they may wait in a buffer until [flush]. */
    fun write(bytes: ByteArray)

    fun flush()
}

/** Whole bytes and whole blocks off a [ByteConnection], buffered; the stream's end is an EOFException. */
class ConnectionReader(private val connection: ByteConnection, bufferSize: Int = 8192) {
    private val buffer = ByteArray(bufferSize)
    private var start = 0
    private var end = 0

    fun readUnsignedByte(): Int {
        if (start == end) fill()
        return buffer[start++].toInt() and 0xFF
    }

    fun readFully(target: ByteArray, offset: Int = 0, length: Int = target.size - offset) {
        var done = 0
        while (done < length) {
            if (start == end) {
                // Large reads go straight into the target.
                if (length - done >= buffer.size) {
                    val n = connection.read(target, offset + done, length - done)
                    if (n < 0) throw EOFException("The stream ended.")
                    done += n
                    continue
                }
                fill()
            }
            val n = minOf(end - start, length - done)
            buffer.copyInto(target, offset + done, start, start + n)
            start += n
            done += n
        }
    }

    private fun fill() {
        val n = connection.read(buffer, 0, buffer.size)
        if (n < 0) throw EOFException("The stream ended.")
        start = 0
        end = n
    }
}
