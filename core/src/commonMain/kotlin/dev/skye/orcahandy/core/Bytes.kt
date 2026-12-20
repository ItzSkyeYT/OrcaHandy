package dev.skye.orcahandy.core

/** java.io.ByteArrayOutputStream's write, size and toByteArray, for shared code (shared core, 12 Dec). */
class ByteSink(initialSize: Int = 32) {
    private var buffer = ByteArray(maxOf(initialSize, 1))
    private var count = 0

    /** Writes the low 8 bits of [byte], as OutputStream.write(int) does. */
    fun write(byte: Int) {
        room(1)
        buffer[count++] = byte.toByte()
    }

    fun write(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset) {
        if (offset < 0 || length < 0 || offset + length > bytes.size) throw IndexOutOfBoundsException("$offset+$length of ${bytes.size}")
        room(length)
        bytes.copyInto(buffer, count, offset, offset + length)
        count += length
    }

    fun size(): Int = count

    fun toByteArray(): ByteArray = buffer.copyOf(count)

    private fun room(more: Int) {
        if (count + more <= buffer.size) return
        var size = buffer.size
        while (size < count + more) size = if (size > Int.MAX_VALUE / 2) Int.MAX_VALUE else size * 2
        buffer = buffer.copyOf(size)
    }
}

/** `String(bytes, offset, length, Charsets.US_ASCII)`: bytes from 0x80 up become U+FFFD, as Java's decoder makes them. */
fun ByteArray.decodeAscii(offset: Int = 0, length: Int = size - offset): String {
    if (offset < 0 || length < 0 || offset + length > size) throw IndexOutOfBoundsException("$offset+$length of $size")
    return buildString(length) {
        for (i in offset until offset + length) {
            val b = this@decodeAscii[i].toInt() and 0xFF
            append(if (b < 0x80) b.toChar() else '�')
        }
    }
}
