package dev.skye.orcahandy.core.slicer.scene

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * One thing to arrange: its outline relative to its position ([PlateObject.footprint] minus the
 * position), whether it must stay where it is ([fixed], at [position]), and its current position.
 * [height], [filament], [brim] and [tree] are what Orca's arrange knows of an object besides its outline (its height for
 * printing by object, its first filament for the order by layer, its arrange brim and tree supports for the spacing:
 * [ArrangeSpacing]).
 */
data class ArrangeItem(
    val id: Long,
    val footprint: List<Vec2>,
    val fixed: Boolean = false,
    val position: Vec2 = Vec2(0f, 0f),
    val height: Float = 0f,
    val filament: Int = 0,
    val brim: Float = ArrangeSpacing.BRIM_PLAIN,
    val tree: Boolean = false,
)

/**
 * Where an item goes: [plate] 0 is the plate being arranged, 1 the first new plate after it, and
 * so on; [position] is its new position; [rotationZDeg] is a turn about Z (counter-clockwise, about
 * its position) to apply before, as `Quat.axisAngle(Vec3.Z, rad) * rotation`. [order]: when it was placed (0 first, -1
 * for one that stayed), which is the order it prints in when printing by object, as in Orca.
 */
data class ArrangeResult(val id: Long, val plate: Int, val position: Vec2, val rotationZDeg: Float = 0f, val order: Int = -1)

/**
 * Orca-like arrange: each item where it keeps the pile smallest and squarest (filling from one corner), found on a fine
 * grid (about 2 mm on a 256 mm bed) and then nudged closer, and the finished pile moved to the middle of the bed (or as
 * near as it can go). How far apart things stay is Orca's ([ArrangeLayout], from [ArrangeSpacing]): each item and
 * keep-out is grown by its inflation and the grown shapes mustn't overlap; the grown items must fit the bed less its
 * margin. [ArrangeItem.fixed] items stay and are kept clear of; nothing touches an excluded area; what doesn't fit goes
 * to the next plate. An item too big for an empty plate gets a plate of its own, centred.
 *
 * Printing by object ([ArrangeLayout.sequential]) it follows Orca's sequential rules: the shortest first, packed from the
 * front left corner row by row, and never where the gantry or the head would hit one printed earlier (Orca's objfunc:
 * a taller one never in front of the others, nor to the left of one in its row; only the last may be taller than the
 * head).
 */
object Arrange {
    private val TURNS = floatArrayOf(0f, 90f, 180f, 270f, 45f, 135f, 225f, 315f)

    fun arrange(
        items: List<ArrangeItem>,
        bed: BedShape,
        spacing: Float = 6f,
        allowRotation: Boolean = false,
        /** Keep-out polygons on every plate, e.g. the prime tower's footprint. */
        avoid: List<List<Vec2>> = emptyList(),
    ): List<ArrangeResult> = arrange(items, bed, ArrangeLayout.uniform(items, spacing, avoid), allowRotation)

