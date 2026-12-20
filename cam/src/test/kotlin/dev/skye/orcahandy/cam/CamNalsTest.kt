package dev.skye.orcahandy.cam

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class CamNalsTest {
    private val sps = byteArrayOf(0x67, 0x42, 0x00, 0x1F)
    private val pps = byteArrayOf(0x68, 0xCE.toByte(), 0x3C, 0x80.toByte())
    private val idr = byteArrayOf(0x65, 0x11, 0x00, 0x00, 0x02, 0x22)

    @Test
    fun bothStartCodesAndZerosInsideANal() {
        val data = byteArrayOf(0, 0, 0, 1) + sps + byteArrayOf(0, 0, 1) + pps + byteArrayOf(0, 0, 0, 1) + idr
        val nals = annexBNals(data)
        assertEquals(3, nals.size)
        assertArrayEquals(sps, nals[0])
        assertArrayEquals(pps, nals[1])
        assertArrayEquals(idr, nals[2])
        assertEquals(listOf(7, 8, 5), nals.map(::nalType))
    }

    @Test
    fun noStartCodeIsOneNal() {
        assertArrayEquals(sps, annexBNals(sps).single())
        assertEquals(emptyList<ByteArray>(), annexBNals(ByteArray(0)))
    }
}
