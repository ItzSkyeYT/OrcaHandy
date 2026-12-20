package dev.skye.orcahandy.core.slicer.gcode

import dev.skye.orcahandy.core.slicer.scene.Mesh
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * The shape a G-code file prints, for a picture of it (MeshPicture): the outer walls as upright strips and the top
 * surfaces as flat ones. For files that came without a picture of their own: old slices, and ones sliced on a PC
 * without a screen.
 *
 * A tall print keeps every second, fourth … layer's walls, made as much taller, once it passes [maxWalls].
 */
class GcodeShape(private val maxWalls: Int = 150_000, private val maxTops: Int = 80_000) : GcodeMoves.Sink {
    /** Strips as x0, y0, x1, y1, z, size (a wall's height, a top line's width), layer. */
    private class Strips {
        var data = FloatArray(7 * 1024)
        var count = 0

        fun add(x0: Float, y0: Float, x1: Float, y1: Float, z: Float, size: Float, layer: Float, at: Int = count) {
            val i = at * 7
            if (i + 7 > data.size) data = data.copyOf(data.size * 2)
            data[i] = x0; data[i + 1] = y0; data[i + 2] = x1; data[i + 3] = y1; data[i + 4] = z; data[i + 5] = size; data[i + 6] = layer
            if (at == count) count++
        }
    }

    private var walls = Strips()
    private var tops = Strips()
    /** Where the next top line goes once [maxTops] are kept: over the oldest, which later layers cover anyway. */
    private var oldestTop = 0
    private var px = 0f; private var py = 0f
    private var layer = 0
    private var layerZ = Float.NaN
    /** Only each [step]th layer's walls are kept. */
    private var step = 1

    override fun firstLabel() {
        walls = Strips(); tops = Strips(); oldestTop = 0
        layer = 0; layerZ = Float.NaN; step = 1
    }

    override fun move(x: Float, y: Float, z: Float, extrudes: Boolean, role: Int, width: Float, height: Float, feedrate: Float, tool: Int) {
        val x0 = px; val y0 = py
        px = x; py = y
        if (!extrudes) return
        val top = role == GcodeMoves.TOP_SURFACE || role == GcodeMoves.IRONING
        if (!top && role != GcodeMoves.OUTER_WALL && role != GcodeMoves.OVERHANG_WALL && role != GcodeMoves.UNLABELLED) return
        if (z != layerZ) {
            layerZ = z
            layer++
        }
        if (top) {
            if (tops.count < maxTops) tops.add(x0, y0, x, y, z, width, 0f)
            else {
                tops.add(x0, y0, x, y, z, width, 0f, at = oldestTop)
                oldestTop = (oldestTop + 1) % maxTops
            }
            return
        }
        if (layer % step != 0) return
        if (walls.count >= maxWalls) {
            thin()
            if (layer % step != 0) return
        }
        if (walls.count < maxWalls) walls.add(x0, y0, x, y, z, height, layer.toFloat())
    }

    /** Half the layers go; [toMesh] makes the others' walls taller. */
    private fun thin() {
        step *= 2
        val kept = Strips()
        val d = walls.data
        for (n in 0 until walls.count) {
            val i = n * 7
            if (d[i + 6].toInt() % step == 0) kept.add(d[i], d[i + 1], d[i + 2], d[i + 3], d[i + 4], d[i + 5], d[i + 6])
        }
        walls = kept
    }

    val isEmpty: Boolean get() = walls.count == 0 && tops.count == 0

    fun toMesh(): Mesh {
        val out = FloatArray((walls.count + tops.count) * 18)
        var o = 0
        fun corner(x: Float, y: Float, z: Float) { out[o++] = x; out[o++] = y; out[o++] = z }
        var d = walls.data
        for (n in 0 until walls.count) {
            val i = n * 7
            val top = d[i + 4]
            val low = max(0f, min(top, top - d[i + 5] * step))
            corner(d[i], d[i + 1], low); corner(d[i + 2], d[i + 3], low); corner(d[i + 2], d[i + 3], top)
            corner(d[i], d[i + 1], low); corner(d[i + 2], d[i + 3], top); corner(d[i], d[i + 1], top)
        }
        d = tops.data
        for (n in 0 until tops.count) {
            val i = n * 7
            val dx = d[i + 2] - d[i]; val dy = d[i + 3] - d[i + 1]
            val length = sqrt(dx * dx + dy * dy).takeIf { it > 1e-6f } ?: 1f
            // A little wider than printed, so no gaps show between the lines.
            val sx = -dy / length * d[i + 5] * 0.55f; val sy = dx / length * d[i + 5] * 0.55f
            val z = d[i + 4]
            corner(d[i] - sx, d[i + 1] - sy, z); corner(d[i + 2] - sx, d[i + 3] - sy, z); corner(d[i + 2] + sx, d[i + 3] + sy, z)
            corner(d[i] - sx, d[i + 1] - sy, z); corner(d[i + 2] + sx, d[i + 3] + sy, z); corner(d[i] + sx, d[i + 1] + sy, z)
        }
        return Mesh(out)
    }
}
