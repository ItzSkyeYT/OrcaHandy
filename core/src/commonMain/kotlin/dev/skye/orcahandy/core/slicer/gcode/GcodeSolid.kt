package dev.skye.orcahandy.core.slicer.gcode

import dev.skye.orcahandy.core.slicer.scene.Earcut
import dev.skye.orcahandy.core.slicer.scene.FilamentWish
import dev.skye.orcahandy.core.slicer.scene.Mesh
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * The 3D model back out of G-code, to slice again when the sliced file carries none, so the user can edit the model
 * or add to it.
 *
 * An outer wall runs half its own width inside the model's surface, so each layer's walls moved out by that much are
 * the model's outline halfway up that layer: the slicer cut it there. Outlines that follow each other are joined into
 * one skin, so slopes and curves come back smooth, through every cut the slicer made. Those that stay the same, or
 * change by the same bit each time, need only their ends: a straight-sided part comes back as clean as it was drawn.
 * Where the outline jumps (a ledge, a hole closing over) there's a flat face between two layers; what runs on beside it
 * still meets halfway.
 *
 * What can't come back: anything finer than a layer or a line, and what the slicer left out or closed.
 */
class GcodeSolid : GcodeMoves.Sink {
    /** One thing of the plate, where the print had it. [name] is the file's label for it ("45", "cube.stl"), empty without one. */
    class Part(val name: String, val mesh: Mesh, /** What most of its outside was printed in. */ val filament: FilamentWish? = null)

    // --- What the file is printing now -----------------------------------------------------

    private val things = LinkedHashMap<String, Thing>()
    private var thing: Thing? = null
    private var px = 0f; private var py = 0f
    private var path = Points()
    /** The path's width, by length; which line types it has. */
    private var widthSum = 0.0; private var lengthSum = 0.0
    private var outer = false; private var inner = false
    private var pathZ = 0f; private var pathHeight = 0f
    private var lowest = 0f
    private var layers = false
    private var firstLayerGrowth = 0f
    /** Walls round each side. */
    private var loops = 2
    /** One wall that climbs all the way (vase mode): a turn ends a little away from where it began. */
    private var spiral = false

    override fun move(x: Float, y: Float, z: Float, extrudes: Boolean, role: Int, width: Float, height: Float, feedrate: Float, tool: Int) {
        val x0 = px; val y0 = py
        px = x; py = y
        val wall = role == GcodeMoves.OUTER_WALL || role == GcodeMoves.OVERHANG_WALL || role == INNER_WALL
        if (!extrudes || !wall) {
            if (path.count > 0) endPath()
            return
        }
        if (!layers && path.count == 0 && abs(z - pathZ) > 0.02f) flush()
        if (path.count == 0) {
            path.add(x0, y0)
            lowest = z
        }
        pathZ = max(if (path.count == 1) z else pathZ, z)
        pathHeight = height
        val length = sqrt((x - x0) * (x - x0) + (y - y0) * (y - y0))
        widthSum += width.toDouble() * length
        lengthSum += length
        path.add(x, y)
        if (role == GcodeMoves.OUTER_WALL) outer = true
        if (role == INNER_WALL) inner = true
        // A vase in a file that doesn't say where its turns begin. (A slanted seam climbs too, by one layer at most.)
        if (z - lowest >= height * 1.6f && path.count > 8 && outer) {
            spiral = true
            endPath()
            flush()
        }
    }

    override val arcError: Float get() = 0.01f

    /** The filament now, from 0; null for the one the machine started with. */
    private var filament: Int? = null
    private val changes = HashSet<Int>()
    private var used = emptyList<Int>()
    private var types = emptyList<String>()
    private var colours = emptyList<String>()

    override fun changesTo(filament: Int) {
        if (path.count > 0) endPath()
        this.filament = filament
        changes += filament
    }

    /** The wish for filament [n]; for the first one, of which the file only says that it's used: the one never changed to. */
    private fun wish(n: Int?): FilamentWish? {
        val i = n ?: (used.firstOrNull { it !in changes } ?: used.firstOrNull() ?: 0)
        return colours.getOrNull(i)?.takeIf { it.startsWith("#") }?.let { FilamentWish(types.getOrElse(i) { "" }, it.take(7).uppercase()) }
    }

    override fun firstLabel() {
        val now = thing?.name
        things.clear()
        thing = now?.let { things.getOrPut(it) { Thing(it) } }
        clearPath()
    }

