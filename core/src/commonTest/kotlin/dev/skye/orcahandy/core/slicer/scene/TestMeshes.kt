package dev.skye.orcahandy.core.slicer.scene

import dev.skye.orcahandy.core.ByteSink
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** Small meshes for the tests, counter-clockwise seen from outside. */
object TestMeshes {
    fun box(x0: Float, y0: Float, z0: Float, x1: Float, y1: Float, z1: Float): Mesh {
        val v = arrayOf(
            floatArrayOf(x0, y0, z0), floatArrayOf(x1, y0, z0), floatArrayOf(x1, y1, z0), floatArrayOf(x0, y1, z0),
            floatArrayOf(x0, y0, z1), floatArrayOf(x1, y0, z1), floatArrayOf(x1, y1, z1), floatArrayOf(x0, y1, z1),
        )
        val tris = intArrayOf(
            0, 3, 2, 0, 2, 1, // bottom
            4, 5, 6, 4, 6, 7, // top
            0, 1, 5, 0, 5, 4, // front (y0)
            3, 7, 6, 3, 6, 2, // back (y1)
            0, 4, 7, 0, 7, 3, // left (x0)
            1, 2, 6, 1, 6, 5, // right (x1)
        )
        return Mesh(FloatArray(tris.size * 3) { v[tris[it / 3]][it % 3] })
    }

    fun cube(size: Float): Mesh = box(0f, 0f, 0f, size, size, size)

    fun tetrahedron(a: Vec3, b: Vec3, c: Vec3, d: Vec3): Mesh {
        // Make (a, b, c) face away from d.
        val n = (b - a).cross(c - a)
        val (p, q) = if (n.dot(d - a) > 0) c to b else b to c
        val faces = listOf(listOf(a, p, q), listOf(p, a, d), listOf(q, p, d), listOf(a, q, d))
        return Mesh(faces.flatMap { f -> f.flatMap { listOf(it.x, it.y, it.z) } }.toFloatArray())
    }

    fun regularTetrahedron(size: Float): Mesh = tetrahedron(
        Vec3(size, size, size), Vec3(size, -size, -size), Vec3(-size, size, -size), Vec3(-size, -size, size),
    )

    /** A UV sphere. */
    fun sphere(radius: Float, slices: Int, stacks: Int): Mesh {
        fun p(i: Int, j: Int): Vec3 {
            val theta = PI * j / stacks
            val phi = 2 * PI * i / slices
            return Vec3((radius * sin(theta) * cos(phi)).toFloat(), (radius * sin(theta) * sin(phi)).toFloat(), (radius * cos(theta)).toFloat())
        }
        val out = ArrayList<Float>()
        fun tri(a: Vec3, b: Vec3, c: Vec3) {
            if ((b - a).cross(c - a).length() < 1e-9f) return
            listOf(a, b, c).forEach { out.add(it.x); out.add(it.y); out.add(it.z) }
        }
        for (j in 0 until stacks) for (i in 0 until slices) {
            val a = p(i, j); val b = p(i + 1, j); val c = p(i + 1, j + 1); val d = p(i, j + 1)
            // Outward: going down the stacks then round.
            tri(a, d, c)
            tri(a, c, b)
        }
        return Mesh(out.toFloatArray())
    }

    fun binaryStl(mesh: Mesh, header: String = "binary"): ByteArray {
        val out = ByteSink(84 + mesh.triangleCount * 50)
        // The header in ASCII (anything else as '?', as Java's US_ASCII encoder writes it), padded to 80 bytes.
        out.write(header.map { if (it.code < 0x80) it.code.toByte() else '?'.code.toByte() }.toByteArray().copyOf(80))
        fun int(v: Int) { for (i in 0 until 4) out.write(v ushr (8 * i)) }
        int(mesh.triangleCount)
        for (t in 0 until mesh.triangleCount) {
            for (k in 0 until 3) int(mesh.normals[t * 9 + k].toRawBits())
            for (k in 0 until 9) int(mesh.positions[t * 9 + k].toRawBits())
            out.write(0)
            out.write(0)
        }
        return out.toByteArray()
    }

    fun asciiStl(mesh: Mesh): String = buildString {
        append("solid test\n")
        for (t in 0 until mesh.triangleCount) {
            append("  facet normal ${mesh.normals[t * 9]} ${mesh.normals[t * 9 + 1]} ${mesh.normals[t * 9 + 2]}\n")
            append("    outer loop\n")
            for (k in 0 until 3) {
                append("      vertex ${mesh.positions[t * 9 + k * 3]} ${mesh.positions[t * 9 + k * 3 + 1]} ${mesh.positions[t * 9 + k * 3 + 2]}\n")
            }
            append("    endloop\n  endfacet\n")
        }
        append("endsolid test\n")
    }

    fun near(a: Float, b: Float, eps: Float = 1e-4f): Boolean = abs(a - b) <= eps

    fun near(a: Vec3, b: Vec3, eps: Float = 1e-4f): Boolean = (a - b).length() <= eps
}
