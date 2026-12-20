package dev.skye.orcahandy.app.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PrinterOwnTimelapseTest {
    private val context = RuntimeEnvironment.getApplication()

    @Test
    fun aPrintEndedWhileOutIsKeptUntilItsVideoIsFetchedOrThreeDaysGoBy() {
        val now = System.currentTimeMillis()
        val print = PrinterOwnTimelapse.Print("p2s", "Workshop P2S", "top|0", now - 3_600_000, now)
        PrinterOwnTimelapse.remember(context, print)
        assertEquals(listOf(print), PrinterOwnTimelapse.pending(context))
        PrinterOwnTimelapse.forget(context, print)
        assertTrue(PrinterOwnTimelapse.pending(context).isEmpty())
        // Noted four days ago: dropped.
        PrinterOwnTimelapse.remember(context, print.copy(notedAt = now - 4 * 24 * 3_600_000L))
        assertTrue(PrinterOwnTimelapse.pending(context).isEmpty())
    }
}