    override fun layer() {
        if (path.count > 0) endPath()
        layers = true
        flush()
    }

    override fun thing(name: String?) {
        if (path.count > 0) endPath()
        thing = name?.let { things.getOrPut(it) { Thing(it) } }
    }

    override fun setting(name: String, value: String) {
        when (name) {
            "elefant_foot_compensation" -> value.toFloatOrNull()?.takeIf { it in 0f..0.5f }?.let { firstLayerGrowth = it }
            "spiral_mode", "spiral_vase" -> if (value == "1") spiral = true
            "wall_loops", "perimeters" -> value.toIntOrNull()?.takeIf { it > 0 }?.let { loops = it }
            "filament" -> used = value.split(',').mapNotNull { it.trim().toIntOrNull()?.minus(1) }
            "filament_type" -> types = value.split(';').map { it.trim() }
            "filament_colour" -> colours = value.split(';').map { it.trim().trim('"') }
        }
    }

    private fun clearPath() {
        path = Points()
        widthSum = 0.0; lengthSum = 0.0
        outer = false; inner = false
    }

    private fun endPath() {
        val width = if (lengthSum > 0) (widthSum / lengthSum).toFloat() else 0f
        val points = path
        val isOuter = outer
        val keep = !inner && width > 0.05f && points.count >= 2 && lengthSum > 0.3
        clearPath()
        if (!keep) return
        val of = thing ?: things.getOrPut("") { Thing("") }
        if (isOuter) of.printedIn[filament] = (of.printedIn[filament] ?: 0.0) + points.length()
        val into = of.walls
        points.withoutOverlap(width)
        val n = points.count
        val gap = distance(points.x(0), points.y(0), points.x(n - 1), points.y(n - 1))
        // A wall stops a little short of where it began, to hide the seam.
        val closed = n >= 4 && gap <= max(width * 1.6f, if (spiral) 2f else 0f)
        if (!closed && !isOuter) return
        into += Wall(points, closed, width, pathZ, pathHeight, isOuter)
    }

    private fun flush() {
        for (t in things.values) if (t.walls.isNotEmpty()) t.endLayer(loops)
    }

    // --- One thing, layer by layer ----------------------------------------------------------

    private class Wall(val points: Points, val closed: Boolean, val width: Float, val z: Float, val height: Float, val surely: Boolean)

    private class Thing(val name: String) {
        val walls = ArrayList<Wall>()
        val stacks = ArrayList<Stack>()
        /** How much of its outer wall is in which filament. */
        val printedIn = HashMap<Int?, Double>()
        /** The stacks the next layer may go on with. */
        var top: List<Stack> = emptyList()
        /** The first layer is drawn in a little by the slicer, against its squashing: grown back once the file said by how much. */
        var first: List<Wall> = emptyList()
        /** The top of the last layer. */
        private var reached = 0f

        private fun heightOf(layer: List<Wall>) = layer.groupingBy { it.height }.eachCount().maxBy { it.value }.key

        fun endLayer(loops: Int) {
            val layer = walls.toList()
            walls.clear()
            val high = layer.maxOf { it.z }
            val under = reached
            reached = high
            if (first.isEmpty()) {
                first = layer
                return
            }
            val said = heightOf(layer)
            // On the layer below, when the file's word for the height leaves a gap or runs into it.
            val low = if (abs(high - said - under) < said * 0.6f) under else high - said
            val height = high - low
            val open = top.filter { abs(it.levels.last().high - low) < 0.05f }.toMutableList()
            val left = islands(layer, 0f, loops).toMutableList()
            val next = ArrayList<Stack>()
            val below = top.flatMap { it.levels.last().island.rings }
            val here = left.flatMap { it.rings }
            // The nearest to each other first: in a row of small things every one is near enough to the next.
            fun goOn(how: (Stack, Island) -> Boolean) {
                class Pairing(val stack: Stack, val island: Island, val apart: Float)
                val pairs = ArrayList<Pairing>()
                for (island in left) for (stack in open) {
                    val apart = stack.levels.last().island.apartFrom(island)
                    if (apart <= height * STEPS.last() * 4) pairs += Pairing(stack, island, apart)
                }
                pairs.sortBy { it.apart }
                for (pair in pairs) {
                    if (pair.stack !in open || pair.island !in left || !how(pair.stack, pair.island)) continue
                    open.remove(pair.stack)
                    left.remove(pair.island)
                    next += pair.stack
                }
            }
            // The ones that stay as they are first, so a neighbour that only comes near doesn't take their place.
            goOn { stack, island -> stack.levels.last().island.sameAs(island).also { if (it) stack.straightUp(high, height) } }
            goOn { stack, island -> stack.joins(island, low, high) }
            // What ends here and what begins: its edges still go on into the ones near them.
            for (stack in open) stack.ceiling = stack.levels.last().island.halfwayTo(here, height * NEAR)
            for (island in left) next += Stack(Level(island, low, high)).also {
                it.floor = island.halfwayTo(below, height * NEAR)
                stacks += it
            }
            top = next
        }

