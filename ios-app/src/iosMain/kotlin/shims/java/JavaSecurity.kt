// iOS stand-in for java.security.SecureRandom on the shared secureRandomBytes (SecRandomCopyBytes).
package java.security

import dev.skye.orcahandy.core.secureRandomBytes

class SecureRandom {
    fun nextBytes(bytes: ByteArray) {
        secureRandomBytes(bytes.size).copyInto(bytes)
    }

    fun nextInt(): Int {
        val b = secureRandomBytes(4)
        return (b[0].toInt() and 0xff shl 24) or (b[1].toInt() and 0xff shl 16) or (b[2].toInt() and 0xff shl 8) or (b[3].toInt() and 0xff)
    }

    /** Uniform in 0 until [bound], without modulo bias (rejection, as Java does). */
    fun nextInt(bound: Int): Int {
        require(bound > 0) { "bound must be positive" }
        while (true) {
            val r = nextInt() ushr 1
            val v = r % bound
            if (r - v + (bound - 1) >= 0) return v
        }
    }
}
