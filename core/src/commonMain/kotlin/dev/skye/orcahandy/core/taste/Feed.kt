package dev.skye.orcahandy.core.taste

import kotlin.random.Random

/** A card for For you: the model, its score, and whether it is one of the exploration cards (§6.8). */
data class TasteCard(
    val item: TasteItem,
    val score: Float,
    val exploration: Boolean,
    /** The two largest contributions to its score, for "Why this?" (§6.9). */
    val reasons: List<TasteFeature>,
) {
    val id: String get() = item.id
}

/**
 * For you, built page by page (§6.8):
 *
 * 1. Variety (MMR): the next card by `0.75·score' − 0.25·sim'`, both scaled to 0–1 (score over this page's candidates;
 *    similarity = (word cosine + 0.5 same designer + 0.3 same category) / 1.8, the largest to a card already on the page).
 * 2. Caps: at most 2 cards per designer and 5 per category in a page.
 * 3. Exploration: 2 of every 20 cards from good models (top third by quality) outside your interests, chosen at random.
 * 4. Seen: a card shown 3 times without being opened is out for two weeks (left out before this is built).
 *
 * Not thread-safe; one feed per visit to the tab.
 */
class TasteFeed internal constructor(
    private val scores: Scores,
    private val candidates: IntArray,
    private val exploreSet: BooleanArray,
    private val random: Random,
    val pageSize: Int,
    /** Cards shown lately: taken only once nothing else is left (a refresh shows something new). */
    private val back: BooleanArray = BooleanArray(scores.size),
) {
    private val used = BooleanArray(scores.size)
    /** Cards your things helped (any hardware match), over this whole feed: a few, not a page of them on every page. */
    private var hardwareShown = 0
    private var left = candidates.size

    /** No card is left in the pool: time to top it up (the planner says what to fetch). */
    val done: Boolean get() = left == 0

    fun nextPage(): List<TasteCard> {
        if (left == 0) return emptyList()
        val page = ArrayList<TasteCard>(pageSize)
        val perDesigner = HashMap<String, Int>()
        val perCategory = HashMap<String, Int>()
        // Cards there mainly because they fit your things (this phone, a printer, your gear): a few, not a page of them
        // (not five cases for this phone in the first six).
        var hardwareLed = 0

        // This page's window: the best 100 left, by score.
        val window = IntArray(minOf(WINDOW, left))
        var wn = 0
        for (i in candidates) {
            if (used[i] || back[i]) continue
            window[wn++] = i
            if (wn == window.size) break
        }
        if (wn < minOf(pageSize, window.size)) for (i in candidates) {
            if (used[i] || !back[i]) continue
            window[wn++] = i
            if (wn == window.size) break
        }
        var lo = Float.POSITIVE_INFINITY
        var hi = Float.NEGATIVE_INFINITY
        for (k in 0 until wn) {
            val s = scores.score[window[k]]
            if (s < lo) lo = s
            if (s > hi) hi = s
        }
        val span = hi - lo
        val maxSim = FloatArray(wn)

        // Where the exploration cards go: 2 in 20, never first.
        val exploreCount = (pageSize * EXPLORE_PER_20 + 10) / 20
        val explorePlaces = HashSet<Int>()
        if (pageSize > 1) while (explorePlaces.size < minOf(exploreCount, pageSize - 1)) explorePlaces += 1 + random.nextInt(pageSize - 1)

        fun fits(i: Int): Boolean {
            val item = scores.entries[i].item
            val d = item.designerId
            if (d != null && (perDesigner[d] ?: 0) >= MAX_PER_DESIGNER) return false
            for (c in scores.entries[i].catKeys) if ((perCategory[c] ?: 0) >= MAX_PER_CATEGORY) return false
            if (helpedByThings(i) && (hardwareLed >= MAX_HARDWARE_LED || hardwareShown >= MAX_HARDWARE_FEED)) return false
            return true
        }

        fun take(i: Int, exploration: Boolean) {
            used[i] = true
            left--
            val e = scores.entries[i]
            e.item.designerId?.let { perDesigner[it] = (perDesigner[it] ?: 0) + 1 }
            for (c in e.catKeys) perCategory[c] = (perCategory[c] ?: 0) + 1
            if (helpedByThings(i)) { hardwareLed++; hardwareShown++ }
            for (k in 0 until wn) {
                val j = window[k]
                if (used[j]) continue
                val s = similarity(scores.entries[i], scores.entries[j])
                if (s > maxSim[k]) maxSim[k] = s
            }
            val reasons = ArrayList<TasteFeature>(2)
            if (scores.top1[i] >= 0) reasons += TasteFeature.entries[scores.top1[i]]
            if (scores.top2[i] >= 0) reasons += TasteFeature.entries[scores.top2[i]]
            page += TasteCard(e.item, scores.score[i], exploration, reasons)
        }

        for (place in 0 until pageSize) {
            if (left == 0) break
            if (place in explorePlaces) {
                val pick = explorationPick(::fits)
                if (pick >= 0) {
                    take(pick, true)
                    continue
                }
            }
            var best = -1
            var bestValue = Float.NEGATIVE_INFINITY
            for (k in 0 until wn) {
                val i = window[k]
                if (used[i] || !fits(i)) continue
                // Not up top: a card there for your things waits for the second row and below.
                if (place < TOP_FREE_OF_THINGS && helpedByThings(i)) continue
                // Almost the same as a card already on this page (another version, the same case for another phone).
                if (maxSim[k] >= NEAR_COPY) continue
                val s = if (span > 1e-9f) (scores.score[i] - lo) / span else 1f
                val v = LAMBDA * s - (1 - LAMBDA) * maxSim[k]
                if (v > bestValue) {
                    bestValue = v
                    best = i
                }
            }
            if (best < 0) {
                // The window is used up or capped: anything further down that fits.
                for (i in candidates) if (!used[i] && !back[i] && fits(i)) { best = i; break }
                if (best < 0) for (i in candidates) if (!used[i] && fits(i)) { best = i; break }
            }
            if (best < 0) break
            take(best, false)
        }
        return page
    }

    private fun helpedByThings(i: Int): Boolean = scores.features[i * TasteFeature.COUNT + TasteFeature.HARDWARE.ordinal] > 0f

    private fun explorationPick(fits: (Int) -> Boolean): Int {
        var count = 0
        for (i in candidates) if (exploreSet[i] && !used[i] && !back[i] && fits(i)) count++
        if (count == 0) return -1
        var r = random.nextInt(count)
        for (i in candidates) if (exploreSet[i] && !used[i] && !back[i] && fits(i)) {
            if (r == 0) return i
            r--
        }
        return -1
    }

    internal companion object {
        const val WINDOW = 100
        const val LAMBDA = 0.75f
        /** Cards your things helped, per page of 20, and over a whole feed (until it's pulled down). */
        const val MAX_HARDWARE_LED = 2
        const val MAX_HARDWARE_FEED = 4
        /** The first places of a page, kept for cards that aren't there for your things. */
        const val TOP_FREE_OF_THINGS = 4
        /** Similarity (0–1) above which a card counts as a near copy of one already on the page. */
        const val NEAR_COPY = 0.62f
        const val MAX_PER_DESIGNER = 2
        const val MAX_PER_CATEGORY = 5
        const val EXPLORE_PER_20 = 2

        /** Word cosine, +0.5 for the same designer, +0.3 for a category in common, divided by 1.8: between 0 and 1. */
        fun similarity(a: PoolEntry, b: PoolEntry): Float {
            var s = a.vector.dot(b.vector)
            val da = a.item.designerId
            if (da != null && da == b.item.designerId) s += 0.5f
            var shared = false
            for (c in a.catKeys) {
                for (d in b.catKeys) if (c == d) { shared = true; break }
                if (shared) break
            }
            if (shared) s += 0.3f
            return (s / 1.8f).coerceIn(0f, 1f)
        }

        /**
         * The candidates in score order (allowed, not dropped by the Seen rule), and which of them may be exploration
         * cards: top third by quality among the candidates, and outside your interests (not like your likes, no love for
         * their tags, category or designer, not related to what you liked).
         */
        fun build(scores: Scores, st: TasteState, nowMs: Long, random: Random, pageSize: Int, later: Set<String> = emptySet()): TasteFeed {
            val list = ArrayList<Int>()
            for (i in 0 until scores.size) if (scores.allowed[i] && !st.seenDropped(scores.entries[i].item.id, nowMs)) list += i
            // Cards just shown go to the back (a pulled-down feed shows something new), still there if nothing else is left.
            list.sortWith(
                compareBy<Int> { scores.entries[it].item.id in later }
                    .thenByDescending { scores.score[it] }.thenBy { scores.entries[it].item.id },
            )
            val candidates = list.toIntArray()
            val explore = BooleanArray(scores.size)
            if (candidates.isNotEmpty()) {
                val qs = candidates.map { scores.entries[it].quality }.sorted()
                val cut = qs[(qs.size * 2) / 3]
                for (i in candidates) {
                    if (scores.entries[i].quality < cut) continue
                    val outside = scores.likeCos[i] < 0.2f &&
                        scores.feature(i, TasteFeature.CATEGORY) <= 0.05f &&
                        scores.feature(i, TasteFeature.TAGS) <= 0.05f &&
                        scores.feature(i, TasteFeature.DESIGNER) <= 0.05f &&
                        scores.feature(i, TasteFeature.RELATED) <= 0f
                    explore[i] = outside
                }
            }
            val back = BooleanArray(scores.size)
            if (later.isNotEmpty()) for (i in candidates) back[i] = scores.entries[i].item.id in later
            return TasteFeed(scores, candidates, explore, random, pageSize.coerceAtLeast(1), back)
        }
    }
}

