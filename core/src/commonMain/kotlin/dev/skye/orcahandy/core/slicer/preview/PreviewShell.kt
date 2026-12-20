package dev.skye.orcahandy.core.slicer.preview

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.sqrt

/**
 * Which of a sliced plate's lines can be seen from outside at all: on a Benchy scaled to 400 %, 283,000 of 785,000. The
 * rest is infill and walls behind walls, and drawing it took most of the time.
 *
 * Every layer is painted on a fine grid (sparse infill left out: it keeps nothing from being seen). What's empty is joined up
 * through all the layers, and what reaches the plate's rim is the air outside; cracks between lines are sealed first, or the
 * air would leak into the print through them. A line is seen when that air touches it. Against a picture of every line from
 * eight sides this left 0.03 % of the pixels different (0.06 % on a 100 % Benchy).
 */
internal class PreviewShell private constructor(private val p: Preview, private val cell: Float, private val lowX: Float, private val lowY: Float, private val w: Int, private val h: Int) {
    private val words = (w + 63) / 64
    private val layers = p.layers

    /**
     * The empty stretches of each row of layers [first] until [end], as from shl 16 or to, and which of them belong together.
     * Number 0 is the outside. [rowAt]: where each row's begin.
     */
    private class Air(val first: Int, val end: Int, h: Int, size: Int) {
        var runs = IntArray(size)
        var parent = IntArray(size)
        var count = 1
        val rowAt = IntArray((end - first) * h + 1)

        fun root(of: Int): Int {
            var a = of
            while (parent[a] != a) { parent[a] = parent[parent[a]]; a = parent[a] }
            return a
        }

        fun join(a: Int, b: Int) {
            val x = root(a)
            val y = root(b)
            if (x < y) parent[y] = x else if (y < x) parent[x] = y
        }

        /** Joins the stretches of two rows that lie over each other. */
        fun touch(a: Int, aEnd: Int, b: Int, bEnd: Int) {
            var i = a
            var j = b
            while (i < aEnd && j < bEnd) {
                val x = runs[i]
                val y = runs[j]
                val xEnd = x and 0xFFFF
                val yEnd = y and 0xFFFF
                if ((x ushr 16) < yEnd && (y ushr 16) < xEnd) join(i, j)
                if (xEnd < yEnd) i++ else j++
            }
        }
    }

    /** Layer [l] onto [g]: a bit for every cell whose middle a line covers. */
    private fun paint(l: Int, g: LongArray) {
        g.fill(0L)
        if (l < 0 || l >= layers.size) return
        val layer = layers[l]
        for (i in maxOf(layer.firstMove, 1) until layer.firstMove + layer.moveCount) {
            if (p.type[i].toInt() != PreviewMoveTypes.EXTRUDE || p.role[i].toInt() == SPARSE) continue
            val ax = (p.xyz[i * 3 - 3] - lowX) / cell
            val ay = (p.xyz[i * 3 - 2] - lowY) / cell
            val bx = (p.xyz[i * 3] - lowX) / cell
            val by = (p.xyz[i * 3 + 1] - lowY) / cell
            val r = p.widthOf(i) / 2 / cell
            val dx = bx - ax
            val dy = by - ay
            val len = sqrt(dx * dx + dy * dy)
            val nx = if (len > 1e-4f) -dy / len * r else 0f
            val ny = if (len > 1e-4f) dx / len * r else 0f
            for (y in maxOf(0, floor(minOf(ay, by) - r).toInt())..minOf(h - 1, ceil(maxOf(ay, by) + r).toInt())) {
                val cy = y + 0.5f
                var left = Float.MAX_VALUE
                var right = -Float.MAX_VALUE
                // The round ends, then the four sides between them.
                val da = r * r - (cy - ay) * (cy - ay)
                if (da >= 0) { val d = sqrt(da); left = ax - d; right = ax + d }
                val db = r * r - (cy - by) * (cy - by)
                if (db >= 0) { val d = sqrt(db); if (bx - d < left) left = bx - d; if (bx + d > right) right = bx + d }
                if (len > 1e-4f) {
                    for (k in 0 until 4) {
                        val x0: Float; val y0: Float; val x1: Float; val y1: Float
                        when (k) {
                            0 -> { x0 = ax + nx; y0 = ay + ny; x1 = bx + nx; y1 = by + ny }
                            1 -> { x0 = bx + nx; y0 = by + ny; x1 = bx - nx; y1 = by - ny }
                            2 -> { x0 = bx - nx; y0 = by - ny; x1 = ax - nx; y1 = ay - ny }
                            else -> { x0 = ax - nx; y0 = ay - ny; x1 = ax + nx; y1 = ay + ny }
                        }
                        if ((y0 <= cy) != (y1 <= cy)) {
                            val x = x0 + (cy - y0) / (y1 - y0) * (x1 - x0)
                            if (x < left) left = x
                            if (x > right) right = x
                        }
                    }
                }
                if (right < left) continue
                val from = maxOf(0, ceil(left - 0.5f).toInt())
                val to = minOf(w - 1, floor(right - 0.5f).toInt())
                if (to < from) continue
                set(g, y, from, to)
            }
        }
    }

