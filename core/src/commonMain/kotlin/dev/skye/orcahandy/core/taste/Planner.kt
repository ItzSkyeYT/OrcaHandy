package dev.skye.orcahandy.core.taste

import kotlin.random.Random

/**
 * One list or search to fetch for the pool (§6.2), abstract: the source's adapter turns it into its own address. Taste has
 * no network code at all; it only says what it would like.
 */
sealed interface TasteRequest {
    val why: Why
    val limit: Int

    /** Which share of §6.2's table it fills. */
    enum class Why { INTERESTS, HARDWARE, DESIGNERS, RELATED, WIDE_WORLD }

    /** A search (`keyword`), filtered to a printer when [printerCode] is set. */
    data class Search(val words: String, val printerCode: String? = null, override val why: Why, override val limit: Int = TasteLimits.REQUEST_LIMIT) : TasteRequest

    /** A category's list; [name] for display, [printerCode] to filter it like a search. */
    data class Category(
        val id: String,
        val name: String? = null,
        val printerCode: String? = null,
        val offset: Int = 0,
        override val why: Why,
        override val limit: Int = TasteLimits.REQUEST_LIMIT,
    ) : TasteRequest

    data class Trending(val offset: Int = 0, override val limit: Int = TasteLimits.REQUEST_LIMIT) : TasteRequest {
        override val why: Why get() = Why.WIDE_WORLD
    }

    data class New(val offset: Int = 0, override val limit: Int = TasteLimits.REQUEST_LIMIT) : TasteRequest {
        override val why: Why get() = Why.WIDE_WORLD
    }

    data class StaffPicks(val offset: Int = 0, override val limit: Int = TasteLimits.REQUEST_LIMIT) : TasteRequest {
        override val why: Why get() = Why.WIDE_WORLD
    }

    /** The source's own "related" list for a model you liked, downloaded or printed. */
    data class Related(val itemId: String, override val limit: Int = TasteLimits.REQUEST_LIMIT) : TasteRequest {
        override val why: Why get() = Why.RELATED
    }

    /** A designer's newest models. */
    data class Designer(val id: String, override val limit: Int = TasteLimits.REQUEST_LIMIT) : TasteRequest {
        override val why: Why get() = Why.DESIGNERS
    }
}

/**
 * The candidate planner (§6.2): when the pool needs topping up (fewer than 100 unseen models, or older than 6 hours), at
 * most 6 requests, from sources taking turns: your interests 2, your hardware 1, designers or Related 1, the wide world 2
 * (always, so the feed never closes in on itself). With "Ask MakerWorld for things like mine" off, only wide-world lists.
 * A share with nothing to ask goes to the wide world. Personal requests are mixed between wide-world ones, never sent as
 * one burst that spells out a profile; the app sends them one a second or slower.
 */
