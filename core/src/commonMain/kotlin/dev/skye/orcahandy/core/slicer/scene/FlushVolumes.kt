package dev.skye.orcahandy.core.slicer.scene

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Orca's automatic flushing volumes from the spools' colours (libslic3r FlushVolCalc.cpp, its
 * colour formula): more when going to a lighter colour, the hue difference on top, at least 60,
 * plus [auto]'s `minFlush` (Orca: the nozzle volume, 107 mm³ on Bambu printers).
 */
object FlushVolumes {
    /**
     * matrix[from][to] in mm³ for spools coloured "#RRGGBB" (or "#RRGGBBAA"; fully transparent
     * counts as white, as in Orca), 0 on the diagonal, each value Orca's rounded-down figure capped
     * at [maxFlush] and then times [multiplier].
     */
    fun auto(colours: List<String>, multiplier: Float = 1f, minFlush: Int = 107, maxFlush: Int = 800): Array<FloatArray> {
        val rgba = colours.map { parse(it) }
        return Array(rgba.size) { from ->
            FloatArray(rgba.size) { to ->
                if (from == to) 0f else flush(rgba[from], rgba[to], minFlush, maxFlush) * multiplier
            }
        }
    }

    /** Orca's calc_flush_vol for one pair (before the multiplier). */
    fun flush(from: IntArray, to: IntArray, minFlush: Int, maxFlush: Int): Float {
        val src = if (from[3] == 0) intArrayOf(255, 255, 255) else from
        val dst = if (to[3] == 0) intArrayOf(255, 255, 255) else to
        val v = rgbFlush(src, dst) + minFlush
        return min(v, maxFlush).toFloat()
    }

    /** Orca's calc_flush_vol_rgb: the colour part, truncated to whole mm³ as Orca does. */
    private fun rgbFlush(src: IntArray, dst: IntArray): Int {
        val sr = src[0] / 255f; val sg = src[1] / 255f; val sb = src[2] / 255f
        val dr = dst[0] / 255f; val dg = dst[1] / 255f; val db = dst[2] / 255f
        val (fh, fs, fv) = hsv(sr, sg, sb)
        val (th, ts, tv) = hsv(dr, dg, db)
        var hsDist = deltaHs(fh, fs, fv, th, ts, tv)
        // A colour difference shows more going to a light colour, and coming from a dark one.
        val fromLumi = luminance(sr, sg, sb)
        val toLumi = luminance(dr, dg, db)
        val lumiFlush: Float
        if (toLumi >= fromLumi) {
            lumiFlush = (toLumi - fromLumi).pow(0.7f) * 560f
        } else {
            lumiFlush = (fromLumi - toLumi) * 80f
            val interV = (0.67 * tv + 0.33 * fv).toFloat()
            hsDist = min(interV, hsDist)
        }
        val hsFlush = 230f * hsDist
        // The third side of a triangle with sides hsFlush and lumiFlush at 120 degrees (in floats, like Orca).
        val c = cos((120f / 180f * PI).toFloat())
        var volume = sqrt(hsFlush * hsFlush + lumiFlush * lumiFlush - 2f * hsFlush * lumiFlush * c)
        volume = max(volume, 60f)
        return volume.toInt()
    }

    private fun luminance(r: Float, g: Float, b: Float): Float = (r * 0.3 + g * 0.59 + b * 0.11).toFloat()

    private fun deltaHs(h1: Float, s1: Float, v1: Float, h2: Float, s2: Float, v2: Float): Float {
        val r1 = (h1 / 180f * PI).toFloat()
        val r2 = (h2 / 180f * PI).toFloat()
        val dx = cos(r1) * s1 * v1 - cos(r2) * s2 * v2
        val dy = sin(r1) * s1 * v1 - sin(r2) * s2 * v2
        return min(1.2f, sqrt(dx * dx + dy * dy))
    }

    /** Orca's RGB2HSV: hue in degrees (may be negative), saturation and value 0..1. */
    private fun hsv(r: Float, g: Float, b: Float): Triple<Float, Float, Float> {
        val cMax = max(max(r, g), b)
        val cMin = min(min(r, g), b)
        val delta = cMax - cMin
        val h = when {
            abs(delta) < 0.001f -> 0f
            cMax == r -> 60f * (((g - b) / delta) % 6f)
            cMax == g -> 60f * ((b - r) / delta + 2f)
            else -> 60f * ((r - g) / delta + 4f)
        }
        val s = if (abs(cMax) < 0.001f) 0f else delta / cMax
        return Triple(h, s, cMax)
    }

    /** "#RRGGBB" or "#RRGGBBAA" (the # is optional) as r, g, b, a 0..255. */
    fun parse(colour: String): IntArray {
        val hex = colour.trim().removePrefix("#")
        require((hex.length == 6 || hex.length == 8) && hex.all { it in '0'..'9' || it.lowercaseChar() in 'a'..'f' }) {
            "Not a colour: \"$colour\" (expected #RRGGBB)"
        }
        val v = hex.toLong(16)
        return if (hex.length == 6) {
            intArrayOf(((v shr 16) and 0xff).toInt(), ((v shr 8) and 0xff).toInt(), (v and 0xff).toInt(), 255)
        } else {
            intArrayOf(((v shr 24) and 0xff).toInt(), ((v shr 16) and 0xff).toInt(), ((v shr 8) and 0xff).toInt(), (v and 0xff).toInt())
        }
    }
}
