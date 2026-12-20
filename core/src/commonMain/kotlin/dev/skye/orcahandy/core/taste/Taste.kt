package dev.skye.orcahandy.core.taste

import kotlin.random.Random

/**
 * Taste: OrcaHandy's private recommendation engine for "For you". Everything happens on the
 * phone and nothing is ever sent by it: Taste has no network code at all. It says which lists it would like fetched
 * ([plan]); the app fetches them (or not) and hands the hits back ([addToPool]).
 *
 * The app's part:
 * 1. Keep it: [decode] at start (a damaged text gives an empty state), [encode] after changes, in `noBackupFilesDir/taste/`.
 * 2. Tell it what you have ([things]; the gear list is Taste's own, [setGear]) and the switches ([settings]).
 * 3. Feed it events ([record], [notInterested], [fewerFromDesigner], [pickInterest]) and cards on screen ([seen]).
 * 4. When the tab opens: [plan] → fetch → [addToPool]; [wantDetails] → fetch those models → [addDetails].
 * 5. Show [feed] (page by page) and [rows]; [why] from a card's menu; [learn] after a session.
 * 6. Settings › What it knows: [knows] and its operations; [startOver].
 *
 * All times are passed in ([nowMs]) and all chance comes from the [Random] given, so it is deterministic in tests.
 * Not thread-safe: use it from one thread (or behind one lock).
 */
class Taste private constructor(private val st: TasteState) {
    companion object {
        const val MAKERWORLD = "makerworld"
        /** The id prefix of a search's pseudo-item ([searched]). */
        const val SEARCH = "search:"

        fun empty(): Taste = Taste(TasteState())

        /** The state written by [encode]; anything unreadable (damaged, cut off, not Taste's) gives an empty state. */
        fun decode(text: String?): Taste = Taste(text?.let { Storage.decode(it) } ?: TasteState())
    }

    fun encode(): String = Storage.encode(st)

    // ---- what it depends on, so that it is worked out again only when needed ----

    private var version = 0
    private var thingsVersion = 0
    private var poolVersion = 0
    private var profileKey = ""
    private var profileCache: Profile? = null
    private var scoresKey = ""
    private var scoresCache: Scores? = null
    private var productsKey = -1
    private var productsCache: List<Product> = emptyList()

    private fun changed() {
        version++
    }

    private fun thingsChanged() {
        version++
        thingsVersion++
    }

    private fun products(): List<Product> {
        if (productsKey != thingsVersion) {
            productsCache = productsOf(things, st.gear, st.settings)
            productsKey = thingsVersion
        }
        return productsCache
    }

    private fun profile(nowMs: Long): Profile {
        val key = "$version/$poolVersion/${nowMs / 60_000}"
        profileCache?.let { if (key == profileKey) return it }
        val p = Profile.build(st, st.pool.idf, nowMs)
        profileCache = p
        profileKey = key
        return p
    }

    private fun weights(): FloatArray {
        val learned = st.weights
        return if (learned != null && st.settings.learning(LearnSwitch.OPENS)) learned.w else TasteFeature.HAND
    }

    private fun scores(nowMs: Long): Scores {
        val key = "$version/$poolVersion/$thingsVersion/${nowMs / 60_000}"
        scoresCache?.let { if (key == scoresKey) return it }
        val s = Ranker.score(st.pool.entries.values, profile(nowMs), FitContext(things, st.settings), products(), thingsVersion, weights(), st, nowMs)
        scoresCache = s
        scoresKey = key
        return s
    }

    // ---- settings and your things ----

    /** Every switch of Settings › MakerWorld (§6.11). */
    var settings: TasteSettings
        get() = st.settings
        set(value) {
            if (value != st.settings) {
                st.settings = value
                thingsChanged()
            }
        }

    /** What you have, as the app knows it now (not kept: give it again at each start). */
    var things: TasteThings = TasteThings.NONE
        set(value) {
            if (value != field) {
                field = value
                thingsChanged()
            }
        }

    /** The gear list you typed ("Steam Deck", "Switch 2", "Galaxy Watch 7"). */
    val gear: List<String> get() = st.gear.toList()

    fun setGear(items: List<String>) {
        val clean = items.map { it.trim() }.filter { it.isNotEmpty() }.distinctBy { it.lowercase() }
        if (clean == st.gear) return
        st.gear.clear()
        st.gear += clean
        thingsChanged()
    }

    /** Your own interests from Settings. */
    val interests: List<ExplicitInterest> get() = st.interests.toList()

    /** Adds or changes one of your interests (same key: replaced); un-removes its key if it was removed. */
    fun setInterest(interest: ExplicitInterest) {
        if (interest.label.isBlank()) return
        val i = interest.copy(label = interest.label.trim(), strength = interest.strength.coerceIn(-1f, 1f))
        st.interests.removeAll { it.key == i.key }
        st.interests += i
        st.removed -= i.key
        i.categoryId?.let { st.categoryNames.getOrPut(it) { i.label } }
        changed()
    }

