package dev.skye.orcahandy.core

/**
 * MD5 (RFC 1321) and SHA-256 (FIPS 180-4) for shared code, which has no MessageDigest (shared core, 12 Dec).
 * Only for protocols that ask for them, such as RTSP Digest sign-in; DigestsTest and JavaCasesTest compare them
 * with Java's MessageDigest.
 */
object Digests {
    fun md5(input: ByteArray): ByteArray = Md5().update(input).digest()

    /**
     * MD5 fed piece by piece, for a file too big to hold (an upload to a printer's file service, 13 Dec): [update]
     * as the bytes come, then [digest] once.
     */
    class Md5 {
        private val state = intArrayOf(0x67452301, 0xefcdab89.toInt(), 0x98badcfe.toInt(), 0x10325476)
        private val block = ByteArray(64)
        private val words = IntArray(16)
        private var filled = 0
        private var length = 0L

        fun update(bytes: ByteArray, offset: Int = 0, count: Int = bytes.size - offset): Md5 {
            require(offset >= 0 && count >= 0 && offset + count <= bytes.size) { "outside the bytes" }
            length += count
            var at = offset
            val end = offset + count
            while (at < end) {
                val n = minOf(64 - filled, end - at)
                bytes.copyInto(block, filled, at, at + n)
                filled += n
                at += n
                if (filled == 64) {
                    md5Block(state, block, words)
                    filled = 0
                }
            }
            return this
        }

        /** The 16-byte digest: a 1 bit, zeros, and the length in bits (64 bits, little-endian) end the message. */
        fun digest(): ByteArray {
            val bits = length * 8
            block[filled++] = 0x80.toByte()
            if (filled > 56) {
                block.fill(0, filled, 64)
                md5Block(state, block, words)
                filled = 0
            }
            block.fill(0, filled, 56)
            for (i in 0 until 8) block[56 + i] = (bits ushr (8 * i)).toByte()
            md5Block(state, block, words)
            val out = ByteArray(16)
            state.forEachIndexed { i, v -> for (j in 0 until 4) out[i * 4 + j] = (v ushr (8 * j)).toByte() }
            return out
        }
    }

    /** One 64-byte block into the MD5 [state] ([m]: room for its 16 words). */
    private fun md5Block(state: IntArray, block: ByteArray, m: IntArray) {
        for (i in 0 until 16) m[i] = intLe(block, i * 4)
        var a = state[0]
        var b = state[1]
        var c = state[2]
        var d = state[3]
        for (i in 0 until 64) {
            val f: Int
            val g: Int
            when (i / 16) {
                0 -> { f = (b and c) or (b.inv() and d); g = i }
                1 -> { f = (d and b) or (d.inv() and c); g = (5 * i + 1) % 16 }
                2 -> { f = b xor c xor d; g = (3 * i + 5) % 16 }
                else -> { f = c xor (b or d.inv()); g = (7 * i) % 16 }
            }
            val rotated = (a + f + MD5_K[i] + m[g]).rotateLeft(MD5_S[i])
            a = d
            d = c
            c = b
            b += rotated
        }
        state[0] += a
        state[1] += b
        state[2] += c
        state[3] += d
    }

    fun sha256(input: ByteArray): ByteArray {
        val words = pad(input, bigEndianLength = true)
        val h = SHA256_H.copyOf()
        val w = IntArray(64)
        for (block in 0 until words.size / 64) {
            for (i in 0 until 16) w[i] = intBe(words, block * 64 + i * 4)
            for (i in 16 until 64) {
                val s0 = w[i - 15].rotateRight(7) xor w[i - 15].rotateRight(18) xor (w[i - 15] ushr 3)
                val s1 = w[i - 2].rotateRight(17) xor w[i - 2].rotateRight(19) xor (w[i - 2] ushr 10)
                w[i] = w[i - 16] + s0 + w[i - 7] + s1
            }
            var a = h[0]
            var b = h[1]
            var c = h[2]
            var d = h[3]
            var e = h[4]
            var f = h[5]
            var g = h[6]
            var hh = h[7]
            for (i in 0 until 64) {
                val s1 = e.rotateRight(6) xor e.rotateRight(11) xor e.rotateRight(25)
                val ch = (e and f) xor (e.inv() and g)
                val t1 = hh + s1 + ch + SHA256_K[i] + w[i]
                val s0 = a.rotateRight(2) xor a.rotateRight(13) xor a.rotateRight(22)
                val maj = (a and b) xor (a and c) xor (b and c)
                val t2 = s0 + maj
                hh = g
                g = f
                f = e
                e = d + t1
                d = c
                c = b
                b = a
                a = t1 + t2
            }
            h[0] += a; h[1] += b; h[2] += c; h[3] += d; h[4] += e; h[5] += f; h[6] += g; h[7] += hh
        }
        val out = ByteArray(32)
        for (i in 0 until 8) for (j in 0 until 4) out[i * 4 + j] = (h[i] ushr (24 - 8 * j)).toByte()
        return out
    }

