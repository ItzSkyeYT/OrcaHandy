package dev.skye.orcahandy.core.stats

import dev.skye.orcahandy.core.ConnectionState
import dev.skye.orcahandy.core.PrinterId
import dev.skye.orcahandy.core.PrinterState
import dev.skye.orcahandy.core.PrinterStatus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PrintLogTest {
    private val p2s = PrinterId("p2s")

    private fun status(state: PrinterState, at: Long, job: String? = "Benchy.3mf", connection: ConnectionState = ConnectionState.CONNECTED) =
        PrinterStatus(p2s, connection, state, jobName = job, totalLayers = 120, observedAtEpochMs = at)

    @Test
    fun aPrintOpensWhenItStartsAndClosesWhenItEnds() {
        val tracker = PrintTracker()
        assertTrue(tracker.onStatus(status(PrinterState.IDLE, 0), "P2S").isEmpty())
        val opened = tracker.onStatus(status(PrinterState.PREPARING, 1_000), "P2S").single()
        assertTrue(opened.running)
        assertEquals("Benchy.3mf", opened.jobName)
        assertTrue(tracker.onStatus(status(PrinterState.PRINTING, 61_000), "P2S").isEmpty())
        assertTrue(tracker.onStatus(status(PrinterState.PAUSED, 121_000), "P2S").isEmpty())
        assertTrue(tracker.onStatus(status(PrinterState.PRINTING, 3_600_000), "P2S").isEmpty())
        val closed = tracker.onStatus(status(PrinterState.FINISHED, 3_601_000), "P2S").single()
        assertEquals(PrintResult.FINISHED, closed.result)
        assertEquals(3_600L, closed.seconds)
        assertFalse(closed.endApproximate)
        assertTrue(tracker.openPrints.isEmpty())
        // Still showing finished afterwards: nothing new.
        assertTrue(tracker.onStatus(status(PrinterState.FINISHED, 3_700_000), "P2S").isEmpty())
    }

    @Test
    fun failedAndStoppedPrintsAreTold() {
        val tracker = PrintTracker()
        tracker.onStatus(status(PrinterState.PRINTING, 0), "P2S")
        assertEquals(PrintResult.FAILED, tracker.onStatus(status(PrinterState.FAILED, 10_000), "P2S").single().result)
        tracker.onStatus(status(PrinterState.PRINTING, 20_000), "P2S")
        assertEquals(PrintResult.UNKNOWN, tracker.onStatus(status(PrinterState.IDLE, 30_000), "P2S").single().result)
    }

    @Test
    fun goingOfflineMidPrintKeepsItAndAnEndSeenLateIsApproximate() {
        val tracker = PrintTracker()
        tracker.onStatus(status(PrinterState.PRINTING, 0), "P2S")
        assertTrue(tracker.onStatus(status(PrinterState.UNKNOWN, 60_000, connection = ConnectionState.DISCONNECTED), "P2S").isEmpty())
        assertEquals(1, tracker.openPrints.size)
        val closed = tracker.onStatus(status(PrinterState.FINISHED, 2 * 3_600_000), "P2S").single()
        assertTrue(closed.endApproximate)
    }

    @Test
    fun aRestartedAppCarriesOnTheOpenPrint() {
        val first = PrintTracker()
        val open = first.onStatus(status(PrinterState.PRINTING, 0), "P2S")
        val again = PrintTracker(open)
        assertTrue(again.onStatus(status(PrinterState.PRINTING, 30_000), "P2S").isEmpty())
        val closed = again.onStatus(status(PrinterState.FINISHED, 60_000), "P2S").single()
        assertEquals(open.single().id, closed.id)
        assertFalse(closed.endApproximate)
        // Restarted after it ended: the first report already says finished, so the end is only approximate.
        val late = PrintTracker(open).onStatus(status(PrinterState.FINISHED, 90_000), "P2S").single()
        assertTrue(late.endApproximate)
    }

    @Test
    fun aPrintFirstSeenHalfwayStartsWhenThePrinterSaysItDid() {
        val tracker = PrintTracker()
        val opened = tracker.onStatus(status(PrinterState.PRINTING, 5_000_000).copy(jobStartedAtEpochMs = 1_000_000), "P2S").single()
        assertEquals(1_000_000L, opened.startedAtEpochMs)
        // A start "in the future" is not believed.
        val other = PrintTracker().onStatus(status(PrinterState.PRINTING, 5_000_000).copy(jobStartedAtEpochMs = 9_000_000), "P2S").single()
        assertEquals(5_000_000L, other.startedAtEpochMs)
    }

    @Test
    fun aNewJobClosesTheOneBefore() {
        val tracker = PrintTracker()
        tracker.onStatus(status(PrinterState.PRINTING, 0, job = "A.3mf"), "P2S")
        val changed = tracker.onStatus(status(PrinterState.PRINTING, 600_000, job = "B.3mf"), "P2S")
        assertEquals(listOf("A.3mf", "B.3mf"), changed.map { it.jobName })
        assertEquals(PrintResult.UNKNOWN, changed[0].result)
        assertTrue(changed[1].running)
    }

    @Test
    fun theLogReadsBackWhatItWrote() {
        val record = PrintRecord(
            id = "p2s@1", source = PrintSource.BAMBU_CLOUD, printerId = "p2s", printerName = "Workshop \"P2S\" printer\n",
            jobName = "Benchy, café", startedAtEpochMs = 1, endedAtEpochMs = 3_601_000, result = PrintResult.FINISHED,
            endApproximate = true, totalLayers = 120, weightGrams = 12.5,
            filaments = listOf(FilamentUse("PLA", "#1A1A1AFF", 10.0), FilamentUse("PETG", null, 2.5)),
            coverUrl = "https://example.test/c.png", timelapse = "content://media/1",
        )
        val text = PrintLogCodec.encode(record) + "\nnot json\n" + PrintLogCodec.encode(record.copy(id = "p2s@2"))
        val back = PrintLogCodec.decode(text)
        assertEquals(listOf(record, record.copy(id = "p2s@2")), back)
    }

    @Test
    fun statsAddUp() {
        val done = PrintRecord("a", PrintSource.BAMBU_CLOUD, "p2s", null, "A", 0, 3_600_000, PrintResult.FINISHED,
            filaments = listOf(FilamentUse("PLA", "#000000FF", 30.0)))
        val failed = PrintRecord("b", PrintSource.BAMBU_CLOUD, "p2s", null, "B", 0, 1_800_000, PrintResult.FAILED,
            filaments = listOf(FilamentUse("PLA", "#000000FF", 5.0), FilamentUse("PETG", "#FFFFFFFF", 20.0)))
        val running = PrintRecord("c", PrintSource.THIS_PHONE, "p2s", null, "C", 0)
        val stats = PrintStats.of(listOf(done, failed, running))
        assertEquals(2, stats.prints)
        assertEquals(0.5, stats.successRate!!, 1e-9)
        assertEquals(5_400L, stats.seconds)
        assertEquals(55.0, stats.grams, 1e-9)
        assertEquals(listOf("PLA" to 35.0, "PETG" to 20.0), stats.filament.map { it.type to it.grams })
        assertNull(PrintStats.of(emptyList()).successRate)
    }

    @Test
    fun bothSourcesCountAPrintOnce() {
        val local = PrintRecord("p2s@1000", PrintSource.THIS_PHONE, "p2s", "P2S", "Benchy.gcode.3mf", 1_000, 3_600_000,
            PrintResult.FINISHED, timelapse = "content://t")
        val other = PrintRecord("p2s@9000000", PrintSource.THIS_PHONE, "p2s", "P2S", "Clip", 9_000_000, 9_500_000, PrintResult.FINISHED)
        val cloud = PrintRecord("cloud:1", PrintSource.BAMBU_CLOUD, "p2s", "P2S", "Benchy", 60_000, 3_590_000,
            PrintResult.FINISHED, weightGrams = 14.0)
        val all = mergePrints(listOf(local, other), listOf(cloud))
        assertEquals(listOf("Clip", "Benchy"), all.map { it.jobName })
        assertEquals("content://t", all[1].timelapse)
        assertEquals(14.0, all[1].weightGrams!!, 1e-9)
    }

    @Test
    fun bambuCloudsHistoryIsRead() {
        val json = """{"total":3,"hits":[
            {"id":101,"title":"Benchy","cover":"https://public-cdn.example.test/c.png","status":2,"startTime":"2026-12-01T10:00:00Z",
             "endTime":"2026-12-01T11:30:00Z","weight":14.5,"deviceId":"SERIAL0001","deviceName":"P2S",
             "amsDetailMapping":[{"ams":0,"filamentType":"PLA","targetFilamentType":"PETG","sourceColor":"00AE42FF","targetColor":"1A1A1AFF","weight":14.5},
               {"ams":1,"filamentType":"PLA","sourceColor":"FFFFFFFF","weight":0}]},
            {"id":"102","designTitle":"Clip","designId":1283144,"status":3,"startTime":"2026-12-02T10:00:00Z","endTime":"2026-12-02T10:10:00Z","deviceId":"OTHER"},
            {"id":103,"title":"Now","status":1,"startTime":"2026-12-03T10:00:00Z","endTime":"","deviceId":"SERIAL0001"},
            {"title":"no id or time"}]}"""
        val prints = BambuTasks.parse(json) { serial -> if (serial == "SERIAL0001") "p2s" else null }
        assertEquals(listOf("Benchy", "Clip", "Now"), prints.map { it.jobName })
        val benchy = prints[0]
        assertEquals(PrintResult.FINISHED, benchy.result)
        assertEquals(5_400L, benchy.seconds)
        assertEquals("p2s", benchy.printerId)
        // The roll really used, and a mapped slot that used nothing is left out.
        // "ams": 0 is the slot it came from (A1), for the grams-left estimate.
        assertEquals(listOf(FilamentUse("PETG", "1A1A1AFF", 14.5, tray = 0)), benchy.filaments)
        assertEquals(PrintResult.FAILED, prints[1].result)
        assertNull(prints[1].printerId)
        assertTrue(prints[2].running)
        assertTrue(BambuTasks.parse("not json").isEmpty())
        // Printed from a MakerWorld model: which one, and it's kept with the record.
        assertEquals(1283144L, prints[1].makerWorldId)
        assertNull(prints[0].makerWorldId)
        assertEquals(prints[1], PrintLogCodec.decode(PrintLogCodec.encode(prints[1])).single())
    }
}
