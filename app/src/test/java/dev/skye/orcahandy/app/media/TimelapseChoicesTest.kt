package dev.skye.orcahandy.app.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A timelapse from each camera, to pick the one to keep. */
class TimelapseChoicesTest {
    private val now = 1_800_000_000_000L
    private fun group(id: String, key: String, job: String?, at: Long, vararg labels: String, printer: String = "p1") =
        TimelapseChoices.Group(id, printer, "Workshop P2S", job, key, at, labels.map { TimelapseChoices.Video("content://$id/$it", it) }, attached = null)

    @Test
    fun theCamsVideoJoinsThePrinterCamerasOfTheSamePrint() {
        val printerOne = group("a", "1700|Whippet", "Whippet", now - 60_000, "Printer camera")
        assertEquals("a", TimelapseChoices.matching(listOf(printerOne), "p1", "1700|Whippet", "Whippet", "Side Cam, wide lens", now)?.id)
    }

    @Test
    fun aStartTimeOnlyOneSideKnewStillFindsThePrint() {
        val printerOne = group("a", "|Whippet", "Whippet", now - 60_000, "Printer camera")
        assertEquals("a", TimelapseChoices.matching(listOf(printerOne), "p1", "1700|Whippet", "Whippet", "Side Cam", now)?.id)
        // Not another printer's, nor one from yesterday, nor one that already has this camera's.
        assertNull(TimelapseChoices.matching(listOf(printerOne), "p2", "1700|Whippet", "Whippet", "Side Cam", now))
        assertNull(TimelapseChoices.matching(listOf(group("b", "|Whippet", "Whippet", now - 13 * 3_600_000L, "Printer camera")), "p1", "1700|Whippet", "Whippet", "Side Cam", now))
        assertNull(TimelapseChoices.matching(listOf(group("c", "|Whippet", "Whippet", now - 60_000, "Side Cam")), "p1", "1800|Whippet", "Whippet", "Side Cam", now))
    }

    @Test
    fun theSameFilePrintedTwiceIsTwoPrints() {
        val first = group("a", "1700|Clips", "Clips", now - 3_600_000, "Printer camera", "Side Cam")
        // The second print's printer-camera video: its own print (another start time), and the first has that camera's already.
        assertNull(TimelapseChoices.matching(listOf(first), "p1", "1800|Clips", "Clips", "Printer camera", now))
    }

    @Test
    fun onlyPrintsWithSeveralAreOfferedAndLoneOnesWaitAWeek() {
        val lone = group("a", "1|A", "A", now - 8 * 24 * 3_600_000L, "Printer camera")
        val fresh = group("b", "2|B", "B", now - 3_600_000, "Printer camera")
        val pair = group("c", "3|C", "C", now - 30 * 24 * 3_600_000L, "Printer camera", "Side Cam")
        assertEquals(listOf("b", "c"), TimelapseChoices.prune(listOf(lone, fresh, pair), now).map { it.id })

        val newer = group("d", "4|D", "D", now, "Printer camera", "Side Cam, wide lens", "Side Cam, normal lens")
        val waiting = TimelapseChoices.waiting(listOf(fresh, pair, newer, group("e", "5|E", "E", now, "Printer camera", "Side Cam", printer = "p2")))
        assertEquals(setOf("p1", "p2"), waiting.keys)
        assertEquals(TimelapseProgress.Choice("d", "D", 3, 2), waiting["p1"])
        assertEquals("3 timelapses of D to pick from (and 1 more print)", TimelapseProgress.choiceWords(waiting.getValue("p1")))
        assertEquals("2 timelapses of E to pick from", TimelapseProgress.choiceWords(waiting.getValue("p2")))
    }

    @Test
    fun keptAllStaysSoALateVideoJoinsItWithoutAsking() {
        // "Keep all", then the printer's own video came (it started a group of its own and went onto another print).
        val settled = group("a", "|Cam-Mount", "Cam-Mount", now - 3_600_000, "Printer camera", "Side Cam, wide lens").copy(settled = true)
        assertEquals("a", TimelapseChoices.matching(listOf(settled), "p1", "|Cam-Mount", "Cam-Mount", "Printer camera, Bambu's", now)?.id)
        assertTrue(TimelapseChoices.waiting(listOf(settled)).isEmpty())
        // Kept three days (the printer's own video can be fetched that late, noted while out), then forgotten.
        assertEquals(listOf("a"), TimelapseChoices.prune(listOf(settled.copy(createdAt = now - 2 * 24 * 3_600_000L)), now).map { it.id })
        assertTrue(TimelapseChoices.prune(listOf(settled.copy(createdAt = now - 4 * 24 * 3_600_000L)), now).isEmpty())
    }