    /** Cells [from] to [to] of row [y]. */
    private fun set(g: LongArray, y: Int, from: Int, to: Int) {
        val a = y * words + (from shr 6)
        val b = y * words + (to shr 6)
        val first = -1L shl (from and 63)
        val last = -1L ushr (63 - (to and 63))
        if (a == b) { g[a] = g[a] or (first and last); return }
        g[a] = g[a] or first
        for (k in a + 1 until b) g[k] = -1L
        g[b] = g[b] or last
    }

    /** Everything on [g] a cell wider all round, into [out]. */
    private fun widen(g: LongArray, row: LongArray, out: LongArray) {
        for (y in 0 until h) for (k in 0 until words) {
            val at = y * words + k
            val q = g[at]
            row[at] = q or (q shl 1) or (q ushr 1) or (if (k > 0) g[at - 1] ushr 63 else 0L) or (if (k < words - 1) g[at + 1] shl 63 else 0L)
        }
        for (y in 0 until h) for (k in 0 until words) {
            val at = y * words + k
            out[at] = row[at] or (if (y > 0) row[at - words] else 0L) or (if (y < h - 1) row[at + words] else 0L)
        }
    }

    /** The air of layers [first] until [end] by themselves; null when there's too much of it to keep. */
    private fun airOf(first: Int, end: Int): Air? {
        val air = Air(first, end, h, 1 shl 16)
        val painted = LongArray(words * h)
        val row = LongArray(words * h)
        val g = LongArray(words * h)
        for (l in first until end) {
            paint(l, painted)
            widen(painted, row, g)
            for (y in 0 until h) {
                val at = air.count
                val k = (l - first) * h + y
                air.rowAt[k] = at
                var x = next(g, y, 0, 0L)
                while (x < w) {
                    val from = x
                    x = next(g, y, x, -1L)
                    val n = air.count
                    if (n == air.runs.size) {
                        if (n > MOST_RUNS) return null
                        air.runs = air.runs.copyOf(n * 2)
                        air.parent = air.parent.copyOf(n * 2)
                    }
                    air.runs[n] = (from shl 16) or x
                    air.parent[n] = n
                    // The rim, and over the last layer and under the first there's nothing but air.
                    if (from == 0 || x == w || y == 0 || y == h - 1 || l == 0 || l == layers.lastIndex) air.join(0, n)
                    air.count = n + 1
                    if (x < w) x = next(g, y, x, 0L)
                }
                if (y > 0) air.touch(air.rowAt[k - 1], at, at, air.count)
                if (l > first) air.touch(air.rowAt[k - h], air.rowAt[k - h + 1], at, air.count)
            }
        }
        air.rowAt[air.rowAt.lastIndex] = air.count
        return air
    }

