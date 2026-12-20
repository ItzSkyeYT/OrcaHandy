package dev.skye.orcahandy.core.camera

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** A grey picture: [pixels] row by row, any scale (only differences count). */
class GrayImage(val width: Int, val height: Int, val pixels: FloatArray) {
    init {
        require(width > 0 && height > 0 && pixels.size == width * height) { "bad picture size" }
    }

    operator fun get(x: Int, y: Int): Float = pixels[y * width + x]

    /** Bilinear sample at a point in pixels (clamped to the picture). */
    fun sample(x: Float, y: Float): Float {
        val cx = x.coerceIn(0f, (width - 1).toFloat())
        val cy = y.coerceIn(0f, (height - 1).toFloat())
        val x0 = cx.toInt().coerceAtMost(width - 2).coerceAtLeast(0)
        val y0 = cy.toInt().coerceAtMost(height - 2).coerceAtLeast(0)
        val fx = cx - x0
        val fy = cy - y0
        val x1 = min(x0 + 1, width - 1)
        val y1 = min(y0 + 1, height - 1)
        val top = this[x0, y0] * (1 - fx) + this[x1, y0] * fx
        val bottom = this[x0, y1] * (1 - fx) + this[x1, y1] * fx
        return top * (1 - fy) + bottom * fy
    }
}

/**
 * Finds where one lens's picture sits inside a wider lens's picture (a phone's main lens in its
 * ultrawide), from two frames of the same scene. The fitted geometry holds for one depth only (one
 * phone measured 2.028x at 18 cm and 2.000x at 36 cm, 16 ultrawide pixels apart), so a
 * lens switch measures it again from the old lens's last frame and the new lens's first.
 *
 * It matches edges, not brightness, so the lenses' different exposure and colour do not matter:
 * a normalised cross-correlation of gradient pictures, coarse then fine, over a small range of
 * sizes and shifts around the expected place. It gives up (null) on a flat or dark scene or a weak
 * match, and the caller keeps the fitted geometry.
 */
object LensAlignment {
    /** Where the narrow picture sits in the wide one, as fractions of the wide picture. */
    data class Frame(val left: Float, val top: Float, val size: Float)

    data class Result(val frame: Frame, val score: Float)

    /**
     * [wide] and [narrow] must have the same size and shape (the same view box). The answer is
     * looked for within [maxShift] of [expected]'s corner (fractions of the wide picture) and
     * within [maxScale] (a fraction) of its size.
     */
    fun locate(
        wide: GrayImage,
        narrow: GrayImage,
        expected: Frame,
        maxShift: Float = 0.04f,
        maxScale: Float = 0.05f,
        minScore: Float = MIN_SCORE,
    ): Result? {
        require(wide.width == narrow.width && wide.height == narrow.height) { "the two pictures must be the same size" }
        val fineWide = edges(blur(wide))
        val fineNarrow = blur(narrow)
        if (spread(fineWide) < MIN_EDGE_SPREAD) return null
        val coarseWide = edges(blur(shrink(wide, COARSE)))
        val coarseNarrow = blur(shrink(narrow, COARSE))

        // Coarse: every size step and every shift in the window.
        var best: Candidate? = null
        val sizes = generateSequence(expected.size * (1 - maxScale)) { it + COARSE_SIZE_STEP }
            .takeWhile { it <= expected.size * (1 + maxScale) + 1e-6f }
        for (size in sizes) {
            val template = templateOf(coarseNarrow, size, coarseWide.width, coarseWide.height) ?: continue
            val cx = expected.left * coarseWide.width
            val cy = expected.top * coarseWide.height
            val rx = (maxShift * coarseWide.width).roundToInt().coerceAtLeast(1)
            val ry = (maxShift * coarseWide.height).roundToInt().coerceAtLeast(1)
            for (dy in -ry..ry) for (dx in -rx..rx) {
                val x = (cx + dx).roundToInt()
                val y = (cy + dy).roundToInt()
                val score = ncc(coarseWide, template, x, y) ?: continue
                if (best == null || score > best.score) best = Candidate(size, x, y, score)
            }
        }
        val coarse = best ?: return null

        // Fine: around the coarse answer, at full resolution.
        val factor = wide.width.toFloat() / coarseWide.width
        var fine: Candidate? = null
        var fineTemplate: GrayImage? = null
        var size = coarse.size - 3 * FINE_SIZE_STEP
        while (size <= coarse.size + 3 * FINE_SIZE_STEP + 1e-6f) {
            val template = templateOf(fineNarrow, size, fineWide.width, fineWide.height)
            if (template != null) {
                val cx = (coarse.x * factor).roundToInt()
                val cy = (coarse.y * factor).roundToInt()
                val r = factor.roundToInt() + 1
                for (dy in -r..r) for (dx in -r..r) {
                    val score = ncc(fineWide, template, cx + dx, cy + dy) ?: continue
                    if (fine == null || score > fine.score) {
                        fine = Candidate(size, cx + dx, cy + dy, score)
                        fineTemplate = template
                    }
                }
            }
            size += FINE_SIZE_STEP
        }
        val answer = fine ?: return null
        if (answer.score < minScore) return null
        // Half-pixel refinement from the neighbouring scores.
        val template = fineTemplate!!
        val sx = parabola(ncc(fineWide, template, answer.x - 1, answer.y), answer.score, ncc(fineWide, template, answer.x + 1, answer.y))
        val sy = parabola(ncc(fineWide, template, answer.x, answer.y - 1), answer.score, ncc(fineWide, template, answer.x, answer.y + 1))
        val frame = Frame(
            left = (answer.x + sx) / fineWide.width,
            top = (answer.y + sy) / fineWide.height,
            size = answer.size,
        )
        // An answer on the edge of the window is the window's limit, not the place.
        if (abs(frame.left - expected.left) > maxShift + 0.5f / coarseWide.width) return null
        if (abs(frame.top - expected.top) > maxShift + 0.5f / coarseWide.height) return null
        return Result(frame, answer.score)
    }

