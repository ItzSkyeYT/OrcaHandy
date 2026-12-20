package dev.skye.orcahandy.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StickerIdTest {
    @Test
    fun onlyFixedIdsAreKept() {
        assertEquals("04A1B2C3D4E5F6", stickerIdOf(byteArrayOf(0x04, 0xA1.toByte(), 0xB2.toByte(), 0xC3.toByte(), 0xD4.toByte(), 0xE5.toByte(), 0xF6.toByte())))
        assertNull(stickerIdOf(null))
        assertNull(stickerIdOf(byteArrayOf()))
        // 0x08...: a random id, new at each read (a phone emulating a tag).
        assertNull(stickerIdOf(byteArrayOf(0x08, 1, 2, 3)))
    }
}
