package dev.skye.orcahandy.core.slicer.scene

import dev.skye.orcahandy.core.slicer.scene.TestMeshes.near
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI

class SceneMathTest {
    private fun assertNear(expected: Vec3, actual: Vec3, eps: Float = 1e-4f) {
        assertTrue("expected $expected, got $actual", near(expected, actual, eps))
    }

    @Test
    fun aMatrixTimesItsInverseIsTheIdentity() {
        val m = Mat4.translation(10f, -4f, 3f) * Mat4.rotation(Quat.fromEulerDeg(20f, -35f, 70f)) * Mat4.scale(2f, 0.5f, 3f)
        assertTrue((m * m.inverse()).approxEquals(Mat4.identity(), 1e-5f))
        assertTrue((m.inverse() * m).approxEquals(Mat4.identity(), 1e-5f))
        val p = Vec3(1f, 2f, 3f)
        assertNear(p, m.inverse().transformPoint(m.transformPoint(p)))
    }

    @Test
    fun translationsMovePointsButNotDirections() {
        val t = Mat4.translation(5f, 6f, 7f)
        assertEquals(Vec3(6f, 6f, 7f), t.transformPoint(Vec3.X))
        assertEquals(Vec3.X, t.transformDir(Vec3.X))
        // Column major: the translation sits in elements 12..14.
        assertEquals(5f, t.m[12]); assertEquals(6f, t.m[13]); assertEquals(7f, t.m[14])
    }

    @Test
    fun theNormalMatrixUndoesAStretch() {
        val n = Mat4.scale(2f, 1f, 4f).normalMatrix3()
        assertEquals(0.5f, n[0], 1e-6f)
        assertEquals(1f, n[4], 1e-6f)
        assertEquals(0.25f, n[8], 1e-6f)
        // A pure rotation keeps its own normal matrix.
        val r = Mat4.rotation(Quat.fromEulerDeg(10f, 20f, 30f))
        val nr = r.normalMatrix3()
        for (c in 0 until 3) for (row in 0 until 3) assertEquals(r[row, c], nr[c * 3 + row], 1e-5f)
    }

    @Test
    fun cameraMatricesPutTheTargetInFront() {
        val view = Mat4.lookAt(Vec3(0f, 0f, 10f), Vec3.ZERO, Vec3.Y)
        assertNear(Vec3(0f, 0f, -10f), view.transformPoint(Vec3.ZERO))
        assertNear(Vec3(1f, 0f, -10f), view.transformPoint(Vec3.X))
        val proj = Mat4.perspective(60f, 1f, 1f, 100f)
        assertEquals(-1f, proj.transformPoint(Vec3(0f, 0f, -1f)).z, 1e-5f)
        assertEquals(1f, proj.transformPoint(Vec3(0f, 0f, -100f)).z, 1e-4f)
        val ortho = Mat4.ortho(-10f, 10f, -5f, 5f, 1f, 50f)
        assertNear(Vec3(1f, 1f, -1f), ortho.transformPoint(Vec3(10f, 5f, -1f)))
    }

    @Test
    fun quaternionsRotateLikeTheirMatrices() {
        val q = Quat.axisAngle(Vec3.Z, (PI / 2).toFloat())
        assertNear(Vec3.Y, q.rotate(Vec3.X))
        val r = Quat.fromEulerDeg(15f, -40f, 120f)
        val v = Vec3(1f, 2f, -3f)
        assertNear(Mat4.rotation(r).transformDir(v), r.rotate(v))
        assertTrue((r * r.inverse()).sameRotation(Quat.IDENTITY))
        // a * b turns by b first.
        val a = Quat.axisAngle(Vec3.X, 0.3f)
        val b = Quat.axisAngle(Vec3.Y, 1.1f)
        assertNear(a.rotate(b.rotate(v)), (a * b).rotate(v))
    }

    @Test
    fun eulerAnglesAreOrcasXThenYThenZ() {
        // 90 degrees about X takes Y to Z.
        assertNear(Vec3.Z, Quat.fromEulerDeg(90f, 0f, 0f).rotate(Vec3.Y))
        // R = Rz * Ry * Rx.
        val expected = Quat.axisAngle(Vec3.Z, Math.toRadians(50.0).toFloat()) *
            Quat.axisAngle(Vec3.Y, Math.toRadians(40.0).toFloat()) *
            Quat.axisAngle(Vec3.X, Math.toRadians(30.0).toFloat())
        assertTrue(Quat.fromEulerDeg(30f, 40f, 50f).sameRotation(expected))
    }

    @Test
    fun eulerAnglesRoundTrip() {
        val cases = listOf(
            Vec3(0f, 0f, 0f), Vec3(30f, 40f, 50f), Vec3(10f, -20f, 30f),
            Vec3(120f, 10f, -90f), Vec3(0f, 0f, -135f), Vec3(-170f, 5f, 0f),
        )
        for (c in cases) {
            val back = Quat.fromEulerDeg(c.x, c.y, c.z).toEulerDeg()
            assertNear(c, back, 1e-2f)
        }
        // Where two sets of angles give the rotation, Orca shows the one with the smallest angle:
        // (-45, 60, 170) comes back as (135, 120, -10).
        assertNear(Vec3(135f, 120f, -10f), Quat.fromEulerDeg(-45f, 60f, 170f).toEulerDeg(), 1e-2f)
        // At 90 degrees about Y the angles aren't unique, but the rotation still is.
        val q = Quat.fromEulerDeg(20f, 90f, 0f)
        val e = q.toEulerDeg()
        assertTrue(Quat.fromEulerDeg(e.x, e.y, e.z).sameRotation(q, 1e-4f))
    }

    @Test
    fun betweenIsTheShortestTurn() {
        assertNear(Vec3.Y, Quat.between(Vec3.X, Vec3.Y).rotate(Vec3.X))
        assertNear(-Vec3.Z, Quat.between(Vec3.Z, -Vec3.Z).rotate(Vec3.Z))
        assertNear(-Vec3.X, Quat.between(Vec3.X, -Vec3.X).rotate(Vec3.X))
        assertEquals(Quat.IDENTITY, Quat.between(Vec3.Y, Vec3.Y))
        val from = Vec3(1f, 2f, 3f).normalized()
        val to = Vec3(-2f, 0.5f, 1f).normalized()
        val q = Quat.between(from, to)
        assertNear(to, q.rotate(from))
        // Shortest: the axis is square to both.
        val axis = Vec3(q.x, q.y, q.z).normalized()
        assertEquals(0f, axis.dot(from), 1e-4f)
        assertEquals(0f, axis.dot(to), 1e-4f)
    }

    @Test
    fun boxesTransformByTheirCorners() {
        val box = Box3(Vec3(-1f, -1f, -1f), Vec3(1f, 1f, 1f))
        val turned = box.transformed(Mat4.rotation(Quat.axisAngle(Vec3.Z, (PI / 4).toFloat())))
        assertEquals(kotlin.math.sqrt(2f), turned.max.x, 1e-5f)
        assertEquals(Vec3(2f, 2f, 2f), box.size)
        assertEquals(Vec3.ZERO, box.center)
        assertTrue(Box3.EMPTY.isEmpty)
        assertTrue(Box3.EMPTY.transformed(Mat4.identity()).isEmpty)
    }
}
