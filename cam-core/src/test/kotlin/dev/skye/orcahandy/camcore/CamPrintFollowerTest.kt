package dev.skye.orcahandy.camcore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CamPrintFollowerTest {
    private val follower = CamPrintFollower()
    private val steps = mutableListOf<String>()
    private var canBegin = true

    private fun report(name: String?, layer: Int?, percent: Int? = null, key: String = "pw1-0", startKnown: Boolean = false) =
        follower.printing(
            key, name, layer, percent, startKnown,
            begin = { newPrint -> steps += if (newPrint) "begin new" else "begin"; canBegin },
            rename = { steps += "rename $it" },
            picture = { steps += "picture" },
        )

    @Test
    fun aPrintsFirstReportsCarryingTheLastPrintsLayerDontSplitIt() {
        // "Impossible Shape" began with the layer (and percent) "top" ended on, then its own from 0.
        report("Impossible Shape", 200, 100)
        report("Impossible Shape", 0, 0)
        report("Impossible Shape", 1, 1)
        report("Impossible Shape", 1, 1)
        report("Impossible Shape", 2, 2)
        assertEquals(listOf("begin", "picture", "picture", "picture"), steps)
        assertEquals("pw1-0", follower.job)
    }

    @Test
    fun aStaleNameAtTheStartIsPutRightNotTakenForAnotherPrint() {
        report("top", 0, 0)
        report("Impossible Shape", 0, 0)
        report("Impossible Shape", 1, 1)
        assertEquals(listOf("begin", "picture", "rename Impossible Shape", "picture"), steps)
    }

    @Test
    fun oneObjectAtATimeIsOnePrintWithAPictureAtEveryLayer() {
        // By object: the layer starts again at 1 for each object while the percentage goes on rising.
        report("Gears", 1, 1); report("Gears", 2, 5); report("Gears", 3, 10); report("Gears", 80, 40)
        report("Gears", 1, 41); report("Gears", 2, 43); report("Gears", 60, 90)
        assertEquals(listOf("begin") + List(7) { "picture" }, steps)
        assertEquals("pw1-0", follower.job)
    }

    @Test
    fun anotherPrintUnderTheSameIdIsSeenOnceThisOneWasPrinting() {
        // The end of the last print was missed: its percentage was rising, then a print starts at 0.
        report("top", 1, 1); report("top", 2, 2); report("top", 3, 3); report("top", 150, 60)
        steps.clear()
        report("top", 1, 0)
        assertEquals(listOf("begin new", "picture"), steps)
        // Or its name changes, once printing.
        report("top", 2, 1); report("top", 3, 2)
        steps.clear()
        report("Benchy", 4, 3)
        assertEquals(listOf("begin new", "picture"), steps)
    }

    @Test
    fun withAStartTimeTheIdItselfTellsPrintsApart() {
        report("top", 1, 1, key = "pw1-a"); report("top", 2, 2, key = "pw1-a"); report("top", 3, 3, key = "pw1-a")
        steps.clear()
        // Going back under a known start is the same print (no "new print" guess), a new start time a new id.
        report("top", 1, 0, key = "pw1-a", startKnown = true)
        assertEquals(listOf("picture"), steps)
        steps.clear()
        report("Benchy", 1, 0, key = "pw1-b", startKnown = true)
        assertEquals(listOf("begin", "picture"), steps)
    }

    @Test
    fun beginningWaitsWhileTheLastVideoIsMadeThenGoesOn() {
        canBegin = false
        assertFalse(report("top", 0, 0))
        assertNull(follower.job)
        canBegin = true
        assertTrue(report("top", 1, 1))
        assertEquals(listOf("begin", "begin", "picture"), steps)
        assertEquals("pw1-0", follower.over())
        assertNull(follower.over())
    }

    @Test
    fun aPrintStoppedInItsFirstPercentsThenPrintedAgainIsANewOne() {
        // "top" stopped at 2 % (its end missed), then printed again: back to 0 % is another print.
        report("top", 0, 0)
        report("top", 1, 1)
        report("top", 2, 2)
        report("top", 3, 2)
        report("top", 0, 0)
        assertEquals(2, steps.count { it.startsWith("begin") })
        assertTrue(steps.contains("begin new"))
    }
}
