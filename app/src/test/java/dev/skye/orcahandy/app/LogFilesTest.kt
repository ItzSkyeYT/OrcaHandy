package dev.skye.orcahandy.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** The log keeper's rules that need no phone: which files, in which order, which go, which lines are kept. */
class LogFilesTest {
    @get:Rule
    val folder = TemporaryFolder()

    private fun file(name: String, bytes: Int, modified: Long): File =
        folder.newFile(name).apply { writeText("x".repeat(bytes)); setLastModified(modified) }

    private val day = 24L * 60 * 60 * 1000
    private val now = 1_800_000_000_000L

    @Test
    fun filesComeOldestFirstWithTheCurrentOneLast() {
        val current = file(LogKeeper.CURRENT, 10, now - 1000)
        val older = file("orcahandy-20261215-090000.log", 10, now - 2 * day)
        val newer = file("orcahandy-20261216-090000.log", 10, now - day)
        file("notes.txt", 10, now)
        assertEquals(listOf(older, newer, current), LogFiles.ordered(folder.root.listFiles()!!.toList()))
    }

    @Test
    fun theOldestPartsGoPastTheSizeOrTheAge() {
        file(LogKeeper.CURRENT, 600, now)
        file("orcahandy-a.log", 500, now - 3 * 60_000)
        file("orcahandy-b.log", 500, now - 2 * 60_000)
        file("orcahandy-c.log", 500, now - 60_000)
        val gone = LogFiles.prune(folder.root, keepBytes = 1700, keepDays = 5, now = now)
        assertEquals(listOf("orcahandy-a.log"), gone)
        file("orcahandy-old.log", 10, now - 6 * day)
        assertEquals(listOf("orcahandy-old.log"), LogFiles.prune(folder.root, keepBytes = 10_000, keepDays = 5, now = now))
        assertTrue("the current file stays whatever its size", File(folder.root, LogKeeper.CURRENT).exists())
        assertEquals(emptyList<String>(), LogFiles.prune(folder.root, keepBytes = 1, keepDays = 5, now = now).filter { it == LogKeeper.CURRENT })
    }

    @Test
    fun aPartIsNamedByItsFirstLinesTime() {
        val name = LogFiles.partName(LogFiles.epochMsOf("2026-12-17 14:12:03.123  1234  1250 I OrcaPrint: x")!!)
        assertEquals("orcahandy-20261217-141203.log", name)
    }

    @Test
    fun logcatsShapeIsRead() {
        val line = "2026-12-17 14:12:03.123  1234  1250 W OrcaPrinter: Workshop P2S …6789: print_error 0700_8011"
        assertEquals('W' to "OrcaPrinter", LogFiles.levelAndTag(line))
        assertNull(LogFiles.levelAndTag("\tat dev.skye.orcahandy.Foo.bar(Foo.kt:12)"))
        assertNotNull(LogFiles.epochMsOf(line))
        assertNull(LogFiles.epochMsOf("not a line"))
        assertEquals("1734441123.045", LogFiles.logcatTime(1_734_441_123_045L))
    }

    @Test
    fun theKeepersOwnLinesHaveLogcatsShape() {
        val ms = LogFiles.epochMsOf("2026-12-17 14:12:03.123  1 1 I X: y")!!
        val line = LogFiles.stamp(ms, 4321, 'E', "AndroidRuntime", "FATAL EXCEPTION: main")
        assertEquals("2026-12-17 14:12:03.123  4321  4321 E AndroidRuntime: FATAL EXCEPTION: main", line)
        assertEquals('E' to "AndroidRuntime", LogFiles.levelAndTag(line))
    }

    @Test
    fun theLastLinesAreReadFromTheEnd() {
        val f = folder.newFile("t.log")
        f.writeText((1..500).joinToString("\n") { "line $it" } + "\n")
        assertEquals(listOf("line 499", "line 500"), LogFiles.lastLines(f, 2))
        assertEquals(emptyList<String>(), LogFiles.lastLines(File(folder.root, "missing.log"), 3))
    }

    @Test
    fun longMessagesAreCutAtLineEnds() {
        val text = (1..100).joinToString("\n") { "frame $it of a long trace" }
        val pieces = LogFiles.pieces(text, 300)
        assertTrue(pieces.all { it.length <= 300 })
        assertEquals(text, pieces.joinToString("\n"))
        assertEquals(listOf("short"), LogFiles.pieces("short", 300))
        assertEquals(3, LogFiles.pieces("y".repeat(700), 300).size)
    }

