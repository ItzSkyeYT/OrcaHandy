package dev.skye.orcahandy.core.slicer.scene

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Cuts a flat polygon with holes into triangles. A port of Mapbox's earcut (ISC licence, github.com/mapbox/earcut):
 * quick, and it copes with outlines that touch themselves, as walls read back from G-code sometimes do.
 */
internal object Earcut {
    private class Node(val i: Int, val x: Double, val y: Double) {
        lateinit var prev: Node
        lateinit var next: Node
        var z = 0
        var prevZ: Node? = null
        var nextZ: Node? = null
    }

    /** [points] are x, y pairs, the outline first; [holes] is where each hole starts (a point's number). Gives point numbers, three a triangle. */
    fun cut(points: FloatArray, holes: IntArray = IntArray(0)): IntArray {
        val n = points.size / 2
        val out = Ints(max(0, n + 2 * holes.size) * 3)
        var outer = ring(points, 0, holes.firstOrNull() ?: n, true) ?: return IntArray(0)
        if (outer.next === outer.prev) return IntArray(0)
        if (holes.isNotEmpty()) outer = withoutHoles(points, holes, outer)
        var minX = 0.0; var minY = 0.0; var inverse = 0.0
        if (n > 80) {
            var maxX = Double.NEGATIVE_INFINITY; var maxY = Double.NEGATIVE_INFINITY
            minX = Double.POSITIVE_INFINITY; minY = Double.POSITIVE_INFINITY
            for (k in 0 until (holes.firstOrNull() ?: n)) {
                val x = points[k * 2].toDouble(); val y = points[k * 2 + 1].toDouble()
                minX = min(minX, x); minY = min(minY, y); maxX = max(maxX, x); maxY = max(maxY, y)
            }
            val size = max(maxX - minX, maxY - minY)
            inverse = if (size != 0.0) 32767 / size else 0.0
        }
        linked(outer, out, minX, minY, inverse, 0)
        return out.toArray()
    }

    private class Ints(expected: Int) {
        private var data = IntArray(max(expected, 12))
        private var size = 0
        fun add(a: Int, b: Int, c: Int) {
            if (size + 3 > data.size) data = data.copyOf(data.size * 2)
            data[size++] = a; data[size++] = b; data[size++] = c
        }
        fun toArray() = data.copyOf(size)
    }

    private fun ring(p: FloatArray, start: Int, end: Int, clockwise: Boolean): Node? {
        var sum = 0.0
        var j = end - 1
        for (i in start until end) {
            sum += (p[j * 2].toDouble() - p[i * 2]) * (p[i * 2 + 1].toDouble() + p[j * 2 + 1])
            j = i
        }
        var last: Node? = null
        val order = if (clockwise == (sum > 0)) (start until end) else (end - 1 downTo start)
        for (i in order) last = insert(i, p[i * 2].toDouble(), p[i * 2 + 1].toDouble(), last)
        if (last != null && same(last, last.next)) {
            remove(last)
            last = last.next
        }
        return last
    }

    private fun filter(start: Node, until: Node = start): Node {
        var end = until
        var p = start
        do {
            var again = false
            if (same(p, p.next) || area(p.prev, p, p.next) == 0.0) {
                remove(p)
                end = p.prev
                p = end
                if (p === p.next) break
                again = true
            } else {
                p = p.next
            }
        } while (again || p !== end)
        return end
    }

    private fun linked(from: Node, out: Ints, minX: Double, minY: Double, inverse: Double, pass: Int) {
        var ear = from
        if (pass == 0 && inverse != 0.0) index(ear, minX, minY, inverse)
        var stop = ear
        while (ear.prev !== ear.next) {
            val prev = ear.prev
            val next = ear.next
            if (if (inverse != 0.0) isEarHashed(ear, minX, minY, inverse) else isEar(ear)) {
                out.add(prev.i, ear.i, next.i)
                remove(ear)
                ear = next.next
                stop = next.next
                continue
            }
            ear = next
            if (ear === stop) {
                when (pass) {
                    0 -> linked(filter(ear), out, minX, minY, inverse, 1)
                    1 -> linked(cure(filter(ear), out), out, minX, minY, inverse, 2)
                    else -> split(ear, out, minX, minY, inverse)
                }
                break
            }
        }
    }

    private fun isEar(ear: Node): Boolean {
        val a = ear.prev; val c = ear.next
        if (area(a, ear, c) >= 0) return false
        val x0 = min(a.x, min(ear.x, c.x)); val y0 = min(a.y, min(ear.y, c.y))
        val x1 = max(a.x, max(ear.x, c.x)); val y1 = max(a.y, max(ear.y, c.y))
        var p = c.next
        while (p !== a) {
            if (p.x in x0..x1 && p.y in y0..y1 && inside(a, ear, c, p.x, p.y) && area(p.prev, p, p.next) >= 0) return false
            p = p.next
        }
        return true
    }

