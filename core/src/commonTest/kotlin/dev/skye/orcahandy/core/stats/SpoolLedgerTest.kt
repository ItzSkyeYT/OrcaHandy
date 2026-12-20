package dev.skye.orcahandy.core.stats

import dev.skye.orcahandy.core.AmsKind
import dev.skye.orcahandy.core.AmsUnit
import dev.skye.orcahandy.core.DryingAdviser
import dev.skye.orcahandy.core.FilamentCatalog
import dev.skye.orcahandy.core.FilamentPresets
import dev.skye.orcahandy.core.FilamentSlot
import dev.skye.orcahandy.core.FilamentStatus
import dev.skye.orcahandy.core.SlotRef
import dev.skye.orcahandy.core.validationProblem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SpoolLedgerTest {
    private val p2s = "lan-p2s"
    private val a2 = SlotRef(0, 1)

    private fun bambu(percent: Int?, weight: Int = 1000) =
        FilamentSlot(a2, present = true, type = "PLA", color = "0A2989FF", remainPercent = percent, rfid = true, spoolId = "SPOOL-A2", weightGrams = weight)

    private fun status(slot: FilamentSlot) = FilamentStatus(units = listOf(AmsUnit(0, AmsKind.AMS_2_PRO, slots = listOf(slot))))

    @Test
    fun aSpoolStartsAtTheAmsPercentOfItsWeight() {
        val ledger = SpoolLedger()
        ledger.observe(p2s, status(bambu(21)))
        assertEquals(210, ledger.grams(p2s, bambu(21)))
        val unknown = SpoolLedger().apply { observe(p2s, status(bambu(null))) }
        assertNull(unknown.grams(p2s, bambu(null)), "no percentage yet: no estimate")
    }

    private fun tagless(percent: Int? = null) =
        FilamentSlot(a2, present = true, type = "PLA", color = "1A1A1AFF", remainPercent = percent, rfid = false, spoolId = null)

    @Test
    fun aTaggedRollJumpingToFullIsTheAmsMeasuringAgainNotARefill() {
        // A printer just switched on: the AMS said 100 % for a black PLA roll at 77 % before, then 91, 81, 76, 72 %
        // within 16 minutes of printing. Taken as a refill, the roll went to 1000 g.
        val ledger = SpoolLedger()
        ledger.observe(p2s, status(bambu(77)))
        val key = SpoolLedger.keyOf(p2s, bambu(77))!!
        ledger.observe(p2s, status(bambu(100)))
        assertEquals(770.0, ledger.spools()[key]!!.grams!!, 0.01, "neither a refill nor a pull up to the AMS's 100 %")
        // Still up there after an update: the hold is kept with the spools.
        val reloaded = SpoolLedger.decode(ledger.encode())
        reloaded.observe(p2s, status(bambu(100)))
        assertEquals(770.0, reloaded.spools()[key]!!.grams!!, 0.01)
        reloaded.observe(p2s, status(bambu(91)))
        assertEquals(770.0, reloaded.spools()[key]!!.grams!!, 0.01, "91 % is still far from the 77 % before the jump")
        reloaded.observe(p2s, status(bambu(85)))
        assertEquals(770.0, reloaded.spools()[key]!!.grams!!, 0.01, "85 %: no 65 g gained by a roll that can't gain any")
        // Back where it was, within its jitter: followed again, the AMS's band closing a small gap as before.
        reloaded.observe(p2s, status(bambu(80)))
        assertEquals(785.0, reloaded.spools()[key]!!.grams!!, 0.01)
        // Pulling down is never held back.
        reloaded.observe(p2s, status(bambu(60)))
        assertEquals(615.0, reloaded.spools()[key]!!.grams!!, 0.01)
    }

    @Test
    fun anUntaggedRollJumpingToFullIsStillARefill() {
        // Known by slot, material and colour: a new roll of the same filament looks the same, and starts whole.
        val ledger = SpoolLedger()
        ledger.observe(p2s, status(tagless(30)))
        val key = SpoolLedger.keyOf(p2s, tagless(30))!!
        assertEquals(300.0, ledger.spools()[key]!!.grams!!, 0.01)
        ledger.observe(p2s, status(tagless(100)))
        assertEquals(1000.0, ledger.spools()[key]!!.grams!!, 0.01)
    }

    @Test
    fun aNewSpoolIsCountedFromItsWholeWeightBySlicerFigures() {
        // The slicer's figures are more exact than the AMS's percentage.
        val ledger = SpoolLedger()
        ledger.observe(p2s, status(bambu(100)))
        assertEquals(1000, ledger.grams(p2s, bambu(100)))
        val key = SpoolLedger.keyOf(p2s, bambu(100))!!
        ledger.plan(p2s, "job-1", status(bambu(100)), mapOf(a2 to 12.3))
        ledger.progressGrams(p2s, "job-1", mapOf(key to 12.3))
        ledger.finish(p2s, "job-1", finished = true)
        // The AMS now says 98 % (980 g): the count stays at 987.7.
        ledger.observe(p2s, status(bambu(98)))
        assertEquals(987.7, ledger.spools()[key]!!.grams!!, 0.01)
        // A spool that went in part-used is still read from the AMS, and nudged by it.
        val used = SpoolLedger().apply { observe(p2s, status(bambu(60))) }
        assertEquals(false, used.spools()[key]!!.counted)
    }

    @Test
    fun aTaglessSpoolIsTakenAsNewThenTheHistoryTellsWhatItGave() {
        val ledger = SpoolLedger()
        ledger.observe(p2s, status(tagless()))
        assertEquals(1000, ledger.grams(p2s, tagless()))
        val key = SpoolLedger.keyOf(p2s, tagless())!!
        assertEquals(listOf(key), ledger.toWalk().map { it.key })
        assertEquals(true, ledger.recount(key, SpoolHistory.Used(157.87, 3, complete = true)))
        assertEquals(842.13, ledger.spools()[key]!!.grams!!, 0.01)
        assertEquals(emptyList<String>(), ledger.toWalk().map { it.key })
        // Saved and read back, it stays counted and walked.
        val back = SpoolLedger.decode(ledger.encode()).spools()[key]!!
        assertEquals(true, back.counted)
        assertEquals(true, back.walked)
    }

    @Test
    fun theHistoryIsTakenForATaggedSpoolOnlyWhenTheAmsAgrees() {
        val near = SpoolLedger().apply { observe(p2s, status(bambu(80))) }
        val key = SpoolLedger.keyOf(p2s, bambu(80))!!
        // 210 g of prints: 790, the AMS says 800. Taken.
        assertEquals(true, near.recount(key, SpoolHistory.Used(210.0, 4, complete = true)))
        assertEquals(790.0, near.spools()[key]!!.grams!!, 0.01)
        // 500 g of prints: 500, the AMS says 800. The walk crossed an older spool: the AMS's figure stays.
        val far = SpoolLedger().apply { observe(p2s, status(bambu(80))) }
        assertEquals(false, far.recount(key, SpoolHistory.Used(500.0, 9, complete = false)))
        assertEquals(800.0, far.spools()[key]!!.grams!!, 0.01)
        assertEquals(true, far.spools()[key]!!.walked)
        // ...and the AMS's next reading bounds it: 800 g is more than 77 % and a step and a half.
        far.observe(p2s, status(bambu(77)))
        assertEquals(785.0, far.spools()[key]!!.grams!!, 0.01)
    }

    @Test
    fun theCountStaysWithinTheAmsStepBetweenPrints() {
        // A black PLA roll counted from new at 1000 g, every print since missed, the AMS at 86 %.
        val ledger = SpoolLedger().apply { observe(p2s, status(bambu(100)), nowMs = 0L) }
        val key = SpoolLedger.keyOf(p2s, bambu(100))!!
        assertEquals(1000.0, ledger.spools()[key]!!.grams!!, 0.01)
        ledger.observe(p2s, status(bambu(86)), nowMs = 1L)
        assertEquals(875.0, ledger.spools()[key]!!.grams!!, 0.01)
        // The same reading again changes nothing.
        ledger.observe(p2s, status(bambu(86)), nowMs = 2L)
        assertEquals(875.0, ledger.spools()[key]!!.grams!!, 0.01)
    }

    @Test
    fun theCountIsLeftAloneDuringAPrintAndForAWhileAfter() {
        val ledger = SpoolLedger().apply { observe(p2s, status(bambu(90)), nowMs = 0L) }
        val key = SpoolLedger.keyOf(p2s, bambu(90))!!
        ledger.observe(p2s, status(bambu(90)), nowMs = 1_000L, printing = true)
        ledger.plan(p2s, "job-1", status(bambu(90)), mapOf(a2 to 200.0))
        ledger.finish(p2s, "job-1", finished = true)
        assertEquals(700.0, ledger.spools()[key]!!.grams!!, 0.01)
        // Five minutes after the print the AMS may still be catching up.
        ledger.observe(p2s, status(bambu(90)), nowMs = 1_000L + 5 * 60_000L)
        assertEquals(700.0, ledger.spools()[key]!!.grams!!, 0.01)
        // Twenty minutes after, it still says 90 %: more likely an AMS still behind than a 200 g print that used
        // 15 g, so it may not pull the count up yet.
        ledger.observe(p2s, status(bambu(90)), nowMs = 1_000L + 20 * 60_000L)
        assertEquals(700.0, ledger.spools()[key]!!.grams!!, 0.01)
        // An hour after, it still says 90 %: then it's taken, to within its step.
        ledger.observe(p2s, status(bambu(90)), nowMs = 1_000L + 61 * 60_000L)
        assertEquals(885.0, ledger.spools()[key]!!.grams!!, 0.01)
    }

    @Test
    fun aStaleAmsPullsACountDownAfterTenMinutesButUpOnlyAfterAnHour() {
        val ledger = SpoolLedger().apply { observe(p2s, status(bambu(50)), nowMs = 0L) }
        val key = SpoolLedger.keyOf(p2s, bambu(50))!!
        ledger.observe(p2s, status(bambu(50)), nowMs = 1_000L, printing = true)
        ledger.plan(p2s, "job-1", status(bambu(50)), mapOf(a2 to 100.0))
        ledger.finish(p2s, "job-1", finished = true)
        assertEquals(400.0, ledger.spools()[key]!!.grams!!, 0.01)
        // Down: 15 minutes after, the AMS says 30 % (300 g): the count goes to the top of its band.
        ledger.observe(p2s, status(bambu(30)), nowMs = 1_000L + 15 * 60_000L)
        assertEquals(315.0, ledger.spools()[key]!!.grams!!, 0.01)
    }

    @Test
    fun theHourAfterAPrintOutlivesARestart() {
        // An update 15 minutes after a 200 g print: the ledger is loaded again, the AMS still says 90 %.
        val ledger = SpoolLedger().apply { observe(p2s, status(bambu(90)), nowMs = 0L) }
        val key = SpoolLedger.keyOf(p2s, bambu(90))!!
        ledger.observe(p2s, status(bambu(90)), nowMs = 1_000L, printing = true)
        ledger.plan(p2s, "job-1", status(bambu(90)), mapOf(a2 to 200.0))
        ledger.finish(p2s, "job-1", finished = true)
        val loaded = SpoolLedger.decode(ledger.encode())
        loaded.observe(p2s, status(bambu(90)), nowMs = 1_000L + 15 * 60_000L)
        assertEquals(700.0, loaded.spools()[key]!!.grams!!, 0.01)
        loaded.observe(p2s, status(bambu(90)), nowMs = 1_000L + 61 * 60_000L)
        assertEquals(885.0, loaded.spools()[key]!!.grams!!, 0.01)
    }

    @Test
    fun anEmptiedRollStaysEmptyAgainstASmallLeftoverAmsFigure() {
        val ledger = SpoolLedger().apply { observe(p2s, status(bambu(10)), nowMs = 0L) }
        val key = SpoolLedger.keyOf(p2s, bambu(10))!!
        ledger.observe(p2s, status(bambu(10)), nowMs = 1_000L, printing = true)
        ledger.plan(p2s, "job-1", status(bambu(10)), mapOf(a2 to 100.0))
        ledger.finish(p2s, "job-1", finished = true)
        assertEquals(0, ledger.grams(p2s, bambu(10)))
        // Hours later the AMS still says 3 % of a roll that ran out: the count stays at nothing.
        ledger.observe(p2s, status(bambu(3)), nowMs = 5 * 60 * 60_000L)
        assertEquals(0, ledger.grams(p2s, bambu(3)))
    }

    @Test
    fun aCountRunOutByMistakeComesBackUpAfterAnHour() {
        // 500 g put on this roll by a print that took 100 g from it: the AMS stays at 40 %, which is no leftover.
        val ledger = SpoolLedger().apply { observe(p2s, status(bambu(50)), nowMs = 0L) }
        ledger.observe(p2s, status(bambu(50)), nowMs = 1_000L, printing = true)
        ledger.plan(p2s, "job-1", status(bambu(50)), mapOf(a2 to 500.0))
        ledger.finish(p2s, "job-1", finished = true)
        assertEquals(0, ledger.grams(p2s, bambu(50)))
        ledger.observe(p2s, status(bambu(40)), nowMs = 30 * 60_000L)
        assertEquals(0, ledger.grams(p2s, bambu(40)), "half an hour on, the AMS may still be behind")
        ledger.observe(p2s, status(bambu(40)), nowMs = 2 * 60 * 60_000L)
        assertEquals(385, ledger.grams(p2s, bambu(40)), "two hours on, to the bottom of its band")
    }

    @Test
    fun aPrintsGcodeSaysExactlyWhatEachLayerUsed() {
        // #14: half the layers of a bottom-heavy part used 77 % of its filament (a real OrcaSlicer print).
        val ledger = SpoolLedger()
        ledger.observe(p2s, status(bambu(50)))
        ledger.plan(p2s, "job-1", status(bambu(50)), mapOf(a2 to 90.0))
        val key = SpoolLedger.keyOf(p2s, bambu(50))!!
        ledger.progressGrams(p2s, "job-1", mapOf(key to 69.6))
        assertEquals(430, ledger.grams(p2s, bambu(50)))
        ledger.progressGrams(p2s, "job-1", mapOf(key to 60.0)) // never gives grams back
        assertEquals(430, ledger.grams(p2s, bambu(50)))
        // Stopped there: what the layers used stands.
        ledger.finish(p2s, "job-1", finished = false)
        assertEquals(430, ledger.grams(p2s, bambu(50)))
    }

    @Test
    fun aRemovedPrintersPrintIsForgotten() {
        val ledger = SpoolLedger()
        ledger.observe(p2s, status(bambu(50)))
        ledger.plan(p2s, "job-1", status(bambu(50)), mapOf(a2 to 90.0))
        ledger.forgetJob(p2s)
        assertNull(ledger.job(p2s))
        assertEquals(false, SpoolLedger.decode(ledger.encode()).encode().contains("job-1"))
    }

    @Test
    fun aPrinterRemovedAndAddedAgainMidPrintIsNotChargedTwice() {
        val ledger = SpoolLedger()
        ledger.observe(p2s, status(bambu(50)))
        ledger.plan(p2s, "job-1", status(bambu(50)), mapOf(a2 to 90.0))
        val key = SpoolLedger.keyOf(p2s, bambu(50))!!
        ledger.progressGrams(p2s, "job-1", mapOf(key to 30.0))
        assertEquals(470, ledger.grams(p2s, bambu(50)))
        ledger.forgetJob(p2s)
        // Added again during the same print: it picks up where it was, 40 g in all, not 30 + 40.
        ledger.plan(p2s, "job-1", status(bambu(50)), mapOf(a2 to 90.0))
        ledger.progressGrams(p2s, "job-1", mapOf(key to 40.0))
        assertEquals(460, ledger.grams(p2s, bambu(50)))
    }

    @Test
    fun aPrintTakesOffWhatItsLayersUsed() {
        val ledger = SpoolLedger()
        ledger.observe(p2s, status(bambu(50)))
        ledger.plan(p2s, "job-1", status(bambu(50)), mapOf(a2 to 100.0))
        ledger.progress(p2s, "job-1", 0.25)
        assertEquals(475, ledger.grams(p2s, bambu(50)))
        ledger.progress(p2s, "job-1", 0.20) // never gives grams back
        assertEquals(475, ledger.grams(p2s, bambu(50)))
        ledger.finish(p2s, "job-1", finished = true)
        assertEquals(400, ledger.grams(p2s, bambu(50)), "a finished print used all it planned")
        assertNull(ledger.job(p2s))
    }

    @Test
    fun aStoppedPrintCountsByLayersPrinted() {
        val ledger = SpoolLedger()
        ledger.observe(p2s, status(bambu(50)))
        ledger.plan(p2s, "job-1", status(bambu(50)), mapOf(a2 to 100.0))
        ledger.progress(p2s, "job-1", 0.3)
        ledger.finish(p2s, "job-1", finished = false)
        assertEquals(470, ledger.grams(p2s, bambu(50)))
    }

    @Test
    fun theAmsBoundsTheEstimateOnlyWhenTheyDisagree() {
        val ledger = SpoolLedger()
        ledger.observe(p2s, status(bambu(50)))
        ledger.plan(p2s, "job", status(bambu(50)), mapOf(a2 to 10.0))
        ledger.finish(p2s, "job", finished = true) // 490 g
        ledger.observe(p2s, status(bambu(49)))
        assertEquals(490, ledger.grams(p2s, bambu(49)), "49 % is 490 g: they agree")
        ledger.observe(p2s, status(bambu(40)))
        assertEquals(415, ledger.grams(p2s, bambu(40)), "within a step and a half of 400 g")
        // A jump up on the same tagged roll is the AMS measuring again (a new roll has a tag of its own): held.
        ledger.observe(p2s, status(bambu(95)))
        assertEquals(415, ledger.grams(p2s, bambu(95)), "a tagged roll can't gain filament")
    }

    @Test
    fun aThirdPartySpoolIsKnownBySlotTypeAndColourAndItsWeightCanBeSet() {
        val third = FilamentSlot(a2, present = true, type = "PETG", color = "FF0000FF", remainPercent = 80)
        val ledger = SpoolLedger()
        ledger.observe(p2s, status(third))
        assertEquals(800, ledger.grams(p2s, third))
        ledger.setNetGrams(p2s, third, 750)
        assertEquals(600, ledger.grams(p2s, third))
        ledger.observe(p2s, status(third))
        assertEquals(750, ledger.netGrams(p2s, third), "the owner's weight stays")
        assertNull(SpoolLedger.keyOf(p2s, FilamentSlot(a2)), "an unset slot is no spool")
        assertTrue(SpoolLedger.keyOf(p2s, third)!!.startsWith("slot:lan-p2s|A2|PETG|"))
    }

    @Test
    fun theLedgerSurvivesSavingAndLoading() {
        val ledger = SpoolLedger()
        ledger.observe(p2s, status(bambu(50)))
        ledger.plan(p2s, "job-1", status(bambu(50)), mapOf(a2 to 100.0))
        ledger.progress(p2s, "job-1", 0.5)
        val again = SpoolLedger.decode(ledger.encode())
        assertEquals(ledger.spools(), again.spools())
        assertEquals(ledger.job(p2s), again.job(p2s))
        assertEquals(0, SpoolLedger.decode("not json").spools().size)
    }

    @Test
    fun historyTraysMapToSlots() {
        assertEquals(SlotRef(0, 1), SpoolLedger.slotOfTray(1))
        assertEquals(SlotRef(3, 3), SpoolLedger.slotOfTray(15))
        assertEquals(SlotRef(255, 0), SpoolLedger.slotOfTray(255))
        assertNull(SpoolLedger.slotOfTray(100))
    }

    // ---------------------------------------------------------------- the filament list and drying advice

    @Test
    fun bambuStudiosListIsThere() {
        assertTrue(FilamentPresets.ALL.size >= 100)
        assertEquals("Bambu PLA Basic", FilamentCatalog.byId("GFA00")!!.name)
        assertEquals("Generic PLA", FilamentCatalog.byId("GFL99")!!.name)
        assertEquals("Bambu Lab", FilamentCatalog.search("pla").first().vendor)
        assertTrue(FilamentCatalog.search("polymaker").isNotEmpty() || FilamentCatalog.search("polylite").isNotEmpty())
        // Every entry can be sent: ids and materials within the action's bounds.
        FilamentPresets.ALL.forEach { preset ->
            val problem = dev.skye.orcahandy.core.FilamentCommand.SetSlot(
                dev.skye.orcahandy.core.PrinterId("p"), a2, preset.setting("FFFFFFFF"),
            ).let { it as dev.skye.orcahandy.core.FilamentCommand }.validationProblem()
            assertNull(problem, "${preset.name}: $problem")
        }
    }

    @Test
    fun dryingStartsFromTheSpoolsOwnAdviceTheLowestWins() {
        val pla = FilamentSlot(SlotRef(0, 0), type = "PLA", filamentId = "GFA00", dryingCelsius = 55, dryingHours = 8)
        val petg = FilamentSlot(SlotRef(0, 1), type = "PETG", filamentId = "GFG00", dryingCelsius = 65, dryingHours = 8)
        val unit = AmsUnit(0, AmsKind.AMS_2_PRO, slots = listOf(petg, pla))
        val idle = DryingAdviser.suggest(unit, printing = false)!!
        assertEquals(55, idle.celsius)
        assertEquals(8, idle.hours)
        assertEquals("PLA", idle.filamentType)
        val printing = DryingAdviser.suggest(unit, printing = true)!!
        assertTrue(printing.celsius <= 55, "never warmer during a print")
        assertNull(DryingAdviser.suggest(AmsUnit(1, AmsKind.AMS, slots = listOf(pla)), printing = false))
        assertNotNull(DryingAdviser.suggest(AmsUnit(0, AmsKind.AMS_2_PRO), printing = false), "an empty AMS 2 Pro still offers a start")
    }

    /** Drying a mix of filaments warns, and seriously when the heat can soften a spool. */
    @Test
    fun dryingAMixWarns() {
        val pla = FilamentSlot(SlotRef(0, 0), type = "PLA", filamentId = "GFA00", dryingCelsius = 55, dryingHours = 8)
        val pla2 = FilamentSlot(SlotRef(0, 2), type = "pla", filamentId = "GFA00", dryingCelsius = 55, dryingHours = 8)
        val petg = FilamentSlot(SlotRef(0, 1), type = "PETG", filamentId = "GFG00", dryingCelsius = 65, dryingHours = 8)
        val mixed = AmsUnit(0, AmsKind.AMS_2_PRO, slots = listOf(petg, pla, pla2))
        assertEquals(listOf(DryingAdviser.TypeHeat("PLA", 55), DryingAdviser.TypeHeat("PETG", 65)), DryingAdviser.mixedTypes(mixed, printing = false))
        val safe = DryingAdviser.mixedWarning(mixed, printing = false, celsius = 55)!!
        assertTrue(!safe.serious && safe.text.contains("PETG won't dry fully"))
        val hot = DryingAdviser.mixedWarning(mixed, printing = false, celsius = 65)!!
        assertTrue(hot.serious && hot.text.contains("PLA can soften"))
        assertNull(DryingAdviser.mixedWarning(AmsUnit(0, AmsKind.AMS_2_PRO, slots = listOf(pla, pla2)), printing = false, celsius = 55), "one type: no warning")
    }

    @Test
    fun whatASpoolIsAndWhereItWasLastSeenAreKept() {
        val ledger = SpoolLedger()
        ledger.observe(p2s, status(bambu(80).copy(name = "PLA Basic", filamentId = "GFA00")), nowMs = 1_000)
        val seen = ledger.spools().getValue("tag:SPOOL-A2").seen!!
        assertEquals(SpoolLedger.Seen(p2s, "A2", "PLA", "PLA Basic", "0A2989FF", "GFA00", 1_000), seen)
        // Every report says the same: "last seen" doesn't move each time (no file write per report)...
        ledger.observe(p2s, status(bambu(80).copy(name = "PLA Basic", filamentId = "GFA00")), nowMs = 5_000)
        assertEquals(1_000L, ledger.spools().getValue("tag:SPOOL-A2").seen!!.atMs)
        // ...but an hour on, it does.
        ledger.observe(p2s, status(bambu(80).copy(name = "PLA Basic", filamentId = "GFA00")), nowMs = 1_000 + SpoolLedger.SEEN_REFRESH_MS)
        assertEquals(1_000 + SpoolLedger.SEEN_REFRESH_MS, ledger.spools().getValue("tag:SPOOL-A2").seen!!.atMs)
        // Kept through the saved file; files from before have none.
        val back = SpoolLedger.decode(ledger.encode())
        assertEquals(ledger.spools().getValue("tag:SPOOL-A2").seen, back.spools().getValue("tag:SPOOL-A2").seen)
        assertNull(SpoolLedger.decode("""{"version":1,"spools":[{"key":"tag:X","net":1000}],"jobs":[]}""").spools().getValue("tag:X").seen)
    }

    private val scanned = SpoolLedger.Added("Bambu Lab", "PLA", "PLA Basic", "0A2989FF", 1_000)

    @Test
    fun aRollScannedOnTheShelfIsTheSameSpoolOnceItIsInAnAms() {
        // Bambu rolls read with the phone's NFC.
        val ledger = SpoolLedger()
        val key = ledger.addByHand(scanned, netGrams = 1000, grams = 640, spoolId = "SPOOL-A2")
        assertEquals(SpoolLedger.keyOf(p2s, bambu(64)), key)
        ledger.observe(p2s, status(bambu(64)))
        assertEquals(1, ledger.spools().size, "one roll, one spool")
        assertEquals(640, ledger.grams(p2s, bambu(64)))
        assertEquals("PLA Basic", ledger.spools().getValue(key).added?.name)
    }

    @Test
    fun theAmsCorrectsARollAddedAsFullThatIsNot() {
        val ledger = SpoolLedger()
        ledger.addByHand(scanned, netGrams = 1000, grams = 1000, spoolId = "SPOOL-A2")
        ledger.observe(p2s, status(bambu(null)))
        assertEquals(1000, ledger.grams(p2s, bambu(null)))
        ledger.observe(p2s, status(bambu(45)))
        assertEquals(450, ledger.grams(p2s, bambu(45)))
        // A small difference: the owner's figure, as near as the AMS's step allows (92 % and a step and a half).
        val close = SpoolLedger()
        close.addByHand(scanned, netGrams = 1000, grams = 1000, spoolId = "SPOOL-A2")
        close.observe(p2s, status(bambu(92)))
        assertEquals(935, close.grams(p2s, bambu(92)))
    }

    @Test
    fun scanningARollAlreadyKnownMakesNoSecondOne() {
        val ledger = SpoolLedger()
        ledger.observe(p2s, status(bambu(50)))
        val key = ledger.addByHand(scanned, netGrams = 1000, grams = 480, spoolId = "SPOOL-A2")
        assertEquals(1, ledger.spools().size)
        assertEquals(480, ledger.grams(p2s, bambu(50)))
        assertNotNull(ledger.spools().getValue(key).seen, "where it was stays known")
    }
}
