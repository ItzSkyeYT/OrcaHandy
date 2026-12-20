package dev.skye.orcahandy.core.slicer.scene

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** One object in a picture: its mesh, where it stands (a plate transform, or identity), its colour (0xAARRGGBB). */
class PicturePart(val mesh: Mesh, val transform: Mat4, val colour: Int)

/**
 * A small shaded picture of models, drawn on the CPU: the Files tab's cards and a slice's plate picture,
 * which OrcaSlicer draws with OpenGL and our engine can't, having no screen.
 *
 * Seen from the front, a little from the right and above, like OrcaSlicer's thumbnails; flat shading from one
 * light plus some ambient light, both sides of a triangle lit alike (so a mesh with flipped triangles still
 * looks right); a depth buffer; drawn at [supersample] times the size and averaged down for smooth edges.
 * Transparent around the models. Returns [size]×[size] ARGB pixels (not premultiplied), row by row from the top.
 */
object MeshPicture {
    /** From the front (−Y on a Bambu plate), a little to the right, from above. */
    internal val VIEW_DIR = Vec3(0.45f, -1f, 0.8f).normalized()

    /** The light, in view space: from the upper left, towards the model. */
    private val LIGHT = Vec3(-0.35f, 0.55f, 1f).normalized()

    /** The brightest channel of the darkest colour drawn. */
    private const val DARKEST = 96

    /** The room around the model, as a share of the picture. */
    const val MARGIN = 0.06f

    fun render(parts: List<PicturePart>, size: Int, supersample: Int = 2, margin: Float = MARGIN): IntArray {
        require(size > 0 && supersample > 0)
        val s = size * supersample
        val out = IntArray(size * size)
        val triangles = parts.sumOf { it.mesh.triangleCount }
        if (triangles == 0) return out

        // Every corner into view space: x right, y up, z towards the eye.
        val view = Mat4.lookAt(VIEW_DIR, Vec3.ZERO, Vec3.Z)
        val xs = FloatArray(triangles * 3)
        val ys = FloatArray(triangles * 3)
        val zs = FloatArray(triangles * 3)
        val colours = IntArray(triangles)
        var t = 0
        var minX = Float.POSITIVE_INFINITY; var maxX = Float.NEGATIVE_INFINITY
        var minY = Float.POSITIVE_INFINITY; var maxY = Float.NEGATIVE_INFINITY
        for (part in parts) {
            val m = (view * part.transform).m
            val p = part.mesh.positions
            for (tri in 0 until part.mesh.triangleCount) {
                for (corner in 0 until 3) {
                    val i = tri * 9 + corner * 3
                    val c = t * 3 + corner
                    val x = p[i]; val y = p[i + 1]; val z = p[i + 2]
                    val vx = m[0] * x + m[4] * y + m[8] * z + m[12]
                    val vy = m[1] * x + m[5] * y + m[9] * z + m[13]
                    xs[c] = vx; ys[c] = vy
                    zs[c] = m[2] * x + m[6] * y + m[10] * z + m[14]
                    if (vx < minX) minX = vx
                    if (vx > maxX) maxX = vx
                    if (vy < minY) minY = vy
                    if (vy > maxY) maxY = vy
                }
                colours[t] = part.colour
                t++
            }
        }

        // Fit the whole thing in the square, centred.
        val extent = max(maxX - minX, maxY - minY).takeIf { it > 0f } ?: 1f
        val scale = s * (1f - 2f * margin) / extent
        val cx = (minX + maxX) / 2f
        val cy = (minY + maxY) / 2f
        val half = s / 2f
        for (c in xs.indices) {
            xs[c] = (xs[c] - cx) * scale + half
            ys[c] = half - (ys[c] - cy) * scale
        }

        val depth = FloatArray(s * s) { Float.NEGATIVE_INFINITY }
        val pixels = IntArray(s * s)
        for (tri in 0 until triangles) {
            val a = tri * 3; val b = a + 1; val c = a + 2
            val ax = xs[a]; val ay = ys[a]; val bx = xs[b]; val by = ys[b]; val qx = xs[c]; val qy = ys[c]
            val area = (bx - ax) * (qy - ay) - (by - ay) * (qx - ax)
            if (abs(area) < 1e-9f) continue
            val shade = shade(tri, xs, ys, zs, scale)
            val colour = lit(colours[tri], shade)
            val x0 = max(0, floor(min(ax, min(bx, qx))).toInt())
            val x1 = min(s - 1, ceil(max(ax, max(bx, qx))).toInt())
            val y0 = max(0, floor(min(ay, min(by, qy))).toInt())
            val y1 = min(s - 1, ceil(max(ay, max(by, qy))).toInt())
            val inv = 1f / area
            for (py in y0..y1) {
                val fy = py + 0.5f
                for (px in x0..x1) {
                    val fx = px + 0.5f
                    // Barycentric weights; the same sign as the area means inside.
                    val w0 = ((bx - fx) * (qy - fy) - (by - fy) * (qx - fx)) * inv
                    val w1 = ((qx - fx) * (ay - fy) - (qy - fy) * (ax - fx)) * inv
                    val w2 = 1f - w0 - w1
                    if (w0 < 0f || w1 < 0f || w2 < 0f) continue
                    val z = w0 * zs[a] + w1 * zs[b] + w2 * zs[c]
                    val k = py * s + px
                    if (z <= depth[k]) continue
                    depth[k] = z
                    pixels[k] = colour
                }
            }
        }

        // Average each supersample block; the edges get partial alpha.
        val n = supersample * supersample
        for (y in 0 until size) for (x in 0 until size) {
            var r = 0; var g = 0; var bl = 0; var count = 0
            for (dy in 0 until supersample) for (dx in 0 until supersample) {
                val p = pixels[(y * supersample + dy) * s + x * supersample + dx]
                if (p ushr 24 == 0) continue
                r += (p shr 16) and 0xFF; g += (p shr 8) and 0xFF; bl += p and 0xFF; count++
            }
            if (count > 0) {
                val alpha = (255 * count + n / 2) / n
                out[y * size + x] = (alpha shl 24) or ((r / count) shl 16) or ((g / count) shl 8) or (bl / count)
            }
        }
        return out
    }