/** A row above or between the cards (§6.8), shown only with at least 6 good models. */
data class TasteRow(val kind: Kind, val title: String, val items: List<TasteItem>) {
    enum class Kind { FOR_YOUR_PRINTER, BECAUSE_YOU, NEW_FROM_DESIGNERS, UNDER_AN_HOUR, USES_YOUR_AMS }
}

internal object Rows {
    const val MIN = 6
    const val MAX = 12

    fun build(scores: Scores, profile: Profile, fit: FitContext, st: TasteState, nowMs: Long): List<TasteRow> {
        val candidates = (0 until scores.size).filter { scores.allowed[it] && !st.seenDropped(scores.entries[it].item.id, nowMs) }
        if (candidates.isEmpty()) return emptyList()
        // "Good": at least the median score of the candidates.
        val median = candidates.map { scores.score[it] }.sorted()[candidates.size / 2]
        val good = candidates.filter { scores.score[it] >= median }.sortedWith(compareByDescending<Int> { scores.score[it] }.thenBy { scores.entries[it].item.id })
        val rows = ArrayList<TasteRow>()
        fun row(kind: TasteRow.Kind, title: String, pick: (Int) -> Boolean) {
            val items = good.filter(pick).take(MAX)
            if (items.size >= MIN) rows += TasteRow(kind, title, items.map { scores.entries[it].item })
        }

        for ((k, printer) in fit.printers.withIndex()) {
            row(TasteRow.Kind.FOR_YOUR_PRINTER, "For your " + Products.printerName(printer.code)) { scores.exactPrinter[it] == k }
        }
        // Because you printed / downloaded / liked X: the most recent such model with enough related ones.
        val recent = st.events.asReversed().asSequence()
            .mapNotNull { e -> e.itemId?.takeIf { it in profile.recentPositive } }
            .distinct().take(5).toList()
        for (source in recent) {
            val title = st.items[source]?.title ?: continue
            val kind = profile.recentPositive.getValue(source)
            val before = rows.size
            row(TasteRow.Kind.BECAUSE_YOU, "Because you ${kind.verb} $title") { source in scores.entries[it].item.fetchedWith.relatedTo }
            if (rows.size > before) break
        }
        row(TasteRow.Kind.NEW_FROM_DESIGNERS, "New from designers you like") {
            val item = scores.entries[it].item
            val created = item.createdMs
            created != null && nowMs - created <= 30 * DAY_MS && (item.designerId?.let { d -> profile.designerLove[d] } ?: 0f) > 0.1f
        }
        row(TasteRow.Kind.UNDER_AN_HOUR, "Under an hour") { scores.seconds[it] in 1L..3600L }
        if (fit.amsKnown && fit.spools.isNotEmpty()) {
            row(TasteRow.Kind.USES_YOUR_AMS, "Uses what's in your AMS") { scores.colours[it] >= 2 && scores.ams[it] > 0f && scores.filament[it] > 0f }
        }
        return rows
    }
}
