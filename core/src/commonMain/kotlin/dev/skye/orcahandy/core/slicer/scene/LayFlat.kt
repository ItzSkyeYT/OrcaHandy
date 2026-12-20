package dev.skye.orcahandy.core.slicer.scene

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sqrt

/**
 * A face an object can be laid on: its outward normal (world), its outline (world, convex,
 * counter-clockwise seen from outside, pulled in a little from the edges, corners rounded, and
 * lifted 0.1 mm off the surface so it can be drawn over it: fan-triangulate from the first corner)
 * and its area (mm²).
 */
data class FlatFace(val normal: Vec3, val outline: List<Vec3>, val area: Float)

/**
 * Orca's "lay on face" tool, with few faces instead of every one: the convex hull's triangles are merged into planes where
 * their normals agree within about a degree, and of those only two kinds are offered, the ones that are really flat on the
 * model and the ones it would come to rest on by itself, and of several that face nearly the same way only the best.
 *
 * Orca offers every plane over 5 mm². That's 315 on a Stanford bunny, a cobweb under a finger; here it's six.
 */
object LayFlat {
    private val SAME_PLANE = cos(1.0 * PI / 180.0)
    /** These say which way a plane faces; the rest, up to a degree off, only widen it. */
    private val FLAT = cos(0.1 * PI / 180.0)
    private val SHARP_CORNER = cos(1.0 * PI / 180.0)
    /** As flat as the plane: a triangle of the model this near to its direction, and to it. */
    private val TOUCHES = cos(1.5 * PI / 180.0).toFloat()
    private const val TOUCH_GAP = 0.05f
    /** Two that face less than this apart are one choice. */
    private val APART = cos(30.0 * PI / 180.0).toFloat()
    private const val MAX_FACES = 16

    /** A plane of the hull before it's chosen: its [width] where it's narrowest, if the model would [rest] on it, and how much of the model is flat on it. */
    private class Plane(val face: FlatFace, val height: Float, val width: Float, val rest: Boolean) { var touch = 0f }
    private const val LIFT = 0.1f

    /** The faces of [mesh] placed by [transform] (an object's [PlateObject.transform]), biggest first. */
    fun faces(mesh: Mesh, transform: Mat4): List<FlatFace> {
        val hull = mesh.hull
        val tris = hull.triangles
        val tc = tris.size / 3
        if (tc == 0) return emptyList()
        // Hull corners in world coordinates (the hull of the moved mesh is the moved hull).
        val pc = hull.points.size / 3
        val wp = DoubleArray(pc * 3)
        for (i in 0 until pc) {
            val v = transform.transformPoint(Vec3(hull.points[i * 3], hull.points[i * 3 + 1], hull.points[i * 3 + 2]))
            wp[i * 3] = v.x.toDouble(); wp[i * 3 + 1] = v.y.toDouble(); wp[i * 3 + 2] = v.z.toDouble()
        }
        val flip = transform.determinant3() < 0f // a mirror turns the corners' order around
        val normals = DoubleArray(tc * 3)
        val areas = DoubleArray(tc)
        for (t in 0 until tc) {
            val a = tris[t * 3]; val b = tris[t * 3 + if (flip) 2 else 1]; val c = tris[t * 3 + if (flip) 1 else 2]
            val ux = wp[b * 3] - wp[a * 3]; val uy = wp[b * 3 + 1] - wp[a * 3 + 1]; val uz = wp[b * 3 + 2] - wp[a * 3 + 2]
            val vx = wp[c * 3] - wp[a * 3]; val vy = wp[c * 3 + 1] - wp[a * 3 + 1]; val vz = wp[c * 3 + 2] - wp[a * 3 + 2]
            val nx = uy * vz - uz * vy; val ny = uz * vx - ux * vz; val nz = ux * vy - uy * vx
            val l = sqrt(nx * nx + ny * ny + nz * nz)
            areas[t] = l / 2.0
            if (l > 0.0) { normals[t * 3] = nx / l; normals[t * 3 + 1] = ny / l; normals[t * 3 + 2] = nz / l }
        }
        // Neighbours across each edge.
        val edgeOwner = HashMap<Long, Int>(tc * 4)
        for (t in 0 until tc) for (e in 0 until 3) edgeOwner[edgeKey(tris[t * 3 + e], tris[t * 3 + (e + 1) % 3])] = t
        val group = IntArray(tc) { -1 }
        val com = transform.transformPoint(mesh.centroid)
        val planes = ArrayList<Plane>()
        // The biggest first: a plane is as its biggest triangle lies.
        for (seed in (0 until tc).sortedByDescending { areas[it] }) {
            if (group[seed] >= 0 || areas[seed] == 0.0) continue
            val sx = normals[seed * 3]; val sy = normals[seed * 3 + 1]; val sz = normals[seed * 3 + 2]
            val members = ArrayList<Int>()
            val todo = ArrayDeque<Int>()
            group[seed] = seed
            todo.addLast(seed)
            while (todo.isNotEmpty()) {
                val t = todo.removeLast()
                members.add(t)
                for (e in 0 until 3) {
                    val o = edgeOwner[edgeKey(tris[t * 3 + (e + 1) % 3], tris[t * 3 + e])] ?: continue
                    if (group[o] >= 0) continue
                    val d = normals[o * 3] * sx + normals[o * 3 + 1] * sy + normals[o * 3 + 2] * sz
                    if (areas[o] > 0.0 && d >= SAME_PLANE) {
                        group[o] = seed
                        todo.addLast(o)
                    }
                }
            }
            planeFrom(members, tris, wp, normals, areas, com)?.let { planes.add(it) }
        }
        return chosen(mesh, transform, flip, planes, areas.sum().toFloat())
    }

