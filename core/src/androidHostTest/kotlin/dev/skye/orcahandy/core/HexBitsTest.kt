package dev.skye.orcahandy.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.math.BigInteger
import kotlin.random.Random

class HexBitsTest {
    private fun bothOrNeither(text: String) {
        val java = runCatching { BigInteger(text, 16) }.getOrNull()
        val ours = runCatching { HexBits.parse(text) }.getOrNull()
        if (java == null) { assertNull(text, ours); return }
        for (n in 0 until 300) assertEquals("$text bit $n", java.testBit(n), ours!!.testBit(n))
        assertEquals("$text toInt", java.toInt(), ours!!.toInt())
    }

    @Test
    fun matchesBigIntegerOnThePrintersFields() {
        listOf("3EC1AFFF9CFF", "0", "00000000", "1", "FFFFFFFF", "ffff", "8000000000000000", "-1", "-0", "+F",
            "-7F", "-80", "", "-", "+", "xyz", "1 2", "0x1F", "deadBEEF").forEach(::bothOrNeither)
        val random = Random(1212)
        repeat(3_000) {
            val length = random.nextInt(1, 40)
            val digits = (1..length).map { "0123456789abcdefABCDEF"[random.nextInt(22)] }.joinToString("")
            bothOrNeither(listOf("", "-", "+")[random.nextInt(3)] + digits)
        }
    }
}