        fun finish(growth: Float, loops: Int) {
            if (first.isEmpty()) return
            val high = first.maxOf { it.z }
            val height = heightOf(first)
            // On a raft or on supports it starts up in the air, where nothing was drawn in.
            val low = if (high - height > max(height, 0.25f)) high - height else 0f
            for (island in islands(first, if (low == 0f) growth else 0f, loops)) {
                val above = stacks.filter { abs(it.levels.first().low - high) < 0.05f }.sortedBy { it.levels.first().island.apartFrom(island) }
                val same = above.firstOrNull { it.levels.first().island.sameAs(island) }
                if (same != null) {
                    same.levels.first().let { it.low = low; it.from = (low + high) / 2 }
                    continue
                }
                val ground = Level(island, low, high)
                if (above.none { it.standsOn(ground) }) stacks += Stack(ground)
            }
            first = emptyList()
        }
    }

    /**
     * An outline from [low] to [high], the layers it was the same in. [from] and [to] are the middles of the first and
     * the last of them, where the model was really cut.
     */
    private class Level(val island: Island, var low: Float, var high: Float) {
        var from = (low + high) / 2
        var to = from
        /** How far the outline moved from the level under it, in layer heights, and in the steps before and after that. */
        var jump = 0f; var before = 0f; var after = 0f
        /** The outlines left out between the level under it and this one, with their heights: the straight way must pass them all. */
        var leftOut: List<Pair<Float, Island>> = emptyList()
    }

    /** Outlines that follow each other up the print. */
    private class Stack(first: Level) {
        val levels = arrayListOf(first)
        /** The outline at its very bottom and top, where those lean towards a neighbour's; the levels' own without. */
        var floor: Island? = null
        var ceiling: Island? = null

        fun straightUp(high: Float, height: Float) = levels.last().let { it.high = high; it.to = high - height / 2 }

        fun joins(island: Island, low: Float, high: Float): Boolean {
            val under = levels.last()
            val height = high - low
            val moved = under.island.movedTo(island, height) ?: return false
            val level = Level(under.island.inOrder(island, moved.order), low, high)
            level.jump = moved.by
            level.before = if (under.to > under.from + 0.001f) 0f else under.jump
            under.after = moved.by
            // The same change again: the level between says nothing.
            val base = levels.getOrNull(levels.size - 2)
            if (base != null && under.to <= under.from + 0.001f && under.before > 0f == (base.jump > 0f && base.to <= base.from + 0.001f) &&
                (under.leftOut + (under.from to under.island)).all { (z, outline) -> outline.isBetween(base.island, base.to, z, level.island, level.from) }
            ) {
                level.leftOut = (under.leftOut + (under.from to under.island)).let { all -> if (all.size > 24) all.filterIndexed { i, _ -> i % 2 == 0 } else all }
                level.low = under.low
                level.jump = under.jump
                level.before = under.before
                levels.removeAt(levels.size - 1)
            }
            levels += level
            return true
        }

        /** [ground] under this stack, when its outline leads into it. */
        fun standsOn(ground: Level): Boolean {
            val over = levels.first()
            val moved = over.island.movedTo(ground.island, ground.high - ground.low) ?: return false
            val under = Level(over.island.inOrder(ground.island, moved.order), ground.low, ground.high)
            over.jump = moved.by
            over.after = if (over.to > over.from + 0.001f) 0f else levels.getOrNull(1)?.jump ?: 0f
            levels.add(0, under)
            return true
        }

        /** The stack in its smooth pieces: a step bigger than a layer is high, with none like it beside it, is a ledge. */
        fun pieces(): List<Piece> {
            val out = ArrayList<List<Level>>()
            var from = 0
            for (i in 1 until levels.size) {
                val l = levels[i]
                if (l.jump > 1f && l.before < l.jump * 0.4f && l.after < l.jump * 0.4f) {
                    out += levels.subList(from, i)
                    from = i
                }
            }
            out += levels.subList(from, levels.size)
            return out.mapIndexed { i, part -> Piece(part, floor.takeIf { i == 0 }, ceiling.takeIf { i == out.size - 1 }) }
        }
    }