    /** The faces of [mesh] at [scale], neither turned nor put anywhere: what [placed] turns along with an object. */
    fun faces(mesh: Mesh, scale: Vec3): List<FlatFace> {
        val c = mesh.bounds.center
        return faces(mesh, Mat4.scale(scale.x, scale.y, scale.z) * Mat4.translation(-c.x, -c.y, -c.z))
    }

    /** [faces] of [o]'s mesh at its scale, as [o] lies now. Turning a model doesn't change which faces it has, and finding them takes a while. */
    fun placed(faces: List<FlatFace>, mesh: Mesh, o: PlateObject): List<FlatFace> {
        val middle = o.transform(mesh).transformPoint(mesh.bounds.center)
        return faces.map { f -> FlatFace(o.rotation.rotate(f.normal), f.outline.map { o.rotation.rotate(it) + middle }, f.area) }
    }

    /** The few of [planes] worth offering, the best first. */
    private fun chosen(mesh: Mesh, transform: Mat4, flip: Boolean, planes: List<Plane>, whole: Float): List<FlatFace> {
        val size = sqrt(whole)
        val could = planes.filter { it.face.area >= minOf(5f, 0.01f * whole) && it.width >= minOf(1.5f, 0.03f * size) }
        touch(mesh, transform, flip, could)
        val good = could.filter { p ->
            (p.touch >= 0.3f * p.face.area && p.face.area >= 0.002f * whole) ||
                (p.rest && p.face.area >= 0.005f * whole && p.width >= minOf(3f, 0.05f * size))
        }
        val kept = ArrayList<FlatFace>()
        // What's really flat on the model goes before what only spans its hollows.
        for (p in good.sortedByDescending { it.face.area + 10f * minOf(it.touch, it.face.area) }) {
            if (kept.size < MAX_FACES && kept.all { it.normal.dot(p.face.normal) < APART }) kept.add(p.face)
        }
        return kept
    }

