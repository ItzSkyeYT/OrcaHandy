package dev.skye.orcahandy.core

/**
 * java.util.Random's own generator (the 48-bit LCG its documentation gives), for shared tests whose seeds were
 * picked for the exact numbers Java draws: they see the very same numbers on every platform. JavaRandomTest
 * compares it with java.util.Random.
 */
class JavaRandom(seed: Long) {
    private var state = (seed xor MULTIPLIER) and MASK

    private fun next(bits: Int): Int {
        state = (state * MULTIPLIER + 0xBL) and MASK
        return (state ushr (48 - bits)).toInt()
    }

    fun nextInt(): Int = next(32)

    fun nextInt(bound: Int): Int {
        require(bound > 0) { "bound must be positive" }
        val m = bound - 1
        var r = next(31)
        if (bound and m == 0) return ((bound.toLong() * r.toLong()) shr 31).toInt()
        var u = r
        while (true) {
            r = u % bound
            if (u - r + m < 0) u = next(31) else return r
        }
    }

    private companion object {
        const val MULTIPLIER = 0x5DEECE66DL
        const val MASK = (1L shl 48) - 1
    }
}
