package dev.skye.orcahandy.app.slicer.view

import dev.skye.orcahandy.core.slicer.scene.Mat4
import dev.skye.orcahandy.core.slicer.scene.Mesh
import dev.skye.orcahandy.core.slicer.scene.MeshPicture
import dev.skye.orcahandy.core.slicer.scene.PictureFrame
import dev.skye.orcahandy.core.slicer.scene.PicturePart
import dev.skye.orcahandy.core.slicer.scene.Shape
import dev.skye.orcahandy.core.slicer.scene.Vec3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.tan

/** The slicer's 3D view must start exactly as the model's picture. */
class CameraGlideTest {
    private val w = 1080f
    private val h = 2340f

    /** Two things of different heights, off the plate's middle. */
    private val parts = listOf(
        Shape.BLOCK.mesh(30f) to Mat4.translation(90f, 120f, 15f),
        Shape.CONE.mesh(22f) to Mat4.translation(130f, 150f, 11f),
    )
    private val frame = PictureFrame.of(parts)!!
    private val rest = OrbitCamera(target = frame.anchor, azimuth = frame.side.azimuth, elevation = frame.side.elevation, distance = 380f, centreY = 0.3f)

    @Test
    fun itStartsAsThePicture() {
        val side = 900
        val x = 540f
        val y = 700f
        val camera = CameraGlide(frame, x, y, frame.scale(side.toFloat())).at(rest, w, h, 0f)
        // The picture itself, and every corner of the models as the 3D view has it: none outside what's drawn, and the same box.
        val picture = MeshPicture.render(parts.map { (m, t) -> PicturePart(m, t, 0xFF00AE42.toInt()) }, side)
        val drawn = picture.indices.filter { picture[it] ushr 24 > 128 }
        val box = floatArrayOf(drawn.minOf { it % side } + 0f, drawn.minOf { it / side } + 0f, drawn.maxOf { it % side } + 1f, drawn.maxOf { it / side } + 1f)
        val seen = parts.flatMap { (m, t) -> corners(m).map { camera.project(t.transformPoint(it), w, h)!! } }.map { (a, b) -> a - x + side / 2f to b - y + side / 2f }
        assertEquals(box[0], seen.minOf { it.first }, 4f)
        assertEquals(box[1], seen.minOf { it.second }, 4f)
        assertEquals(box[2], seen.maxOf { it.first }, 4f)
        assertEquals(box[3], seen.maxOf { it.second }, 4f)
        // Not only the box: the cone's tip is where the picture's highest bright pixel of it is.
        val tip = camera.project(Mat4.translation(130f, 150f, 11f).transformPoint(Vec3(0f, 0f, 0f).let { _ -> corners(parts[1].first).maxBy { it.z } }), w, h)!!
        val px = (tip.first - x + side / 2f).toInt()
        val py = (tip.second - y + side / 2f).toInt()
        assertTrue("the tip is drawn there", (-6..6).any { dy -> (-6..6).any { dx -> picture[(py + dy) * side + px + dx] ushr 24 > 128 } })
        assertTrue("and nothing a little over it", picture[(py - 14) * side + px] ushr 24 == 0)
    }

    @Test
    fun itEndsAtRestWithoutAJolt() {
        val glide = CameraGlide(frame, 540f, 700f, frame.scale(900f))
        assertEquals(rest, glide.at(rest, w, h, CameraGlide.SECONDS))
        var last = glide.at(rest, w, h, 0f).project(frame.anchor, w, h)!!
        assertEquals(540f, last.first, 1f); assertEquals(700f, last.second, 1f)
        var step = 0f
        for (k in 1..120) {
            val at = glide.at(rest, w, h, CameraGlide.SECONDS * k / 120f).project(frame.anchor, w, h)!!
            val now = kotlin.math.hypot(at.first - last.first, at.second - last.second)
            assertTrue("a jolt at $k: $now after $step px", abs(now - step) < 2.5f)
            step = now; last = at
        }
        assertEquals(h / 2f * (1f - 0.3f), last.second, 1f)
    }

    private fun corners(m: Mesh) = (0 until m.triangleCount * 3).map { Vec3(m.positions[it * 3], m.positions[it * 3 + 1], m.positions[it * 3 + 2]) }
}