    fun arrange(items: List<ArrangeItem>, bed: BedShape, layout: ArrangeLayout, allowRotation: Boolean = false): List<ArrangeResult> {
        val outline = Polygons.counterClockwise(bed.outline)
        if (outline.size < 3) return items.map { ArrangeResult(it.id, 0, it.position) }
        val ctx = Context(outline, layout)
        val shared = ArrayList<Shape>()
        layout.keepOuts.filter { it.outline.size >= 3 }.forEach { shared.add(Shape(Polygons.convexHull(it.outline), it.inflation)) }
        bed.excluded.filter { it.size >= 3 }.forEach { shared.add(Shape(Polygons.convexHull(it), layout.excludedInflation)) }

        val results = HashMap<Long, ArrangeResult>()
        val first = PlateState(ArrayList(shared))
        for (f in items.filter { it.fixed }) {
            val poly = Polygons.translate(cleanFootprint(f.footprint), f.position)
            first.obstacles.add(Shape(poly, layout.inflationOf(f)))
            first.standing.add(Standing(Polygons.bounds(poly), layout.inflationOf(f), f.height, arranged = false))
            first.hasFixed = true
            results[f.id] = ArrangeResult(f.id, 0, f.position)
        }
        val plates = arrayListOf(first)
        val movable = items.filter { !it.fixed }.map { Moving(it, cleanFootprint(it.footprint)) }.sortedWith(order(layout.sequential != null))
        var placedCount = 0
        for (m in movable) {
            val item = m.item
            val poly = m.poly
            val inflation = layout.inflationOf(item)
            var found: Placed? = null
            var plateIndex = -1
            for ((p, plate) in plates.withIndex()) {
                found = ctx.place(plate, poly, inflation, item.height, allowRotation) ?: continue
                plateIndex = p
                break
            }
            val placed: Placed = found ?: run {
                val fresh = PlateState(ArrayList(shared))
                ctx.place(fresh, poly, inflation, item.height, allowRotation)?.let { spot ->
                    plates.add(fresh)
                    plateIndex = plates.size - 1
                    return@run spot
                }
                // Bigger than the bed: alone and centred, on the first plate with nothing on it
                // yet (or a new one), and nothing else goes there.
                val empty = plates.indexOfFirst { !it.full && it.placed.isEmpty() && !it.hasFixed }
                plateIndex = if (empty >= 0) empty else plates.size.also { plates.add(fresh) }
                val c = ctx.center
                val b = Polygons.bounds(poly)
                plates[plateIndex].full = true
                Placed(item.id, Vec2(c.x - (b[0] + b[2]) / 2f, c.y - (b[1] + b[3]) / 2f), 0f, poly)
            }
            plates[plateIndex].add(placed.copy(id = item.id), inflation, item.height)
            results[item.id] = ArrangeResult(item.id, plateIndex, placed.position, placed.turn, placedCount++)
        }
        // Each plate's pile goes to the middle of the bed, or as far towards it as stays clear.
        for ((p, plate) in plates.withIndex()) {
            if (plate.full || plate.placed.isEmpty()) continue
            val pile = plate.pileBox() ?: continue
            val shift = Vec2(ctx.center.x - (pile[0] + pile[2]) / 2f, ctx.center.y - (pile[1] + pile[3]) / 2f)
            if (shift.length() < 0.01f) continue
            fun fitsAt(f: Float) = plate.placed.all { pl -> ctx.fits(plate, pl, pl.position + shift * f) }
            var t = 0f
            if (fitsAt(1f)) {
                t = 1f
            } else {
                var lo = 0f
                var hi = 1f
                repeat(10) {
                    val mid = (lo + hi) / 2f
                    if (fitsAt(mid)) lo = mid else hi = mid
                }
                t = lo
            }
            if (t > 0f) {
                for (pl in plate.placed) results[pl.id] = results.getValue(pl.id).copy(position = pl.position + shift * t)
            }
        }
        return items.map { results.getValue(it.id) }
    }

    private class Moving(val item: ArrangeItem, val poly: List<Vec2>) {
        val area = Polygons.area(poly)
    }

    /**
     * Orca's order (Arrange.cpp, sortfunc): by layer, by filament and then the biggest first; by object, the shortest
     * first, then the bigger (when they differ by more than a fifth), then by filament.
     */
    private fun order(sequential: Boolean): Comparator<Moving> = if (!sequential) {
        compareBy<Moving> { it.item.filament }.thenByDescending { it.area }.thenBy { it.item.id }
    } else {
        Comparator { a, b ->
            when {
                a.item.height != b.item.height -> a.item.height.compareTo(b.item.height)
                b.area > 0f && abs(a.area / b.area - 1f) > 0.2f -> b.area.compareTo(a.area)
                a.item.filament != b.item.filament -> a.item.filament.compareTo(b.item.filament)
                else -> a.item.id.compareTo(b.item.id)
            }
        }
    }

