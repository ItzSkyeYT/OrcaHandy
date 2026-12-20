package dev.skye.orcahandy.app.cloud

import org.junit.Assert.assertEquals
import org.junit.Test

class CameraBackoffTest {
    /** Measured 9 Dec: once Bambu holds back, only a quiet spell of about 9 minutes ended it. */
    @Test
    fun theWaitsAfterRefusalsInARow() {
        assertEquals(0L, cameraRestartGapMs(0))
        assertEquals(0L, cameraRestartGapMs(1)) // the first refusal: a fresh plugin at once
        assertEquals(90_000L, cameraRestartGapMs(2)) // another viewer that just left
        assertEquals(600_000L, cameraRestartGapMs(3))
        assertEquals(600_000L, cameraRestartGapMs(40))
    }

    @Test
    fun waitsInWords() {
        assertEquals("1 s", waitWords(1))
        assertEquals("40 s", waitWords(39_200))
        assertEquals("89 s", waitWords(89_000))
        assertEquals("2 min", waitWords(90_000))
        assertEquals("10 min", waitWords(600_000))
        assertEquals("0 s", waitWords(-5))
    }
}
