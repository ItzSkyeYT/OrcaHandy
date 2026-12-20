package dev.skye.orcahandy.core.cloud

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SendOnceTimingTest {
    private val t0 = 1_765_000_000_000L

    @Test
    fun aMoveHeldUpPastOneAndAHalfSecondsIsNotSent() {
        assertFalse(SendOnceTiming.tooLate(t0, t0 + 1_500))
        assertTrue(SendOnceTiming.tooLate(t0, t0 + 1_501))
        assertTrue(SendOnceTiming.tooLate(t0, t0 + 5_000), "the camera held the worker 5 s")
    }

    @Test
    fun aReportOlderThanTwentySecondsIsAskedForAgain() {
        assertFalse(SendOnceTiming.needsFreshReport(t0, t0 + 20_000))
        assertTrue(SendOnceTiming.needsFreshReport(t0, t0 + 20_001))
        assertTrue(SendOnceTiming.needsFreshReport(0L, t0), "never a report")
    }

    @Test
    fun theAnswerIsAwaitedUntilEightSecondsAfterTheTapButAtLeastOne() {
        assertEquals(8_000L, SendOnceTiming.answerWaitMs(t0, t0))
        assertEquals(3_500L, SendOnceTiming.answerWaitMs(t0, t0 + 4_500))
        assertEquals(1_000L, SendOnceTiming.answerWaitMs(t0, t0 + 7_900))
    }

    @Test
    fun everyWaitTogetherStaysUnderWhatTheCallersWait() {
        // Queue, the report, the last chance to send, and plugin-host's answer: the plugin side always answers
        // (sent, refused or "not confirmed") by about CloudTransport's 9 s, and well before the router's 15 s.
        val latestSend = SendOnceTiming.LATE_MS + SendOnceTiming.REPORT_WAIT_MS + SendOnceTiming.LATE_MS
        assertTrue(latestSend + SendOnceTiming.REQUEST_MS <= 9_100)
        assertTrue(SendOnceTiming.ANSWER_MS + SendOnceTiming.MIN_ANSWER_MS <= 9_000)
        assertTrue(SendOnceTiming.FRESH_REPORT_MS < 30_000, "plugin-host refuses moves on reports older than 30 s")
    }
}
