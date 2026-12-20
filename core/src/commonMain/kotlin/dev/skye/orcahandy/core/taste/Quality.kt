package dev.skye.orcahandy.core.taste

import kotlin.math.log10
import kotlin.math.min

/**
 * How good a model is, without trusting popularity (§6.5):
 *
 * `quality = 0.35·printsPerDownload' + 0.2·rating' + 0.2·liked + 0.15·boosted + 0.1·made' + bonuses`
 *
 * - printsPerDownload = `(prints + 20·p₀) / (downloads + 20)`, p₀ the pool's median prints per download;
 * - rating = `(10·m + Σscores) / (10 + n)`, m the pool's mean rating (stage 2);
 * - liked = `log10(1 + likes + collections) / 5`, boosted = `log10(1 + boosts) / 3`, both capped at 1;
 * - made = `(makes + 20·q₀) / (downloads + 20)`, q₀ the pool's median makes per download (stage 2);
 * - staff pick +0.1, official +0.05.
 *
 * The primed parts are scaled to 0–1 over the pool (liked and boosted already are); a part not known yet counts as the
 * pool's median.
 */
internal class QualityStats private constructor(
    private val p0: Double,
    private val m: Double,
    private val q0: Double,
    private val ppd: Range,
    private val rating: Range,
    private val made: Range,
    private val ratingMedian: Double,
    private val madeMedian: Double,
) {
    private class Range(val lo: Double, val hi: Double) {
        fun scale(x: Double): Double = if (hi - lo < 1e-12) 0.5 else ((x - lo) / (hi - lo)).coerceIn(0.0, 1.0)
    }

    fun printsPerDownload(item: TasteItem): Double = (item.prints + 20 * p0) / (item.downloads + 20.0)

    /** The Bayesian rating, or null when no profile has ratings (stage 1). */
    fun rating(item: TasteItem): Double? {
        val ps = item.details?.profiles ?: return null
        var total = 0.0
        var n = 0
        for (p in ps) if (p.ratingCount > 0) {
            total += p.ratingTotal
            n += p.ratingCount
        }
        if (n == 0) return null
        return (10 * m + total) / (10.0 + n)
    }

    fun made(item: TasteItem): Double? {
        val makes = item.details?.makes ?: return null
        return (makes + 20 * q0) / (item.downloads + 20.0)
    }

    fun quality(item: TasteItem): Float {
        val ppdPart = ppd.scale(printsPerDownload(item))
        val ratingPart = rating(item)?.let { rating.scale(it) } ?: ratingMedian
        val madePart = made(item)?.let { made.scale(it) } ?: madeMedian
        var q = 0.35 * ppdPart + 0.2 * ratingPart + 0.2 * liked(item) + 0.15 * boosted(item) + 0.1 * madePart
        if (item.staffPick) q += 0.1
        if (item.details?.profiles?.any { it.official } == true) q += 0.05
        return q.toFloat()
    }

    companion object {
        fun liked(item: TasteItem): Double = min(1.0, log10(1.0 + item.likes.coerceAtLeast(0) + item.collections.coerceAtLeast(0)) / 5)
        fun boosted(item: TasteItem): Double = min(1.0, log10(1.0 + item.boosts.coerceAtLeast(0)) / 3)

        fun of(items: Collection<TasteItem>): QualityStats {
            val ratios = items.filter { it.downloads > 0 }.map { it.prints.toDouble() / it.downloads }
            val p0 = median(ratios) ?: 0.1
            val means = items.mapNotNull { item ->
                val ps = item.details?.profiles ?: return@mapNotNull null
                val n = ps.sumOf { it.ratingCount }
                if (n == 0) null else ps.sumOf { it.ratingTotal } / n
            }
            val m = if (means.isEmpty()) 4.0 else means.average()
            val makeRatios = items.mapNotNull { item -> item.details?.makes?.let { it.toDouble() / item.downloads.coerceAtLeast(1) } }
            val q0 = median(makeRatios) ?: 0.0
            // A first pass with these, for the ranges and medians the scaled parts need.
            val first = QualityStats(p0, m, q0, Range(0.0, 0.0), Range(0.0, 0.0), Range(0.0, 0.0), 0.5, 0.5)
            val ppd = items.map { first.printsPerDownload(it) }
            val ratings = items.mapNotNull { first.rating(it) }
            val mades = items.mapNotNull { first.made(it) }
            val ppdRange = range(ppd)
            val ratingRange = range(ratings)
            val madeRange = range(mades)
            return QualityStats(
                p0, m, q0, ppdRange, ratingRange, madeRange,
                ratingMedian = median(ratings.map { ratingRange.scale(it) }) ?: 0.5,
                madeMedian = median(mades.map { madeRange.scale(it) }) ?: 0.5,
            )
        }

        private fun range(xs: List<Double>): Range = if (xs.isEmpty()) Range(0.0, 0.0) else Range(xs.min(), xs.max())

        fun median(xs: List<Double>): Double? {
            if (xs.isEmpty()) return null
            val s = xs.sorted()
            val n = s.size
            return if (n % 2 == 1) s[n / 2] else (s[n / 2 - 1] + s[n / 2]) / 2
        }
    }
}
