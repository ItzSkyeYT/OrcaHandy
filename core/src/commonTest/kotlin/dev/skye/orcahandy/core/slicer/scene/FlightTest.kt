package dev.skye.orcahandy.core.slicer.scene

import kotlin.math.abs
import kotlin.math.max
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FlightTest {
    private val w = 1080f
    private val h = 2340f
    private val eye = Vec3(-180f, -260f, 330f)
    private val view = Mat4.lookAt(eye, Vec3(128f, 128f, 10f), Vec3.Z)
    private val projection = Mat4.perspective(35f, w / h, 5f, 3000f)

    private fun project(p: Vec3): Pair<Float, Float> {
        val m = (projection * view).m
        val cw = m[3] * p.x + m[7] * p.y + m[11] * p.z + m[15]
        return ((m[0] * p.x + m[4] * p.y + m[8] * p.z + m[12]) / cw + 1f) * w / 2f to (1f - (m[1] * p.x + m[5] * p.y + m[9] * p.z + m[13]) / cw) * h / 2f
    }

    private fun ray(x: Float, y: Float): Vec3 {
        val t = kotlin.math.tan(35.0 * kotlin.math.PI / 360).toFloat()
        val v = Vec3((2f * x / w - 1f) * t * w / h, (1f - 2f * y / h) * t, -1f)
        return Flight.quatOf(view).inverse().rotate(v).normalized()
    }

    /** A block with a foot on one side, so it looks different from every side. */
    private val mesh = Shape.BLOCK.mesh().let { a -> Mesh(a.positions + FloatArray(a.positions.size) { i -> a.positions[i] * (if (i % 3 == 0) 1.6f else 0.4f) + if (i % 3 == 0) 14f else 0f }) }

    @Test
    fun itStartsAsItsPictureAndEndsInItsPlace() {
        for (turned in listOf(Quat.IDENTITY, Quat.fromEulerDeg(0f, 0f, 70f), Quat.fromEulerDeg(90f, 20f, 0f))) {
            val o = PlateObject(1, "x", "x", Vec2(90f, 170f), rotation = turned)
            val plate = o.transform(mesh)
            for ((cx, cy) in listOf(540f to 1170f, 300f to 700f, 800f to 1500f)) {
                val side = 620f
                val f = Flight.fromPicture(mesh, turned, plate, cx, cy, side, view, eye, ray(cx, cy), 35f, h, (Vec3(128f, 128f, 10f) - eye).length())
                // Where MeshPicture puts each corner in a picture of that size, there.
                val toPicture = Mat4.lookAt(MeshPicture.VIEW_DIR, Vec3.ZERO, Vec3.Z)
                val box = mesh.transformedBounds(toPicture)
                val scale = side * (1 - 2 * MeshPicture.MARGIN) / max(box.size.x, box.size.y)
                val at = f.pressed(0f)!! * f.at(0f)
                for (i in 0 until mesh.triangleCount * 3) {
                    val p = Vec3(mesh.positions[i * 3], mesh.positions[i * 3 + 1], mesh.positions[i * 3 + 2])
                    val v = toPicture.transformPoint(p)
                    val wanted = cx + (v.x - box.center.x) * scale to cy - (v.y - box.center.y) * scale
                    val got = project(at.transformPoint(p))
                    // To within a hundredth of the picture: they can be swapped unseen.
                    assertTrue(abs(got.first - wanted.first) < side * 0.011f && abs(got.second - wanted.second) < side * 0.011f, "$turned: $got for $wanted")
                }
                val end = f.at(1f)
                for (k in 0 until 16) assertEquals(plate.m[k], end.m[k], 1e-3f)
            }
        }
    }

    @Test
    fun itNeverGoesThroughThePlate() {
        val plate = PlateObject(1, "x", "x", Vec2(128f, 128f)).transform(mesh)
        val flights = listOf(Flight.drop(mesh, plate), Flight.fromPicture(mesh, Quat.IDENTITY, plate, 540f, 700f, 600f, view, eye, ray(540f, 700f), 35f, h, 500f))
        for (f in flights) {
            var last = f.at(0f)
            var step0 = 0f
            for (k in 0..100) {
                val m = f.at(k / 100f)
                assertTrue(mesh.lowestZ(m) > -0.6f, "at $k: ${mesh.lowestZ(m)}")
                val step = (m.transformPoint(Vec3.ZERO) - last.transformPoint(Vec3.ZERO)).length()
                assertTrue(step < 30f, "no jump at $k: $step mm")
                // One movement: its speed never changes from one hundredth to the next by more than a little, start and stop too.
                assertTrue(abs(step - step0) < 1.2f, "a jolt at $k: $step after $step0 mm")
                step0 = step
                last = m
            }
        }
    }
}
