package dev.skye.orcahandy.app.media

import dev.skye.orcahandy.app.media.TimelapseFolderRule.Action
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PrintSeenTest {
    private val box = "Maze_Puzzle_Box"
    private fun first(layer: Int? = 1, percent: Int? = 0, start: Long? = null) = PrintSeen.next(null, box, start, layer, percent, 1_000)

    @Test
    fun theSameFileStartedAgainIsAnotherPrint() {
        // Stopped at layer 256, the same file started again, its end missed, and no start time from the P2S.
        val stopped = PrintSeen.next(first(), box, null, 256, 38, 50_000)
        assertEquals(1_000, stopped.startedAt)
        val again = PrintSeen.next(stopped, box, null, 1, 0, 90_000)
        assertEquals(90_000, again.startedAt)
        // Which is what makes the first print's pictures a video of their own, for every camera.
        assertEquals(
            Action.FINISH_OLD,
            TimelapseFolderRule.onCapture(TimelapseFolderRule.key(box, stopped.startedAt), 256, TimelapseFolderRule.key(box, again.startedAt)),
        )
    }

    @Test
    fun stoppedOnTheFirstLayersToo() {
        val stopped = PrintSeen.next(first(), box, null, 4, 1, 5_000)
        assertNotEquals(stopped.startedAt, PrintSeen.next(stopped, box, null, 1, 0, 9_000).startedAt)
    }

    @Test
    fun onePrintStaysOnePrint() {
        var print = first()
        for ((layer, percent) in listOf(2 to 0, 10 to 3, 60 to 20, 60 to 19, null to null, 200 to 80, 400 to 100)) {
            print = PrintSeen.next(print, box, null, layer, percent, 2_000)
            assertEquals("layer $layer, $percent %", 1_000, print.startedAt)
        }
        // One object at a time: the layers begin again, the percentage goes on.
        assertEquals(1_000, PrintSeen.next(PrintSeen.next(first(), box, null, 120, 45, 2_000), box, null, 1, 45, 3_000).startedAt)
    }

    @Test
    fun theNameAndThePrintersStartCanComeLate() {
        val nameless = PrintSeen.next(null, null, null, 1, 0, 1_000)
        val named = PrintSeen.next(nameless, box, 777, 2, 1, 2_000)
        assertEquals(box, named.jobName)
        assertEquals("what the pictures are already filed under", 1_000, named.startedAt)
        assertEquals(1_000, PrintSeen.next(named, box, 777, 3, 2, 3_000).startedAt)
        assertEquals("the printer gives another start", 888, PrintSeen.next(named, box, 888, 3, 2, 4_000).startedAt)
        assertEquals("another file", 5_000, PrintSeen.next(named, "Lid", null, 3, 2, 5_000).startedAt)
    }

    @Test
    fun isKeptAsText() {
        for (print in listOf(first(), first(null, null, 777), PrintSeen(null, 5, null, null, 3))) assertEquals(print, PrintSeen.decode(print.encode()))
        assertNull(PrintSeen.decode(null))
        assertNull(PrintSeen.decode("x"))
    }
}