    private class Piece(val levels: List<Level>, val floor: Island?, val ceiling: Island?)

    fun build(): List<Part> {
        if (path.count > 0) endPath()
        flush()
        return things.values.mapNotNull { t ->
            t.finish(firstLayerGrowth, loops)
            if (t.stacks.isEmpty()) null else Part(t.name, mesh(t.stacks.flatMap { it.pieces() }), t.printedIn.maxByOrNull { it.value }?.let { wish(it.key) })
        }
    }

    private class Triangles {
        private var data = FloatArray(9 * 1024)
        private var size = 0
        fun corner(x: Float, y: Float, z: Float) {
            if (size + 3 > data.size) data = data.copyOf(data.size * 2)
            data[size++] = x; data[size++] = y; data[size++] = z
        }
        fun toMesh() = Mesh(data.copyOf(size))
    }

    private fun mesh(pieces: List<Piece>): Mesh {
        val out = Triangles()
        val tops = pieces.map { it.levels.last().high }.distinct()
        for (piece in pieces) {
            val levels = piece.levels
            val bottom = levels.first(); val top = levels.last()
            // Into what's right below by a hair, so a cut right between two finds one of them.
            val low = if (tops.any { abs(it - bottom.low) < 0.05f }) bottom.low - OVERLAP else bottom.low
            lid(piece.floor ?: bottom.island, low, up = false, out)
            lid(piece.ceiling ?: top.island, top.high, up = true, out)
            piece.floor?.rings?.forEachIndexed { r, ring -> lean(ring, low, bottom.island.rings[r], bottom.from, out) }
            piece.ceiling?.rings?.forEachIndexed { r, ring -> lean(top.island.rings[r], top.to, ring, top.high, out) }
            for ((i, level) in levels.withIndex()) {
                val from = if (i == 0 && piece.floor == null) low else level.from
                val to = if (i == levels.size - 1 && piece.ceiling == null) top.high else level.to
                for (r in level.island.rings.indices) {
                    if (i > 0) skin(levels[i - 1].island.rings[r], levels[i - 1].to, level.island.rings[r], level.from, out)
                    if (to - from > 0.0005f) lean(level.island.rings[r], from, level.island.rings[r], to, out)
                }
            }
        }
        return out.toMesh()
    }

    private fun lid(island: Island, z: Float, up: Boolean, out: Triangles) {
        val t = island.cut()
        val p = island.points
        for (i in t.indices step 3) {
            val a = t[i]; val b = t[i + 1]; val c = t[i + 2]
            val turn = (p[b * 2] - p[a * 2]) * (p[c * 2 + 1] - p[a * 2 + 1]) - (p[b * 2 + 1] - p[a * 2 + 1]) * (p[c * 2] - p[a * 2])
            for (v in if ((turn > 0) == up) intArrayOf(a, b, c) else intArrayOf(c, b, a)) out.corner(p[v * 2], p[v * 2 + 1], z)
        }
    }

    /** From [a] up to [b], the same ring or one with the same corners moved. The outline runs against the clock and the holes with it, so every side faces out. */
    private fun lean(a: Points, low: Float, b: Points, high: Float, out: Triangles) {
        for (i in 0 until a.count) {
            val j = if (i + 1 == a.count) 0 else i + 1
            out.corner(a.x(i), a.y(i), low); out.corner(a.x(j), a.y(j), low); out.corner(b.x(j), b.y(j), high)
            out.corner(a.x(i), a.y(i), low); out.corner(b.x(j), b.y(j), high); out.corner(b.x(i), b.y(i), high)
        }
    }

    /** From outline [a] up to [b], which needn't have as many corners: round both at once, by the shorter line across each time. */
    private fun skin(a: Points, low: Float, b: Points, high: Float, out: Triangles) {
        val start = (0 until b.count).minBy { distance(a.x(0), a.y(0), b.x(it), b.y(it)) }
        var i = 0; var j = 0
        while (i < a.count || j < b.count) {
            val ai = i % a.count; val an = (i + 1) % a.count
            val bj = (start + j) % b.count; val bn = (start + j + 1) % b.count
            val alongA = when {
                i == a.count -> false
                j == b.count -> true
                else -> distance(a.x(an), a.y(an), b.x(bj), b.y(bj)) <= distance(a.x(ai), a.y(ai), b.x(bn), b.y(bn))
            }
            out.corner(a.x(ai), a.y(ai), low)
            if (alongA) {
                out.corner(a.x(an), a.y(an), low)
                i++
            } else {
                out.corner(b.x(bn), b.y(bn), high)
                j++
            }
            out.corner(b.x(bj), b.y(bj), high)
        }
    }

