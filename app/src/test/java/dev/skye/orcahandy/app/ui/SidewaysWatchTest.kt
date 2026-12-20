package dev.skye.orcahandy.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Turning the phone sideways over a live camera puts it on the whole screen. */
class SidewaysWatchTest {
    private fun SidewaysWatch.hold(degrees: Int, fromMs: Long, toMs: Long): Int =
        (fromMs..toMs step 50).count { feed(degrees, it) }

    @Test
    fun uprightThenSidewaysCountsOnceAfterTheHold() {
        val watch = SidewaysWatch(holdMs = 350)
        assertEquals(0, watch.hold(5, 0, 500))
        assertFalse(watch.feed(90, 600))
        assertFalse(watch.feed(88, 800))
        assertTrue(watch.feed(92, 950))
        // Held sideways on: once only.
        assertEquals(0, watch.hold(90, 1000, 3000))
    }

    @Test
    fun theOtherSideCountsToo() {
        val watch = SidewaysWatch(holdMs = 350)
        watch.feed(350, 0)
        assertEquals(1, watch.hold(270, 100, 1000))
    }

    @Test
    fun aPageOpenedWithThePhoneSidewaysWaitsForItToBeUprightFirst() {
        val watch = SidewaysWatch(holdMs = 350)
        assertEquals(0, watch.hold(90, 0, 2000))
        watch.feed(0, 2100)
        assertEquals(1, watch.hold(90, 2200, 3000))
    }

    @Test
    fun aQuickTiltOrTheInBetweenAnglesDoNothing() {
        val watch = SidewaysWatch(holdMs = 350)
        watch.feed(0, 0)
        assertEquals(0, watch.hold(90, 100, 300))
        watch.feed(45, 350)
        assertEquals(0, watch.hold(90, 400, 600))
        assertEquals(0, watch.hold(45, 700, 2000))
        assertEquals(0, watch.hold(180, 2100, 3000))
    }

    @Test
    fun lyingFlatResetsTheHold() {
        val watch = SidewaysWatch(holdMs = 350)
        watch.feed(0, 0)
        assertFalse(watch.feed(90, 100))
        assertFalse(watch.feed(-1, 300))
        assertFalse(watch.feed(90, 400))
        assertFalse(watch.feed(90, 600))
        assertTrue(watch.feed(90, 800))
    }

    @Test
    fun itSaysWhenItIsHoldingSoAPhoneHeldStillCanBeFedAgain() {
        // The sensor speaks only when the angle changes: the page feeds the last reading again while this is true.
        val watch = SidewaysWatch(holdMs = 350)
        watch.feed(0, 0)
        assertFalse(watch.holding)
        assertFalse(watch.feed(90, 100))
        assertTrue(watch.holding)
        assertFalse(watch.feed(90, 275))
        assertTrue(watch.feed(90, 450))
        assertFalse(watch.holding)
        watch.feed(0, 500)
        assertFalse(watch.holding)
    }

    @Test
    fun closedWhileSidewaysItOpensAgainOnlyAfterUpright() {
        val watch = SidewaysWatch(holdMs = 350)
        watch.feed(0, 0)
        assertEquals(1, watch.hold(90, 100, 1000))
        assertEquals(0, watch.hold(90, 1100, 5000))
        watch.feed(10, 5100)
        assertEquals(1, watch.hold(90, 5200, 6000))
    }
}
