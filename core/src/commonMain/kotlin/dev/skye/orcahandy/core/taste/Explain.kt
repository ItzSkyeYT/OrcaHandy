package dev.skye.orcahandy.core.taste

import kotlin.math.abs

/**
 * "Why this?" (§6.9): the two largest contributions in plain words ("You liked 3 models tagged cable management",
 * "Fits your AMS: 4 colours", "Related to Carabiner, which you printed", "Made for your P2S", "Something new: popular, not
 * like what you usually open"). Only on request, so it may take its time.
 */
internal object Explain {
    fun why(i: Int, exploration: Boolean, scores: Scores, profile: Profile, fit: FitContext, products: List<Product>, st: TasteState, nowMs: Long): List<String> {
        val out = ArrayList<String>(2)
        if (exploration) out += "Something new, and popular"
        for (f in listOf(scores.top1[i], scores.top2[i])) {
            if (f < 0 || out.size >= 2) continue
            line(TasteFeature.entries[f], i, scores, profile, fit, products, st, nowMs)?.let { if (it !in out) out += it }
        }
        if (out.isEmpty()) out += if (profile.empty) "Popular now" else "Popular, and close to what you open"
        return out
    }

    private fun line(f: TasteFeature, i: Int, scores: Scores, profile: Profile, fit: FitContext, products: List<Product>, st: TasteState, nowMs: Long): String? {
        val e = scores.entries[i]
        val item = e.item
        return when (f) {
            TasteFeature.LIKES -> {
                // The model you did something with that is most like this one.
                var best: ItemRef? = null
                var bestKind: TasteEventKind? = null
                var bestSim = 0.05f
                val kinds = strongestKinds(st)
                for ((id, kind) in kinds) {
                    if (id == item.id) continue
                    val ref = st.items[id] ?: continue
                    val s = st.pool.idf.vector(ref.counts).dot(e.vector)
                    if (s > bestSim) { bestSim = s; best = ref; bestKind = kind }
                }
                if (best != null && bestKind != null) "Like ${best.title}, which you ${bestKind.verb}" else "Close to what you said you like"
            }
            TasteFeature.TAGS -> {
                var tag: String? = null
                var love = 0f
                for (t in e.tagKeys) {
                    val v = profile.tagLove[t] ?: continue
                    if (v > love) { love = v; tag = t }
                }
                val t = tag ?: return null
                val label = item.tags.firstOrNull { Words.key(it) == t }?.trim() ?: t
                if ("tag:$t" in profile.explicitKeys) "You said you're into $label"
                else countLine(st, "tagged $label") { ref -> t in ref.tagKeys }
            }
            TasteFeature.CATEGORY -> {
                var cat: TasteCategory? = null
                var love = 0f
                for (c in item.categories) {
                    val v = profile.categoryLove[c.id] ?: continue
                    if (v > love) { love = v; cat = c }
                }
                val c = cat ?: return null
                if ("cat:${c.id}" in profile.explicitKeys) "You said you like ${c.name}"
                else countLine(st, "in ${c.name}") { ref -> ref.categories.any { it.id == c.id } }
                    .takeIf { !it.startsWith("You picked 0") } ?: "You picked ${c.name} as an interest"
            }
            TasteFeature.DESIGNER -> {
                val d = item.designerId ?: return null
                val name = item.designerName ?: "this designer"
                val line = countLine(st, "by $name") { ref -> ref.designerId == d }
                if (line.startsWith("You picked 0")) "By $name, whose models you like" else line
            }
            TasteFeature.RELATED -> {
                var source: String? = null
                var rank = Int.MAX_VALUE
                for ((s, r) in item.fetchedWith.relatedTo) if (s in profile.recentPositive && r < rank) { rank = r; source = s }
                val s = source ?: return null
                val title = st.items[s]?.title ?: return "Related to something you liked"
                "Related to $title, which you ${profile.recentPositive.getValue(s).verb}"
            }
            TasteFeature.QUALITY -> when {
                item.staffPick -> "A staff pick, and people print it"
                item.boosts >= 10 -> "Boosted by ${item.boosts} people, and often printed"
                else -> "Often printed by the people who download it"
            }
            TasteFeature.FIT -> fitLine(i, scores, fit)
            TasteFeature.HARDWARE -> {
                val p = e.hwProduct
                if (p in products.indices) {
                    val prod = products[p]
                    if (e.hw >= 1f) "For your ${prod.name}" else "For the family of your ${prod.name}"
                } else null
            }
            TasteFeature.FRESH -> {
                val created = item.createdMs ?: return null
                if (nowMs - created <= 7 * DAY_MS) "New this week" else "New this season"
            }
            TasteFeature.DISLIKES -> null
        }
    }

    private fun fitLine(i: Int, scores: Scores, fit: FitContext): String? {
        val k = scores.exactPrinter[i]
        val parts = ArrayList<String>()
        if (k in fit.printers.indices) parts += "Made for your ${Products.printerName(fit.printers[k].code)}"
        val colours = scores.colours[i]
        if (scores.ams[i] > 0f && colours >= 2) parts += "Fits your AMS: $colours colours"
        if (scores.filament[i] > 0f) parts += "Uses filaments you have"
        if (parts.isEmpty() && fit.printers.isNotEmpty() && abs(scores.feature(i, TasteFeature.FIT)) > 0f) {
            parts += "The right size for your ${Products.printerName(fit.printers[0].code)}"
        }
        return parts.firstOrNull()
    }

    /** "You liked 3 models tagged X": the most common thing done with the models that match. */
    private fun countLine(st: TasteState, what: String, match: (ItemRef) -> Boolean): String {
        val perKind = HashMap<TasteEventKind, MutableSet<String>>()
        for (e in st.events) {
            if (e.weight <= 0.0 || e.kind == TasteEventKind.INTEREST_PICKED) continue
            val sw = e.kind.learn
            if (sw != null && !st.settings.learning(sw)) continue
            val ref = e.itemId?.let { st.items[it] } ?: continue
            if (match(ref)) perKind.getOrPut(e.kind) { HashSet() } += ref.id
        }
        val top = perKind.entries.maxWithOrNull(compareBy<Map.Entry<TasteEventKind, MutableSet<String>>> { it.value.size }.thenBy { it.key.weight })
            ?: return "You picked 0 models $what"
        val n = top.value.size
        return "You ${top.key.verb} $n ${if (n == 1) "model" else "models"} $what"
    }

    /** Each model you did something positive with, and the strongest thing done. */
    private fun strongestKinds(st: TasteState): Map<String, TasteEventKind> {
        val out = LinkedHashMap<String, TasteEventKind>()
        for (e in st.events) {
            if (e.weight <= 0.0) continue
            val sw = e.kind.learn
            if (sw != null && !st.settings.learning(sw)) continue
            val id = e.itemId ?: continue
            val was = out[id]
            if (was == null || e.kind.weight > was.weight) out[id] = e.kind
        }
        return out
    }
}
