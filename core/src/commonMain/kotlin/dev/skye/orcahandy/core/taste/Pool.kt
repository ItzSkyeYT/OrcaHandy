package dev.skye.orcahandy.core.taste

/** The texts whose words describe a model (§6.3): title, tags, category names and the summary's first 300 characters. */
internal fun wordTexts(title: String, tags: List<String>, categories: List<TasteCategory>, summary: String?): List<String> {
    val out = ArrayList<String>(2 + tags.size + categories.size)
    out += title
    out.addAll(tags)
    for (c in categories) out += c.name
    if (!summary.isNullOrBlank()) out += summary.take(300)
    return out
}

/** A model as remembered for the events that name it, after it may have left the pool: only what words and loves need. */
data class ItemRef(
    val id: String,
    val title: String,
    val tags: List<String> = emptyList(),
    val categories: List<TasteCategory> = emptyList(),
    val designerId: String? = null,
    val designerName: String? = null,
    val summary: String = "",
) {
    internal val tagKeys: List<String> by lazy { tags.map(Words::key).filter { it.isNotEmpty() }.distinct() }
    internal val counts: SparseVector by lazy { Words.counts(wordTexts(title, tags, categories, summary)) }

    companion object {
        fun of(item: TasteItem): ItemRef = ItemRef(
            item.id, item.title, item.tags.take(30), item.categories, item.designerId, item.designerName,
            item.details?.summary?.take(300).orEmpty(),
        )
    }
}

/**
 * One model in the candidate pool, with what is worked out from it once (words, keys, hardware tokens) rather than for
 * every score.
 */
internal class PoolEntry(var item: TasteItem, val firstMs: Long, var lastMs: Long) {
    lateinit var counts: SparseVector
    var vector: SparseVector = SparseVector.EMPTY
    lateinit var tagKeys: Array<String>
    lateinit var catKeys: Array<String>
    lateinit var hwTokens: Array<String>

    /** Hardware match (0, 0.4, 1) and which product, for the products of [hwVersion]. */
    var hw = 0f
    var hwProduct = -1
    var hwVersion = -1

    /** Quality (§6.5) for the pool statistics of the last [Pool.rebuild]. */
    var quality = 0f

    init {
        derive()
    }

    fun derive() {
        val it = item
        counts = Words.counts(wordTexts(it.title, it.tags, it.categories, it.details?.summary))
        tagKeys = it.tags.asSequence().map(Words::key).filter { k -> k.isNotEmpty() }.distinct().take(30).toList().toTypedArray()
        catKeys = it.categories.map { c -> c.id }.distinct().toTypedArray()
        val hwText = StringBuilder(it.title)
        for (t in it.tags) hwText.append(" | ").append(t)
        it.details?.summary?.let { s -> hwText.append(" | ").append(s.take(300)) }
        hwTokens = Products.tokens(hwText.toString())
        hwVersion = -1
    }
}

/**
 * The candidate pool (§6.2): about 600 hits from lists and searches, kept on disk, with document frequencies learned from it.
 * Grows from [add]; the oldest, already-had and Seen-dropped go first when it is over [TasteLimits.POOL_CAP].
 */
internal class Pool {
    val entries = LinkedHashMap<String, PoolEntry>()
    var lastTopUpMs = 0L
    var idf: Idf = Idf.NONE
        private set

    /** Adds hits, merging with what is there; [from] says what they were fetched with. */
    fun add(items: List<TasteItem>, from: TasteRequest?, nowMs: Long) {
        for ((rank, raw) in items.withIndex()) {
            if (raw.id.isBlank() || raw.title.isBlank()) continue
            val item = withRequest(raw, from, rank, nowMs)
            val old = entries[item.id]
            if (old == null) {
                entries[item.id] = PoolEntry(item, nowMs, nowMs)
            } else {
                old.item = merge(old.item, item)
                old.lastMs = nowMs
                old.derive()
            }
        }
    }