    // --- Outlines -----------------------------------------------------------------------------

    /** A growing list of x, y. */
    private class Points(var data: FloatArray = FloatArray(64), var count: Int = 0) {
        fun add(x: Float, y: Float) {
            if (count * 2 + 2 > data.size) data = data.copyOf(data.size * 2)
            data[count * 2] = x; data[count * 2 + 1] = y
            count++
        }
        fun x(i: Int) = data[i * 2]
        fun y(i: Int) = data[i * 2 + 1]

        /** A slanted ("scarf") seam goes on over its own beginning: the ring ends where it comes back to it. */
        fun withoutOverlap(width: Float) {
            val near = width * 0.35f
            if (count < 8 || distance(x(0), y(0), x(count - 1), y(count - 1)) <= near) return
            var k = count - 1
            while (k > count / 3 && toLine(x(0), y(0), x(k - 1), y(k - 1), x(k), y(k)) > near) k--
            if (k <= count / 3) return
            // And its end runs where it began, or it's a line that only touches itself.
            val ex = x(count - 1); val ey = y(count - 1)
            if ((1..count / 2).none { toLine(ex, ey, x(it - 1), y(it - 1), x(it), y(it)) <= near }) return
            count = k
        }

        fun area(): Float {
            var a = 0.0
            var j = count - 1
            for (i in 0 until count) {
                a += x(j).toDouble() * y(i) - x(i).toDouble() * y(j)
                j = i
            }
            return (a / 2).toFloat()
        }

        fun reversed(): Points {
            val out = Points(FloatArray(max(2, count * 2)))
            for (i in count - 1 downTo 0) out.add(x(i), y(i))
            return out
        }

        /** The same ring, begun at corner [first]. */
        fun from(first: Int): Points {
            val out = Points(FloatArray(max(2, count * 2)))
            for (i in 0 until count) ((first + i) % count).let { out.add(x(it), y(it)) }
            return out
        }

        fun length(): Float {
            var l = 0f
            var j = count - 1
            for (i in 0 until count) { l += distance(x(j), y(j), x(i), y(i)); j = i }
            return l
        }

        fun box(): FloatArray {
            val b = floatArrayOf(Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE)
            for (i in 0 until count) { b[0] = min(b[0], x(i)); b[1] = min(b[1], y(i)); b[2] = max(b[2], x(i)); b[3] = max(b[3], y(i)) }
            return b
        }

        fun contains(px: Float, py: Float): Boolean {
            var isInside = false
            var j = count - 1
            for (i in 0 until count) {
                if ((y(i) > py) != (y(j) > py) && px < (x(j) - x(i)) * (py - y(i)) / (y(j) - y(i)) + x(i)) isInside = !isInside
                j = i
            }
            return isInside
        }

        /** How far from the closed outline a point is. */
        fun distanceTo(px: Float, py: Float): Float {
            var best = Float.MAX_VALUE
            var j = count - 1
            for (i in 0 until count) { best = min(best, toLine(px, py, x(j), y(j), x(i), y(i))); j = i }
            return best
        }

        /** Every corner within [near] of [other]'s outline. */
        fun follows(other: Points, near: Float): Boolean {
            var from = 0
            for (i in 0 until count) {
                var found = false
                // From where the last one was: they run alongside.
                for (k in 0 until other.count) {
                    val a = (from + k) % other.count
                    val b = if (a + 1 == other.count) 0 else a + 1
                    if (toLine(x(i), y(i), other.x(a), other.y(a), other.x(b), other.y(b)) <= near) {
                        from = a
                        found = true
                        break
                    }
                }
                if (!found) return false
            }
            return true
        }
    }

    /** An outline (against the clock) with its holes (with it). */
    private class Island(val rings: List<Points>) {
        val points: FloatArray by lazy {
            val out = FloatArray(rings.sumOf { it.count } * 2)
            var o = 0
            for (r in rings) { r.data.copyInto(out, o, 0, r.count * 2); o += r.count * 2 }
            out
        }
        private val boxes = rings.map { it.box() }
        private val areas = rings.map { it.area() }
        private val lengths = rings.map { it.length() }

