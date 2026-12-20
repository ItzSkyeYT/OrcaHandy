package dev.skye.orcahandy.core.taste

/** Weights learned on the phone (§6.7): one per [TasteFeature], plus the intercept. */
class LearnedWeights internal constructor(internal val w: FloatArray, val intercept: Float, val trainedMs: Long, val samples: Int) {
    fun weight(f: TasteFeature): Float = w[f.ordinal]
    val weights: List<Float> get() = w.toList()
}

/**
 * Everything Taste keeps (§3.6: `noBackupFilesDir/taste/`), in one place so that [Taste.encode] writes all of it and
 * [Taste.startOver] can clear all of it. Settings survive Start over; nothing else does.
 */
internal class TasteState {
    var settings = TasteSettings()
    val interests = ArrayList<ExplicitInterest>()
    val gear = ArrayList<String>()

    /** Interests, categories and designers you removed in What it knows (§7 ×): `"tag:…"`, `"cat:…"`, `"designer:…"`. */
    val removed = LinkedHashSet<String>()

    /** Not interested, by item id → when (§7 Hidden, with Undo). Kept whatever the switches say. */
    val hidden = LinkedHashMap<String, Long>()
    val events = ArrayList<TasteEvent>()

    /** The models named by events and the hidden list, as remembered. */
    val items = LinkedHashMap<String, ItemRef>()
    val seen = LinkedHashMap<String, SeenEntry>()
    var weights: LearnedWeights? = null

    /** Cards shown and opened, per surface (What it knows: For you against Trending). Only with "what I open" on. */
    val shown = LinkedHashMap<Surface, Long>()
    val opened = LinkedHashMap<Surface, Long>()

    /** Category names by id, as learned from the models seen, for words in What it knows and the planner. */
    val categoryNames = LinkedHashMap<String, String>()
    val pool = Pool()

    /** Top-ups planned so far (to rotate what is asked). */
    var turn = 0

    fun remember(item: TasteItem) {
        items[item.id] = ItemRef.of(item)
        for (c in item.categories) categoryNames[c.id] = c.name
    }

    /** The caps of §6.4: 18 months (not for Not interested, which lasts until undone), then 5000 events. */
    fun pruneEvents(nowMs: Long) {
        var removed = events.removeAll { it.kind.halfLifeDays != null && nowMs - it.atMs > TasteLimits.MAX_AGE_MS }
        if (events.size > TasteLimits.MAX_EVENTS) {
            events.sortBy { it.atMs }
            val extra = events.size - TasteLimits.MAX_EVENTS
            events.subList(0, extra).clear()
            removed = true
        }
        if (removed) pruneItems()
    }

    fun pruneItems() {
        val used = HashSet<String>()
        for (e in events) e.itemId?.let { used += it }
        used.addAll(hidden.keys)
        items.keys.retainAll(used)
    }

    fun pruneSeen(nowMs: Long) {
        seen.values.removeAll { nowMs - it.lastMs > TasteLimits.MAX_AGE_MS }
        if (seen.size > TasteLimits.MAX_SEEN) {
            val drop = seen.entries.sortedBy { it.value.lastMs }.take(seen.size - TasteLimits.MAX_SEEN).map { it.key }
            for (k in drop) seen.remove(k)
        }
    }

    /** The Seen rule (§6.8): shown 3 times without being opened, out for two weeks. */
    fun seenDropped(id: String, nowMs: Long): Boolean {
        if (!settings.learning(LearnSwitch.OPENS)) return false
        val s = seen[id] ?: return false
        return s.times >= TasteLimits.SEEN_DROP_AFTER && nowMs - s.lastMs < TasteLimits.SEEN_DROP_FOR_MS
    }

    /** Start over (§7): everything but the settings. */
    fun clear() {
        interests.clear()
        gear.clear()
        removed.clear()
        hidden.clear()
        events.clear()
        items.clear()
        seen.clear()
        weights = null
        shown.clear()
        opened.clear()
        categoryNames.clear()
        pool.clear()
        turn = 0
    }
}
