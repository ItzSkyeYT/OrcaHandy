package dev.skye.orcahandy.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShownAlertsTest {
    private val store = HashMap<String, Long>()
    private val shown = ShownAlerts({ store[it] ?: 0L }, { id, at -> store[id] = at })

    @Test
    fun theSameAlertReplayedAfterARestartIsNotShownAgain() {
        assertTrue(shown.firstTime("cam-1", 1_000))
        // The restarted listener gets the room's last 30 s again.
        assertFalse(ShownAlerts({ store[it] ?: 0L }, { id, at -> store[id] = at }).firstTime("cam-1", 1_000))
        assertTrue(shown.firstTime("cam-1", 2_000))
        assertFalse(shown.firstTime("cam-1", 1_500))
    }

    @Test
    fun eachCamHasItsOwnLastAlertAndAnUnknownTimeAlwaysShows() {
        assertTrue(shown.firstTime("cam-1", 5_000))
        assertTrue(shown.firstTime("cam-2", 1_000))
        assertTrue(shown.firstTime("cam-1", 0))
        assertTrue(shown.firstTime("cam-1", 0))
    }
}