        fun cut(): IntArray {
            var at = 0
            val holes = IntArray(rings.size - 1) { k -> at += rings[k].count; at }
            return Earcut.cut(points, holes)
        }

        /** The same outline, but for what rounding and the seam move. */
        fun sameAs(other: Island): Boolean = pairs(other) { i, k -> abs(areas[i] - other.areas[k]) <= SAME * lengths[i] / 2 && near(i, other, k, SAME) } != null

        /** [order] is which ring of the other each of these became; [by] how far the furthest corner went, about, in [height]s. */
        class Moved(val by: Float, val order: List<Int>)

        /** When [other] is this outline a little further on: the same holes, nothing further than a shallow slope goes. */
        fun movedTo(other: Island, height: Float): Moved? {
            val order = pairs(other) { i, k -> near(i, other, k, height * STEPS.last()) } ?: return null
            val by = STEPS.first { step -> rings.indices.all { near(it, other, order[it], height * step) } }
            return Moved(by, order)
        }

        /** Each corner halfway to the nearest edge of [others], where that's [within]; null when none is. */
        fun halfwayTo(others: List<Points>, within: Float): Island? {
            val near = others.map { it to it.box() }
            var any = false
            val moved = rings.map { ring ->
                val out = Points(FloatArray(max(2, ring.count * 2)))
                for (i in 0 until ring.count) {
                    val x = ring.x(i); val y = ring.y(i)
                    var best = within
                    var bx = x; var by = y
                    for ((o, box) in near) {
                        if (x < box[0] - best || y < box[1] - best || x > box[2] + best || y > box[3] + best) continue
                        var j = o.count - 1
                        for (k in 0 until o.count) {
                            val ax = o.x(j); val ay = o.y(j); val dx = o.x(k) - ax; val dy = o.y(k) - ay
                            val l = dx * dx + dy * dy
                            val t = if (l < 1e-12f) 0f else (((x - ax) * dx + (y - ay) * dy) / l).coerceIn(0f, 1f)
                            val d = distance(x, y, ax + dx * t, ay + dy * t)
                            if (d < best) { best = d; bx = ax + dx * t; by = ay + dy * t }
                            j = k
                        }
                    }
                    if (best > 0.002f && best < within) any = true
                    out.add((x + bx) / 2, (y + by) / 2)
                }
                out
            }
            return if (any) Island(moved) else null
        }

        /** How far the boxes round them are from each other, all sides added up. */
        fun apartFrom(other: Island): Float = (0..3).sumOf { abs(boxes[0][it] - other.boxes[0][it]).toDouble() }.toFloat()

        fun inOrder(other: Island, order: List<Int>) = if (order == rings.indices.toList()) other else Island(order.map { other.rings[it] })

        private fun near(i: Int, other: Island, k: Int, within: Float) = (0..3).all { abs(boxes[i][it] - other.boxes[k][it]) <= within } &&
            rings[i].follows(other.rings[k], within) && other.rings[k].follows(rings[i], within)

        private inline fun pairs(other: Island, fits: (Int, Int) -> Boolean): List<Int>? {
            if (rings.size != other.rings.size) return null
            val left = other.rings.indices.toMutableList()
            return rings.indices.map { i ->
                // The one most in the same place: holes side by side can all be near enough.
                val found = left.filter { k -> (i == 0) == (k == 0) }.minByOrNull { k -> (0..3).sumOf { abs(boxes[i][it] - other.boxes[k][it]).toDouble() } } ?: return null
                if (!fits(i, found)) return null
                left.remove(found)
                found
            }
        }

        /** On the straight way from [a] at height [za] to [b] at [zb], every corner of it. */
        fun isBetween(a: Island, za: Float, z: Float, b: Island, zb: Float): Boolean {
            val t = (z - za) / (zb - za)
            return rings.indices.all { r ->
                val p = rings[r]; val q = a.rings[r]; val s = b.rings[r]
                p.count == q.count && p.count == s.count && (0 until p.count).all { i ->
                    distance(p.x(i), p.y(i), q.x(i) + (s.x(i) - q.x(i)) * t, q.y(i) + (s.y(i) - q.y(i)) * t) <= SAME / 2
                }
            }
        }
    }