    /** A convex, counter-clockwise outline; a point or line becomes a small square. */
    private fun cleanFootprint(footprint: List<Vec2>): List<Vec2> {
        val hull = Polygons.convexHull(footprint)
        if (hull.size >= 3 && Polygons.area(hull) > 1e-6f) return hull
        val b = if (footprint.isEmpty()) floatArrayOf(0f, 0f, 0f, 0f) else Polygons.bounds(footprint)
        val x0 = b[0] - 0.5f; val y0 = b[1] - 0.5f; val x1 = b[2] + 0.5f; val y1 = b[3] + 0.5f
        return listOf(Vec2(x0, y0), Vec2(x1, y0), Vec2(x1, y1), Vec2(x0, y1))
    }

    /** A convex polygon with its edge normals, box, and how far it's grown (Orca's inflation). */
    private class Shape(val poly: List<Vec2>, val inflation: Float, val arranged: Boolean = false) {
        val xs = FloatArray(poly.size) { poly[it].x }
        val ys = FloatArray(poly.size) { poly[it].y }
        val nx = FloatArray(poly.size)
        val ny = FloatArray(poly.size)
        val x0: Float; val y0: Float; val x1: Float; val y1: Float

        init {
            for (i in poly.indices) {
                val a = poly[i]
                val b = poly[(i + 1) % poly.size]
                val ex = b.x - a.x; val ey = b.y - a.y
                val l = sqrt(ex * ex + ey * ey)
                // Outward for a counter-clockwise polygon.
                if (l > 0f) { nx[i] = ey / l; ny[i] = -ex / l }
            }
            val bb = Polygons.bounds(poly)
            x0 = bb[0]; y0 = bb[1]; x1 = bb[2]; y1 = bb[3]
        }
    }

    private data class Placed(
        val id: Long, val position: Vec2, val turn: Float, val poly: List<Vec2>, val inflation: Float = 0f, val height: Float = 0f,
    ) {
        fun shape(): Shape = Shape(poly, 0f)
    }

    /** Something standing on a plate, for the rules of printing by object: its box, its growth and its height. */
    private class Standing(val box: FloatArray, val inflation: Float, val height: Float, val arranged: Boolean) {
        val x0 get() = box[0] - inflation
        val y0 get() = box[1] - inflation
        val y1 get() = box[3] + inflation
    }

    private class PlateState(val obstacles: ArrayList<Shape>) {
        val placed = ArrayList<Placed>()
        val standing = ArrayList<Standing>()
        var full = false
        var hasFixed = false

        fun add(p: Placed, inflation: Float, height: Float) {
            placed.add(p.copy(inflation = inflation, height = height))
            val poly = Polygons.translate(p.poly, p.position)
            obstacles.add(Shape(poly, inflation, arranged = true))
            standing.add(Standing(Polygons.bounds(poly), inflation, height, arranged = true))
        }

        /** x0, y0, x1, y1 of the arranged items, or null. */
        fun pileBox(): FloatArray? {
            if (placed.isEmpty()) return null
            var x0 = Float.POSITIVE_INFINITY; var y0 = Float.POSITIVE_INFINITY
            var x1 = Float.NEGATIVE_INFINITY; var y1 = Float.NEGATIVE_INFINITY
            for (p in placed) {
                val b = Polygons.bounds(p.poly)
                x0 = min(x0, b[0] + p.position.x); y0 = min(y0, b[1] + p.position.y)
                x1 = max(x1, b[2] + p.position.x); y1 = max(y1, b[3] + p.position.y)
            }
            return floatArrayOf(x0, y0, x1, y1)
        }
    }

    /**
     * Separating-axis gaps between one item (at any offset) and one obstacle, with what doesn't
     * depend on the offset worked out once.
     */
    private class Pair2(item: Shape, val ob: Shape) {
        // Item edges: gap = minB(n) - maxA(n) - n·t.
        private val itemConst = FloatArray(item.xs.size)
        private val itemNx = item.nx
        private val itemNy = item.ny
        // Obstacle edges: gap = minA(m) + m·t - maxB(m).
        private val obConst = FloatArray(ob.xs.size)

