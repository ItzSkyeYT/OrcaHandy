package dev.skye.orcahandy.app.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/** A camera phone upside down in its mount: its picture is turned on show, and a tap goes back to its own picture. */
class CamTurnsTest {
    private fun near(expected: Pair<Float, Float>, actual: Pair<Float, Float>) {
        assertEquals(expected.first, actual.first, 0.0001f)
        assertEquals(expected.second, actual.second, 0.0001f)
    }

    @Test
    fun aTapOnTheTurnedPictureIsThePlaceInTheCamerasOwn() {
        near(0.2f to 0.3f, CamTurns.untap(0.2f, 0.3f, 0))
        // Upside down: the top left on screen is the camera's bottom right.
        near(0.8f to 0.7f, CamTurns.untap(0.2f, 0.3f, 180))
        // A quarter turn clockwise on show: the screen's top right was the camera's top left.
        near(0f to 0f, CamTurns.untap(1f, 0f, 90))
        near(1f to 0f, CamTurns.untap(1f, 1f, 90))
        // And back the other way.
        near(0f to 0f, CamTurns.untap(0f, 1f, 270))
        near(0.3f to 0.2f, CamTurns.untap(0.2f, 0.7f, 270))
    }
}