    private fun isEarHashed(ear: Node, minX: Double, minY: Double, inverse: Double): Boolean {
        val a = ear.prev; val c = ear.next
        if (area(a, ear, c) >= 0) return false
        val x0 = min(a.x, min(ear.x, c.x)); val y0 = min(a.y, min(ear.y, c.y))
        val x1 = max(a.x, max(ear.x, c.x)); val y1 = max(a.y, max(ear.y, c.y))
        val minZ = order(x0, y0, minX, minY, inverse); val maxZ = order(x1, y1, minX, minY, inverse)
        fun blocks(p: Node) = p.x in x0..x1 && p.y in y0..y1 && p !== a && p !== c && inside(a, ear, c, p.x, p.y) && area(p.prev, p, p.next) >= 0
        var p = ear.prevZ
        while (p != null && p.z >= minZ) { if (blocks(p)) return false; p = p.prevZ }
        p = ear.nextZ
        while (p != null && p.z <= maxZ) { if (blocks(p)) return false; p = p.nextZ }
        return true
    }

    /** Takes out places where the outline crosses itself over one corner. */
    private fun cure(from: Node, out: Ints): Node {
        var start = from
        var p = start
        do {
            val a = p.prev
            val b = p.next.next
            if (!same(a, b) && crosses(a, p, p.next, b) && within(a, b) && within(b, a)) {
                out.add(a.i, p.i, b.i)
                remove(p)
                remove(p.next)
                start = b
                p = b
            }
            p = p.next
        } while (p !== start)
        return filter(p)
    }

    private fun split(start: Node, out: Ints, minX: Double, minY: Double, inverse: Double) {
        var a = start
        do {
            var b = a.next.next
            while (b !== a.prev) {
                if (a.i != b.i && isDiagonal(a, b)) {
                    val c = cutAcross(a, b)
                    linked(filter(a, a.next), out, minX, minY, inverse, 0)
                    linked(filter(c, c.next), out, minX, minY, inverse, 0)
                    return
                }
                b = b.next
            }
            a = a.next
        } while (a !== start)
    }

    private fun withoutHoles(p: FloatArray, holes: IntArray, from: Node): Node {
        var outer = from
        holes.indices.mapNotNull { k -> ring(p, holes[k], holes.getOrElse(k + 1) { p.size / 2 }, false)?.let(::leftmost) }
            .sortedWith(compareBy({ it.x }, { it.y }))
            .forEach { hole ->
                val bridge = bridge(hole, outer) ?: return@forEach
                val back = cutAcross(bridge, hole)
                filter(back, back.next)
                outer = filter(bridge, bridge.next)
            }
        return outer
    }

    private fun bridge(hole: Node, outer: Node): Node? {
        var p = outer
        val hx = hole.x; val hy = hole.y
        var qx = Double.NEGATIVE_INFINITY
        var found: Node? = null
        do {
            if (hy <= p.y && hy >= p.next.y && p.next.y != p.y) {
                val x = p.x + (hy - p.y) * (p.next.x - p.x) / (p.next.y - p.y)
                if (x <= hx && x > qx) {
                    qx = x
                    found = if (p.x < p.next.x) p else p.next
                    if (x == hx) return found
                }
            }
            p = p.next
        } while (p !== outer)
        var m = found ?: return null
        val stop = m
        val mx = m.x; val my = m.y
        var best = Double.POSITIVE_INFINITY
        p = m
        do {
            if (hx >= p.x && p.x >= mx && hx != p.x &&
                inside(if (hy < my) hx else qx, hy, mx, my, if (hy < my) qx else hx, hy, p.x, p.y)
            ) {
                val tan = abs(hy - p.y) / (hx - p.x)
                if (within(p, hole) && (tan < best || (tan == best && (p.x > m.x || (p.x == m.x && area(m.prev, m, p.prev) < 0 && area(p.next, m, m.next) < 0))))) {
                    m = p
                    best = tan
                }
            }
            p = p.next
        } while (p !== stop)
        return m
    }

    private fun leftmost(start: Node): Node {
        var p = start
        var left = start
        do {
            if (p.x < left.x || (p.x == left.x && p.y < left.y)) left = p
            p = p.next
        } while (p !== start)
        return left
    }

    private fun index(start: Node, minX: Double, minY: Double, inverse: Double) {
        val all = ArrayList<Node>()
        var p = start
        do {
            p.z = order(p.x, p.y, minX, minY, inverse)
            all += p
            p = p.next
        } while (p !== start)
        all.sortBy { it.z }
        all.forEachIndexed { i, node -> node.prevZ = all.getOrNull(i - 1); node.nextZ = all.getOrNull(i + 1) }
    }