        init {
            for (i in item.xs.indices) {
                var maxA = Float.NEGATIVE_INFINITY
                for (k in item.xs.indices) maxA = max(maxA, item.xs[k] * item.nx[i] + item.ys[k] * item.ny[i])
                var minB = Float.POSITIVE_INFINITY
                for (k in ob.xs.indices) minB = min(minB, ob.xs[k] * item.nx[i] + ob.ys[k] * item.ny[i])
                itemConst[i] = minB - maxA
            }
            for (j in ob.xs.indices) {
                var minA = Float.POSITIVE_INFINITY
                for (k in item.xs.indices) minA = min(minA, item.xs[k] * ob.nx[j] + item.ys[k] * ob.ny[j])
                var maxB = Float.NEGATIVE_INFINITY
                for (k in ob.xs.indices) maxB = max(maxB, ob.xs[k] * ob.nx[j] + ob.ys[k] * ob.ny[j])
                obConst[j] = minA - maxB
            }
        }

        fun gap(tx: Float, ty: Float): Float {
            var best = Float.NEGATIVE_INFINITY
            for (i in itemConst.indices) {
                if (itemNx[i] == 0f && itemNy[i] == 0f) continue
                best = max(best, itemConst[i] - (itemNx[i] * tx + itemNy[i] * ty))
            }
            for (j in obConst.indices) {
                if (ob.nx[j] == 0f && ob.ny[j] == 0f) continue
                best = max(best, obConst[j] + (ob.nx[j] * tx + ob.ny[j] * ty))
            }
            return best
        }
    }

    private class Context(val outline: List<Vec2>, val layout: ArrangeLayout) {
        val bx0: Float; val by0: Float; val bx1: Float; val by1: Float
        val center: Vec2
        val step: Float
        val maxSide: Float
        val bedArea: Float
        val halfDiag: Float
        private val outlineConvex: Boolean
        private val sequential = layout.sequential

        init {
            val b = Polygons.bounds(outline)
            bx0 = b[0]; by0 = b[1]; bx1 = b[2]; by1 = b[3]
            center = Vec2((bx0 + bx1) / 2f, (by0 + by1) / 2f)
            maxSide = max(bx1 - bx0, by1 - by0)
            bedArea = max((bx1 - bx0) * (by1 - by0), 1f)
            halfDiag = max(hypot(bx1 - bx0, by1 - by0) / 2f, 1f)
            step = max(1f, min(bx1 - bx0, by1 - by0) / 128f)
            outlineConvex = Polygons.convexHull(outline).size == outline.size
        }

        /** How far inside the bed's edges an item grown by [inflation] keeps its own outline. */
        private fun insetX(inflation: Float) = layout.binInsetX + inflation
        private fun insetY(inflation: Float) = layout.binInsetY + inflation