    /** The pieces' air as one, and every stretch's own answer: its parent is 0 when it's the outside's. */
    private fun together(pieces: List<Air>): Air? {
        val size = pieces.sumOf { it.count.toLong() - 1 } + 1
        if (size > MOST_RUNS) return null
        val all = Air(0, layers.size, h, size.toInt())
        for (piece in pieces) {
            val shift = all.count - 1
            piece.runs.copyInto(all.runs, all.count, 1, piece.count)
            for (i in 1 until piece.count) all.parent[i + shift] = piece.parent[i].let { if (it == 0) 0 else it + shift }
            for (k in 0 until (piece.end - piece.first) * h) all.rowAt[piece.first * h + k] = piece.rowAt[k] + shift
            all.count += piece.count - 1
        }
        all.rowAt[all.rowAt.lastIndex] = all.count
        for (piece in pieces) if (piece.first > 0) for (y in 0 until h) {
            val k = piece.first * h + y
            all.touch(all.rowAt[k - h], all.rowAt[k - h + 1], all.rowAt[k], all.rowAt[k + 1])
        }
        // Parents always come first, so one pass does it.
        for (i in 1 until all.count) if (all.parent[all.parent[i]] == 0) all.parent[i] = 0
        return all
    }

    /** The first cell from [x] on in row [y] that is set, or empty when [not] is 0; [w] when there's none. */
    private fun next(g: LongArray, y: Int, x: Int, not: Long): Int {
        val flip = not.inv() // looking for empty cells: turned round
        var k = x shr 6
        var v = (g[y * words + k] xor flip) ushr (x and 63)
        var at = x
        while (v == 0L) {
            if (++k >= words) return w
            at = k shl 6
            v = g[y * words + k] xor flip
        }
        return minOf(w, at + v.countTrailingZeroBits())
    }

    /**
     * Where a line next to layer [l], or in it, is open to the outside: the empty cells with the air outside on them or a few
     * cells off (the sealing has covered what's right beside a line).
     */
    private fun openings(l: Int, air: Air, solid: LongArray, spare: LongArray, out: LongArray) {
        if (l < 0 || l >= layers.size) { out.fill(-1L); return }
        paint(l, solid)
        out.fill(0L)
        for (y in 0 until h) for (i in air.rowAt[l * h + y] until air.rowAt[l * h + y + 1]) {
            if (air.parent[i] == 0) set(out, y, air.runs[i] ushr 16, (air.runs[i] and 0xFFFF) - 1)
        }
        repeat(REACH) { widen(out, spare, out) }
        for (k in out.indices) out[k] = out[k] and solid[k].inv()
    }

    private fun judge(from: Int, to: Int, air: Air, seen: BooleanArray) {
        val solid = LongArray(words * h)
        val spare = LongArray(words * h)
        var below = LongArray(words * h)
        var here = LongArray(words * h)
        var above = LongArray(words * h)
        openings(from - 1, air, solid, spare, below)
        openings(from, air, solid, spare, here)
        for (l in from until to) {
            openings(l + 1, air, solid, spare, above)
            val layer = layers[l]
            for (i in maxOf(layer.firstMove, 1) until layer.firstMove + layer.moveCount) {
                if (p.type[i].toInt() == PreviewMoveTypes.EXTRUDE) seen[i] = seen(i, below, here, above)
            }
            val last = below
            below = here; here = above; above = last
        }
    }

    private fun bit(g: LongArray, x: Float, y: Float) = (g[y.toInt() * words + (x.toInt() shr 6)] ushr (x.toInt() and 63)) and 1L != 0L

