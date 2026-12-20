package dev.skye.orcahandy.app.cloud

import dev.skye.orcahandy.core.cloud.SignedControlRouter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A start from the printer's storage answers within the router's 60 s, a late refusal included. */
class StoragePrintBudgetTest {
    @Test
    fun thePluginWaitLeavesTheWholeStartInsideTheRoutersTime() {
        assertEquals(53_900L, storagePluginWaitMs(100)) // a quick request: about the 55 s it always had
        assertEquals(39_000L, storagePluginWaitMs(15_000)) // a slow one: less waiting, never more time in all
        assertEquals(0L, storagePluginWaitMs(60_000))
        assertTrue(STORAGE_PRINT_BUDGET_MS < SignedControlRouter.STORAGE_PRINT_TIMEOUT_MS)
        for (elapsed in 0L..STORAGE_PRINT_BUDGET_MS step 250L) {
            val afterPlugin = elapsed + storagePluginWaitMs(elapsed)
            // As BambuCloud.storagePrint waits for the printer's own answer: what's left of the budget, 10 s at most.
            val answerWait = (STORAGE_PRINT_BUDGET_MS - afterPlugin).coerceIn(0L, 10_000L)
            assertTrue("whole start at $elapsed ms", afterPlugin + answerWait <= STORAGE_PRINT_BUDGET_MS)
            if (elapsed <= 40_000L) assertTrue("room for the printer's answer at $elapsed ms", answerWait >= PRINT_ANSWER_RESERVE_MS)
        }
    }
}
