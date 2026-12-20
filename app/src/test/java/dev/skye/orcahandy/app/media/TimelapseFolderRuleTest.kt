package dev.skye.orcahandy.app.media

import dev.skye.orcahandy.app.media.TimelapseFolderRule.Action
import org.junit.Assert.assertEquals
import org.junit.Test

class TimelapseFolderRuleTest {
    private val whippet = TimelapseFolderRule.key("Laying_Whippet_Statue", 1_765_458_000_000)

    @Test
    fun anotherPrintsPicturesBecomeTheirOwnVideo() {
        // A timelapse opened with an older print's pictures (red parts on the plate).
        val parts = TimelapseFolderRule.key("Clips", 1_765_200_000_000)
        assertEquals(Action.FINISH_OLD, TimelapseFolderRule.onCapture(parts, 120, whippet))
        assertEquals("Clips", TimelapseFolderRule.jobNameOf(parts))
        // A single left-over picture makes no video: dropped.
        assertEquals(Action.CLEAR, TimelapseFolderRule.onCapture(parts, 1, whippet))
    }

    @Test
    fun picturesFromBeforeTheFoldersWereTaggedAreDropped() {
        assertEquals(Action.CLEAR, TimelapseFolderRule.onCapture(null, 104, whippet))
        assertEquals(Action.KEEP, TimelapseFolderRule.onCapture(null, 0, whippet))
    }

    @Test
    fun theSamePrintCarriesOn() {
        assertEquals(Action.KEEP, TimelapseFolderRule.onCapture(whippet, 200, whippet))
        // The start time, or the name, came a report after the first picture: still the same print.
        assertEquals(Action.KEEP, TimelapseFolderRule.onCapture(TimelapseFolderRule.key("Laying_Whippet_Statue", null), 3, whippet))
        assertEquals(Action.KEEP, TimelapseFolderRule.onCapture(TimelapseFolderRule.key(null, 1_765_458_000_000), 3, whippet))
        // The same file printed again (another start): a new print.
        assertEquals(Action.FINISH_OLD, TimelapseFolderRule.onCapture(TimelapseFolderRule.key("Laying_Whippet_Statue", 1_765_400_000_000), 50, whippet))
    }
}
