package dev.skye.orcahandy.core.stats

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PrintReportsTest {
    @Test
    fun theEndedPrintsLastLayerUnderItsKeyIsItsTail() {
        // "top" ended at layer 200; the next print's first report still says "top", layer 200, 100 %.
        val endedAt = listOf((82 to 90), (82 to 100)) // a print's last printing report, then its end
        assertTrue(PrintReports.tailOfEnded("0|top", "0|top", 82, 100, endedAt))
        assertTrue(PrintReports.tailOfEnded("0|top", "0|top", 82, 90, endedAt))
        // Back at its first layer under the same name: the same file printed again.
        assertFalse(PrintReports.tailOfEnded("0|top", "0|top", 0, 0, endedAt))
        assertFalse(PrintReports.tailOfEnded("0|top", "0|top", 1, 37, endedAt))
        // Another name: another print.
        assertFalse(PrintReports.tailOfEnded("0|cube", "0|top", 82, 100, endedAt))
        assertFalse(PrintReports.tailOfEnded("0|top", null, 82, 100, endedAt))
        // The same file printed again, first seen mid-way (the app in the background at its start): a print, not a tail.
        assertFalse(PrintReports.tailOfEnded("0|top", "0|top", 30, 12, endedAt))
    }

    @Test
    fun aPrintsFileIsAskedAgainThreeTimesFurtherApart() {
        // Refused at a print's start, readable 47 minutes later: tries at 0, 3, 12 and 39 minutes.
        assertEquals(3 * 60_000L, PrintReports.fileRetryAfterMs(1))
        assertEquals(9 * 60_000L, PrintReports.fileRetryAfterMs(2))
        assertEquals(27 * 60_000L, PrintReports.fileRetryAfterMs(3))
        assertEquals(null, PrintReports.fileRetryAfterMs(4))
    }

    @Test
    fun progressWaitsForAFreshReportOrAMinute() {
        assertFalse(PrintReports.progressAllowed(freshSeen = false, firstSeenMs = 0, nowMs = 5_000, waitMs = 60_000))
        assertTrue(PrintReports.progressAllowed(freshSeen = true, firstSeenMs = 0, nowMs = 5_000, waitMs = 60_000))
        // The app opened mid-print: no fresh report will come; a minute on, progress goes.
        assertTrue(PrintReports.progressAllowed(freshSeen = false, firstSeenMs = 0, nowMs = 60_000, waitMs = 60_000))
        assertTrue(PrintReports.fresh(null, null))
        assertFalse(PrintReports.fresh(120, 40))
    }
}