        /** The best spot for [poly] on [plate] (turned too if [allowRotation]), or null if it doesn't fit. */
        fun place(plate: PlateState, poly: List<Vec2>, inflation: Float, height: Float, allowRotation: Boolean): Placed? {
            if (plate.full) return null
            val pile = plate.pileBox()
            var best: Placed? = null
            var bestScore = Float.POSITIVE_INFINITY
            val turns = if (allowRotation) TURNS else floatArrayOf(0f)
            val ix = insetX(inflation)
            val iy = insetY(inflation)
            for ((ti, turn) in turns.withIndex()) {
                val shapePoly = Polygons.convexHull(Polygons.rotate(poly, turn))
                val shape = Shape(shapePoly, 0f)
                val pairs = plate.obstacles.map { Pair2(shape, it) to (it.inflation + inflation) }
                val turnPenalty = ti * 1e-4f
                val xLo = bx0 + ix - shape.x0; val xHi = bx1 - ix - shape.x1
                val yLo = by0 + iy - shape.y0; val yHi = by1 - iy - shape.y1
                if (xLo > xHi + 1e-4f || yLo > yHi + 1e-4f) continue
                val nx = ((xHi - xLo) / step).toInt() + 1
                val ny = ((yHi - yLo) / step).toInt() + 1
                // Grid positions sorted by score (packed as float bits + index: scores are positive).
                val keys = LongArray(nx * ny)
                for (i in 0 until nx) for (j in 0 until ny) {
                    val tx = min(xLo + i * step, xHi)
                    val ty = min(yLo + j * step, yHi)
                    val s = score(pile, shape, inflation, tx, ty)
                    keys[i * ny + j] = (s.toRawBits().toLong() shl 32) or (i * ny + j).toLong()
                }
                keys.sort()
                for (key in keys) {
                    val s = Float.fromBits((key ushr 32).toInt()) + turnPenalty
                    if (s >= bestScore) break
                    val idx = (key and 0xffffffffL).toInt()
                    val tx = min(xLo + (idx / ny) * step, xHi)
                    val ty = min(yLo + (idx % ny) * step, yHi)
                    if (!valid(shape, inflation, height, plate, pairs, tx, ty)) continue
                    // Nudge it closer in smaller steps while that still fits and scores better.
                    var cx = tx; var cy = ty; var cs = s
                    var h = step / 2f
                    while (h >= step / 16f) {
                        var moved = true
                        var guard = 0
                        while (moved && guard++ < 64) {
                            moved = false
                            for (d in NUDGES) {
                                val x = cx + d[0] * h; val y = cy + d[1] * h
                                if (x < xLo - 1e-4f || x > xHi + 1e-4f || y < yLo - 1e-4f || y > yHi + 1e-4f) continue
                                val ns = score(pile, shape, inflation, x, y) + turnPenalty
                                if (ns < cs - 1e-7f && valid(shape, inflation, height, plate, pairs, x, y)) {
                                    cx = x; cy = y; cs = ns; moved = true
                                }
                            }
                        }
                        h /= 2f
                    }
                    if (cs < bestScore) {
                        bestScore = cs
                        best = Placed(0L, Vec2(cx, cy), turn, shapePoly)
                    }
                    break
                }
            }
            return best
        }

        /**
         * Smaller is better. By layer: the pile small and square, and among spots that are as good, the one nearest the
         * bed's first corner (bottom-left filling packs tighter than spreading round the middle; the pile is centred at
         * the end). By object: Orca's corner packing from the front left (dist_for_BOTTOM_LEFT), a row costing half as
         * much along X as a new row along Y (Orca: "we prefer print row-by-row"). Every score is above 1, so their float
         * bits sort like the scores.
         */
        private fun score(pile: FloatArray?, shape: Shape, inflation: Float, tx: Float, ty: Float): Float {
            val ix0 = shape.x0 + tx; val iy0 = shape.y0 + ty; val ix1 = shape.x1 + tx; val iy1 = shape.y1 + ty
            if (sequential != null) {
                // From the corner of the bed less its margin, where the first one goes.
                val dy = max(0f, iy0 - by0 - insetY(inflation))
                val dx = max(0f, ix0 - bx0 - insetX(inflation))
                return 1f + (dy + 0.5f * dx) / maxSide
            }
            val corner = hypot((ix0 + ix1) / 2f - bx0, (iy0 + iy1) / 2f - by0) / (2f * halfDiag)
            if (pile == null) return 1f + corner
            val x0 = min(pile[0], ix0); val y0 = min(pile[1], iy0)
            val x1 = max(pile[2], ix1); val y1 = max(pile[3], iy1)
            val w = x1 - x0; val h = y1 - y0
            return 1f + max(w, h) / maxSide + 0.5f * (w * h) / bedArea + 0.05f * corner
        }

        private fun valid(
            shape: Shape, inflation: Float, height: Float, plate: PlateState, pairs: List<kotlin.Pair<Pair2, Float>>, tx: Float, ty: Float,
        ): Boolean {
            if (!insideBed(shape, inflation, tx, ty)) return false
            for ((pair, gap) in pairs) {
                val ob = pair.ob
                // Boxes further apart than the gap can't be closer.
                if (shape.x0 + tx >= ob.x1 + gap || ob.x0 >= shape.x1 + tx + gap ||
                    shape.y0 + ty >= ob.y1 + gap || ob.y0 >= shape.y1 + ty + gap
                ) continue
                if (pair.gap(tx, ty) < gap - 1e-4f) return false
            }
            if (sequential != null && heightConflict(sequential, shape, inflation, height, plate, tx, ty)) return false
            return true
        }