    /** Adds up, for each of [planes], the model's own triangles that lie in it. */
    private fun touch(mesh: Mesh, transform: Mat4, flip: Boolean, planes: List<Plane>) {
        if (planes.isEmpty()) return
        // By the side they face most, so a triangle is only held against a few of them.
        fun side(x: Float, y: Float, z: Float): Int {
            val ax = kotlin.math.abs(x); val ay = kotlin.math.abs(y); val az = kotlin.math.abs(z)
            return if (ax >= ay && ax >= az) (if (x > 0) 0 else 1) else if (ay >= az) (if (y > 0) 2 else 3) else if (z > 0) 4 else 5
        }
        val sides = List(6) { k ->
            planes.filter { p ->
                val n = p.face.normal
                val most = maxOf(kotlin.math.abs(n.x), kotlin.math.abs(n.y), kotlin.math.abs(n.z))
                val here = when (k) { 0 -> n.x; 1 -> -n.x; 2 -> n.y; 3 -> -n.y; 4 -> n.z; else -> -n.z }
                here > most - 0.08f
            }
        }
        val p = mesh.positions
        val m = transform.m
        val turn = if (flip) -1f else 1f
        // Plain numbers: a million triangles, and a finger waiting.
        for (t in 0 until mesh.triangleCount) {
            val i = t * 9
            val ux = p[i + 3] - p[i]; val uy = p[i + 4] - p[i + 1]; val uz = p[i + 5] - p[i + 2]
            val vx = p[i + 6] - p[i]; val vy = p[i + 7] - p[i + 1]; val vz = p[i + 8] - p[i + 2]
            val ax = m[0] * ux + m[4] * uy + m[8] * uz; val ay = m[1] * ux + m[5] * uy + m[9] * uz; val az = m[2] * ux + m[6] * uy + m[10] * uz
            val bx = m[0] * vx + m[4] * vy + m[8] * vz; val by = m[1] * vx + m[5] * vy + m[9] * vz; val bz = m[2] * vx + m[6] * vy + m[10] * vz
            val nx = turn * (ay * bz - az * by); val ny = turn * (az * bx - ax * bz); val nz = turn * (ax * by - ay * bx)
            val l = sqrt(nx * nx + ny * ny + nz * nz)
            if (l <= 0f) continue
            val near = sides[side(nx, ny, nz)]
            for (k in near.indices) {
                val plane = near[k]
                val f = plane.face.normal
                if (nx * f.x + ny * f.y + nz * f.z < TOUCHES * l) continue
                val x = p[i] + (ux + vx) / 3f; val y = p[i + 1] + (uy + vy) / 3f; val z = p[i + 2] + (uz + vz) / 3f
                val at = (m[0] * x + m[4] * y + m[8] * z + m[12]) * f.x + (m[1] * x + m[5] * y + m[9] * z + m[13]) * f.y +
                    (m[2] * x + m[6] * y + m[10] * z + m[14]) * f.z
                if (plane.height - at < TOUCH_GAP) plane.touch += l / 2f
            }
        }
    }

    /** The nearest of [faces] that [ray] goes through from the front, or null. */
    fun hit(ray: Ray, faces: List<FlatFace>): FlatFace? {
        var best: FlatFace? = null
        var bestT = Float.POSITIVE_INFINITY
        for (face in faces) {
            val toward = face.normal.dot(ray.dir)
            if (toward >= -1e-5f) continue // seen from behind, or edge on
            val t = face.normal.dot(face.outline[0] - ray.origin) / toward
            if (t <= 0f || t >= bestT) continue
            val at = ray.at(t)
            // Convex and counter-clockwise from the front: inside is left of every edge. A fingertip's grace round it.
            val inside = face.outline.indices.all { i ->
                val a = face.outline[i]
                val edge = face.outline[(i + 1) % face.outline.size] - a
                edge.cross(at - a).dot(face.normal) >= -0.6f * edge.length()
            }
            if (inside) { best = face; bestT = t }
        }
        return best
    }

    /** The rotation that puts [face] on the bed (its normal to −Z), turning the object from [current]. */
    fun rotationToLay(face: FlatFace, current: Quat): Quat =
        (Quat.between(face.normal, Vec3(0f, 0f, -1f)) * current).normalized()

