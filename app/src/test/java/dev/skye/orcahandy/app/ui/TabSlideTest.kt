package dev.skye.orcahandy.app.ui

import kotlinx.coroutines.yield
import kotlinx.coroutines.launch
import androidx.compose.runtime.BroadcastFrameClock
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The tab bar's pill, held and slid to move the selection between tabs, as on iOS. */
class TabSlideTest {
    private val last = AppTab.entries.lastIndex

    @Test
    fun theFingerTakesItFromTabToTab() {
        val slide = TabSlide(start = 0, openWeight = 2.2f)
        slide.grab()
        assertFalse("still on its own tab", slide.follow(0.4f))
        assertTrue("a tick at the next one", slide.follow(0.6f))
        assertEquals(1, slide.over)
        assertFalse("one tick only", slide.follow(1.3f))
        assertTrue("and across two at once", slide.follow(3.2f))
        assertEquals(3, slide.over)
    }

    @Test
    fun pastTheEndsItGivesALittle() {
        val slide = TabSlide(start = 0, openWeight = 2.2f)
        slide.grab()
        slide.follow(-2f)
        assertEquals(0, slide.over)
        assertTrue(slide.finger < 0f && slide.finger > -0.5f)
        slide.follow(last + 3f)
        assertEquals(last, slide.over)
        assertTrue(slide.finger > last && slide.finger < last + 0.5f)
    }

    @Test
    fun theBarIsAlwaysFull() = runBlocking {
        // Whatever the pill is on, the tabs fill the bar: no gap and nothing pushed out of it.
        val slide = TabSlide(start = 2, openWeight = 2.2f)
        val all = last + 2.2f
        fun sum() = (0..last).map(slide::weight).sum()
        assertEquals(all, sum(), 0.001f)
        slide.grab()
        for (at in listOf(-1f, 0f, 0.3f, 1.5f, 2.75f, last.toFloat(), last + 2f)) {
            slide.follow(at)
            assertEquals("at $at", all, sum(), 0.001f)
        }
        slide.letGo()
        assertEquals("let go half way", all, sum(), 0.001f)
        assertFalse(slide.held)
    }

    /** Frames at 120 a second with one touch in each. [touch] gives where the finger is in each frame. */
    private fun slid(slide: TabSlide, frames: Int, touch: (Int) -> Float, after: (Int) -> Unit) = runBlocking {
        val clock = BroadcastFrameClock()
        slide.grab()
        val held = launch(clock) { slide.whileHeld() }
        for (frame in 0 until frames) {
            slide.follow(touch(frame))
            repeat(5) { yield() }
            clock.sendFrame((frame + 1) * 8_333_333L)
            repeat(5) { yield() }
            after(frame)
        }
        held.cancel()
    }

    @Test
    fun thePillIsWhereTheFingerIsInEveryFrame() {
        // The pill lagged: a spring started anew by each touch never moved.
        val slide = TabSlide(start = 0, openWeight = 2.2f)
        var fastest = 0f
        slid(slide, 45, { 3f * it / 44 }) { frame ->
            assertEquals("frame $frame", 3f * frame / 44, slide.at, 0.001f)
            fastest = maxOf(fastest, slide.speed)
        }
        assertEquals("three tabs in 45 frames", 8.2f, fastest, 0.3f)
    }

    @Test
    fun heldOnAnotherTabItComesOverSmoothly() {
        val slide = TabSlide(start = 0, openWeight = 2.2f)
        var last = -1f
        slid(slide, 30, { 3f }) { frame ->
            assertTrue("never back", slide.at >= last)
            last = slide.at
            if (frame == 0) assertTrue("not in one jump: ${slide.at}", slide.at < 1f)
            if (frame == 17) assertEquals("there in 150 ms", 3f, slide.at, 0.15f)
        }
        assertEquals(3f, slide.at, 0.01f)
    }

    @Test
    fun letGoItStartsFromWhereItWas() {
        val slide = TabSlide(start = 0, openWeight = 2.2f)
        slid(slide, 20, { 1.7f * it / 19 }) { }
        runBlocking {
            assertTrue("as fast as the finger", slide.letGo() > 5f)
            assertEquals(1.7f, slide.at, 0.001f)
        }
    }
}
