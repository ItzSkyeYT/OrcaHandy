package dev.skye.orcahandy.app.slicer.view

import dev.skye.orcahandy.core.slicer.scene.Vec3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Zoom always goes into the centre of the view, never towards the fingers. */
class OrbitCameraTest {
    private val eps = 1e-3f
    private val start = OrbitCamera(target = Vec3(100f, 140f, 5f), distance = 400f, azimuth = 200f, elevation = 30f)

    private fun assertVec(expected: Vec3, actual: Vec3) {
        assertEquals(expected.x, actual.x, eps)
        assertEquals(expected.y, actual.y, eps)
        assertEquals(expected.z, actual.z, eps)
    }

    @Test
    fun zoomInKeepsTheCentreAndShortensTheDistance() {
        val c = start.zoom(2f)
        assertVec(start.target, c.target)
        assertEquals(200f, c.distance, eps)
        assertEquals(start.azimuth, c.azimuth, eps)
        assertEquals(start.elevation, c.elevation, eps)
    }

    @Test
    fun zoomOutKeepsTheCentre() {
        val c = start.zoom(0.5f)
        assertVec(start.target, c.target)
        assertEquals(800f, c.distance, eps)
    }

    @Test
    fun theEyeMovesStraightTowardsTheCentre() {
        val c = start.zoom(1.6f)
        val before = (start.eye - start.target).normalized()
        val after = (c.eye - c.target).normalized()
        assertVec(before, after)
    }

    @Test
    fun manySmallPinchStepsNeverDriftTheCentre() {
        var c = start
        repeat(200) { i -> c = c.zoom(if (i % 3 == 0) 0.97f else 1.03f) }
        assertVec(start.target, c.target)
    }

    @Test
    fun zoomStopsAtTheLimits() {
        assertEquals(OrbitCamera.MIN_DISTANCE, start.zoom(1000f).distance, eps)
        assertEquals(OrbitCamera.MAX_DISTANCE, start.zoom(0.001f).distance, eps)
        assertVec(start.target, start.zoom(1000f).target)
    }

    @Test
    fun panStillMovesTheCentre() {
        val c = start.pan(120f, 0f, 1000f)
        assertTrue((c.target - start.target).length() > 1f)
        assertEquals(start.distance, c.distance, eps)
    }
}