    companion object {
        private const val INNER_WALL = 1
        /** Outlines this near each other are the same one (mm). */
        private const val SAME = 0.04f
        private const val OVERLAP = 0.01f
        /** How far an outline can move from one layer to the next and still be one surface, in layer heights: 16 is a slope of 3.6°. */
        private val STEPS = floatArrayOf(0.25f, 0.5f, 1f, 2f, 4f, 8f, 16f)
        /** And how far edges may be from each other, in layer heights, to still meet where the outlines as a whole don't go on: 14°. */
        private const val NEAR = 4f
        /** Corners this near a straight line say nothing. */
        private const val FLAT = 0.008f

        private fun distance(x0: Float, y0: Float, x1: Float, y1: Float) = sqrt((x1 - x0) * (x1 - x0) + (y1 - y0) * (y1 - y0))

        private fun toLine(px: Float, py: Float, ax: Float, ay: Float, bx: Float, by: Float): Float {
            val dx = bx - ax; val dy = by - ay
            val l = dx * dx + dy * dy
            val t = if (l < 1e-12f) 0f else (((px - ax) * dx + (py - ay) * dy) / l).coerceIn(0f, 1f)
            return distance(px, py, ax + dx * t, ay + dy * t)
        }

        /**
         * Over air a slicer calls every wall the same ("Overhang wall"), inner ones too. Walls side by side are one set:
         * round the outside of a thing its first is the real one, round a hole its last. More of them than the [loops] a
         * side has are both sides of something narrow. [rings] come largest first.
         */
        private fun outside(rings: List<Pair<Points, Wall>>, loops: Int): List<Pair<Points, Wall>> {
            fun beside(p: Points, q: Points, width: Float) = (0 until p.count).count { q.distanceTo(p.x(it), p.y(it)) < width * 1.3f } > p.count * 0.8f
            val sets = ArrayList<ArrayList<Pair<Points, Wall>>>()
            for (ring in rings) {
                val set = sets.firstOrNull { set -> set.any { other -> !(other.second.surely && ring.second.surely) && beside(ring.first, other.first, ring.second.width) } }
                if (set != null) set += ring else sets += arrayListOf(ring)
            }
            val out = ArrayList<Pair<Points, Wall>>()
            for (set in sets) {
                val sure = set.filter { it.second.surely }
                val first = set.first()
                val inSolid = out.count { it.first.contains(first.first.x(0), first.first.y(0)) } % 2 == 1
                out += sure
                if (inSolid) {
                    if (sure.isEmpty()) out += set.last()
                } else {
                    if (!first.second.surely) out += first
                    if (set.size > loops && !set.last().second.surely) out += set.last()
                }
            }
            return out
        }

        /** The solid parts of a layer from its outer walls, each grown by [extra] more. */
        private fun islands(walls: List<Wall>, extra: Float, loops: Int): List<Island> {
            val rings = ArrayList<Pair<Points, Wall>>()
            val thin = ArrayList<Island>()
            for (w in walls.sortedByDescending { if (it.closed) abs(it.points.area()) else 0f }) {
                if (!w.closed) {
                    // One line wide: a wall with no other side.
                    if (w.surely) stroke(w.points, w.width / 2 + extra)?.let { thin += Island(listOf(it)) }
                    continue
                }
                val p = tidy(w.points)
                if (p.count < 3 || abs(p.area()) < 0.02f) continue
                rings += p to w
            }
            if (rings.any { !it.second.surely }) outside(rings, loops).let { real -> rings.clear(); rings += real }
            val boxes = rings.map { it.first.box() }
            fun holds(a: Int, b: Int) = a != b && boxes[a][0] <= boxes[b][0] && boxes[a][1] <= boxes[b][1] && boxes[a][2] >= boxes[b][2] && boxes[a][3] >= boxes[b][3] &&
                rings[a].first.contains(rings[b].first.x(0), rings[b].first.y(0))
            val around = rings.indices.map { b -> rings.indices.filter { a -> holds(a, b) } }
            val out = ArrayList<Island>()
            for (i in rings.indices) {
                if (around[i].size % 2 != 0) continue
                val outline = outward(rings[i].first, rings[i].second.width / 2 + extra, hole = false) ?: continue
                val holes = rings.indices.filter { k -> i in around[k] && around[k].size == around[i].size + 1 }
                    .mapNotNull { k -> outward(rings[k].first, rings[k].second.width / 2 + extra, hole = true) }
                out += Island(listOf(outline) + holes)
            }
            return out + thin
        }

        /** Without corners that are on top of each other or on a straight line; the end isn't the beginning again. */
        private fun tidy(p: Points): Points {
            var n = p.count
            while (n > 3 && distance(p.x(0), p.y(0), p.x(n - 1), p.y(n - 1)) < 0.02f) n--
            if (n < 4) return Points(p.data, n)
            // Cut in two at the corner furthest from the first, so each half has ends to measure from.
            val far = (1 until n).maxBy { distance(p.x(0), p.y(0), p.x(it), p.y(it)) }
            val keep = BooleanArray(n)
            keep[0] = true; keep[far] = true
            val todo = ArrayList<Int>()
            fun span(a: Int, b: Int) { todo += a; todo += b }
            span(0, far); span(far, n)
            while (todo.isNotEmpty()) {
                val b = todo.removeAt(todo.size - 1); val a = todo.removeAt(todo.size - 1)
                var worst = FLAT
                var at = -1
                for (i in a + 1 until b) {
                    val d = toLine(p.x(i), p.y(i), p.x(a), p.y(a), p.x(b % n), p.y(b % n))
                    if (d > worst) { worst = d; at = i }
                }
                if (at >= 0) {
                    keep[at] = true
                    span(a, at); span(at, b)
                }
            }
            val out = Points()
            for (i in 0 until n) if (keep[i]) out.add(p.x(i), p.y(i))
            return out
        }

        /** [p] moved to the model's surface by [by]: an outline out, a hole in. Null when nothing is left of a hole. */
        private fun outward(p: Points, by: Float, hole: Boolean): Points? {
            val area = p.area()
            val turned = if ((area > 0) == hole) p.reversed() else p
            val out = Points()
            val n = turned.count
            for (i in 0 until n) {
                val x = turned.x(i); val y = turned.y(i)
                val a = if (i == 0) n - 1 else i - 1; val b = if (i + 1 == n) 0 else i + 1
                val l1 = distance(turned.x(a), turned.y(a), x, y); val l2 = distance(x, y, turned.x(b), turned.y(b))
                if (l1 < 1e-5f || l2 < 1e-5f) continue
                // To the right of where it runs is air.
                val ax = (y - turned.y(a)) / l1; val ay = -(x - turned.x(a)) / l1
                val bx = (turned.y(b) - y) / l2; val by2 = -(turned.x(b) - x) / l2
                val open = 1 + ax * bx + ay * by2
                if (open < 0.22f) {
                    out.add(x + ax * by, y + ay * by)
                    out.add(x + bx * by, y + by2 * by)
                } else {
                    out.add(x + (ax + bx) / open * by, y + (ay + by2) / open * by)
                }
            }
            // From its furthest corner one way: one that's really there, and the same one on every layer.
            val corner = (0 until out.count).maxByOrNull { out.x(it) * 0.8f + out.y(it) * 0.6f } ?: return null
            val done = tidy(out.from(corner))
            if (done.count < 3) return null
            val grown = done.area()
            return if (hole) done.takeIf { grown < -0.005f } else done.takeIf { grown > 0.005f }
        }

        /** A line [half] wide to each side. */
        private fun stroke(p: Points, half: Float): Points? {
            val line = Points()
            for (i in 0 until p.count) if (line.count == 0 || distance(line.x(line.count - 1), line.y(line.count - 1), p.x(i), p.y(i)) > 0.02f) line.add(p.x(i), p.y(i))
            val n = line.count
            if (n < 2) return null
            val left = Points(); val right = Points()
            for (i in 0 until n) {
                val a = max(0, i - 1); val b = min(n - 1, i + 1)
                var dx = line.x(b) - line.x(a); var dy = line.y(b) - line.y(a)
                val l = sqrt(dx * dx + dy * dy)
                if (l < 1e-5f) continue
                dx = dx / l * half; dy = dy / l * half
                // As long as what it printed: the ends are round.
                val ex = if (i == 0) -dx else if (i == n - 1) dx else 0f
                val ey = if (i == 0) -dy else if (i == n - 1) dy else 0f
                right.add(line.x(i) + dy + ex, line.y(i) - dx + ey)
                left.add(line.x(i) - dy + ex, line.y(i) + dx + ey)
            }
            for (i in left.count - 1 downTo 0) right.add(left.x(i), left.y(i))
            return tidy(right).takeIf { it.count >= 3 && abs(it.area()) > 0.01f }?.let { if (it.area() < 0) it.reversed() else it }
        }
    }
}
