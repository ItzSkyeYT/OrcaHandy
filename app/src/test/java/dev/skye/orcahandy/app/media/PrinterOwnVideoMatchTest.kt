package dev.skye.orcahandy.app.media

import dev.skye.orcahandy.core.stats.PrintRecord
import dev.skye.orcahandy.core.stats.PrintResult
import dev.skye.orcahandy.core.stats.PrintSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Which of the printer's own videos is a print's: by our first picture, and when the app joined
 * the print late (Android closed it; the background check comes every 10 minutes), by the print's start in Bambu's history.
 */
class PrinterOwnVideoMatchTest {
    private val min = 60_000L
    private val firstPicture = 1_766_050_000_000L
    private val end = firstPicture + 60 * min

    private fun record(start: Long, ended: Long?, printer: String? = "p2s") = PrintRecord(
        id = "cloud:$start",
        source = PrintSource.BAMBU_CLOUD,
        printerId = printer,
        printerName = "Workshop P2S",
        jobName = "Cube",
        startedAtEpochMs = start,
        endedAtEpochMs = ended,
        result = if (ended == null) null else PrintResult.FINISHED,
    )

    @Test
    fun aPrintSeenFromItsFirstLayerTakesTheVideoThatBeganThen() {
        // The video begins at the first layer, our first picture a few seconds on; the last print's began 3 hours before.
        val videos = listOf("last print" to firstPicture - 180 * min, "this print" to firstPicture - 20_000)
        assertEquals("this print", PrinterOwnTimelapse.match(videos, firstPicture, end, startedAtMs = null))
        // Bambu's history changes nothing here: the same video.
        assertEquals("this print", PrinterOwnTimelapse.match(videos, firstPicture, end, startedAtMs = firstPicture - 8 * min))
    }

    @Test
    fun aPrintJoinedTenMinutesLateFindsItsVideoByItsStartInBambusHistory() {
        val videos = listOf("last print" to firstPicture - 180 * min, "this print" to firstPicture - 10 * min)
        // Our first picture alone: the video began too long before it (5 minutes at most).
        assertNull(PrinterOwnTimelapse.match(videos, firstPicture, end, startedAtMs = null))
        // Started 18 minutes before our first picture (8 minutes heating and levelling): its video is the one after that.
        assertEquals("this print", PrinterOwnTimelapse.match(videos, firstPicture, end, startedAtMs = firstPicture - 18 * min))
    }

    @Test
    fun theStartNeverReachesBackToTheLastPrintsVideo() {
        // Only the last print's video is there (this one's not written yet): not taken for this print.
        val videos = listOf("last print" to firstPicture - 40 * min)
        assertNull(PrinterOwnTimelapse.match(videos, firstPicture, end, startedAtMs = firstPicture - 18 * min))
    }

    @Test
    fun aVideoBeganAfterThePrintsEndIsTheNextPrints() {
        val videos = listOf("next print" to end + 5 * min)
        assertNull(PrinterOwnTimelapse.match(videos, firstPicture, end, startedAtMs = firstPicture - 18 * min))
    }

    @Test
    fun theStartIsThePrintRunningAtTheFirstPicture() {
        val history = listOf(
            record(firstPicture - 300 * min, firstPicture - 200 * min),
            record(firstPicture - 18 * min, ended = null),
            record(firstPicture - 5 * min, ended = null, printer = "another printer"),
        )
        assertEquals(firstPicture - 18 * min, PrinterOwnTimelapse.startFromHistory(history, "p2s", firstPicture))
        // Ended since (the history read after the print's end): the same.
        val later = listOf(record(firstPicture - 18 * min, ended = end))
        assertEquals(firstPicture - 18 * min, PrinterOwnTimelapse.startFromHistory(later, "p2s", firstPicture))
    }

    @Test
    fun noStartWhenThePrintIsNotInTheHistoryYet() {
        // Only the last print, ended long before our first picture: not this one's start.
        val history = listOf(record(firstPicture - 300 * min, firstPicture - 200 * min))
        assertNull(PrinterOwnTimelapse.startFromHistory(history, "p2s", firstPicture))
        assertNull(PrinterOwnTimelapse.startFromHistory(emptyList(), "p2s", firstPicture))
    }

    @Test
    fun aRunningEntryDaysOldIsNotTrusted() {
        // A print whose end the history never got: three days "running".
        val history = listOf(record(firstPicture - 3 * 24 * 60 * min, ended = null))
        assertNull(PrinterOwnTimelapse.startFromHistory(history, "p2s", firstPicture))
    }

    @Test
    fun aCancelledPrintsVideoBeforeThisOneIsNeverIt() {
        // Print A had its first layer at 10:08 and was stopped at 10:10; B's first picture came at 10:11.
        val m = 60_000L
        val videos = listOf("A, cancelled" to 608 * m, "B" to 616 * m)
        assertEquals("A, cancelled", PrinterOwnTimelapse.match(videos, 611 * m, 700 * m, startedAtMs = null))
        assertEquals("B", PrinterOwnTimelapse.match(videos, 611 * m, 700 * m, startedAtMs = null, notBefore = 610 * m))
    }

    @Test
    fun aNotedPrintKeepsThePreviousEndAndOldOnesStillRead() {
        val print = PrinterOwnTimelapse.Print("p2s", "Workshop P2S", "100|Hex", 100L, 200L, previousEndMs = 50L)
        assertEquals(print, PrinterOwnTimelapse.Print.decode(print.encode()))
        val old = listOf("p2s", "Workshop P2S", "100|Hex", "100", "200").joinToString("\u0001")
        assertEquals(PrinterOwnTimelapse.Print("p2s", "Workshop P2S", "100|Hex", 100L, 200L), PrinterOwnTimelapse.Print.decode(old))
    }
}