        /**
         * Orca's objfunc for printing by object: one in front of another (lower Y, so printed earlier) mustn't be taller
         * than the gantry; of two in a row, the one on the left (printed first) mustn't; and once one taller than the
         * head is on the plate nothing more goes there (only the last may be). Boxes as Orca's items, grown.
         */
        private fun heightConflict(rules: SequentialRules, shape: Shape, inflation: Float, height: Float, plate: PlateState, tx: Float, ty: Float): Boolean =
            heightConflict(rules, shape, inflation, height, plate.standing, tx, ty)

        private fun heightConflict(
            rules: SequentialRules, shape: Shape, inflation: Float, height: Float, standing: List<Standing>, tx: Float, ty: Float,
        ): Boolean {
            val iy1 = shape.y0 + ty - inflation
            val iy2 = shape.y1 + ty + inflation
            val ix1 = shape.x0 + tx - inflation
            for (p in standing) {
                if (iy2 < p.y0) {
                    if (height > rules.heightToRod) return true
                } else if (min(iy2, p.y1) - max(iy1, p.y0) > 0f) {
                    val h = if (ix1 < p.x0) height else p.height
                    if (h > rules.heightToRod) return true
                }
                if (p.height > rules.heightToLid) return true
            }
            return false
        }

        private fun insideBed(shape: Shape, inflation: Float, tx: Float, ty: Float): Boolean {
            val ix = insetX(inflation)
            val iy = insetY(inflation)
            if (shape.x0 + tx < bx0 + ix - 1e-3f || shape.x1 + tx > bx1 - ix + 1e-3f ||
                shape.y0 + ty < by0 + iy - 1e-3f || shape.y1 + ty > by1 - iy + 1e-3f
            ) return false
            if (outline.size == 4 && outlineConvex && isAxisAlignedBox()) return true
            val moved = shape.poly.map { Vec2(it.x + tx, it.y + ty) }
            if (!moved.all { Polygons.contains(outline, it, 1e-3f) }) return false
            // A bed that isn't a box: the corners as far inside its edges as the margin asks.
            val keep = min(ix, iy)
            if (keep > 0f) {
                for (p in moved) for (j in outline.indices) {
                    if (Polygons.distanceToSegment(p, outline[j], outline[(j + 1) % outline.size]) < keep - 1e-3f) return false
                }
            }
            if (!outlineConvex) {
                for (i in moved.indices) for (j in outline.indices) {
                    if (Polygons.segmentsCross(moved[i], moved[(i + 1) % moved.size], outline[j], outline[(j + 1) % outline.size])) return false
                }
            }
            return true
        }

        private val axisBox: Boolean by lazy {
            outline.all { (it.x == bx0 || it.x == bx1) && (it.y == by0 || it.y == by1) }
        }

        private fun isAxisAlignedBox(): Boolean = axisBox

        /**
         * Whether a placed item, moved to [at], still keeps clear of the plate's fixed obstacles and inside the bed, and
         * printing by object, of the objects that stay (the arranged ones move together).
         */
        fun fits(plate: PlateState, placed: Placed, at: Vec2): Boolean {
            val shape = placed.shape()
            val inflation = placed.inflation
            if (!insideBed(shape, inflation, at.x, at.y)) return false
            for (ob in plate.obstacles) {
                if (ob.arranged) continue
                val gap = ob.inflation + inflation
                if (Pair2(shape, ob).gap(at.x, at.y) < gap - 1e-4f) return false
            }
            val rules = sequential ?: return true
            return !heightConflict(rules, shape, inflation, placed.height, plate.standing.filter { !it.arranged }, at.x, at.y)
        }
    }

    private val NUDGES = arrayOf(
        floatArrayOf(-1f, 0f), floatArrayOf(1f, 0f), floatArrayOf(0f, -1f), floatArrayOf(0f, 1f),
        floatArrayOf(-1f, -1f), floatArrayOf(1f, -1f), floatArrayOf(-1f, 1f), floatArrayOf(1f, 1f),
    )
}