    /** Adds what a request says about its hits (§6.2: stage 1 knows only its search's filters). */
    private fun withRequest(item: TasteItem, from: TasteRequest?, rank: Int, nowMs: Long): TasteItem = when (from) {
        is TasteRequest.Search -> if (from.printerCode == null) item
        else item.copy(fetchedWith = item.fetchedWith.copy(printerCodes = item.fetchedWith.printerCodes + from.printerCode))
        is TasteRequest.Category -> {
            val withCat = if (item.categories.any { it.id == from.id }) item
            else item.copy(categories = item.categories + TasteCategory(from.id, from.name ?: from.id))
            if (from.printerCode == null) withCat
            else withCat.copy(fetchedWith = withCat.fetchedWith.copy(printerCodes = withCat.fetchedWith.printerCodes + from.printerCode))
        }
        is TasteRequest.Related -> {
            val was = item.fetchedWith.relatedTo[from.itemId]
            if (was != null && was <= rank) item
            else item.copy(fetchedWith = item.fetchedWith.copy(relatedTo = item.fetchedWith.relatedTo + (from.itemId to rank)))
        }
        // A hit of the New list was published about now, even when the hit doesn't say when.
        is TasteRequest.New -> if (item.createdMs != null) item else item.copy(createdMs = nowMs)
        else -> item
    }

    private fun merge(old: TasteItem, new: TasteItem): TasteItem {
        val cats = LinkedHashMap<String, TasteCategory>()
        for (c in old.categories) cats[c.id] = c
        for (c in new.categories) cats[c.id] = c
        val related = LinkedHashMap(old.fetchedWith.relatedTo)
        for ((k, v) in new.fetchedWith.relatedTo) related[k] = minOf(v, related[k] ?: v)
        return new.copy(
            categories = cats.values.toList(),
            tags = new.tags.ifEmpty { old.tags },
            designerId = new.designerId ?: old.designerId,
            designerName = new.designerName ?: old.designerName,
            licence = new.licence ?: old.licence,
            createdMs = new.createdMs ?: old.createdMs,
            details = new.details ?: old.details,
            fetchedWith = FetchedWith(
                printerCodes = old.fetchedWith.printerCodes + new.fetchedWith.printerCodes,
                multiColour = new.fetchedWith.multiColour ?: old.fetchedWith.multiColour,
                maxSeconds = new.fetchedWith.maxSeconds ?: old.fetchedWith.maxSeconds,
                relatedTo = related,
            ),
        )
    }

    /** Stage 2: a model's details (and newer counts), when it is in the pool; what stage 1 knew stays. */
    fun addDetails(item: TasteItem): Boolean {
        val e = entries[item.id] ?: return false
        e.item = merge(e.item, item)
        e.derive()
        return true
    }

    /**
     * Drops what is stale (not fetched for 30 days), then, over the cap, first what can't be shown ([dropFirst]), then what
     * was seen most, then the oldest fetched.
     */
    fun prune(nowMs: Long, dropFirst: (String) -> Boolean, seenTimes: (String) -> Int) {
        entries.values.removeAll { nowMs - it.lastMs > TasteLimits.POOL_STALE_MS }
        val over = entries.size - TasteLimits.POOL_CAP
        if (over <= 0) return
        val order = entries.values.sortedWith(
            compareByDescending<PoolEntry> { dropFirst(it.item.id) }
                .thenByDescending { seenTimes(it.item.id) }
                .thenBy { it.lastMs }
                .thenBy { it.item.id },
        )
        for (k in 0 until over) entries.remove(order[k].item.id)
    }

    /** New document frequencies and word vectors, and the quality statistics (§6.5), after the pool changed. */
    fun rebuild() {
        idf = Idf.of(entries.values.map { it.counts })
        for (e in entries.values) e.vector = idf.vector(e.counts)
        val stats = QualityStats.of(entries.values.map { it.item })
        for (e in entries.values) e.quality = stats.quality(e.item)
    }

    fun clear() {
        entries.clear()
        lastTopUpMs = 0L
        idf = Idf.NONE
    }
}
