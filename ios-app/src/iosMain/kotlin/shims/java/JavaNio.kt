// java.nio.ByteBuffer, big-endian, for the few puts Android's screens make (OrcaHandy on iOS).
package java.nio

class ByteBuffer private constructor(private val bytes: ByteArray) {
    private var position = 0

    fun putLong(value: Long): ByteBuffer {
        for (i in 7 downTo 0) bytes[position++] = (value ushr (i * 8)).toByte()
        return this
    }

    fun putInt(value: Int): ByteBuffer {
        for (i in 3 downTo 0) bytes[position++] = (value ushr (i * 8)).toByte()
        return this
    }

    fun put(value: Byte): ByteBuffer {
        bytes[position++] = value
        return this
    }

    fun put(values: ByteArray): ByteBuffer {
        values.copyInto(bytes, position)
        position += values.size
        return this
    }

    fun array(): ByteArray = bytes

    companion object {
        fun allocate(size: Int): ByteBuffer = ByteBuffer(ByteArray(size))
        fun wrap(bytes: ByteArray): ByteBuffer = ByteBuffer(bytes)
    }
}