    /** Takes one of your own interests off the list (what was learned for it stays). */
    fun dropInterest(key: String) {
        if (st.interests.removeAll { it.key == key }) changed()
    }

    // ---- what you do ----

    /**
     * Something you did with a model (§6.4). Returns false, and keeps nothing, when that kind's "Learn from" switch is
     * off. For "Not interested" use [notInterested] (it also hides the model); for a picked interest, [pickInterest].
     */
    fun record(kind: TasteEventKind, item: TasteItem, nowMs: Long, dwellMs: Long = 0, surface: Surface = Surface.OTHER): Boolean {
        when (kind) {
            TasteEventKind.NOT_INTERESTED -> return notInterested(item, nowMs)
            TasteEventKind.FEWER_FROM_DESIGNER -> return fewerFromDesigner(item, nowMs)
            TasteEventKind.INTEREST_PICKED -> return false
            else -> {}
        }
        val sw = kind.learn
        if (sw != null && !st.settings.learning(sw)) return false
        st.remember(item)
        st.events += TasteEvent(kind, item.id, nowMs, dwellMs.coerceAtLeast(0), surface)
        st.seen[item.id]?.let { st.seen[item.id] = it.copy(times = 0, opened = true) }
        if (kind == TasteEventKind.OPENED || kind == TasteEventKind.STUDIED) st.opened[surface] = (st.opened[surface] ?: 0L) + 1
        st.pruneEvents(nowMs)
        changed()
        return true
    }

    /** Opened a model's page and stayed [dwellMs] (§6.4: 8–30 s +0.5, over 30 s +1, under 3 s −0.3). */
    /** A search you typed (§6.4): its words count as a short-lived interest. Blank or very long ones are ignored. */
    fun searched(words: String, nowMs: Long): Boolean {
        val w = words.trim()
        if (w.length !in 2..80) return false
        return record(TasteEventKind.SEARCHED, TasteItem(id = SEARCH + Words.key(w), title = w), nowMs)
    }

    /** Opened a model's page and looked closely at it (zoomed, stayed on a picture, did several things): [TasteEventKind.STUDIED]. */
    fun studied(item: TasteItem, dwellMs: Long, surface: Surface, nowMs: Long): Boolean = record(TasteEventKind.STUDIED, item, nowMs, dwellMs, surface)

    fun opened(item: TasteItem, dwellMs: Long, surface: Surface, nowMs: Long): Boolean = record(TasteEventKind.OPENED, item, nowMs, dwellMs, surface)

    /**
     * Not interested (§6.4): the model is hidden (always, until [undoHide]); with "Learn from: Not interested" on, it also
     * counts −4 for it and −1.5 for its first 3 tags, its categories and its designer ("and things like it").
     */
    fun notInterested(item: TasteItem, nowMs: Long): Boolean {
        st.remember(item)
        st.hidden[item.id] = nowMs
        if (st.settings.learning(LearnSwitch.NOT_INTERESTED)) {
            st.events += TasteEvent(TasteEventKind.NOT_INTERESTED, item.id, nowMs)
            st.pruneEvents(nowMs)
        }
        changed()
        return true
    }

    /** "Fewer from this designer" (§6.9): −3 for the designer, lasting. Needs "Learn from: Not interested". */
    fun fewerFromDesigner(item: TasteItem, nowMs: Long): Boolean {
        if (item.designerId == null || !st.settings.learning(LearnSwitch.NOT_INTERESTED)) return false
        st.remember(item)
        st.events += TasteEvent(TasteEventKind.FEWER_FROM_DESIGNER, item.id, nowMs)
        st.pruneEvents(nowMs)
        changed()
        return true
    }

    /** An interest picked at the start (§6.4: +2 for that category, half-life 60 days). */
    fun pickInterest(category: TasteCategory, nowMs: Long) {
        st.categoryNames[category.id] = category.name
        st.events += TasteEvent(TasteEventKind.INTEREST_PICKED, null, nowMs, categoryId = category.id)
        st.pruneEvents(nowMs)
        changed()
    }