    /** The message, a 1 bit, zeros, and its length in bits (64 bits), to a whole number of 64-byte blocks. */
    private fun pad(input: ByteArray, bigEndianLength: Boolean): ByteArray {
        val total = ((input.size + 8) / 64 + 1) * 64
        val out = input.copyOf(total)
        out[input.size] = 0x80.toByte()
        val bits = input.size.toLong() * 8
        for (i in 0 until 8) {
            val byte = (bits ushr (8 * i)).toByte()
            if (bigEndianLength) out[total - 1 - i] = byte else out[total - 8 + i] = byte
        }
        return out
    }

    private fun intLe(b: ByteArray, at: Int): Int =
        (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8) or
            ((b[at + 2].toInt() and 0xFF) shl 16) or ((b[at + 3].toInt() and 0xFF) shl 24)

    private fun intBe(b: ByteArray, at: Int): Int =
        ((b[at].toInt() and 0xFF) shl 24) or ((b[at + 1].toInt() and 0xFF) shl 16) or
            ((b[at + 2].toInt() and 0xFF) shl 8) or (b[at + 3].toInt() and 0xFF)

    private val MD5_S = intArrayOf(
        7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22,
        5, 9, 14, 20, 5, 9, 14, 20, 5, 9, 14, 20, 5, 9, 14, 20,
        4, 11, 16, 23, 4, 11, 16, 23, 4, 11, 16, 23, 4, 11, 16, 23,
        6, 10, 15, 21, 6, 10, 15, 21, 6, 10, 15, 21, 6, 10, 15, 21,
    )

    private val MD5_K = longArrayOf(
        0xd76aa478, 0xe8c7b756, 0x242070db, 0xc1bdceee, 0xf57c0faf, 0x4787c62a, 0xa8304613, 0xfd469501,
        0x698098d8, 0x8b44f7af, 0xffff5bb1, 0x895cd7be, 0x6b901122, 0xfd987193, 0xa679438e, 0x49b40821,
        0xf61e2562, 0xc040b340, 0x265e5a51, 0xe9b6c7aa, 0xd62f105d, 0x02441453, 0xd8a1e681, 0xe7d3fbc8,
        0x21e1cde6, 0xc33707d6, 0xf4d50d87, 0x455a14ed, 0xa9e3e905, 0xfcefa3f8, 0x676f02d9, 0x8d2a4c8a,
        0xfffa3942, 0x8771f681, 0x6d9d6122, 0xfde5380c, 0xa4beea44, 0x4bdecfa9, 0xf6bb4b60, 0xbebfbc70,
        0x289b7ec6, 0xeaa127fa, 0xd4ef3085, 0x04881d05, 0xd9d4d039, 0xe6db99e5, 0x1fa27cf8, 0xc4ac5665,
        0xf4292244, 0x432aff97, 0xab9423a7, 0xfc93a039, 0x655b59c3, 0x8f0ccc92, 0xffeff47d, 0x85845dd1,
        0x6fa87e4f, 0xfe2ce6e0, 0xa3014314, 0x4e0811a1, 0xf7537e82, 0xbd3af235, 0x2ad7d2bb, 0xeb86d391,
    ).map { it.toInt() }.toIntArray()

    private val SHA256_K = longArrayOf(
        0x428a2f98, 0x71374491, 0xb5c0fbcf, 0xe9b5dba5, 0x3956c25b, 0x59f111f1, 0x923f82a4, 0xab1c5ed5,
        0xd807aa98, 0x12835b01, 0x243185be, 0x550c7dc3, 0x72be5d74, 0x80deb1fe, 0x9bdc06a7, 0xc19bf174,
        0xe49b69c1, 0xefbe4786, 0x0fc19dc6, 0x240ca1cc, 0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
        0x983e5152, 0xa831c66d, 0xb00327c8, 0xbf597fc7, 0xc6e00bf3, 0xd5a79147, 0x06ca6351, 0x14292967,
        0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13, 0x650a7354, 0x766a0abb, 0x81c2c92e, 0x92722c85,
        0xa2bfe8a1, 0xa81a664b, 0xc24b8b70, 0xc76c51a3, 0xd192e819, 0xd6990624, 0xf40e3585, 0x106aa070,
        0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3,
        0x748f82ee, 0x78a5636f, 0x84c87814, 0x8cc70208, 0x90befffa, 0xa4506ceb, 0xbef9a3f7, 0xc67178f2,
    ).map { it.toInt() }.toIntArray()

    private val SHA256_H = longArrayOf(
        0x6a09e667, 0xbb67ae85, 0x3c6ef372, 0xa54ff53a, 0x510e527f, 0x9b05688c, 0x1f83d9ab, 0x5be0cd19,
    ).map { it.toInt() }.toIntArray()
}

/** Lower-case hex, two digits a byte: what `joinToString("") { "%02x".format(it) }` gave. */
fun ByteArray.hexString(): String = joinToString("") { it.hex(2) }