    /** A point's place along a curve that keeps neighbours together. */
    private fun order(px: Double, py: Double, minX: Double, minY: Double, inverse: Double): Int {
        fun spread(v: Int): Int {
            var x = v
            x = (x or (x shl 8)) and 0x00FF00FF
            x = (x or (x shl 4)) and 0x0F0F0F0F
            x = (x or (x shl 2)) and 0x33333333
            return (x or (x shl 1)) and 0x55555555
        }
        val x = ((px - minX) * inverse).toInt().coerceIn(0, 32767)
        val y = ((py - minY) * inverse).toInt().coerceIn(0, 32767)
        return spread(x) or (spread(y) shl 1)
    }

    private fun inside(a: Node, b: Node, c: Node, px: Double, py: Double) = inside(a.x, a.y, b.x, b.y, c.x, c.y, px, py)

    private fun inside(ax: Double, ay: Double, bx: Double, by: Double, cx: Double, cy: Double, px: Double, py: Double) =
        (cx - px) * (ay - py) >= (ax - px) * (cy - py) && (ax - px) * (by - py) >= (bx - px) * (ay - py) && (bx - px) * (cy - py) >= (cx - px) * (by - py)

    private fun isDiagonal(a: Node, b: Node): Boolean =
        a.next.i != b.i && a.prev.i != b.i && !crossesAny(a, b) &&
            (
                (within(a, b) && within(b, a) && middleInside(a, b) && (area(a.prev, a, b.prev) != 0.0 || area(a, b.prev, b) != 0.0)) ||
                    (same(a, b) && area(a.prev, a, a.next) > 0 && area(b.prev, b, b.next) > 0)
                )

    private fun area(p: Node, q: Node, r: Node) = (q.y - p.y) * (r.x - q.x) - (q.x - p.x) * (r.y - q.y)
    private fun same(a: Node, b: Node) = a.x == b.x && a.y == b.y

    private fun crosses(p1: Node, q1: Node, p2: Node, q2: Node): Boolean {
        fun side(p: Node, q: Node, r: Node) = area(p, q, r).let { if (it > 0) 1 else if (it < 0) -1 else 0 }
        fun on(p: Node, q: Node, r: Node) = q.x <= max(p.x, r.x) && q.x >= min(p.x, r.x) && q.y <= max(p.y, r.y) && q.y >= min(p.y, r.y)
        val o1 = side(p1, q1, p2); val o2 = side(p1, q1, q2); val o3 = side(p2, q2, p1); val o4 = side(p2, q2, q1)
        return (o1 != o2 && o3 != o4) || (o1 == 0 && on(p1, p2, q1)) || (o2 == 0 && on(p1, q2, q1)) || (o3 == 0 && on(p2, p1, q2)) || (o4 == 0 && on(p2, q1, q2))
    }

    private fun crossesAny(a: Node, b: Node): Boolean {
        var p = a
        do {
            if (p.i != a.i && p.next.i != a.i && p.i != b.i && p.next.i != b.i && crosses(p, p.next, a, b)) return true
            p = p.next
        } while (p !== a)
        return false
    }

    /** Whether the line from [a] to [b] starts out inside the outline. */
    private fun within(a: Node, b: Node) =
        if (area(a.prev, a, a.next) < 0) area(a, b, a.next) >= 0 && area(a, a.prev, b) >= 0
        else area(a, b, a.prev) < 0 || area(a, a.next, b) < 0

    private fun middleInside(a: Node, b: Node): Boolean {
        var p = a
        var isInside = false
        val px = (a.x + b.x) / 2; val py = (a.y + b.y) / 2
        do {
            if ((p.y > py) != (p.next.y > py) && p.next.y != p.y && px < (p.next.x - p.x) * (py - p.y) / (p.next.y - p.y) + p.x) isInside = !isInside
            p = p.next
        } while (p !== a)
        return isInside
    }

    /** Joins two corners with a line there and back: one ring becomes two, or a hole becomes part of the outline. */
    private fun cutAcross(a: Node, b: Node): Node {
        val a2 = Node(a.i, a.x, a.y)
        val b2 = Node(b.i, b.x, b.y)
        val an = a.next; val bp = b.prev
        a.next = b; b.prev = a
        a2.next = an; an.prev = a2
        b2.next = a2; a2.prev = b2
        bp.next = b2; b2.prev = bp
        return b2
    }

    private fun insert(i: Int, x: Double, y: Double, last: Node?): Node {
        val p = Node(i, x, y)
        if (last == null) {
            p.prev = p
            p.next = p
        } else {
            p.next = last.next
            p.prev = last
            last.next.prev = p
            last.next = p
        }
        return p
    }

    private fun remove(p: Node) {
        p.next.prev = p.prev
        p.prev.next = p.next
        p.prevZ?.nextZ = p.nextZ
        p.nextZ?.prevZ = p.prevZ
    }
}
