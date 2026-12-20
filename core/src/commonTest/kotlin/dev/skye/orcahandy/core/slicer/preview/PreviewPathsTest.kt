package dev.skye.orcahandy.core.slicer.preview

import dev.skye.orcahandy.core.slicer.preview.PreviewPaths.Companion.ROLE
import dev.skye.orcahandy.core.slicer.preview.PreviewPaths.Companion.SHORTS
import dev.skye.orcahandy.core.slicer.preview.PreviewPaths.Lines
import dev.skye.orcahandy.core.slicer.scene.Mat4
import dev.skye.orcahandy.core.slicer.scene.Vec3
import kotlinx.coroutines.runBlocking
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PreviewPathsTest {
    private val wall = 2
    private val top = 6

    /** [layers] layers of [lines] walls each, 0.2 mm high; a top surface line on the layers [flat] says; [heights] for another order. */
    private fun slice(layers: Int, lines: Int, flat: Set<Int> = emptySet(), heights: (Int) -> Float = { 0.2f * (it + 1) }): Preview {
        val list = ArrayList<PreviewLayer>()
        val type = ArrayList<Byte>(); val role = ArrayList<Byte>(); val xyz = ArrayList<Float>()
        fun move(t: Int, r: Int, x: Float, y: Float, z: Float) { type += t.toByte(); role += r.toByte(); xyz += x; xyz += y; xyz += z }
        for (l in 0 until layers) {
            val first = type.size
            val z = heights(l)
            move(PreviewMoveTypes.TRAVEL, 0, 10f, 10f, z)
            for (i in 0 until lines) move(PreviewMoveTypes.EXTRUDE, wall, 10f + (i % 2) * 100f, 10f + i * 0.05f, z)
            if (l in flat) move(PreviewMoveTypes.EXTRUDE, top, 60f, 60f, z)
            list += PreviewLayer(z, first, type.size - first)
        }
        val n = type.size
        return Preview(
            list, 1, type.toByteArray(), role.toByteArray(), ByteArray(n), ByteArray(n), xyz.toFloatArray(),
            FloatArray(n) { 0.42f }, FloatArray(n) { 0.2f }, FloatArray(n), FloatArray(n),
        )
    }

    private class Line(val from: Vec3, val to: Vec3, val width: Float, val height: Float, val role: Int)

    /** A line as the shader reads it back. */
    private fun PreviewPaths.read(set: ShortArray, i: Int): Line {
        fun u(k: Int) = (set[i * SHORTS + k].toInt() and 0xFFFF)
        fun place(k: Int) = Vec3(min.x + u(k) / 65535f * size.x, min.y + u(k + 1) / 65535f * size.y, min.z + u(k + 2) / 65535f * size.z)
        val tag = u(7)
        return Line(place(0), place(4), u(3) / 65535f * PreviewPaths.WIDEST, (tag % ROLE) / PreviewPaths.HEIGHT, tag / ROLE)
    }

    private val everything = 0..100_000

    private fun PreviewPaths.drawn(plan: List<PreviewPaths.Draw>, split: PreviewPaths.Split?, all: ShortArray = lines) = plan.flatMap { d ->
        val set = when (d.set) { Lines.ALL -> all; Lines.SHELL -> split!!.shell.lines; Lines.INSIDE -> split!!.inside.lines }
        (d.from until d.to).map { read(set, it) }
    }

    @Test
    fun aLineKeepsItsPlaceSizeAndRole() {
        val p = slice(40, 50)
        val paths = PreviewPaths.of(p)
        assertEquals(40 * 50, paths.lineCount)
        assertEquals(39, paths.travelCount, "the first move has nowhere to come from")
        var line = 0
        for (i in 1 until p.moveCount) if (p.isExtrusion(i)) {
            val l = paths.read(paths.lines, line++)
            for ((got, at) in listOf(l.from to i - 1, l.to to i)) {
                assertTrue(abs(got.x - p.xyz[at * 3]) < 0.005f && abs(got.y - p.xyz[at * 3 + 1]) < 0.005f && abs(got.z - p.xyz[at * 3 + 2]) < 0.005f, "line $i at $got")
            }
            assertEquals(0.42f, l.width, 0.001f)
            assertEquals(0.2f, l.height, 0.0011f)
            assertEquals(wall, l.role)
        }
        assertEquals(PreviewPaths.TRAVEL, paths.read(paths.travels, 0).role)
    }

    @Test
    fun aSmallSliceIsDrawnAsItIs() = runBlocking<Unit> {
        val p = slice(40, 50)
        val paths = PreviewPaths.of(p)
        assertNull(paths.split(p))
        assertEquals(listOf(PreviewPaths.Draw(Lines.ALL, 0, 2000)), paths.plan(0, 39, p.moveCount, everything, null, true))
        assertEquals(listOf(PreviewPaths.Draw(Lines.ALL, 500, 520)), paths.plan(10, 10, p.layers[10].firstMove + 21, everything, null, false))
        assertEquals(listOf(PreviewPaths.Draw(Lines.ALL, 1000, 1500)), paths.plan(0, 39, p.moveCount, 20..29, null, false), "only what's on the screen")
    }

    /** A box of 60 mm with two walls and infill 2 mm apart, closed at the top and the bottom, or [open] at the top. */
    private fun box(open: Boolean): Preview {
        val type = ArrayList<Byte>(); val role = ArrayList<Byte>(); val xyz = ArrayList<Float>(); val layers = ArrayList<PreviewLayer>()
        fun move(t: Int, r: Int, x: Float, y: Float, z: Float) { type += t.toByte(); role += r.toByte(); xyz += x; xyz += y; xyz += z }
        for (l in 0 until 300) {
            val first = type.size
            val z = 0.2f * (l + 1)
            fun ring(r: Int, at: Float) {
                val a = 50f + at; val b = 110f - at
                move(PreviewMoveTypes.TRAVEL, 0, a, a, z)
                for ((x, y) in listOf(b to a, b to b, a to b, a to a)) {
                    // In short pieces, as round things are.
                    val from = xyz.size - 3
                    val x0 = xyz[from]; val y0 = xyz[from + 1]
                    for (k in 1..60) move(PreviewMoveTypes.EXTRUDE, r, x0 + (x - x0) * k / 60, y0 + (y - y0) * k / 60, z)
                }
            }
            ring(2, 0f); ring(1, 0.4f)
            val solid = l < 4 || (!open && l >= 296)
            val r = if (l == 0) 15 else if (l == 299) 6 else if (solid) 5 else 4
            var y = 50.8f
            while (y < 109.3f) {
                move(PreviewMoveTypes.TRAVEL, 0, 50.8f, y, z)
                move(PreviewMoveTypes.EXTRUDE, r, 109.2f, y, z)
                y += if (solid) 0.4f else 2f
            }
            layers += PreviewLayer(z, first, type.size - first)
        }
        val n = type.size
        return Preview(layers, 1, type.toByteArray(), role.toByteArray(), ByteArray(n), ByteArray(n), xyz.toFloatArray(), FloatArray(n) { 0.45f }, FloatArray(n) { 0.2f }, FloatArray(n), FloatArray(n))
    }

    private fun Preview.count(role: Int) = (0 until moveCount).count { isExtrusion(it) && roleOf(it) == role }

    @Test
    fun aClosedBoxIsItsShell() = runBlocking<Unit> {
        val p = box(open = false)
        val paths = PreviewPaths.of(p)
        val all = paths.lines
        val split = paths.split(p)!!
        for (moving in listOf(false, true)) {
            val lines = paths.drawn(paths.plan(0, 299, p.moveCount, everything, split, moving), split)
            fun drawn(role: Int) = lines.count { it.role == role }
            assertEquals(p.count(2), drawn(2), "every outer wall")
            assertEquals(p.count(6), drawn(6), "the top")
            assertEquals(p.count(15), drawn(15), "the bottom")
            assertEquals(0, drawn(4), "no infill: it's inside")
            assertEquals(0, drawn(5), "nothing of the solid layers behind the top")
            assertTrue(drawn(1) <= 480, "inner walls only at the very top and bottom, not ${drawn(1)}")
        }
        // Cut open and still: every line up to there. Turned: the layers at the cut whole, of those deeper a part, and all of the outside.
        val still = paths.plan(0, 200, p.layers[201].firstMove, everything, split, false)
        assertEquals(listOf(PreviewPaths.Draw(Lines.ALL, 0, paths.plan(0, 200, p.layers[201].firstMove, everything, null, false).single().to)), still)
        val turned = paths.drawn(paths.plan(0, 200, p.layers[201].firstMove, everything, split, true), split, all)
        assertEquals(201 * 240, turned.count { it.role == 2 })
        assertTrue(turned.size < still.single().to * 0.75, "${turned.size} of ${still.single().to}")
        for (l in 177..200) assertEquals(30, turned.count { it.role == 4 && abs(it.to.z - 0.2f * (l + 1)) < 0.003f && it.height < 0.201f }, "layer $l")
        val heights = turned.filter { it.role == 4 && it.from.y < 51f }.map { (it.to.z - it.height) to it.to.z }.sortedBy { it.first }
        var reached = heights.first().second
        for ((low, high) in heights) { assertTrue(low <= reached + 0.005f, "a gap in the infill at $reached"); reached = maxOf(reached, high) }
        assertEquals(0.2f * 201, reached, 0.005f)
        assertTrue(turned.none { it.to.z > 0.2f * 201 + 0.005f })
    }

    @Test
    fun infillWithNoTopOverItIsSeen() = runBlocking<Unit> {
        val p = box(open = true)
        val paths = PreviewPaths.of(p)
        val split = paths.split(p)!!
        val lines = paths.drawn(listOf(PreviewPaths.Draw(Lines.SHELL, 0, split.shell.from.last())), split)
        assertEquals(p.count(4), lines.count { it.role == 4 }, "looked into from above, all of it")
        assertTrue(lines.count { it.role == 1 } >= 296 * 240, "and the walls round it, but in the solid bottom")
    }

    @Test
    fun itStillPlansOnceTheGpuHasTheLines() = runBlocking<Unit> {
        val p = box(open = false)
        val paths = PreviewPaths.of(p)
        val split = paths.split(p)
        val before = paths.plan(0, 299, p.moveCount, everything, split, true)
        val count = paths.lineCount
        paths.handedOver()
        assertEquals(before, paths.plan(0, 299, p.moveCount, everything, split, true))
        assertEquals(count, paths.lineCount)
        assertTrue(paths.lines.isEmpty() && paths.travels.isEmpty())
    }

    @Test
    fun layersOffTheScreenAreLeftOut() {
        val p = slice(240, 700)
        val paths = PreviewPaths.of(p)
        fun seen(eye: Vec3, target: Vec3) = paths.visibleLayers(Mat4.perspective(35f, 0.46f, 1f, 4000f) * Mat4.lookAt(eye, target, Vec3(0f, 0f, 1f)))
        assertEquals(0..239, seen(Vec3(60f, -600f, 100f), Vec3(60f, 30f, 24f)))
        val near = seen(Vec3(60f, -20f, 40f), Vec3(60f, 10f, 40f))!!
        assertTrue(near.first > 60 && near.last == 239, "close to the upper part: $near")
        assertNull(seen(Vec3(60f, -600f, 100f), Vec3(60f, -900f, 100f)), "looking away from it")
    }
}
