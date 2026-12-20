package dev.skye.orcahandy.core.taste

import kotlin.math.abs

/**
 * The parts of the score (§6.7), with their hand-set weights:
 *
 * ```
 * score(x) =  1.6 · L · cos(x, likes)      − 1.2 · D · cos(x, dislikes)
 *           + 0.8 · categoryLove(x)        + 0.6 · tagLove(x)        + 0.5 · designerLove(x)
 *           + 0.9 · related(x)
 *           + 0.7 · quality(x)             + 0.6 · fit(x)            + 0.8 · hardware(x)
 *           + 0.2 · fresh(x)
 * ```
 */
enum class TasteFeature(val wire: String, val handWeight: Float) {
    LIKES("likes", 1.6f),
    DISLIKES("dislikes", -1.2f),
    CATEGORY("category", 0.8f),
    TAGS("tags", 0.6f),
    DESIGNER("designer", 0.5f),
    RELATED("related", 0.9f),
    QUALITY("quality", 0.7f),
    FIT("fit", 0.6f),
    HARDWARE("hardware", 0.8f),
    FRESH("fresh", 0.2f);

    companion object {
        val COUNT = entries.size
        internal val HAND = FloatArray(COUNT) { entries[it].handWeight }
    }
}

/** Your printers, AMS and spools as fit needs them (§6.6), each only with its switch on. */
internal class FitContext(things: TasteThings, settings: TasteSettings) {
    val printers: List<TastePrinter> = if (settings.uses(ThingSwitch.PRINTERS)) things.printers.distinctBy { it.code } else emptyList()
    private val codes = printers.map { it.code }.toTypedArray()
    private val nozzles = printers.map { it.nozzle }.toTypedArray()
    private val sizes = printers.map { Products.sizeClass(it.code) }.toTypedArray()
    val amsKnown = settings.uses(ThingSwitch.AMS)
    val slots = things.amsSlots.coerceAtLeast(0) + if (things.externalSpool) 1 else 0
    val spools: Set<String> = if (settings.uses(ThingSwitch.SPOOLS)) things.spoolTypes.map(::filamentBase).filter { it.isNotEmpty() }.toSet() else emptySet()

    /** The result of the last [fit]: kept here so that scoring allocates nothing per model. */
    var printer = 0f
    var ams = 0f
    var filament = 0f
    var total = 0f

    /** Which of your printers a profile (or the search filter) was made for, or -1. */
    var exactPrinter = -1

    /** Which of your printers is the same build size, or -1. */
    var samePrinter = -1
    var colours = -1
    var seconds = -1L

    /**
     * Fit of a model (§6.6), from its best profile: printer +1 (your model, your nozzle or not said) / +0.6 (same build
     * size) / +0.3 (raw files only); AMS +0.3 (colours ≤ slots + external spool) / −0.5; filament +0.3 (all in your
     * Spools) / −0.3. Stage 1 knows only its search's filters.
     */
    fun fit(item: TasteItem) {
        printer = 0f; ams = 0f; filament = 0f; total = 0f
        exactPrinter = -1; samePrinter = -1; colours = -1; seconds = -1L
        val d = item.details
        if (d == null) {
            val fw = item.fetchedWith
            for (k in codes.indices) {
                if (codes[k] in fw.printerCodes) {
                    printer = 1f
                    exactPrinter = k
                    break
                }
            }
            if (printer == 0f && sizes.isNotEmpty()) {
                for (code in fw.printerCodes) {
                    val sc = Products.sizeClass(code) ?: continue
                    val k = sizes.indexOf(sc)
                    if (k >= 0) {
                        printer = 0.6f
                        samePrinter = k
                        break
                    }
                }
            }
            if (amsKnown) when (fw.multiColour) {
                false -> { ams = 0.3f; colours = 1 }
                true -> if (slots < 2) ams = -0.5f
                null -> {}
            }
            fw.maxSeconds?.let { seconds = it }
            total = printer + ams + filament
            return
        }
        var best = Float.NEGATIVE_INFINITY
        val ps = d.profiles
        for (i in ps.indices) {
            val p = ps[i]
            var pf = 0f
            var ex = -1
            var same = -1
            for (k in codes.indices) {
                val code = codes[k]
                if (p.printerCode == code || code in p.otherPrinterCodes) {
                    val n = nozzles[k]
                    val nozzleOk = n == null || p.nozzle == null || abs(n - p.nozzle) < 0.01
                    val v = if (nozzleOk) 1f else 0.6f
                    if (v > pf) { pf = v; ex = if (nozzleOk) k else -1; same = k }
                } else if (pf < 0.6f && sizes[k] != null && sizes[k] == Products.sizeClass(p.printerCode)) {
                    pf = 0.6f
                    same = k
                }
            }
            if (pf < 0.3f && d.rawFiles && codes.isNotEmpty()) pf = 0.3f
            var af = 0f
            val c = p.colours
            if (amsKnown && c != null && c > 0) af = if (c <= slots) 0.3f else -0.5f
            var ff = 0f
            if (spools.isNotEmpty() && p.filamentTypes.isNotEmpty()) {
                var all = true
                for (t in p.filamentTypes) if (filamentBase(t) !in spools) { all = false; break }
                ff = if (all) 0.3f else -0.3f
            }
            val t = pf + af + ff
            if (t > best) {
                best = t
                printer = pf; ams = af; filament = ff; total = t
                exactPrinter = ex; samePrinter = same
                colours = c ?: -1
                seconds = p.seconds ?: -1L
            }
        }
        if (ps.isEmpty() && d.rawFiles && codes.isNotEmpty()) {
            printer = 0.3f
            total = 0.3f
        }
    }

