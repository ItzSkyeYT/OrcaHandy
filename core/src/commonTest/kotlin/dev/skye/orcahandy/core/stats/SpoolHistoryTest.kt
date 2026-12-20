package dev.skye.orcahandy.core.stats

import dev.skye.orcahandy.core.SlotRef
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SpoolHistoryTest {
    private val p2s = "lan:p2s"
    private val a2 = SlotRef(0, 1)
    private var clock = 1_000_000L

    /** A print on [printer] that took [uses] (tray, type, colour, grams), ended unless [running]. */
    private fun print(vararg uses: FilamentUse, printer: String = p2s, failed: Boolean = false, running: Boolean = false): PrintRecord {
        clock += 3_600_000
        return PrintRecord(
            id = "cloud:$clock", source = PrintSource.BAMBU_CLOUD, printerId = printer, printerName = "Workshop P2S", jobName = "Job",
            startedAtEpochMs = clock, endedAtEpochMs = if (running) null else clock + 1_000,
            result = if (running) null else if (failed) PrintResult.FAILED else PrintResult.FINISHED, filaments = uses.toList(),
        )
    }

    private fun black(grams: Double, tray: Int = 1) = FilamentUse("PLA", "#1A1A1AFF", grams, tray)
    private fun white(grams: Double, tray: Int = 1) = FilamentUse("PLA", "#FFFFFFFF", grams, tray)

    @Test
    fun theSlotsPrintsSinceTheSpoolWentIn() {
        // Oldest first as written: a white spool, then the black one now in A2 (three prints, one also used A1).
        val history = listOf(
            print(white(120.0)),
            print(black(90.07)),
            print(black(12.3), FilamentUse("PLA", "#FF0000FF", 40.0, tray = 0)),
            print(FilamentUse("PETG", "#00FF00FF", 30.0, tray = 2)), // another slot: not this spool
            print(black(55.5)),
        ).reversed()
        val used = SpoolHistory.usedSince(history, p2s, a2, "PLA", "1A1A1AFF", 1000)
        assertEquals(90.07 + 12.3 + 55.5, used.grams, 0.001)
        assertEquals(3, used.prints)
        assertTrue(used.complete, "found where the black spool started")
    }

    @Test
    fun runningPrintsAndOtherPrintersAreLeftOut() {
        val history = listOf(print(black(10.0)), print(black(20.0), printer = "lan:other"), print(black(500.0), running = true)).reversed()
        assertEquals(10.0, SpoolHistory.usedSince(history, p2s, a2, "PLA", "1A1A1AFF", 1000).grams, 0.001)
    }

    @Test
    fun aFailedPrintCountsHalf() {
        val history = listOf(print(black(80.0), failed = true), print(black(20.0))).reversed()
        assertEquals(60.0, SpoolHistory.usedSince(history, p2s, a2, "PLA", "1A1A1AFF", 1000).grams, 0.001)
    }

    @Test
    fun anEarlierSpoolOfTheSameFilamentStopsTheWalk() {
        // A black spool used up, then a new black one: no more than one spool's worth is counted.
        val history = List(12) { print(black(100.0)) }.reversed()
        val used = SpoolHistory.usedSince(history, p2s, a2, "PLA", "1A1A1AFF", 1000)
        assertEquals(1000.0, used.grams, 0.001)
        assertFalse(used.complete, "can't tell where it started")
    }

    @Test
    fun coloursAreComparedOnTheColourItself() {
        assertTrue(SpoolHistory.sameColor("#1a1a1aff", "1A1A1AFF"))
        assertTrue(SpoolHistory.sameColor("#1A1A1A", "1A1A1A00"))
        assertFalse(SpoolHistory.sameColor("#1A1A1AFF", "FFFFFFFF"))
        // Unknown on either side: no reason to stop.
        assertTrue(SpoolHistory.sameColor(null, "FFFFFFFF"))
    }
}
