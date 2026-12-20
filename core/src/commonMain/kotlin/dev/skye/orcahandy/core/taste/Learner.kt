package dev.skye.orcahandy.core.taste

import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToLong

/**
 * The per-person learner (§6.7): a small logistic regression on the score's features plus a free intercept, trained on
 * cards seen in For you (opened or downloaded = 1, passed over = 0, a passed-over card weighted `1 / log2(position + 2)`),
 * a few gradient steps at a time, pulled back towards the hand-set weights (L2 to the prior, not to zero), each weight kept
 * within ×0.3–×3 of its start. The filters are not features and are never learned.
 */
internal object Learner {
    const val MIN_SAMPLES = 10
    private const val STEPS = 30
    private const val RATE = 0.2f
    private const val PULL = 0.3f

    /** [x]: [TasteFeature.COUNT] features per sample; [y] 1 or 0; [sw] each sample's weight. */
    fun train(x: FloatArray, y: FloatArray, sw: FloatArray, start: LearnedWeights?, nowMs: Long): LearnedWeights? {
        val n = y.size
        if (n < MIN_SAMPLES) return null
        var positives = 0
        for (v in y) if (v > 0.5f) positives++
        if (positives == 0 || positives == n) return null
        val fc = TasteFeature.COUNT
        val prior = TasteFeature.HAND
        val w = start?.w?.copyOf() ?: prior.copyOf()
        var b = start?.intercept ?: ln(positives.toFloat() / (n - positives))
        var total = 0f
        for (v in sw) total += v
        if (total <= 0f) return null
        val grad = FloatArray(fc)
        repeat(STEPS) {
            grad.fill(0f)
            var gb = 0f
            for (s in 0 until n) {
                val o = s * fc
                var z = b
                for (f in 0 until fc) z += w[f] * x[o + f]
                val p = sigmoid(z)
                val err = (p - y[s]) * sw[s]
                gb += err
                for (f in 0 until fc) grad[f] += err * x[o + f]
            }
            b -= RATE * gb / total
            for (f in 0 until fc) {
                val g = grad[f] / total + PULL * (w[f] - prior[f])
                w[f] = clamp(w[f] - RATE * g, prior[f])
            }
        }
        // Rounded to 6 decimals, as they are stored: what is used is exactly what is kept.
        for (f in 0 until fc) w[f] = clamp(round6(w[f]), prior[f])
        return LearnedWeights(w, round6(b), nowMs, n)
    }

    private fun round6(v: Float): Float = ((v.toDouble() * 1e6).roundToLong() / 1e6).toFloat()

    /** Within ×0.3–×3 of the hand-set weight, on its side of zero. */
    fun clamp(v: Float, prior: Float): Float {
        val lo = minOf(prior * 0.3f, prior * 3f)
        val hi = maxOf(prior * 0.3f, prior * 3f)
        return v.coerceIn(lo, hi)
    }

    private fun sigmoid(z: Float): Float = if (z >= 0) 1f / (1f + exp(-z)) else exp(z).let { it / (1f + it) }

    /** How much a passed-over card counts as a rejection: less the further down the page it was. */
    fun positionWeight(position: Int): Float = (1.0 / (ln(position.coerceAtLeast(0) + 2.0) / ln(2.0))).toFloat()
}
