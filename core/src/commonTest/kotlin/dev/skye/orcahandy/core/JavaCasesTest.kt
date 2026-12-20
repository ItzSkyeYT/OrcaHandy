package dev.skye.orcahandy.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * The shared stand-ins for String.format, BigDecimal and BigInteger against what Java itself gave
 * (JavaCases.kt, made by tools/JavaCases.java). Runs on Android's JVM and, with -Porcahandy.nativeCheck,
 * on Kotlin/Native too, so iOS gets the same text as Android.
 */
class JavaCasesTest {
    private fun double(hex: String): Double = Double.fromBits(hex.toULong(16).toLong())

    @Test
    fun fixedDecimalsMatchStringFormat() {
        for (line in FIXED_CASES) {
            val (number, decimals, expected) = line.split(' ', limit = 3)
            val got = if (number.startsWith('f')) {
                Float.fromBits(number.drop(1).toUInt(16).toInt()).fixed(decimals.toInt())
            } else {
                double(number).fixed(decimals.toInt())
            }
            assertEquals(expected, got, "$number to $decimals decimals")
        }
        assertTrue(FIXED_CASES.size > 1900, "only ${FIXED_CASES.size} cases")
    }

    @Test
    fun exactPlainMatchesBigDecimal() {
        for (line in PLAIN_CASES) {
            val (number, scale, expected) = line.split(' ')
            assertEquals(expected, double(number).exactPlain(scale.toInt()), "$number at scale $scale")
        }
        assertTrue(PLAIN_CASES.size >= 1200)
    }

    @Test
    fun paddingAndHexMatchStringFormat() {
        for (line in PAD_CASES) {
            val (number, width, decimal, lower, upper) = line.split(' ')
            val w = width.toInt()
            if (number.startsWith('i')) {
                val v = number.drop(1).toInt()
                assertEquals(decimal, v.zeroPadded(w), "%0${w}d of $v")
                assertEquals(lower, v.hex(w), "%0${w}x of $v")
                assertEquals(upper, v.hex(w, upper = true), "%0${w}X of $v")
            } else {
                val v = number.toLong()
                assertEquals(decimal, v.zeroPadded(w), "%0${w}d of $v")
                assertEquals(lower, v.hex(w), "%0${w}x of $v")
                assertEquals(upper, v.hex(w, upper = true), "%0${w}X of $v")
            }
        }
        assertTrue(PAD_CASES.size >= 800)
    }

    @Test
    fun digestsMatchMessageDigest() {
        for (line in DIGEST_CASES) {
            val parts = line.split(' ')
            val input = if (parts.size == 3) parts[0] else ""
            val bytes = input.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
            assertEquals(parts[parts.size - 2], Digests.md5(bytes).hexString(), "md5 of ${bytes.size} bytes")
            assertEquals(parts[parts.size - 1], Digests.sha256(bytes).hexString(), "sha256 of ${bytes.size} bytes")
        }
        assertTrue(DIGEST_CASES.size >= 15)
    }

    @Test
    fun secureRandomBytesAreAllUsed() {
        val bytes = secureRandomBytes(4096)
        assertEquals(4096, bytes.size)
        // Every bit position turns up both ways: no UUID version or variant bits slipped in.
        for (bit in 0 until 8) {
            val ones = bytes.count { (it.toInt() shr bit) and 1 == 1 }
            assertTrue(ones in 1700..2400, "bit $bit set $ones times in 4096")
        }
        assertEquals(0, secureRandomBytes(0).size)
    }

    @Test
    fun hexBitsMatchBigInteger() {
        for (line in BITS_CASES) {
            val close = line.indexOf("] ")
            val text = line.substring(1, close)
            val result = line.substring(close + 2)
            if (result == "invalid") {
                assertFailsWith<NumberFormatException>("[$text]") { HexBits.parse(text) }
                continue
            }
            val (intValue, set) = result.split(' ')
            val bits = HexBits.parse(text)
            assertEquals(intValue.toInt(), bits.toInt(), "[$text] toInt")
            for (n in set.indices) assertEquals(set[n] == '1', bits.testBit(n), "[$text] bit $n")
        }
        assertTrue(BITS_CASES.size >= 600)
    }
}
