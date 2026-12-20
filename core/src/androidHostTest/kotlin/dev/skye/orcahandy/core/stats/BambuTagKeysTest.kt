package dev.skye.orcahandy.core.stats

import kotlin.test.Test
import kotlin.test.assertEquals

class BambuTagKeysTest {
    /** The example roll's id, and the first key in each of its sectors' trailers (RFID-Tag-Guide, exampleDump.bin). */
    @Test
    fun makesTheExampleRollsKeys() {
        val keys = BambuTagKeys.of(byteArrayOf(0x75, 0x88.toByte(), 0x6B, 0x1D))
        assertEquals(16, keys.size)
        fun hex(i: Int) = keys[i].joinToString("") { "%02x".format(it) }
        assertEquals(
            listOf("6e5b0ec6ef7c", "4ce96076285f", "0b0373be835b", "906b2736c958", "0a7c3aa6e3cb", "9c357ba6842b"),
            (0..5).map(::hex),
        )
    }
}
