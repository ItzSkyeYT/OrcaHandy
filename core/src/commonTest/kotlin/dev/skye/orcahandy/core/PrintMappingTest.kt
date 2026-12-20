package dev.skye.orcahandy.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PrintMappingTest {
    private fun spool(ams: Int, slot: Int, type: String, color: String, id: String? = null) =
        FilamentSlot(SlotRef(ams, slot), present = true, type = type, color = color, filamentId = id)

    // An AMS with A1 black PLA, A2 blue PLA, A3 orange PLA, A4 black PETG.
    private val p2s = listOf(
        spool(0, 0, "PLA", "000000FF", "GFA00"),
        spool(0, 1, "PLA", "0A2989FF", "GFA00"),
        spool(0, 2, "PLA", "FF6A13FF", "GFA00"),
        spool(0, 3, "PETG", "000000FF", "GFG00"),
    )

    @Test
    fun oneEntryPerProjectFilamentUnusedOnesMinusOne() {
        val mapping = PrintMapping(3, mapOf(1 to SlotRef(0, 2), 3 to SlotRef(1, 0)))
        assertEquals("[2,-1,4]", mapping.amsMapping())
        assertEquals("""[{"ams_id":0,"slot_id":2},{"ams_id":255,"slot_id":255},{"ams_id":1,"slot_id":0}]""", mapping.amsMapping2())
        assertTrue(mapping.usesAms)
    }

    @Test
    fun externalAndHtSpools() {
        assertEquals(255, PrintMapping.trayNumber(SlotRef(FilamentIds.EXTERNAL_MAIN, 0)))
        assertEquals(128, PrintMapping.trayNumber(SlotRef(128, 0)))
        val external = PrintMapping(1, mapOf(1 to SlotRef(FilamentIds.EXTERNAL_MAIN, 0)))
        assertEquals("[255]", external.amsMapping())
        // From the phone (Studio's file on the computer): -1, the second form unchanged.
        assertEquals("[-1]", external.amsMapping(fromPhone = true))
        assertEquals("""[{"ams_id":255,"slot_id":0}]""", external.amsMapping2())
        assertEquals("[2,-1,4]", PrintMapping(3, mapOf(1 to SlotRef(0, 2), 3 to SlotRef(1, 0))).amsMapping(fromPhone = true))
        assertFalse(external.usesAms, "only the spool at the back")
    }

    @Test
    fun suggestionsMatchIdAndColourThenTypeAndColourThenType() {
        val needed = listOf(
            NeededFilament(1, "PLA", "FF6A13FF", "GFA00", 10.0), // orange PLA: A3
            NeededFilament(2, "PETG", "FFFFFFFF", null, 5.0), // white PETG: none white, the only PETG (A4)
            NeededFilament(3, "ABS", "000000FF", null, 1.0), // nothing fits
        )
        assertEquals(mapOf(1 to SlotRef(0, 2), 2 to SlotRef(0, 3)), PrintMapping.suggest(needed, p2s))
    }

    @Test
    fun spoolsReportedLateFillOnlyWhatHasNoSpool() {
        val needed = listOf(
            NeededFilament(1, "PLA", "FF6A13FF", "GFA00", 10.0), // orange PLA: A3
            NeededFilament(2, "PLA", "000000FF", "GFA00", 5.0), // black PLA: picked by hand already, A4
            NeededFilament(3, "PLA", "0A2989FF", "GFA00", 1.0), // blue PLA: A2
        )
        // Nothing picked yet (the report came after the file): Studio's match for each.
        assertEquals(mapOf(1 to SlotRef(0, 2), 2 to SlotRef(0, 0), 3 to SlotRef(0, 1)), PrintMapping.suggestMissing(needed, emptyMap(), p2s))
        // A pick made by hand stays out of it, and its spool isn't offered to another filament.
        val byHand = mapOf(2 to SlotRef(0, 3))
        assertEquals(mapOf(1 to SlotRef(0, 2), 3 to SlotRef(0, 1)), PrintMapping.suggestMissing(needed, byHand, p2s))
        // Everything picked: nothing new.
        assertEquals(emptyMap<Int, SlotRef>(), PrintMapping.suggestMissing(needed, mapOf(1 to SlotRef(0, 0), 2 to SlotRef(0, 1), 3 to SlotRef(0, 2)), p2s))
    }

    @Test
    fun aSpoolIsSharedOnlyWhenNoOtherOfItsMaterialIsLeft() {
        // Two PETG colours, one PETG spool: both on it, as Studio does (the setup shows it; the user can change it).
        val needed = listOf(NeededFilament(1, "PETG", null, null, null), NeededFilament(2, "PETG", null, null, null))
        assertEquals(mapOf(1 to SlotRef(0, 3), 2 to SlotRef(0, 3)), PrintMapping.suggest(needed, p2s))
        // The exact same colour twice: both on A1, though A2 and A3 are free (Studio shares a spool only for an exact match).
        val two = listOf(NeededFilament(1, "PLA", "000000FF", "GFA00", 1.0), NeededFilament(2, "PLA", "000000FF", "GFA00", 1.0))
        assertEquals(mapOf(1 to SlotRef(0, 0), 2 to SlotRef(0, 0)), PrintMapping.suggest(two, p2s), "the exact same colour shares A1")
    }

    @Test
    fun theClosestColourOfTheMaterialWins() {
        // A file's red PLA went to A1 black, the first free PLA, instead of the red-orange A3.
        val red = listOf(NeededFilament(1, "PLA", "#E03030", null, 3.0))
        assertEquals(mapOf(1 to SlotRef(0, 2)), PrintMapping.suggest(red, p2s))
        // A dark blue goes to the blue spool, a grey to black (closer than orange or blue).
        assertEquals(mapOf(1 to SlotRef(0, 1)), PrintMapping.suggest(listOf(NeededFilament(1, "PLA", "1A2B8CFF", null, 1.0)), p2s))
        assertEquals(mapOf(1 to SlotRef(0, 0)), PrintMapping.suggest(listOf(NeededFilament(1, "PLA", "333333FF", null, 1.0)), p2s))
        // Three colours, three spools: each to its closest, none shared while a closer free one fits.
        val three = listOf(
            NeededFilament(1, "PLA", "F08F1CFF", null, 1.0), // orange
            NeededFilament(2, "PLA", "C12E1FFF", null, 1.0), // red: orange is closest but taken by a closer match
            NeededFilament(3, "PLA", "101010FF", null, 1.0), // near black
        )
        val picks = PrintMapping.suggest(three, p2s)
        assertEquals(SlotRef(0, 2), picks[1])
        assertEquals(SlotRef(0, 0), picks[3])
        assertEquals(3, picks.size)
    }

    @Test
    fun aDifferentMaterialIsNeverSuggestedWhateverItsColour() {
        // Red PETG: A3 is red-orange but PLA; the only PETG is black (A4).
        assertEquals(mapOf(1 to SlotRef(0, 3)), PrintMapping.suggest(listOf(NeededFilament(1, "PETG", "FF6A13FF", null, 1.0)), p2s))
        // A transparent colour against solid spools: still the material's spool, as a last resort.
        assertEquals(mapOf(1 to SlotRef(0, 3)), PrintMapping.suggest(listOf(NeededFilament(1, "PETG", "FFFFFF00", null, 1.0)), p2s))
    }

    @Test
    fun coloursAreReadAsBambuWritesThem() {
        assertEquals(Rgba(0xE0, 0x30, 0x30, 255), Rgba.parse("#E03030"))
        assertEquals(Rgba(0, 0, 0, 0x80), Rgba.parse("00000080"))
        assertEquals(null, Rgba.parse("red"))
        assertEquals(null, Rgba.parse(null))
        assertTrue(Rgba.parse("000000")!!.distanceTo(Rgba.parse("FFFFFF")!!) > 99.0, "black to white is about 100")
        assertTrue(Rgba.parse("C12E1F")!!.distanceTo(Rgba.parse("C12E1FFF")!!) < 0.0001)
    }

    @Test
    fun mismatchIsTheMaterial() {
        val pla = NeededFilament(1, "PLA", "FFFFFFFF", null, null)
        assertFalse(PrintMapping.mismatched(pla, p2s[1]))
        assertTrue(PrintMapping.mismatched(pla, p2s[3]))
        assertTrue(PrintMapping.mismatched(pla, null), "nothing picked")
    }

    @Test
    fun aSpoolWithLessLeftThanThePlateTakesIsShortFilamentsSharingItAddUp() {
        val a1 = SlotRef(0, 0)
        val a2 = SlotRef(0, 1)
        val needed = listOf(
            NeededFilament(1, "PLA", null, null, 40.0),
            NeededFilament(2, "PLA", null, null, 45.0),
            NeededFilament(3, "PETG", null, null, null),
        )
        val left = mapOf(a1 to 80, a2 to 500)
        // Filaments 1 and 2 both on A1: 85 g wanted, 80 g left.
        assertEquals(listOf(Shortfall(a1, 85.0, 80)), PrintMapping.shortfalls(needed, mapOf(1 to a1, 2 to a1, 3 to a2), left::get))
        // Each on its own spool: enough everywhere.
        assertEquals(emptyList<Shortfall>(), PrintMapping.shortfalls(needed, mapOf(1 to a1, 2 to a2), left::get))
        // No estimate for a spool, or no grams in the file: never a warning.
        assertEquals(emptyList<Shortfall>(), PrintMapping.shortfalls(needed, mapOf(1 to a1, 2 to a1)) { null })
        assertEquals(emptyList<Shortfall>(), PrintMapping.shortfalls(needed, mapOf(3 to a1), left::get))
        // What the plate takes from each spool (#13): 85 g from A1, nothing known from A2 (no grams for PETG).
        assertEquals(mapOf(a1 to 85.0), PrintMapping.gramsPerSpool(needed, mapOf(1 to a1, 2 to a1, 3 to a2)))
    }

    @Test
    fun aPhonePrintsSlotsReadBackAsTheSpoolsItPrintsFrom() {
        // A print started from the phone: its use by layer is read from the phone's copy through these numbers.
        val mapping = PrintMapping(5, mapOf(1 to SlotRef(0, 2), 2 to SlotRef(1, 0), 4 to SlotRef(FilamentIds.EXTERNAL_MAIN, 0), 5 to SlotRef(128, 0)))
        assertEquals(listOf(2, 4, -1, FilamentIds.EXTERNAL_MAIN, 128), mapping.flatSlots())
        val back = dev.skye.orcahandy.core.stats.ElsewherePrint.fromFlatSlots(mapping.flatSlots())
            .map { dev.skye.orcahandy.core.stats.ElsewherePrint.slotOf(it) }
        assertEquals(listOf(SlotRef(0, 2), SlotRef(1, 0), null, SlotRef(FilamentIds.EXTERNAL_MAIN, 0), SlotRef(128, 0)), back)
    }
}