    private class Candidate(val size: Float, val x: Int, val y: Int, val score: Float)

    /** The narrow picture shrunk to [size] of the wide one, as an edge picture. */
    private fun templateOf(narrow: GrayImage, size: Float, wideWidth: Int, wideHeight: Int): GrayImage? {
        val w = (size * wideWidth).roundToInt()
        val h = (size * wideHeight).roundToInt()
        if (w < 8 || h < 8) return null
        val sx = narrow.width.toFloat() / w
        val sy = narrow.height.toFloat() / h
        // Average the narrow picture's pixels into each template pixel (it shrinks about 2x).
        val out = FloatArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            val px = (x + 0.5f) * sx - 0.5f
            val py = (y + 0.5f) * sy - 0.5f
            out[y * w + x] = (
                narrow.sample(px - sx / 4, py - sy / 4) + narrow.sample(px + sx / 4, py - sy / 4) +
                    narrow.sample(px - sx / 4, py + sy / 4) + narrow.sample(px + sx / 4, py + sy / 4)
                ) / 4f
        }
        return edges(GrayImage(w, h, out))
    }

    /** Normalised cross-correlation of [template] placed with its corner at (x, y) in [image], or null if it falls outside. */
    private fun ncc(image: GrayImage, template: GrayImage, x: Int, y: Int): Float? {
        if (x < 0 || y < 0 || x + template.width > image.width || y + template.height > image.height) return null
        var st = 0.0
        var si = 0.0
        var stt = 0.0
        var sii = 0.0
        var sti = 0.0
        val n = template.width * template.height
        for (ty in 0 until template.height) {
            val row = (y + ty) * image.width + x
            val trow = ty * template.width
            for (tx in 0 until template.width) {
                val t = template.pixels[trow + tx].toDouble()
                val i = image.pixels[row + tx].toDouble()
                st += t
                si += i
                stt += t * t
                sii += i * i
                sti += t * i
            }
        }
        val cov = sti - st * si / n
        val vt = stt - st * st / n
        val vi = sii - si * si / n
        if (vt <= 1e-9 || vi <= 1e-9) return null
        return (cov / sqrt(vt * vi)).toFloat()
    }

    private fun parabola(left: Float?, middle: Float, right: Float?): Float {
        if (left == null || right == null) return 0f
        val denominator = left - 2 * middle + right
        if (abs(denominator) < 1e-6f) return 0f
        return (0.5f * (left - right) / denominator).coerceIn(-0.5f, 0.5f)
    }

    /** Gradient strength: |dx| + |dy|. */
    private fun edges(image: GrayImage): GrayImage {
        val w = image.width
        val h = image.height
        val out = FloatArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            val dx = image[min(x + 1, w - 1), y] - image[max(x - 1, 0), y]
            val dy = image[x, min(y + 1, h - 1)] - image[x, max(y - 1, 0)]
            out[y * w + x] = abs(dx) + abs(dy)
        }
        return GrayImage(w, h, out)
    }

    /** A 3x3 box blur, against noise and the encoder's blocks. */
    private fun blur(image: GrayImage): GrayImage {
        val w = image.width
        val h = image.height
        val out = FloatArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            var sum = 0f
            for (dy in -1..1) for (dx in -1..1) sum += image[(x + dx).coerceIn(0, w - 1), (y + dy).coerceIn(0, h - 1)]
            out[y * w + x] = sum / 9f
        }
        return GrayImage(w, h, out)
    }

    /** Averages [factor] x [factor] blocks. */
    private fun shrink(image: GrayImage, factor: Int): GrayImage {
        val w = image.width / factor
        val h = image.height / factor
        require(w > 0 && h > 0) { "picture too small" }
        val out = FloatArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            var sum = 0f
            for (dy in 0 until factor) for (dx in 0 until factor) sum += image[x * factor + dx, y * factor + dy]
            out[y * w + x] = sum / (factor * factor)
        }
        return GrayImage(w, h, out)
    }

    /** How much edge there is, relative to the picture's brightness range: a dark or flat scene has little. */
    private fun spread(edgesImage: GrayImage): Float {
        var sum = 0.0
        for (v in edgesImage.pixels) sum += v
        return (sum / edgesImage.pixels.size).toFloat()
    }

    /** Pictures should come at about 480 pixels wide; the coarse pass works at a third of that. */
    private const val COARSE = 3
    private const val COARSE_SIZE_STEP = 0.0075f
    private const val FINE_SIZE_STEP = 0.002f

    /** A match weaker than this is not trusted (gradient correlation, 0 to 1). */
    const val MIN_SCORE = 0.45f

    /** Mean gradient (in the picture's own units, 0-255 grey) below which the scene is too flat or dark. */
    private const val MIN_EDGE_SPREAD = 1.5f
}
