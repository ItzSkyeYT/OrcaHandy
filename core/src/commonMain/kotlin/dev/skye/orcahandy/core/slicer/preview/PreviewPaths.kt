package dev.skye.orcahandy.core.slicer.preview

import dev.skye.orcahandy.core.slicer.scene.Mat4
import dev.skye.orcahandy.core.slicer.scene.Vec3
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlin.math.roundToInt

/**
 * A sliced plate's lines as the GPU takes them, 16 bytes each ([SHORTS] of two): from x, y, z and its width, to x, y, z
 * and its role with its height. Places are in 65,535ths of the plate's box ([min], [size]: 4 µm on a 256 mm plate).
 *
 * A big slice has a million of them (enough for a fast phone to lag while turning it, and an older one to manage only a
 * couple of frames a second), and two thirds can't be seen from anywhere: [split] sorts those out ([PreviewShell]). Then
 * only the [Split.shell] is drawn, whether it's being turned or not, so the picture never changes under the finger.
 * (Drawing every few layers, thicker, while it turned showed the infill inside on a gentle slope.)
 */
class PreviewPaths private constructor(
    private val layers: List<PreviewLayer>,
    val min: Vec3,
    val size: Vec3,
    /** Every line printed, in order. */
    lines: ShortArray,
    travels: ShortArray,
    private val lineMarks: Marks,
    private val travelMarks: Marks,
) {
    /** How many moves of one [kind] come before a move: written down every [STRIDE] moves, the rest counted from there. */
    class Marks(private val type: ByteArray, count: Int, private val kind: Byte) {
        private val marks = IntArray(count / STRIDE + 1)
        val total: Int

        init {
            var n = 0
            for (i in 0 until count) {
                if (i % STRIDE == 0) marks[i / STRIDE] = n
                // The first move has nowhere to come from.
                if (i > 0 && type[i] == kind) n++
            }
            if (count % STRIDE == 0) marks[count / STRIDE] = n
            total = n
        }

        operator fun get(move: Int): Int {
            var n = marks[move / STRIDE]
            for (i in maxOf(move / STRIDE * STRIDE, 1) until move) if (type[i] == kind) n++
            return n
        }

        private companion object { const val STRIDE = 1024 }
    }

    /** Lines by layer: layer l's are [from] of l until [from] of l + 1. */
    class ByLayer(val lines: ShortArray, val from: IntArray)

    /** The lines that can be seen from outside, and every [STEP]th layer of the others, as thick as the ones it stands for. */
    class Split(val shell: ByLayer, val inside: ByLayer)

    enum class Lines { ALL, SHELL, INSIDE }

    /** Lines [from] until [to] of [set]. */
    data class Draw(val set: Lines, val from: Int, val to: Int)

    var lines = lines
        private set
    var travels = travels
        private set
    val lineCount: Int = lines.size / SHORTS
    val travelCount: Int = travels.size / SHORTS

    /** The GPU has the numbers now: the ones here go (30 MB on a big slice). Planning goes on without them. */
    fun handedOver() {
        lines = ShortArray(0)
        travels = ShortArray(0)
    }

    /** The travels of moves [firstMove] until [endMove]. */
    fun travelRange(firstMove: Int, endMove: Int) = travelMarks[firstMove]..<travelMarks[endMove]

    /**
     * What to draw for layers [first] to [last], the last one until move [endMove], when only the layers [inView] are on the
     * screen. [split]: the shell is known (and no kind of line is hidden: behind a hidden wall is what's inside).
     *
     * The whole print is its shell. Cut open by a slider it's every line; [moving], the layers near the cuts are whole and of
     * the inside of the deeper ones only a part is drawn, which is down between the infill.
     */
    fun plan(first: Int, last: Int, endMove: Int, inView: IntRange, split: Split?, moving: Boolean): List<Draw> {
        val low = maxOf(first, inView.first)
        val high = minOf(last, inView.last)
        if (high < low) return emptyList()
        val begin = lineMarks[layers[low].firstMove]
        val end = if (high < last) lineMarks[layers[high + 1].firstMove] else lineMarks[endMove]
        val all = listOf(Draw(Lines.ALL, begin, end)).filter { it.to > it.from }
        if (split == null || end - begin < SMALL) return all
        if (first == 0 && last == layers.lastIndex && lineMarks[endMove] == lineCount) {
            return listOf(Draw(Lines.SHELL, split.shell.from[low], split.shell.from[high + 1]))
        }
        if (!moving) return all
        val a = (maxOf(low, if (first == 0) 0 else first + EDGE) + STEP - 1) / STEP * STEP
        val b = minOf(high + 1, last + 1 - EDGE) / STEP * STEP
        if (b <= a) return all
        return listOf(
            Draw(Lines.ALL, begin, lineMarks[layers[a].firstMove]),
            Draw(Lines.SHELL, split.shell.from[a], split.shell.from[b]),
            Draw(Lines.INSIDE, split.inside.from[a], split.inside.from[b]),
            Draw(Lines.ALL, lineMarks[layers[b].firstMove], end),
        ).filter { it.to > it.from }
    }

    /** Sorts the lines of [p], the preview this was made of; null when there are few, or it's too much. Takes a second or so. */
    suspend fun split(p: Preview): Split? {
        if (lineCount < SMALL) return null
        val seen = p.seen ?: PreviewShell.of(p)?.also { p.seen = it } ?: return null
        // How much taller each layer's inside lines are to stand for the layers under it; -1: left out.
        val taller = FloatArray(layers.size)
        for (group in layers.indices step STEP) {
            val top = group + STEP - 1
            if (top > layers.lastIndex) break
            // Printed one object after the other the heights start again: those layers stay as they are.
            if ((group until top).any { layers[it + 1].z <= layers[it].z } || layers[top].z - layers[group].z > 3.4f) continue
            for (l in group until top) taller[l] = -1f
            taller[top] = layers[top].z - layers[group].z
        }
        return coroutineScope {
            val shell = async(Dispatchers.Default) { byLayer(p, { _, i -> seen[i] }, { 0f }) }
            val inside = async(Dispatchers.Default) { byLayer(p, { l, i -> !seen[i] && taller[l] >= 0f }, { taller[it] }) }
            Split(shell.await(), inside.await())
        }
    }

    private inline fun byLayer(p: Preview, kept: (Int, Int) -> Boolean, taller: (Int) -> Float): ByLayer {
        val from = IntArray(layers.size + 1)
        var count = 0
        for ((l, layer) in layers.withIndex()) {
            from[l] = count
            for (i in maxOf(layer.firstMove, 1) until layer.firstMove + layer.moveCount) if (p.isExtrusion(i) && kept(l, i)) count++
        }
        from[layers.size] = count
        val out = ShortArray(count * SHORTS)
        var at = 0
        for ((l, layer) in layers.withIndex()) for (i in maxOf(layer.firstMove, 1) until layer.firstMove + layer.moveCount) {
            if (p.isExtrusion(i) && kept(l, i)) put(out, at++, p, i, min, size, p.widthOf(i), p.heightOf(i) + taller(l), p.roleOf(i))
        }
        return ByLayer(out, from)
    }

    /** The layers that can be on the screen at all, seen through [viewProjection]; null when none is. */
    fun visibleLayers(viewProjection: Mat4): IntRange? {
        if (layers.isEmpty()) return null
        var first = -1
        var last = -1
        var at = 0
        while (at < layers.size) {
            val end = minOf(at + SLAB, layers.size) - 1
            var low = Float.MAX_VALUE
            var high = -Float.MAX_VALUE
            for (l in at..end) { low = minOf(low, layers[l].z); high = maxOf(high, layers[l].z) }
            if (inView(viewProjection.m, low - 2f, high + 0.5f)) {
                if (first < 0) first = at
                last = end
            }
            at = end + 1
        }
        return if (first < 0) null else first..last
    }

    /** Whether the plate's box between two heights is not wholly outside one of the view's six sides. */
    private fun inView(m: FloatArray, low: Float, high: Float): Boolean {
        val out = IntArray(6)
        for (corner in 0 until 8) {
            val x = if (corner and 1 == 0) min.x - 2f else min.x + size.x + 2f
            val y = if (corner and 2 == 0) min.y - 2f else min.y + size.y + 2f
            val z = if (corner and 4 == 0) low else high
            val cx = m[0] * x + m[4] * y + m[8] * z + m[12]
            val cy = m[1] * x + m[5] * y + m[9] * z + m[13]
            val cz = m[2] * x + m[6] * y + m[10] * z + m[14]
            val cw = m[3] * x + m[7] * y + m[11] * z + m[15]
            if (cx < -cw) out[0]++
            if (cx > cw) out[1]++
            if (cy < -cw) out[2]++
            if (cy > cw) out[3]++
            if (cz < -cw) out[4]++
            if (cz > cw) out[5]++
        }
        return out.none { it == 8 }
    }

    companion object {
        /** Two-byte numbers in a line. */
        const val SHORTS = 8
        /** A line's width is in 65,535ths of this, in mm. */
        const val WIDEST = 4f
        /** The last number is the role times this, plus the height in [HEIGHT]ths of a mm. */
        const val ROLE = 2048
        const val HEIGHT = 500f
        /** The role number travels go by. */
        const val TRAVEL = 31
        private const val TRAVEL_SIZE = 0.12f
        /** Of the inside, every how manyth layer is drawn while a cut print is turned. */
        const val STEP = 4
        /** How many layers at a cut are whole then: 5 mm down between the infill. */
        const val EDGE = 24
        /** Fewer lines than this are drawn as they are. */
        const val SMALL = 60_000
        private const val SLAB = 16

        fun of(p: Preview): PreviewPaths {
            val n = p.moveCount
            val xyz = p.xyz
            val lineMarks = Marks(p.type, n, PreviewMoveTypes.EXTRUDE.toByte())
            val travelMarks = Marks(p.type, n, PreviewMoveTypes.TRAVEL.toByte())
            val low = FloatArray(3) { Float.MAX_VALUE }
            val high = FloatArray(3) { -Float.MAX_VALUE }
            for (i in 1 until n) {
                val t = p.typeOf(i)
                if (t != PreviewMoveTypes.EXTRUDE && t != PreviewMoveTypes.TRAVEL) continue
                for (k in 0 until 6) {
                    val v = xyz[(i - 1) * 3 + k]
                    if (v < low[k % 3]) low[k % 3] = v
                    if (v > high[k % 3]) high[k % 3] = v
                }
            }
            if (lineMarks.total + travelMarks.total == 0) { low.fill(0f); high.fill(1f) }
            val min = Vec3(low[0], low[1], low[2])
            val size = Vec3(maxOf(high[0] - low[0], 0.001f), maxOf(high[1] - low[1], 0.001f), maxOf(high[2] - low[2], 0.001f))
            val printed = ShortArray(lineMarks.total * SHORTS)
            val travelled = ShortArray(travelMarks.total * SHORTS)
            var line = 0
            var travel = 0
            for (i in 1 until n) when (p.typeOf(i)) {
                PreviewMoveTypes.EXTRUDE -> put(printed, line++, p, i, min, size, p.widthOf(i), p.heightOf(i), p.roleOf(i))
                PreviewMoveTypes.TRAVEL -> put(travelled, travel++, p, i, min, size, TRAVEL_SIZE, TRAVEL_SIZE, TRAVEL)
                else -> Unit
            }
            return PreviewPaths(p.layers, min, size, printed, travelled, lineMarks, travelMarks)
        }

        private fun put(out: ShortArray, line: Int, p: Preview, move: Int, min: Vec3, size: Vec3, width: Float, height: Float, role: Int) {
            val xyz = p.xyz
            val o = line * SHORTS
            val a = (move - 1) * 3
            out[o] = part(xyz[a], min.x, size.x); out[o + 1] = part(xyz[a + 1], min.y, size.y); out[o + 2] = part(xyz[a + 2], min.z, size.z)
            out[o + 3] = part(width, 0f, WIDEST)
            out[o + 4] = part(xyz[a + 3], min.x, size.x); out[o + 5] = part(xyz[a + 4], min.y, size.y); out[o + 6] = part(xyz[a + 5], min.z, size.z)
            out[o + 7] = (role.coerceIn(0, TRAVEL) * ROLE + (height * HEIGHT).roundToInt().coerceIn(0, ROLE - 1)).toShort()
        }

        private fun part(v: Float, from: Float, size: Float): Short = ((v - from) / size * 65_535f).roundToInt().coerceIn(0, 65_535).toShort()
    }
}
