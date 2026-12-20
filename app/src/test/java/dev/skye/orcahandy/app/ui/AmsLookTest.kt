package dev.skye.orcahandy.app.ui

import dev.skye.orcahandy.app.filament.SpoolAmounts
import dev.skye.orcahandy.core.AmsKind
import dev.skye.orcahandy.core.AmsPicture
import dev.skye.orcahandy.core.AmsUnit
import dev.skye.orcahandy.core.FilamentSlot
import dev.skye.orcahandy.core.FilamentStatus
import dev.skye.orcahandy.core.SlotRef
import dev.skye.orcahandy.core.SpoolLook
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the 3D AMS shows for what the printer reports. */
class AmsLookTest {
    private fun slot(i: Int, present: Boolean? = true, type: String? = "PLA", color: String? = null, colors: List<String> = emptyList()) =
        FilamentSlot(SlotRef(0, i), present = present, type = type, color = color, colors = colors)

    private fun look(vararg slots: FilamentSlot, chosen: SlotRef? = null, loaded: SlotRef? = null, external: FilamentSlot? = null): dev.skye.orcahandy.core.AmsLook {
        val unit = AmsUnit(0, AmsKind.AMS_2_PRO, slots = slots.toList())
        return amsLook(FilamentStatus(units = listOf(unit), external = listOfNotNull(external), loaded = loaded), unit, chosen)
    }

    @Test
    fun emptySlotsUnrecognisedRollsAndColours() {
        val slots = look(
            slot(0, color = "3F7F9BFF"),
            slot(1, present = false, type = null),
            slot(2, type = null, color = "FFFFFF00"),
            slot(3, color = "0ACC38FF", colors = listOf("0ACC38FF", "F72323FF")),
        ).slots!!
        assertEquals(SpoolLook(listOf(0x3F7F9B)), slots[0])
        assertNull("no roll in the slot", slots[1])
        assertEquals("a roll nobody recognised: bare", SpoolLook(emptyList()), slots[2])
        assertEquals(listOf(0x0ACC38, 0xF72323), slots[3]!!.colours)
    }

    @Test
    fun aRecognisedRollWithoutAColourIsNotBare() {
        assertEquals(listOf(AmsPicture.UNKNOWN), look(slot(0, type = "PETG", color = "00000000")).slots!![0]!!.colours)
    }

    @Test
    fun slotsTheUnitDoesNotReportAreEmpty() {
        assertEquals(listOf(true, false, false, false), look(slot(0, color = "FFFFFFFF")).slots!!.map { it != null })
    }

    @Test
    fun theLoadedFilamentAndThePickedSpool() {
        val external = FilamentSlot(SlotRef(255, 0), type = "PLA", color = "F72323FF")
        val ext = look(slot(0, color = "FFFFFFFF"), loaded = SlotRef(255, 0), external = external, chosen = SlotRef(0, 0))
        assertTrue(ext.loaded!!.fromExternal)
        assertEquals(0xF72323, ext.loaded!!.colour)
        assertTrue(ext.slots!![0]!!.chosen)
        assertFalse(ext.external!!.chosen)
        assertFalse(look(slot(0, color = "0A2989FF"), loaded = SlotRef(0, 0)).loaded!!.fromExternal)
    }

    @Test
    fun anAmsHtKeepsTheDrawing() {
        assertFalse(isPictured(AmsUnit(128, AmsKind.AMS_HT, slots = listOf(slot(0)))))
        assertTrue(isPictured(AmsUnit(0, AmsKind.AMS_2_PRO, slots = (0..3).map { slot(it) })))
        assertTrue("the external spool alone", isPictured(null))
    }

    @Test
    fun aRollIsDrawnByTheGramsOnItNotByItsPercentage() {
        val small = slot(0, color = "F72323FF").copy(remainPercent = 100, weightGrams = 250, rfid = true, spoolId = "SMALL")
        val big = slot(1, color = "F72323FF").copy(remainPercent = 64, weightGrams = 1000, rfid = true, spoolId = "BIG")
        val unknown = slot(2, type = null)
        val unit = AmsUnit(0, AmsKind.AMS_2_PRO, slots = listOf(small, big, unknown))
        val filament = FilamentStatus(units = listOf(unit))
        fun levels(amounts: SpoolAmounts) = amsLook(filament, unit, null) { amounts.gramsOn("p2s", it) }.slots!!.take(3).map { it!!.level }
        // From the AMS's percentages alone: 250 g and 640 g.
        assertEquals(listOf(AmsPicture.levelOf(250), 600, null), levels(SpoolAmounts()))
        // Our own count, by the slicer's figures, wins.
        assertEquals(listOf(100, 600, null), levels(SpoolAmounts(grams = mapOf("tag:SMALL" to 90))))
    }
}
