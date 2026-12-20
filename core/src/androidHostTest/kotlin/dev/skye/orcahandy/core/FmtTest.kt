package dev.skye.orcahandy.core

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale
import kotlin.random.Random

/** The shared formatters must print exactly what String.format(Locale.ROOT, ...) printed (12 Dec, KMP core). */
class FmtTest {
    private fun java(pattern: String, value: Any) = String.format(Locale.ROOT, pattern, value)

    @Test
    fun fixedDecimalsMatchJavaOnTheTrickyOnes() {
        val tricky = listOf(
            0.0, -0.0, 0.15, 0.25, 0.35, 2.675, 1.005, 9.95, 9.96, 99.95, 0.04, -0.04, -0.05, 0.05,
            1e-5, 5e-5, 0.00005, 123456789.125, 1e20, 1.7976931348623157e308, 4.9e-324, 2.5, -2.5,
            19.999, 0.999999, 1.0, 100.0, 220.0, 60.5, 219.8, 3.14159,
        )
        for (v in tricky) for (n in 0..4) assertEquals("$v with $n decimals", java("%.${n}f", v), v.fixed(n))
    }

    @Test
    fun fixedDecimalsMatchJavaOnRandomNumbers() {
        val random = Random(20261212)
        repeat(20_000) {
            val v = when (it % 4) {
                0 -> random.nextDouble(-1000.0, 1000.0)
                1 -> random.nextDouble() * 10.0
                2 -> (random.nextInt(-100_000, 100_000) / 1000.0) // three decimals, rounding at the edge
                else -> Double.fromBits(random.nextLong()).takeIf { d -> !d.isNaN() && !d.isInfinite() } ?: 1.5
            }
            for (n in 1..4) assertEquals("$v with $n decimals", java("%.${n}f", v), v.fixed(n))
        }
    }

    @Test
    fun floatsAreWidenedFirstAsJavaDoes() {
        for (v in listOf(0.1f, 0.15f, 219.8f, 1.05f, -3.25f, 60.5f)) {
            for (n in 1..2) assertEquals("$v", java("%.${n}f", v), v.fixed(n))
        }
    }

    @Test
    fun paddedNumbersAndHexMatchJava() {
        for (v in listOf(0, 5, 9, 10, 99, 100, 12345, -5, -123, Int.MAX_VALUE, Int.MIN_VALUE)) {
            assertEquals(java("%02d", v), v.zeroPadded(2))
            assertEquals(java("%03d", v), v.zeroPadded(3))
            assertEquals(java("%02x", v), v.hex(2))
            assertEquals(java("%04X", v), v.hex(4, upper = true))
            assertEquals(java("%08x", v), v.hex(8))
            assertEquals(java("%1X", v), v.hex(1, upper = true))
        }
        for (b in listOf<Byte>(0, 1, 15, 16, 127, -1, -128, -16)) {
            assertEquals(java("%02x", b), b.hex())
            assertEquals(java("%02X", b), b.hex(upper = true))
        }
        assertEquals(java("%08X", 0xDEADBEEFL), 0xDEADBEEFL.hex(8, upper = true))
        assertEquals(java("%02d", Long.MIN_VALUE), Long.MIN_VALUE.zeroPadded(2))
    }
}

class ExactPlainTest {
    private fun java(f: Float) = java.math.BigDecimal(f.toDouble()).setScale(6, java.math.RoundingMode.HALF_UP)
        .stripTrailingZeros().toPlainString()

    @Test
    fun matchesBigDecimalForTheSlicersNumbers() {
        val tricky = listOf(0f, -0f, 0.1f, 0.15f, 1e-7f, -1e-7f, 5e-7f, 0.0000005f, 123.456f, 256f, 1e10f, 3.4e38f,
            1.4e-45f, -1.5f, 0.2f, 0.3f, 0.45f, 220f, 0.4f, 1.75f)
        for (f in tricky) assertEquals("$f", java(f), f.toDouble().exactPlain(6))
        val random = kotlin.random.Random(1212)
        repeat(20_000) {
            val f = when (it % 3) {
                0 -> random.nextFloat() * 300f - 50f
                1 -> random.nextFloat()
                else -> Float.fromBits(random.nextInt()).takeIf { v -> v.isFinite() } ?: 2f
            }
            assertEquals("$f", java(f), f.toDouble().exactPlain(6))
        }
    }
}
