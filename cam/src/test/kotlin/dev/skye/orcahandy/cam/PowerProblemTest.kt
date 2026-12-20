package dev.skye.orcahandy.cam

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PowerProblemTest {
    @Test
    fun whatIsWrongWithTheCamsPower() {
        // On a charger that keeps up: nothing to say. One that can't: falling (a phone on a computer's USB port).
        assertNull(powerProblem(62, plugged = true, falling = false, wasPlugged = true))
        assertEquals("falling", powerProblem(59, plugged = true, falling = true, wasPlugged = true))
        // Taken off its charger: unplugged; at 20 % or less: low, whatever came before.
        assertEquals("unplugged", powerProblem(64, plugged = false, falling = false, wasPlugged = true))
        assertEquals("low", powerProblem(20, plugged = false, falling = false, wasPlugged = true))
        assertEquals("low", powerProblem(9, plugged = false, falling = false, wasPlugged = false))
        // Running on its battery from the start (by choice): only said when low.
        assertNull(powerProblem(80, plugged = false, falling = false, wasPlugged = false))
        assertNull(powerProblem(null, plugged = false, falling = false, wasPlugged = false))
    }
}