    companion object {
        /** "PLA Basic" and "PLA Matte" are PLA; "PLA-CF" is its own. */
        fun filamentBase(type: String): String = Words.fold(type).trim().substringBefore(' ')
    }
}

/** Every pool model scored (§6.7), in arrays so that scoring 600 of them allocates nothing per model. */
internal class Scores(
    val entries: Array<PoolEntry>,
    val index: Map<String, Int>,
    /** Passes the two filters: not hidden (Not interested, or mature while that's hidden), not already had. */
    val allowed: BooleanArray,
    val score: FloatArray,
    /** [TasteFeature.COUNT] values per model: the features themselves, before the weights. */
    val features: FloatArray,
    /** Each score's two largest positive contributions ([TasteFeature] ordinals), or -1. */
    val top1: IntArray,
    val top2: IntArray,
    /** The plain word cosine to the likes, for exploration (§6.8). */
    val likeCos: FloatArray,
    val exactPrinter: IntArray,
    val ams: FloatArray,
    val filament: FloatArray,
    val colours: IntArray,
    val seconds: LongArray,
    val weights: FloatArray,
) {
    val size: Int get() = entries.size
    fun feature(i: Int, f: TasteFeature): Float = features[i * TasteFeature.COUNT + f.ordinal]
    /** Weight × value; a zero is a plain 0 (never −0 from a negative weight). */
    fun contribution(i: Int, f: TasteFeature): Float {
        val c = feature(i, f) * weights[f.ordinal]
        return if (c == 0f) 0f else c
    }
}

internal object Ranker {
    private const val FRESH_FULL_MS = 7 * DAY_MS
    private const val FRESH_ZERO_MS = 182 * DAY_MS

