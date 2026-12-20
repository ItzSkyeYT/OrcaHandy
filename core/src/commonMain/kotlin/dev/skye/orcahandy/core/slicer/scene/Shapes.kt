package dev.skye.orcahandy.core.slicer.scene

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Simple bodies to add to a model, closed and facing out. */
enum class Shape(val label: String) {
    BLOCK("Block"), CYLINDER("Cylinder"), BALL("Ball"), CONE("Cone");

    /** [size] mm wide and as high. */
    fun mesh(size: Float = 20f): Mesh {
        val out = ArrayList<Float>()
        fun corner(a: Vec3, b: Vec3, c: Vec3) {
            for (v in arrayOf(a, b, c)) { out += v.x; out += v.y; out += v.z }
        }
        fun side(a: Vec3, b: Vec3, c: Vec3, d: Vec3) { corner(a, b, c); corner(a, c, d) }
        val r = size / 2
        fun round(i: Int, radius: Float, z: Float): Vec3 {
            val turn = 2 * PI * (i % AROUND) / AROUND
            return Vec3((radius * cos(turn)).toFloat(), (radius * sin(turn)).toFloat(), z)
        }
        when (this) {
            BLOCK -> {
                val (a, b, c, d) = listOf(Vec2(-r, -r), Vec2(r, -r), Vec2(r, r), Vec2(-r, r)).map { Vec3(it.x, it.y, 0f) }
                val (e, f, g, h) = listOf(a, b, c, d).map { Vec3(it.x, it.y, size) }
                side(a, d, c, b); side(e, f, g, h)
                side(a, b, f, e); side(b, c, g, f); side(c, d, h, g); side(d, a, e, h)
            }
            CYLINDER, CONE -> {
                val foot = Vec3(0f, 0f, 0f)
                val top = Vec3(0f, 0f, size)
                for (i in 0 until AROUND) {
                    val a = round(i, r, 0f)
                    val b = round(i + 1, r, 0f)
                    corner(foot, b, a)
                    if (this == CONE) corner(a, b, top) else {
                        val c = round(i + 1, r, size)
                        val d = round(i, r, size)
                        side(a, b, c, d)
                        corner(top, d, c)
                    }
                }
            }
            BALL -> {
                val rings = AROUND / 2
                fun at(ring: Int, i: Int): Vec3 {
                    // The poles are one point each, whichever way round.
                    if (ring == 0) return Vec3(0f, 0f, 0f)
                    if (ring == rings) return Vec3(0f, 0f, size)
                    val up = PI * ring / rings
                    return round(i, (r * sin(up)).toFloat(), (r - r * cos(up)).toFloat())
                }
                for (ring in 0 until rings) for (i in 0 until AROUND) {
                    val a = at(ring, i)
                    val b = at(ring, i + 1)
                    val c = at(ring + 1, i + 1)
                    val d = at(ring + 1, i)
                    if (ring > 0) corner(a, b, c)
                    if (ring < rings - 1) corner(a, c, d)
                    // At the foot the first triangle has no length, at the top the second: the other one closes it.
                }
            }
        }
        return Mesh(out.toFloatArray())
    }

    private companion object {
        const val AROUND = 96
    }
}

/**
 * Several bodies as one, each where its own placement puts it. They're kept whole, the overlapping parts too: the engine
 * fills what's inside any of them once (tried with it: two blocks half into each other weigh what one as long does).
 */
fun joined(bodies: List<Pair<Mesh, Mat4>>): Mesh {
    val out = FloatArray(bodies.sumOf { it.first.positions.size })
    var at = 0
    for ((mesh, place) in bodies) {
        val p = mesh.positions
        // A mirrored one has its outside in: its corners go the other way round.
        val mirrored = place.determinant3() < 0f
        var i = 0
        while (i < p.size) {
            for (k in 0..2) {
                val from = i + 3 * (if (mirrored) 2 - k else k)
                val v = place.transformPoint(Vec3(p[from], p[from + 1], p[from + 2]))
                out[at++] = v.x; out[at++] = v.y; out[at++] = v.z
            }
            i += 9
        }
    }
    return Mesh(out)
}