    private fun planeFrom(
        members: List<Int>,
        tris: IntArray,
        wp: DoubleArray,
        normals: DoubleArray,
        areas: DoubleArray,
        com: Vec3,
    ): Plane? {
        // Area-weighted normal of the triangles as good as flat with the first.
        var nx = 0.0; var ny = 0.0; var nz = 0.0
        val s = members[0]
        for (t in members) {
            val d = normals[t * 3] * normals[s * 3] + normals[t * 3 + 1] * normals[s * 3 + 1] + normals[t * 3 + 2] * normals[s * 3 + 2]
            if (d < FLAT) continue
            nx += normals[t * 3] * areas[t]; ny += normals[t * 3 + 1] * areas[t]; nz += normals[t * 3 + 2] * areas[t]
        }
        val normal = Vec3(nx.toFloat(), ny.toFloat(), nz.toFloat()).normalized()
        if (normal == Vec3.ZERO) return null
        // A frame in the plane: u, v, normal.
        val u = (if (kotlin.math.abs(normal.z) < 0.9f) Vec3.Z else Vec3.X).cross(normal).normalized()
        val v = normal.cross(u)
        val corners = LinkedHashSet<Int>()
        for (t in members) for (k in 0 until 3) corners.add(tris[t * 3 + k])
        var height = -Double.MAX_VALUE
        val xs = FloatArray(corners.size)
        val ys = FloatArray(corners.size)
        corners.forEachIndexed { i, c ->
            val p = Vec3(wp[c * 3].toFloat(), wp[c * 3 + 1].toFloat(), wp[c * 3 + 2].toFloat())
            xs[i] = p.dot(u); ys[i] = p.dot(v)
            height = maxOf(height, p.dot(normal).toDouble())
        }
        val poly = Polygons.convexHull(xs, ys, corners.size)
        if (poly.size < 3) return null
        val polyArea = Polygons.area(poly)
        if (polyArea <= 0f) return null
        // Slivers: a corner sharper than a degree.
        for (i in poly.indices) {
            val prev = poly[(i + poly.size - 1) % poly.size] - poly[i]
            val next = poly[(i + 1) % poly.size] - poly[i]
            val lp = prev.length(); val ln = next.length()
            if (lp == 0f || ln == 0f) return null
            if (prev.dot(next) / (lp * ln) > SHARP_CORNER) return null
        }
        val outline = rounded(shrunk(poly)).map { q ->
            u * q.x + v * q.y + normal * (height.toFloat() + LIFT)
        }
        val middle = Vec2(com.dot(u), com.dot(v))
        val width = poly.indices.minOf { i ->
            val e = poly[(i + 1) % poly.size] - poly[i]
            val l = e.length()
            poly.maxOf { q -> kotlin.math.abs((q.x - poly[i].x) * e.y - (q.y - poly[i].y) * e.x) / l }
        }
        return Plane(FlatFace(normal, outline, polyArea), height.toFloat(), width, Polygons.contains(poly, middle, 1e-3f))
    }

    /** Pulled 10% towards the middle so the outline doesn't touch the object's edges. */
    private fun shrunk(poly: List<Vec2>): List<Vec2> {
        var cx = 0f; var cy = 0f
        poly.forEach { cx += it.x; cy += it.y }
        val c = Vec2(cx / poly.size, cy / poly.size)
        return poly.map { it * 0.9f + c * 0.1f }
    }

    /** Corners rounded by cutting them a few times (the outline stays convex). */
    private fun rounded(poly: List<Vec2>): List<Vec2> {
        var cur = poly
        repeat(3) {
            val next = ArrayList<Vec2>(cur.size * 2)
            for (i in cur.indices) {
                val a = cur[i]
                val b = cur[(i + 1) % cur.size]
                next.add(a * 0.8f + b * 0.2f)
                next.add(a * 0.2f + b * 0.8f)
            }
            cur = next
        }
        return cur
    }

    private fun edgeKey(a: Int, b: Int): Long = (a.toLong() shl 32) or (b.toLong() and 0xffffffffL)
}