    @Test
    fun aCamsStatusListsOneVideoPerLens() {
        val status = """{"jobs":[{"id":"oh1-a","pictures":3,"state":"ready","bytes":5,"videos":[{"lens":"0","label":"normal","bytes":5},""" +
            """{"lens":"0@3.0","label":null,"bytes":7}]},{"id":"oh1-b","pictures":0,"state":"ready","bytes":9,"videos":[{"lens":null,"label":null,"bytes":9}]}]}"""
        assertEquals(listOf(CamVideo("0", "normal", 5), CamVideo("0@3.0", null, 7)), camStatusVideos(status, "oh1-a"))
        assertEquals(listOf(CamVideo(null, null, 9)), camStatusVideos(status, "oh1-b"))
        assertEquals("ready" to 5L, camStatusEntry(status, "oh1-a"))
        // An older Cam lists no videos; a job not there, none either (and never the next job's list).
        assertTrue(camStatusVideos("""{"jobs":[{"id":"oh1-a","pictures":0,"state":"ready","bytes":5},{"id":"oh1-b","videos":[{"lens":"2","label":"wide","bytes":1}]}]}""", "oh1-a").isEmpty())
        assertTrue(camStatusVideos(status, "oh1").isEmpty())
    }

    @Test
    fun aCamsVideosAreNamedByLensOnlyWhenThereAreSeveral() {
        assertEquals("Side Cam, wide lens", camVideoLabel("Side Cam", "wide", several = true))
        assertEquals("Side Cam", camVideoLabel("Side Cam", "normal", several = false))
        assertEquals("Cam", camVideoLabel(" ", null, several = true))
        // The printer's own timelapse, copied by the Cam at home (19 Dec): named as when it comes straight from the printer.
        assertEquals(PrinterOwnTimelapse.LABEL, camVideoLabel("Side Cam", "printer", several = true))
    }

    @Test
    fun thePrintersOwnVideoIsKeptOnceWhicheverWayItCame() {
        // Straight from the printer at home, or copied by the Cam and fetched through its link: the second finds the first.
        val label = PrinterOwnTimelapse.LABEL
        val group = TimelapseChoices.Group("g1", "p2s", "Workshop P2S", "Hex spool", "100|Hex spool", 1_000L, listOf(TimelapseChoices.Video("u1", "Side Cam")), "u1")
        val now = 2_000L
        assertEquals(false, TimelapseChoices.holding(listOf(group), "p2s", "100|Hex spool", "Hex spool", label, now))
        val withPrinters = group.copy(videos = group.videos + TimelapseChoices.Video("u2", label))
        assertEquals(true, TimelapseChoices.holding(listOf(withPrinters), "p2s", "100|Hex spool", "Hex spool", label, now))
        // A Cam's video of a print it found itself (no start known): by its name, lately.
        assertEquals(true, TimelapseChoices.holding(listOf(withPrinters), "p2s", "|Hex spool", "Hex spool", label, now))
        // The same file printed again (a model's two halves): two known starts that differ, another print's,
        // even when the first one's video was saved late.
        assertEquals(false, TimelapseChoices.holding(listOf(withPrinters), "p2s", "1500|Hex spool", "Hex spool", label, now))
        assertEquals(false, TimelapseChoices.holding(listOf(withPrinters.copy(createdAt = 1_800L)), "p2s", "1500|Hex spool", "Hex spool", label, 2_000L))
        // Another printer's, or another print's: no.
        assertEquals(false, TimelapseChoices.holding(listOf(withPrinters), "other", "100|Hex spool", "Hex spool", label, now))
        assertEquals(false, TimelapseChoices.holding(listOf(withPrinters), "p2s", "200|Benchy", "Benchy", label, now))
    }

    @Test
    fun keepAllStopsTheAskingEverywhere() {
        // "Keep all" on a print's three, and Files went on asking (it only counted the videos).
        val kept = group("a", "k1", "Reusable_Hex_Spool", 1_000, "Printer camera", "Side Cam, wide lens", "Side Cam, normal lens").copy(settled = true)
        val open = group("b", "k2", "Impossible Shape", 2_000, "Printer camera", "Side Cam, wide lens")
        val alone = group("c", "k3", "Benchy", 3_000, "Printer camera")
        assertEquals(listOf("b"), TimelapseChoices.asking(listOf(kept, open, alone)).map { it.id })
        assertEquals(setOf("p1"), TimelapseChoices.waiting(listOf(kept, open, alone)).keys)
        assertEquals("b", TimelapseChoices.waiting(listOf(kept, open, alone)).getValue("p1").groupId)
    }
}
