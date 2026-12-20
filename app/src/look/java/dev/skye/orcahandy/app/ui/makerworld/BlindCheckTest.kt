package dev.skye.orcahandy.app.ui.makerworld

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The blind check's bar (BlindCheckResult.clearWin) and the kept checks (BlindChecks): newest first, nothing-marked dropped. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BlindCheckTest {
    private val context = RuntimeEnvironment.getApplication()

    @Test
    fun clearWinNeedsAMarkAndAtLeastTwoToOne() {
        assertTrue(BlindCheckResult(0L, 4, 2, 5).clearWin) // exactly 2 to 1
        assertTrue(BlindCheckResult(0L, 1, 0, 5).clearWin) // any mark beats none
        assertFalse(BlindCheckResult(0L, 0, 0, 5).clearWin) // nothing marked
        assertFalse(BlindCheckResult(0L, 0, 3, 5).clearWin) // only Trending marked
        assertFalse(BlindCheckResult(0L, 3, 2, 5).clearWin) // ahead but under 2 to 1
    }

    @Test
    fun addKeepsNewestFirstAndAtMostTwenty() {
        repeat(25) { BlindChecks.add(context, BlindCheckResult(it * 1000L, 3, 1, 5)) }
        val all = BlindChecks.all(context)
        assertEquals(20, all.size)
        assertEquals(24_000L, all.first().at)
        assertEquals(5_000L, all.last().at)
    }

    @Test
    fun aCheckWhereNothingWasMarkedIsNotKept() {
        BlindChecks.add(context, BlindCheckResult(1000L, 0, 0, 5))
        assertEquals(emptyList<BlindCheckResult>(), BlindChecks.all(context))
    }

    @Test
    fun allDropsStoredResultsWhereNothingWasMarked() {
        val stored = "[" +
            "{\"at\":1000,\"forYou\":0,\"trending\":0,\"shown\":5}," +
            "{\"at\":2000,\"forYou\":3,\"trending\":1,\"shown\":5}]"
        context.getSharedPreferences("makerworld-blind-checks", 0).edit().putString("results", stored).apply()
        val all = BlindChecks.all(context)
        assertEquals(listOf(2000L), all.map { it.at })
        assertEquals(3, all[0].forYou)
    }
}