    /**
     * A card was on screen for at least a second (§6.4): once per card per page shown. [position] is its place on the
     * page (0 first). Kept only with "Learn from: what I open" on, which the Seen rule and the learner need.
     */
    fun seen(itemId: String, position: Int, surface: Surface, nowMs: Long): Boolean {
        if (!st.settings.learning(LearnSwitch.OPENS)) return false
        val old = st.seen[itemId]
        val forYou = surface == Surface.FOR_YOU
        st.seen[itemId] = if (old == null) {
            SeenEntry(1, nowMs, nowMs, if (forYou) position else -1, forYou)
        } else {
            // Back after its two weeks out: counting starts again.
            val restart = old.times >= TasteLimits.SEEN_DROP_AFTER && nowMs - old.lastMs >= TasteLimits.SEEN_DROP_FOR_MS
            old.copy(
                times = if (restart) 1 else old.times + 1,
                lastMs = nowMs,
                position = if (forYou) position else old.position,
                inForYou = old.inForYou || forYou,
            )
        }
        st.shown[surface] = (st.shown[surface] ?: 0L) + 1
        if (st.seen.size > TasteLimits.MAX_SEEN) st.pruneSeen(nowMs)
        return true
    }

    /** Undo a Not interested (§7 Hidden): shown again, and its look-alikes no longer lowered. */
    fun undoHide(itemId: String) {
        val was = st.hidden.remove(itemId) != null
        val events = st.events.removeAll { it.kind == TasteEventKind.NOT_INTERESTED && it.itemId == itemId }
        if (was || events) {
            st.pruneItems()
            changed()
        }
    }

    // ---- the pool ----

    val poolSize: Int get() = st.pool.entries.size

    /** A model in the pool. */
    fun item(id: String): TasteItem? = st.pool.entries[id]?.item

    /** Models in the pool that could be shown and were never seen. */
    fun unseen(nowMs: Long): Int {
        val s = scores(nowMs)
        var n = 0
        for (i in 0 until s.size) if (s.allowed[i] && s.entries[i].item.id !in st.seen) n++
        return n
    }

    /**
     * Hits fetched for the pool (§6.2). [from] is the request they answer (its filters are what stage 1 knows about fit);
     * with a request, this counts as a top-up for the 6-hour rule.
     */
    fun addToPool(items: List<TasteItem>, from: TasteRequest?, nowMs: Long) {
        st.pool.add(items, from, nowMs)
        for (item in items) for (c in item.categories) st.categoryNames.getOrPut(c.id) { c.name }
        if (from is TasteRequest.Category) from.name?.let { st.categoryNames.getOrPut(from.id) { it } }
        if (from != null) st.pool.lastTopUpMs = nowMs
        val p = profile(nowMs)
        st.pool.prune(nowMs, { id -> id in st.hidden || id in p.had || st.seenDropped(id, nowMs) }, { id -> st.seen[id]?.times ?: 0 })
        st.pool.rebuild()
        poolVersion++
    }

    /** Stage 2: details of models already in the pool (§6.3). Returns how many were in it. */
    fun addDetails(items: List<TasteItem>, nowMs: Long): Int {
        var n = 0
        for (item in items) {
            if (st.pool.addDetails(item)) n++
            for (c in item.categories) st.categoryNames.getOrPut(c.id) { c.name }
            // Events keep the richer words too.
            if (item.id in st.items) {
                st.remember(item)
                changed()
            }
        }
        if (n > 0) {
            st.pool.rebuild()
            poolVersion++
        }
        return n
    }

    /**
     * What to fetch next (§6.2), or nothing when the pool doesn't need topping up or recommendations aren't OrcaHandy's.
     * [source] picks which site's ids it may name; [categories] are the site's categories for the wide-world picks.
     */
    fun plan(nowMs: Long, random: Random, source: String = MAKERWORLD, categories: List<TasteCategory> = emptyList()): List<TasteRequest> {
        val profile = profile(nowMs)
        val out = Planner.plan(st, profile, things, Knows.interests(profile, st, 20), unseen(nowMs), nowMs, random, source, categories)
        if (out.isNotEmpty()) st.turn++
        return out
    }

    /** The best models still without details, to fetch before they are shown (stage 2, §6.2: about 40). */
    fun wantDetails(nowMs: Long, max: Int = 40): List<String> {
        val s = scores(nowMs)
        return (0 until s.size)
            .filter { s.allowed[it] && s.entries[it].item.details == null && !st.seenDropped(s.entries[it].item.id, nowMs) }
            .sortedWith(compareByDescending<Int> { s.score[it] }.thenBy { s.entries[it].item.id })
            .take(max)
            .map { s.entries[it].item.id }
    }

    // ---- what it shows ----

    /** For you (§6.8), page by page; empty unless recommendations are OrcaHandy's. */
    /** For you, page by page; [later]: ids just shown, put after everything else (a refresh shows something new). */
    fun feed(nowMs: Long, random: Random, pageSize: Int = 20, later: Set<String> = emptySet()): TasteFeed {
        val s = scores(nowMs)
        if (st.settings.mode != RecommendationsMode.PRIVATE) return TasteFeed(s, IntArray(0), BooleanArray(s.size), random, pageSize)
        return TasteFeed.build(s, st, nowMs, random, pageSize, later)
    }

