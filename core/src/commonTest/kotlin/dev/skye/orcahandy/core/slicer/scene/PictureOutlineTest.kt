package dev.skye.orcahandy.core.slicer.scene

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame

/**
 * A file sliced elsewhere brings its own picture, taken from another side than this app's, and one model faded into
 * another lying a different way. (Checked by hand against 14 real files: 13 are Orca's view to within half a percent, and
 * one really shows another arrangement.)
 */
class PictureOutlineTest {
    /** Long and low with a tower at one end: it looks different from every side. */
    private val things = listOf(
        Shape.BLOCK.mesh(20f) to (Mat4.translation(100f, 120f, 10f) * Mat4.scale(4f, 1f, 1f)),
        Shape.BLOCK.mesh(20f) to (Mat4.translation(130f, 120f, 40f) * Mat4.scale(1f, 1f, 3f)),
    )

    /** What a picture of [things] from [side] has in it, at [k] pixels to a mm with its middle at ([mx], [my]). */
    private fun picture(side: PictureSide, k: Float, mx: Float, my: Float, size: Int = 400): IntArray {
        val frame = PictureFrame.of(things, side)!!
        val out = IntArray(size * size)
        for ((mesh, at) in things) for (t in 0 until mesh.triangleCount) {
            val c = (0..2).map { at.transformPoint(Vec3(mesh.positions[t * 9 + it * 3], mesh.positions[t * 9 + it * 3 + 1], mesh.positions[t * 9 + it * 3 + 2])) - frame.anchor }
            val xy = c.map { Vec2(it.dot(side.right) * k + mx, my - it.dot(side.up) * k) }
            for (y in 0 until size) for (x in 0 until size) {
                val p = Vec2(x + 0.5f, y + 0.5f)
                fun s(a: Vec2, b: Vec2) = (b.x - a.x) * (p.y - a.y) - (b.y - a.y) * (p.x - a.x)
                val d = listOf(s(xy[0], xy[1]), s(xy[1], xy[2]), s(xy[2], xy[0]))
                if (d.all { it >= 0f } || d.all { it <= 0f }) out[y * size + x] = 0xFF808080.toInt()
            }
        }
        return out
    }

    @Test
    fun itTellsFromWhichSideAPictureIs() {
        for (side in listOf(PictureSide.OURS, PictureSide.ORCA)) {
            val outline = assertNotNull(PictureOutline.of(picture(side, 2.5f, 190f, 215f), 400, 400))
            val found = assertNotNull(outline.match(things))
            assertSame(side, found.side)
            // And where in the picture it is, and how big.
            assertEquals(190f, (outline.left + outline.right) / 2, 1f)
            assertEquals(215f, (outline.top + outline.bottom) / 2, 1f)
            assertEquals(2.5f, found.scale(outline.width, outline.height), 0.03f)
        }
    }

    @Test
    fun aPictureOfSomethingElseIsNone() {
        val outline = assertNotNull(PictureOutline.of(picture(PictureSide.ORCA, 2.5f, 200f, 200f), 400, 400))
        assertNull(outline.match(listOf(Shape.BLOCK.mesh(20f) to Mat4.translation(100f, 100f, 10f))))
        // A photo, with nothing clear round what's in it; and an empty one.
        assertNull(PictureOutline.of(IntArray(100 * 100) { 0xFF405060.toInt() }, 100, 100))
        assertNull(PictureOutline.of(IntArray(100 * 100), 100, 100))
    }

    @Test
    fun theSidesAreTheCamerasOwn() {
        for (side in listOf(PictureSide.OURS, PictureSide.ORCA)) {
            assertEquals(0f, side.right.dot(side.up), 1e-5f)
            assertEquals(0f, abs((side.right.cross(side.up) - side.back).length()), 1e-5f)
        }
        assertEquals(0f, (PictureSide.OURS.back - MeshPicture.VIEW_DIR).length(), 1e-4f)
    }
}
