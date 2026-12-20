package dev.skye.orcahandy.core.stats

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The Bambu Research Group's example roll (RFID-Tag-Guide, examples/exampleDump.bin): orange PLA Basic. */
class BambuTagTest {
    private fun bytes(hex: String) = ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    private val roll = mapOf(
        0 to "75886b1d8b080400034339db5b5e0a90",
        1 to "4130302d413000004746413030000000",
        2 to "504c4100000000000000000000000000",
        4 to "504c4120426173696300000000000000",
        5 to "ff6a13fffa0000000000e03f00000000",
        6 to "3700080001002d00dc00dc0000000000",
        8 to "8813100ee803e8039a99193fcdcc4c3e",
        9 to "d7ac3b89a16b47c4b061728044e1f2d5",
        10 to "00000000e11900000000000000000000",
        12 to "323032325f31305f31355f30385f3236",
        14 to "00000000520000000000000000000000",
        16 to "00000000000000000000000000000000",
    ).mapValues { bytes(it.value) }

    @Test
    fun readsTheExampleRoll() {
        val spool = BambuTag.read(roll)!!
        assertEquals("Bambu Lab", spool.brand)
        assertEquals("PLA", spool.type)
        assertEquals("PLA Basic", spool.name)
        assertEquals("FF6A13FF", spool.color)
        assertEquals(250, spool.netGrams)
        assertEquals(220, spool.minNozzle)
        assertEquals(220, spool.maxNozzle)
        assertEquals("D7AC3B89A16B47C4B061728044E1F2D5", spool.spoolId)
        assertNull(spool.gramsLeft)
    }

    @Test
    fun isNotFooledByAnotherTag() {
        assertNull(BambuTag.read(emptyMap()))
        assertNull(BambuTag.read((0..18).associateWith { ByteArray(16) }))
        assertNull(BambuTag.read((0..18).associateWith { ByteArray(16) { 0xFF.toByte() } }))
        assertNull(BambuTag.read(roll - 5))
        assertNull(BambuTag.read(roll + (2 to ByteArray(3))))
    }

    @Test
    fun aRollWithoutAnIdHasNone() {
        assertNull(BambuTag.read(roll + (9 to ByteArray(16)))!!.spoolId)
    }
}