    @Test
    fun windowPlumbingIsLeftOutBelowWarnings() {
        val filter = LineFilter(perMinute = 1000)
        assertEquals(LineFilter.Verdict.Drop, filter.check("2026-12-17 14:12:03.123  1  1 I ViewRootImpl@a1b2[MainActivity]: ViewPostIme pointer 0", 0))
        assertEquals(LineFilter.Verdict.Keep, filter.check("2026-12-17 14:12:03.123  1  1 W ViewRootImpl@a1b2[MainActivity]: Dropping event", 0))
        assertEquals(LineFilter.Verdict.Keep, filter.check("2026-12-17 14:12:03.123  1  1 D OrcaCamera: connecting", 0))
        // Samsung's window chatter and the video decoders' (each timelapse picture, 18 Dec).
        assertEquals(LineFilter.Verdict.Drop, filter.check("2026-12-18 12:43:16.001  1  1 I VRI[MainActivity]@acad91e: Relayout returned", 0))
        assertEquals(LineFilter.Verdict.Drop, filter.check("2026-12-18 12:10:12.337  1  1 D CCodec  : encoding statistics level = 0", 0))
        // Warnings Android repeats for nothing wrong; another warning of the same tag stays.
        assertEquals(LineFilter.Verdict.Drop, filter.check("2026-12-18 11:38:48.000  1  1 W ColorUtils: expected specified color aspects (0:0:0:0)", 0))
        assertEquals(LineFilter.Verdict.Drop, filter.check("2026-12-18 11:38:48.000  1  1 W CCodec  : This behavior is subject to change. It is recommended", 0))
        assertEquals(LineFilter.Verdict.Drop, filter.check("2026-12-18 12:41:19.000  1  1 W BitmapFactory: Null Options, creating a new one.", 0))
        assertEquals(LineFilter.Verdict.Keep, filter.check("2026-12-18 12:41:19.000  1  1 W CCodec  : something else went wrong", 0))
        assertEquals(LineFilter.Verdict.Keep, filter.check("2026-12-18 12:41:19.000  1  1 E CCodec  : the decoder failed", 0))
    }

    @Test
    fun aRunawayTagIsCutForTheRestOfTheMinute() {
        val filter = LineFilter(perMinute = 3)
        val line = "2026-12-17 14:12:03.123  1  1 I OrcaChatty: again"
        repeat(3) { assertEquals(LineFilter.Verdict.Keep, filter.check(line, 1000L + it)) }
        assertEquals(LineFilter.Verdict.Drop, filter.check(line, 1005))
        assertEquals(LineFilter.Verdict.Drop, filter.check(line, 1006))
        // Errors always go in.
        assertEquals(LineFilter.Verdict.Keep, filter.check("2026-12-17 14:12:03.123  1  1 E OrcaChatty: broke", 1007))
        // The next minute: a line says what was left out.
        val next = filter.check(line, 62_000)
        assertTrue(next is LineFilter.Verdict.KeepAfter)
        assertEquals("left out in the last minute: 2 lines of OrcaChatty", (next as LineFilter.Verdict.KeepAfter).note)
    }

    @Test
    fun linesWithoutAYearAreDatedToo() {
        // The log kept before 17 Dec wrote "12-15 16:07:28.791 ..." (no year): an upgraded phone's oldest file read as
        // "Empty" on Report a problem.
        val fmt = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", java.util.Locale.ROOT)
        val now = fmt.parse("2026-12-17 10:18:00.000")!!.time
        assertEquals(fmt.parse("2026-12-15 16:07:28.791")!!.time, LogFiles.epochMsOf("12-15 16:07:28.791 24885 24987 D OrcaCloud: x", now))
        // Around New Year: a line from 31 Dec read on 2 Jan is last year's.
        val newYear = fmt.parse("2027-01-02 09:00:00.000")!!.time
        assertEquals(fmt.parse("2026-12-31 23:59:00.000")!!.time, LogFiles.epochMsOf("12-31 23:59:00.000 1 1 I T: y", newYear))
        // Lines with the year as before; anything else isn't a time.
        assertEquals(fmt.parse("2026-12-17 10:16:20.145")!!.time, LogFiles.epochMsOf("2026-12-17 10:16:20.145 13001 13425 I OrcaGuest: z", now))
        assertNull(LogFiles.epochMsOf("--------- beginning of main", now))
    }
}
