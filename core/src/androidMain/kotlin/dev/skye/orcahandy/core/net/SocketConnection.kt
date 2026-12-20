package dev.skye.orcahandy.core.net

import java.io.BufferedOutputStream
import java.net.Socket

/** A [ByteConnection] over a connected java.net socket (TLS or not): reads straight, writes buffered. */
class SocketConnection(private val socket: Socket) : ByteConnection {
    private val input = socket.getInputStream()
    private val output = BufferedOutputStream(socket.getOutputStream())

    override var readTimeoutMs: Int
        get() = socket.soTimeout
        set(value) { socket.soTimeout = value }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int = input.read(buffer, offset, length)

    override fun write(bytes: ByteArray) = output.write(bytes)

    override fun flush() = output.flush()

    override fun close() = socket.close()
}