    fun score(
        pool: Collection<PoolEntry>,
        profile: Profile,
        fit: FitContext,
        products: List<Product>,
        productsVersion: Int,
        weights: FloatArray,
        st: TasteState,
        nowMs: Long,
    ): Scores {
        val entries = pool.toTypedArray()
        val n = entries.size
        val fc = TasteFeature.COUNT
        val index = HashMap<String, Int>(n * 2)
        val allowed = BooleanArray(n)
        val score = FloatArray(n)
        val features = FloatArray(n * fc)
        val top1 = IntArray(n)
        val top2 = IntArray(n)
        val likeCos = FloatArray(n)
        val exact = IntArray(n)
        val ams = FloatArray(n)
        val fil = FloatArray(n)
        val colours = IntArray(n)
        val seconds = LongArray(n)
        val showMature = st.settings.showMature
        val likes = profile.likes
        val dislikes = profile.dislikes
        val tagLove = profile.tagLove
        val catLove = profile.categoryLove
        val desLove = profile.designerLove
        val recent = profile.recentPositive

        for (i in 0 until n) {
            val e = entries[i]
            val item = e.item
            index[item.id] = i
            allowed[i] = item.id !in st.hidden && !(item.nsfw && !showMature) && item.id !in profile.had
            val o = i * fc

            val cos = if (likes != null) e.vector.dot(likes) else 0f
            likeCos[i] = cos
            features[o + 0] = profile.l * cos
            features[o + 1] = if (dislikes != null) profile.d * e.vector.dot(dislikes) else 0f

            var c = 0f
            for (k in e.catKeys) {
                val v = catLove[k] ?: continue
                if (abs(v) > abs(c)) c = v
            }
            features[o + 2] = c

            // The mean of its 3 strongest tag loves, not the sum (a sum rewards models stuffed with tags).
            var a = 0f; var b = 0f; var cc = 0f
            for (k in e.tagKeys) {
                val v = tagLove[k] ?: continue
                val m = abs(v)
                if (m > abs(a)) { cc = b; b = a; a = v } else if (m > abs(b)) { cc = b; b = v } else if (m > abs(cc)) cc = v
            }
            val denom = if (e.tagKeys.size < 3) e.tagKeys.size else 3
            features[o + 3] = if (denom == 0) 0f else (a + b + cc) / denom

            features[o + 4] = item.designerId?.let { desLove[it] } ?: 0f

            var rel = 0f
            val relatedTo = item.fetchedWith.relatedTo
            if (relatedTo.isNotEmpty() && recent.isNotEmpty()) {
                for ((source, rank) in relatedTo) {
                    if (source !in recent) continue
                    val v = 1f / (1f + rank / 10f)
                    if (v > rel) rel = v
                }
            }
            features[o + 5] = rel

            features[o + 6] = e.quality

            fit.fit(item)
            features[o + 7] = fit.total
            exact[i] = fit.exactPrinter
            ams[i] = fit.ams
            fil[i] = fit.filament
            colours[i] = fit.colours
            seconds[i] = fit.seconds

            if (e.hwVersion != productsVersion) {
                var best = 0f
                var which = -1
                for (p in products.indices) {
                    // What it's for counts: an accessory for your printer, AMS or listed gear fully; this phone or a
                    // Bluetooth device half, a Cam less (else the feed fills with cases for this phone).
                    val v = Products.match(products[p], e.hwTokens) * kindWeight(products[p].kind)
                    if (v > best) { best = v; which = p }
                    if (best >= 1f) break
                }
                e.hw = best
                e.hwProduct = which
                e.hwVersion = productsVersion
            }
            features[o + 8] = e.hw

            val created = item.createdMs
            features[o + 9] = if (created == null) 0f else {
                val age = nowMs - created
                when {
                    age <= FRESH_FULL_MS -> 1f
                    age >= FRESH_ZERO_MS -> 0f
                    else -> 1f - (age - FRESH_FULL_MS).toFloat() / (FRESH_ZERO_MS - FRESH_FULL_MS)
                }
            }

            var s = 0f
            var t1 = -1; var t2 = -1
            var v1 = 0f; var v2 = 0f
            for (f in 0 until fc) {
                val contribution = weights[f] * features[o + f]
                s += contribution
                if (contribution > v1) { t2 = t1; v2 = v1; t1 = f; v1 = contribution } else if (contribution > v2) { t2 = f; v2 = contribution }
            }
            score[i] = s
            top1[i] = t1
            top2[i] = t2
        }
        return Scores(entries, index, allowed, score, features, top1, top2, likeCos, exact, ams, fil, colours, seconds, weights)
    }

/** How much a match with each kind of thing counts (§6.6): MakerWorld has hundreds of cases for any phone. */
internal fun kindWeight(k: ThingKind): Float = when (k) {
    // Your gear you typed yourself: as much as your printer.
    ThingKind.PRINTER, ThingKind.AMS, ThingKind.GEAR -> 1f
    ThingKind.PHONE, ThingKind.BLUETOOTH -> 0.5f
    ThingKind.CAM -> 0.4f
}
}
