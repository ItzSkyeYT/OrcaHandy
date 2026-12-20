package dev.skye.orcahandy.app.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class ProgressShareTest {
    @Test
    fun theWordsSayWhatTheCardSays() {
        val job = JobUi("Benchy", 0.42f, "42%", "1 h 20 min left", "Done at 14:05", "Layer 12 of 240")
        assertEquals("Workshop P2S · Benchy: 42%, 1 h 20 min left (Done at 14:05)", ProgressShare.text("Workshop P2S", job))
    }

    @Test
    fun missingPartsAreLeftOut() {
        val job = JobUi("Benchy", null, null, null, null, null)
        assertEquals("Workshop P2S · Benchy", ProgressShare.text("Workshop P2S", job))
        assertEquals("Benchy: 7%", ProgressShare.text("", job.copy(percentText = "7%")))
    }
}