    /** The rows above the cards (§6.8), each with at least 6 good models. */
    fun rows(nowMs: Long): List<TasteRow> {
        if (st.settings.mode != RecommendationsMode.PRIVATE) return emptyList()
        return Rows.build(scores(nowMs), profile(nowMs), FitContext(things, st.settings), st, nowMs)
    }

    /** A model's score and its parts, for tests and tuning: feature → weight × value. Null when it isn't in the pool. */
    fun explainScore(itemId: String, nowMs: Long): TasteScore? {
        val s = scores(nowMs)
        val i = s.index[itemId] ?: return null
        return TasteScore(s.score[i], s.allowed[i], TasteFeature.entries.associateWith { s.contribution(i, it) })
    }

    /** "Why this?" (§6.9): one or two plain lines. Pass the card's [TasteCard.exploration]. */
    fun why(itemId: String, nowMs: Long, exploration: Boolean = false): List<String> {
        val s = scores(nowMs)
        val i = s.index[itemId] ?: return emptyList()
        return Explain.why(i, exploration, s, profile(nowMs), FitContext(things, st.settings), products(), st, nowMs)
    }

    /**
     * A few learning steps after a session (§6.7): from cards seen in For you, opened or downloaded = 1, passed over = 0.
     * Only with "Learn from: what I open" on. Returns true when the weights changed.
     */
    fun learn(nowMs: Long): Boolean {
        if (!st.settings.learning(LearnSwitch.OPENS)) return false
        val s = scores(nowMs)
        val positiveAt = HashMap<String, Long>()
        for (e in st.events) {
            val k = e.kind
            if (!(k == TasteEventKind.OPENED || k == TasteEventKind.STUDIED || k.had || k == TasteEventKind.PRINTED)) continue
            val sw = k.learn
            if (sw != null && !st.settings.learning(sw)) continue
            val id = e.itemId ?: continue
            positiveAt[id] = maxOf(positiveAt[id] ?: Long.MIN_VALUE, e.atMs)
        }
        val fc = TasteFeature.COUNT
        val xs = ArrayList<Float>()
        val ys = ArrayList<Float>()
        val ws = ArrayList<Float>()
        for ((id, shown) in st.seen) {
            if (!shown.inForYou || shown.position < 0) continue
            val i = s.index[id] ?: continue
            val positive = (positiveAt[id] ?: Long.MIN_VALUE) >= shown.firstMs
            for (f in 0 until fc) xs += s.features[i * fc + f]
            ys += if (positive) 1f else 0f
            ws += if (positive) 1f else Learner.positionWeight(shown.position)
        }
        val trained = Learner.train(xs.toFloatArray(), ys.toFloatArray(), ws.toFloatArray(), st.weights, nowMs) ?: return false
        st.weights = trained
        changed()
        return true
    }

    // ---- What it knows (§7) ----

    fun knows(nowMs: Long): TasteKnowledge {
        val p = profile(nowMs)
        return TasteKnowledge(
            interests = Knows.interests(p, st, 20),
            explicitInterests = st.interests.toList(),
            designers = Knows.designers(p, st, 10),
            hidden = st.hidden.entries.sortedByDescending { it.value }.map { (id, t) -> TasteHidden(id, st.items[id]?.title ?: id, t) },
            things = Knows.things(things, st),
            gear = st.gear.toList(),
            counts = Knows.counts(st, nowMs, 90),
            learningFrom = st.settings.learnFrom,
            rates = TasteRates(st.shown[Surface.FOR_YOU] ?: 0L, st.opened[Surface.FOR_YOU] ?: 0L, st.shown[Surface.TRENDING] ?: 0L, st.opened[Surface.TRENDING] ?: 0L),
            events = st.events.size,
            seen = st.seen.size,
            poolSize = st.pool.entries.size,
            learned = st.weights,
        )
    }

    /** × on an interest (§7): its weights go to zero and its events stop counting for it; your own one with that key goes too. */
    fun removeInterest(key: String) {
        st.interests.removeAll { it.key == key }
        st.removed += key
        changed()
    }

    /** × on a designer (§7). */
    fun removeDesigner(designerId: String) = removeInterest("designer:$designerId")

    /** What was removed with ×, by key (`tag:…`, `cat:…`, `designer:…`). */
    val removed: Set<String> get() = st.removed.toSet()

    /** Undoes a ×. */
    fun restore(key: String) {
        if (st.removed.remove(key)) changed()
    }

    /** Start over (§7): every event, the seen table, your interests and gear, the hidden list, learned weights, the pool. Settings stay. */
    fun startOver() {
        st.clear()
        profileCache = null
        scoresCache = null
        thingsChanged()
        poolVersion++
    }
}

/** A model's score and the contribution of each part (weight × value), and whether it passes the filters. */
data class TasteScore(val score: Float, val allowed: Boolean, val parts: Map<TasteFeature, Float>)
