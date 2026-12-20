package dev.skye.orcahandy.app.media

import org.junit.Assert.assertEquals
import org.junit.Test

class CamJobRuleTest {
    private val running = CamTimelapseJobs.Job("oh1-a", "p", "cam", "Workshop P2S", "Bracket", over = false, startedAt = 1_000)

    @Test
    fun theSamePrintCarriesOn() {
        assertEquals(CamJobRule.Choice.Same(running, changed = false), CamJobRule.choose(running, "cam", "Bracket", 1_000))
        // The start time not reported this time (or not yet): still the same.
        assertEquals(CamJobRule.Choice.Same(running, changed = false), CamJobRule.choose(running, "cam", "Bracket", null))
    }

    @Test
    fun whatComesLateIsAdded() {
        val nameless = running.copy(jobName = null, startedAt = null)
        assertEquals(CamJobRule.Choice.Same(running, changed = true), CamJobRule.choose(nameless, "cam", "Bracket", 1_000))
        val timeless = running.copy(startedAt = null)
        assertEquals(CamJobRule.Choice.Same(running, changed = true), CamJobRule.choose(timeless, "cam", "Bracket", 1_000))
    }

    @Test
    fun aNewPrintStartsANewOne() {
        assertEquals(CamJobRule.Choice.New(null), CamJobRule.choose(null, "cam", "Bracket", 1_000))
        // The same file again after a missed end: another start time.
        assertEquals(CamJobRule.Choice.New(running), CamJobRule.choose(running, "cam", "Bracket", 9_000))
        // Another print, or another Cam on that printer.
        assertEquals(CamJobRule.Choice.New(running), CamJobRule.choose(running, "cam", "Lid", 1_000))
        assertEquals(CamJobRule.Choice.New(running), CamJobRule.choose(running, "other-cam", "Bracket", 1_000))
    }
}
