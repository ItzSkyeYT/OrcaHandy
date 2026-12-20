package dev.skye.orcahandy.core

/**
 * `java.math.BigInteger(text, 16)` and its `testBit`, which is all the printers' hex bit fields needed
 * (`fun`, `tray_exist_bits`, `cfg`). Shared core, 12 Dec; HexBitsTest compares it with BigInteger,
 * signs and two's complement included.
 */
class HexBits private constructor(private val magnitude: BooleanArray, private val negative: Boolean) {
    // Two's complement of a negative number: bit n is the inverse of bit n of (magnitude - 1).
    private val lessOne: BooleanArray? = if (negative) minusOne(magnitude) else null

    /** BigInteger.toInt(): the low 32 bits, two's complement. */
    fun toInt(): Int {
        var value = 0
        for (n in 0 until 32) if (testBit(n)) value = value or (1 shl n)
        return value
    }

    fun testBit(n: Int): Boolean {
        if (n < 0) throw ArithmeticException("Negative bit address")
        return if (!negative) n < magnitude.size && magnitude[n] else !(n < lessOne!!.size && lessOne[n])
    }

    companion object {
        /** Like BigInteger(text, 16): an optional sign, then hex digits; anything else is a NumberFormatException. */
        fun parse(text: String): HexBits {
            if (text.isEmpty()) throw NumberFormatException("Zero length BigInteger")
            var start = 0
            var negative = false
            if (text[0] == '-' || text[0] == '+') {
                negative = text[0] == '-'
                start = 1
            }
            if (start >= text.length) throw NumberFormatException("Zero length BigInteger")
            val bits = BooleanArray((text.length - start) * 4)
            var any = false
            for (i in start until text.length) {
                val digit = text[i].digitToIntOrNull(16) ?: throw NumberFormatException("Illegal digit")
                val at = (text.length - 1 - i) * 4
                for (b in 0 until 4) if (digit and (1 shl b) != 0) { bits[at + b] = true; any = true }
            }
            return HexBits(bits, negative && any)
        }

        private fun minusOne(bits: BooleanArray): BooleanArray {
            val out = bits.copyOf()
            for (i in out.indices) {
                if (out[i]) { out[i] = false; return out } else out[i] = true
            }
            return out
        }
    }
}
