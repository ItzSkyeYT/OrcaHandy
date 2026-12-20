package dev.skye.orcahandy.core.taste

/** One of your interests as What it knows shows it (§7): a bar for how strong, × to remove ([Taste.removeInterest]). */
data class TasteInterest(
    /** `"tag:<folded tag>"` or `"cat:<category id>"`. */
    val key: String,
    val label: String,
    val kind: Kind,
    /** −1 to 1 (What it knows lists only those above 0). */
    val strength: Float,
    /** You set it yourself in Settings. */
    val explicit: Boolean,
) {
    enum class Kind { TAG, CATEGORY }
}

data class TasteDesigner(val id: String, val name: String, val strength: Float)

data class TasteHidden(val id: String, val title: String, val atMs: Long)

/** One of your things, as Taste would use it, with its switch (§7 "Your things"). */
data class TasteThing(val kind: ThingKind, val name: String, val on: Boolean)

/** What it learned from, over a period (§7: "41 opens, 6 downloads, 3 prints in the last 90 days"). */
data class TasteCounts(
    val opens: Int,
    val downloads: Int,
    val prints: Int,
    val likes: Int,
    val notInterested: Int,
    val days: Int,
)

/** How it's doing (§7, for you only): cards shown and opened in For you and in Trending. */
data class TasteRates(val forYouShown: Long, val forYouOpened: Long, val trendingShown: Long, val trendingOpened: Long) {
    val forYou: Float? get() = if (forYouShown > 0) forYouOpened.toFloat() / forYouShown else null
    val trending: Float? get() = if (trendingShown > 0) trendingOpened.toFloat() / trendingShown else null
}

/** Everything the engine holds, in words (§7: "a page with it all"). */
data class TasteKnowledge(
    /** The top 20 tags and categories, strongest first. */
    val interests: List<TasteInterest>,
    /** Your own interests from Settings, as set (strength −1 to 1). */
    val explicitInterests: List<ExplicitInterest>,
    /** The top 10 designers. */
    val designers: List<TasteDesigner>,
    val hidden: List<TasteHidden>,
    val things: List<TasteThing>,
    val gear: List<String>,
    val counts: TasteCounts,
    val learningFrom: Set<LearnSwitch>,
    val rates: TasteRates,
    val events: Int,
    val seen: Int,
    val poolSize: Int,
    /** The learned weights, if any (null: the hand-set ones are used). */
    val learned: LearnedWeights?,
)

internal object Knows {
    fun interests(profile: Profile, st: TasteState, limit: Int): List<TasteInterest> {
        val out = ArrayList<TasteInterest>()
        val tagLabels = HashMap<String, String>()
        for (i in st.interests) if (i.categoryId == null) tagLabels[Words.key(i.label)] = i.label.trim()
        for (ref in st.items.values) for (t in ref.tags) {
            val k = Words.key(t)
            if (k.isNotEmpty() && k !in tagLabels) tagLabels[k] = t.trim()
        }
        val catLabels = HashMap<String, String>(st.categoryNames)
        for (i in st.interests) if (i.categoryId != null) catLabels[i.categoryId] = i.label.trim()
        for ((k, v) in profile.tagLove) if (v > 0f) out += TasteInterest("tag:$k", tagLabels[k] ?: k, TasteInterest.Kind.TAG, v, "tag:$k" in profile.explicitKeys)
        for ((k, v) in profile.categoryLove) if (v > 0f) out += TasteInterest("cat:$k", catLabels[k] ?: k, TasteInterest.Kind.CATEGORY, v, "cat:$k" in profile.explicitKeys)
        out.sortWith(compareByDescending<TasteInterest> { it.strength }.thenBy { it.key })
        return out.take(limit)
    }

    fun designers(profile: Profile, st: TasteState, limit: Int): List<TasteDesigner> {
        val names = HashMap<String, String>()
        for (ref in st.items.values) {
            val d = ref.designerId ?: continue
            ref.designerName?.let { names[d] = it }
        }
        for (e in st.pool.entries.values) {
            val d = e.item.designerId ?: continue
            if (d !in names) e.item.designerName?.let { names[d] = it }
        }
        return profile.designerLove.filter { it.value > 0f }
            .map { (id, v) -> TasteDesigner(id, names[id] ?: id, v) }
            .sortedWith(compareByDescending<TasteDesigner> { it.strength }.thenBy { it.id })
            .take(limit)
    }

    fun things(things: TasteThings, st: TasteState): List<TasteThing> {
        val s = st.settings
        val out = ArrayList<TasteThing>()
        for (p in things.printers) out += TasteThing(ThingKind.PRINTER, Products.printerName(p.code), s.uses(ThingSwitch.PRINTERS))
        for (a in things.ams) out += TasteThing(ThingKind.AMS, a, s.uses(ThingSwitch.AMS))
        for (c in things.cams) out += TasteThing(ThingKind.CAM, c, s.uses(ThingSwitch.CAMS))
        things.phone?.takeIf { it.isNotBlank() }?.let { out += TasteThing(ThingKind.PHONE, it, s.uses(ThingSwitch.PHONE)) }
        for (g in st.gear) out += TasteThing(ThingKind.GEAR, g, s.uses(ThingSwitch.GEAR))
        // Bluetooth names only when that switch is on: off, they are not read at all.
        if (s.uses(ThingSwitch.BLUETOOTH)) for (b in things.bluetooth.mapNotNull(Products::cleanBluetooth).distinct()) out += TasteThing(ThingKind.BLUETOOTH, b, true)
        return out
    }

    fun counts(st: TasteState, nowMs: Long, days: Int): TasteCounts {
        var opens = 0; var downloads = 0; var prints = 0; var likes = 0; var no = 0
        val since = nowMs - days * DAY_MS
        for (e in st.events) {
            if (e.atMs < since) continue
            val sw = e.kind.learn
            if (sw != null && !st.settings.learning(sw)) continue
            when (e.kind) {
                TasteEventKind.OPENED, TasteEventKind.STUDIED -> opens++
                TasteEventKind.DOWNLOADED, TasteEventKind.OPENED_IN_SLICER -> downloads++
                TasteEventKind.PRINTED -> prints++
                TasteEventKind.LIKED, TasteEventKind.COLLECTED -> likes++
                TasteEventKind.NOT_INTERESTED -> no++
                else -> {}
            }
        }
        return TasteCounts(opens, downloads, prints, likes, no, days)
    }
}