internal object Planner {
    fun plan(
        st: TasteState,
        profile: Profile,
        things: TasteThings,
        interests: List<TasteInterest>,
        unseen: Int,
        nowMs: Long,
        random: Random,
        source: String,
        categories: List<TasteCategory>,
    ): List<TasteRequest> {
        if (st.settings.mode != RecommendationsMode.PRIVATE) return emptyList()
        val pool = st.pool
        val due = pool.entries.isEmpty() || unseen < TasteLimits.TOP_UP_BELOW_UNSEEN || nowMs - pool.lastTopUpMs >= TasteLimits.TOP_UP_AFTER_MS
        if (!due) return emptyList()
        val turn = st.turn
        fun ours(id: String): Boolean = ':' !in id || id.startsWith("$source:")

        val cats = (categories.ifEmpty { st.categoryNames.map { (id, name) -> TasteCategory(id, name) } }).filter { ours(it.id) }
        val wide = ArrayList<TasteRequest>()
        val rotation = (turn % 3) * TasteLimits.REQUEST_LIMIT
        wide += TasteRequest.Trending(offset = rotation)
        wide += TasteRequest.New(offset = 0)
        wide += TasteRequest.StaffPicks(offset = rotation)
        val shuffled = cats.shuffled(random)
        for (c in shuffled.take(4)) wide += TasteRequest.Category(c.id, c.name, offset = random.nextInt(3) * TasteLimits.REQUEST_LIMIT, why = TasteRequest.Why.WIDE_WORLD)
        // Which wide-world lists come first turns with each top-up.
        val wideOrder = wide.take(3).let { first -> List(first.size) { first[(it + turn) % first.size] } } + wide.drop(3)

        val personal = ArrayList<TasteRequest>()
        if (st.settings.askForThingsLikeMine) {
            val printerCode = if (st.settings.uses(ThingSwitch.PRINTERS)) things.printers.firstOrNull()?.code else null
            // Your interests: 2, chosen among the strongest so that searches vary from one top-up to the next.
            val liked = interests.filter { it.strength > 0f && (it.kind != TasteInterest.Kind.CATEGORY || ours(it.key.substringAfter(':'))) }
            val picks = weightedPicks(liked.take(8), 2, random) { it.strength }
            for (i in picks) personal += if (i.kind == TasteInterest.Kind.CATEGORY) {
                TasteRequest.Category(i.key.substringAfter(':'), i.label, printerCode, why = TasteRequest.Why.INTERESTS)
            } else TasteRequest.Search(i.label, printerCode, why = TasteRequest.Why.INTERESTS)
            // Your hardware: 1.
            // Your printer, AMS and gear each time; this phone, Cams and Bluetooth devices only every third top-up, and fewer
            // of them: there are hundreds of cases for any phone.
            val all = productsOf(things, st.gear, st.settings)
            val main = all.filter { it.kind == ThingKind.PRINTER || it.kind == ThingKind.AMS || it.kind == ThingKind.GEAR }
            val products = if (turn % 3 == 0 || main.isEmpty()) all else main
            val hardware = products.map { it.name }.distinct()
            if (hardware.isNotEmpty()) {
                val name = hardware[(turn + random.nextInt(hardware.size)) % hardware.size]
                val minor = products.first { it.name == name }.kind.let { it != ThingKind.PRINTER && it != ThingKind.AMS && it != ThingKind.GEAR }
                personal.add(minOf(1, personal.size), TasteRequest.Search(name, why = TasteRequest.Why.HARDWARE, limit = if (minor) 30 else TasteLimits.REQUEST_LIMIT))
            }
            // Designers or Related: 1.
            val related = profile.recentPositive.keys.filter { ours(it) && it !in st.hidden }.sorted()
            val designers = profile.designerLove.entries.filter { it.value > 0.2f && ours(it.key) }.sortedWith(compareByDescending<Map.Entry<String, Float>> { it.value }.thenBy { it.key }).map { it.key }.take(5)
            val either = when {
                related.isEmpty() && designers.isEmpty() -> null
                designers.isEmpty() || (related.isNotEmpty() && random.nextBoolean()) -> TasteRequest.Related(related[random.nextInt(related.size)])
                else -> TasteRequest.Designer(designers[random.nextInt(designers.size)])
            }
            if (either != null) personal += either
        }
        val wideTake = wideOrder.take((TasteLimits.MAX_REQUESTS - personal.size).coerceAtLeast(2))
        val mine = personal.take(TasteLimits.MAX_REQUESTS - wideTake.size)
        // The wide-world ones spread evenly, a wide one first: personal ones never come as one burst.
        val total = wideTake.size + mine.size
        val widePlaces = if (wideTake.isEmpty()) emptySet() else wideTake.indices.map { it * total / wideTake.size }.toSet()
        val out = ArrayList<TasteRequest>(total)
        var w = 0
        var p = 0
        for (k in 0 until total) out += if (k in widePlaces && w < wideTake.size || p >= mine.size) wideTake[w++] else mine[p++]
        return out
    }

    private fun <T> weightedPicks(from: List<T>, count: Int, random: Random, weight: (T) -> Float): List<T> {
        val left = from.toMutableList()
        val out = ArrayList<T>()
        while (out.size < count && left.isNotEmpty()) {
            val total = left.sumOf { weight(it).toDouble().coerceAtLeast(0.0) }
            var r = random.nextDouble() * total
            var k = 0
            while (k < left.size - 1) {
                r -= weight(left[k]).toDouble().coerceAtLeast(0.0)
                if (r < 0) break
                k++
            }
            out += left.removeAt(k)
        }
        return out
    }
}
