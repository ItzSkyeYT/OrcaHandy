package dev.skye.orcahandy.app.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class RemoteRetryTest {
    @Test
    fun aCamThatCantBeFoundIsLookedForLessAndLessOften() {
        // Three quick tries (the Cam restarting, the relays slow), then 15 s, 30 s, 1 min, and 2 min from then on.
        assertEquals(listOf(5_000L, 5_000L, 5_000L, 15_000L, 30_000L, 60_000L, 120_000L, 120_000L, 120_000L), (0..8).map(::retryDelayMs))
        assertEquals(120_000L, retryDelayMs(500))
    }
}
