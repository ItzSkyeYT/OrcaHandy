package dev.skye.orcahandy.camcore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** A phone in its mount filmed upside down; the picture is turned by how the phone sits. */
class CamTurnTest {
    @Test
    fun aPhoneUpsideDownInItsMountIsTurned() {
        // Its accelerometer: left side up, the screen facing up and back, the camera looking down into the printer.
        val orientation = CamTurn.deviceOrientation(-8.0f, 0.22f, 5.77f)
        assertEquals(90, orientation)
        // A back camera's sensor turned 90: the picture needs 180.
        assertEquals(180, CamTurn.pictureTurn(90, orientation!!))
    }

    @Test
    fun theOtherWayRoundIsUpright() {
        // Right side up: the camera's own landscape is upright.
        assertEquals(270, CamTurn.deviceOrientation(8.0f, 0.2f, 5.8f))
        assertEquals(0, CamTurn.pictureTurn(90, 270))
        // Upright portrait, and upside-down portrait.
        assertEquals(0, CamTurn.deviceOrientation(0f, 9.8f, 0.5f))
        assertEquals(90, CamTurn.pictureTurn(90, 0))
        assertEquals(180, CamTurn.deviceOrientation(0f, -9.8f, 0.5f))
        assertEquals(270, CamTurn.pictureTurn(90, 180))
    }

    @Test
    fun flatOrBetweenTwoQuartersSaysNothing() {
        assertNull("lying flat", CamTurn.deviceOrientation(0.3f, 0.2f, 9.8f))
        assertNull("at 45 degrees, between two quarters", CamTurn.deviceOrientation(6.9f, 6.9f, 0.5f))
    }

    @Test
    fun theStatusCarriesIt() {
        val status = CamStatus(true, 1, 10, "0", emptyList(), 1f, 0, false, 1920, 1080, 30, rotation = 180)
        val map = dev.skye.orcahandy.camcore.remote.RemoteControl.statusMap(status)
        assertEquals(180, map["rotation"])
        assertEquals(180, dev.skye.orcahandy.camcore.remote.RemoteControl.statusFrom(map)?.rotation)
    }
}
