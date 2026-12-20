package dev.skye.orcahandy.app.makerworld

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** MakerWorld's agreed limits: files spaced and counted, the 24-hour rest, the pause switch. */
class TakeLimitsTest {
    private var now = 1_000_000L
    private var stored = 0L
    private fun limits() = TakeLimits(clock = { now }, readRest = { stored }, writeRest = { stored = it })

    @Test
    fun aFileAtMostEveryTenSeconds() {
        val l = limits()
        assertTrue(l.takeAllowedNow())
        now += 5_000
        assertFalse(l.takeAllowedNow())
        now += 6_000
        assertTrue(l.takeAllowedNow())
    }

    @Test
    fun twentyAnHourThenNoMoreUntilTheFirstIsAnHourOld() {
        val l = limits()
        val first = now
        repeat(20) { assertTrue("take ${it + 1}", l.takeAllowedNow()); now += 11_000 }
        assertFalse(l.takeAllowedNow())
        now = first + TakeLimits.HOUR_MS + 1
        assertTrue(l.takeAllowedNow())
    }

    @Test
    fun aRefusalRestsSignedInCallsForADayAcrossARestart() {
        val l = limits()
        assertTrue(l.signedInAllowed())
        assertFalse(l.refused(200))
        assertFalse(l.refused(404))
        assertTrue(l.signedInAllowed())
        assertTrue(l.refused(429))
        assertFalse(l.signedInAllowed())
        // The app starts again: the rest is still there.
        now += 23 * 60 * 60_000L
        assertFalse(limits().signedInAllowed())
        now += 2 * 60 * 60_000L
        assertTrue(limits().signedInAllowed())
        assertTrue(limits().refused(418))
    }

    @Test
    fun writesWaitTheirTurnThreeSecondsApart() {
        val l = limits()
        assertEquals(0L, l.writeSlot())
        // Asked at once: each one 3 seconds after the one before.
        assertEquals(3_000L, l.writeSlot())
        assertEquals(6_000L, l.writeSlot())
        now += 10_000
        assertEquals(0L, l.writeSlot())
        now += 1_000
        assertEquals(2_000L, l.writeSlot())
    }

    @Test
    fun thirtyWritesAnHourThenNoneUntilTheFirstIsAnHourOld() {
        val l = limits()
        val first = now
        repeat(30) { assertEquals("write ${it + 1}", 0L, l.writeSlot()); now += 5_000 }
        assertNull(l.writeSlot())
        now = first + TakeLimits.HOUR_MS
        assertEquals(0L, l.writeSlot())
        assertNull("only the first one has aged out", l.writeSlot())
    }

    @Test
    fun thePauseSwitchStopsSignedInCalls() {
        val l = limits()
        l.allowSignedIn = false
        assertFalse(l.signedInAllowed())
        l.allowSignedIn = true
        assertTrue(l.signedInAllowed())
    }
}