    /** How lit a triangle is, 0..1, from its normal in view space (screen y points down, hence the minus). */
    private fun shade(tri: Int, xs: FloatArray, ys: FloatArray, zs: FloatArray, scale: Float): Float {
        val a = tri * 3; val b = a + 1; val c = a + 2
        val ux = xs[b] - xs[a]; val uy = -(ys[b] - ys[a]); val uz = (zs[b] - zs[a]) * scale
        val vx = xs[c] - xs[a]; val vy = -(ys[c] - ys[a]); val vz = (zs[c] - zs[a]) * scale
        val nx = uy * vz - uz * vy
        val ny = uz * vx - ux * vz
        val nz = ux * vy - uy * vx
        val len = sqrt(nx * nx + ny * ny + nz * nz)
        if (len == 0f) return 0.5f
        val diffuse = abs(nx * LIGHT.x + ny * LIGHT.y + nz * LIGHT.z) / len
        val facing = abs(nz) / len
        return (0.28f + 0.52f * diffuse + 0.2f * facing).coerceIn(0f, 1f)
    }

    private fun lit(colour: Int, shade: Float): Int {
        // Black filament would be a black blot whatever the light: the darkest colours are lifted to a dark grey.
        val lift = max(0, DARKEST - max((colour shr 16) and 0xFF, max((colour shr 8) and 0xFF, colour and 0xFF)))
        fun ch(v: Int) = ((v + lift) * shade).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (ch((colour shr 16) and 0xFF) shl 16) or (ch((colour shr 8) and 0xFF) shl 8) or ch(colour and 0xFF)
    }
}
