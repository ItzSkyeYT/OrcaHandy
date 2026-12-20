package dev.skye.orcahandy.app.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import org.junit.Assert.assertEquals
import org.junit.Test

class ClampOffsetTest {
    /** The middle of no fingers: until 14 Dec a zoomed picture went there when the last one was lifted, and the screen was black. */
    @Test
    fun nowhereIsTheMiddle() {
        assertEquals(Offset.Zero, clampOffset(Offset(Float.NaN, Float.NaN), 2.5f, IntSize(1080, 607), IntSize(1080, 2400)))
    }

    @Test
    fun itStopsAtItsEdges() {
        assertEquals(Offset(810f, 0f), clampOffset(Offset(5000f, 300f), 2.5f, IntSize(1080, 607), IntSize(1080, 2400)))
    }
}