    private fun seen(i: Int, below: LongArray, here: LongArray, above: LongArray): Boolean {
        // An outer wall, a top, a bottom or a support is there to be seen. Infill, inner walls and gap fill only where they're open.
        val role = p.role[i].toInt()
        if (role != 1 && role != SPARSE && role != 5 && role != 9 && role != 16) return true
        val ax = (p.xyz[i * 3 - 3] - lowX) / cell
        val ay = (p.xyz[i * 3 - 2] - lowY) / cell
        val dx = (p.xyz[i * 3] - lowX) / cell - ax
        val dy = (p.xyz[i * 3 + 1] - lowY) / cell - ay
        val r = p.widthOf(i) / 2 / cell
        val len = sqrt(dx * dx + dy * dy)
        val nx = if (len > 1e-4f) -dy / len else 0f
        val ny = if (len > 1e-4f) dx / len else 1f
        val steps = maxOf(1, ceil(len / 2f).toInt())
        val edge = r * 0.8f
        val side = r + 1f
        for (s in 0..steps) {
            val x = ax + dx * s / steps
            val y = ay + dy * s / steps
            if (bit(above, x, y) || bit(below, x, y)) return true
            if (bit(above, x + nx * edge, y + ny * edge) || bit(below, x + nx * edge, y + ny * edge)) return true
            if (bit(above, x - nx * edge, y - ny * edge) || bit(below, x - nx * edge, y - ny * edge)) return true
            if (bit(here, x + nx * side, y + ny * side) || bit(here, x - nx * side, y - ny * side)) return true
        }
        return false
    }

    companion object {
        private const val SPARSE = 4
        private const val MOST_RUNS = 12_000_000
        /** How many cells from a line the air may be: one for the sealing, and the width of a step. */
        private const val REACH = 3

        /** For each move whether it's a line that can be seen; null when the plate is too much for it, and everything is drawn. */
        suspend fun of(p: Preview): BooleanArray? = coroutineScope {
            var lowX = Float.MAX_VALUE; var lowY = Float.MAX_VALUE; var highX = -Float.MAX_VALUE; var highY = -Float.MAX_VALUE
            var widths = 0.0
            var n = 0
            for (i in 1 until p.moveCount) if (p.isExtrusion(i)) {
                for (e in i - 1..i) {
                    val x = p.xyz[e * 3]; val y = p.xyz[e * 3 + 1]
                    if (x < lowX) lowX = x
                    if (x > highX) highX = x
                    if (y < lowY) lowY = y
                    if (y > highY) highY = y
                }
                widths += p.widthOf(i)
                n++
            }
            if (n == 0 || !(highX - lowX < 2000f && highY - lowY < 2000f)) return@coroutineScope null
            // Just under half a line wide, 0.2 mm for a 0.4 mm nozzle; wider when that would be too many cells.
            var cell = (widths / n * 0.45).toFloat().coerceIn(0.1f, 0.4f)
            while ((highX - lowX + 4) / cell * ((highY - lowY + 4) / cell) / 64 * p.layers.size > 80e6f) cell *= 1.2f
            val rim = 2f + 5 * cell
            val shell = PreviewShell(
                p, cell, lowX - rim, lowY - rim, ((highX - lowX + 2 * rim) / cell).toInt() + 1, ((highY - lowY + 2 * rim) / cell).toInt() + 1,
            )
            if (shell.w > 0xFFFF) return@coroutineScope null
            // In pieces with about as many moves each, more of them than there are fast cores: a slow one then holds up little.
            fun pieces(n: Int): List<IntRange> {
                val cuts = (0..n).map { k -> if (k == n) p.layers.size else p.layers.indexOfFirst { it.firstMove >= p.moveCount.toLong() * k / n }.coerceAtLeast(0) }
                return (0 until n).filter { cuts[it] < cuts[it + 1] }.map { cuts[it] until cuts[it + 1] }
            }
            val parts = pieces(8).map { part -> async(Dispatchers.Default) { shell.airOf(part.first, part.last + 1) } }.awaitAll()
            val air = shell.together(parts.map { it ?: return@coroutineScope null }) ?: return@coroutineScope null
            ensureActive()
            val seen = BooleanArray(p.moveCount)
            pieces(16).map { part -> async(Dispatchers.Default) { shell.judge(part.first, part.last + 1, air, seen) } }.awaitAll()
            seen
        }
    }
}
