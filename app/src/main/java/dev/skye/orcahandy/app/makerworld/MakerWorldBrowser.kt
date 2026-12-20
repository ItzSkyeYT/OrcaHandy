package dev.skye.orcahandy.app.makerworld

import dev.skye.orcahandy.core.log.logFailure
import dev.skye.orcahandy.core.sources.makerworld.MakerWorldApi
import dev.skye.orcahandy.core.sources.makerworld.MwCard
import dev.skye.orcahandy.core.sources.makerworld.MwCategory
import dev.skye.orcahandy.core.sources.makerworld.MwComment
import dev.skye.orcahandy.core.sources.makerworld.MwCommentKind
import dev.skye.orcahandy.core.sources.makerworld.MwModel
import dev.skye.orcahandy.core.sources.makerworld.MwThreads
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Why a list or a model isn't there. */
enum class MwProblem { OFFLINE, SLOW_DOWN }

/**
 * What our own MakerWorld screens show (route B), kept while you're on other tabs: the lists by
 * page, the models opened, and where you are (home, a search, a model). Everything signed out, through [client].
 */
class MakerWorldBrowser(internal val client: MakerWorldClient, private val scope: CoroutineScope) {
    enum class Feed(val label: String) { FOR_YOU("For you"), TRENDING("Trending"), NEW("New"), STAFF("Staff picks") }

    data class Listing(
        val cards: List<MwCard> = emptyList(),
        val loading: Boolean = false,
        val end: Boolean = false,
        val problem: MwProblem? = null,
        /** Pulled down: the cards stay until the fresh ones are in. */
        val refreshing: Boolean = false,
        /** For you's "something new" cards (§6.8), for Why this?. */
        val explore: Set<Long> = emptySet(),
    )

    /** A tab on the home: its name and its list's key. */
    data class HomeTab(val label: String, val key: String)
    data class ModelState(val model: MwModel? = null, val loading: Boolean = false, val problem: MwProblem? = null)
    data class CommentsState(
        val comments: List<MwComment> = emptyList(),
        val total: Int? = null,
        val loading: Boolean = false,
        val end: Boolean = false,
    )

    sealed interface Screen {
        data object Home : Screen
        /** A search; [people]: its Users tab (MakerWorld's people search) instead of models. */
        data class Search(
            val query: String,
            val mine: Boolean,
            val order: MakerWorldApi.Order = MakerWorldApi.Order.RELEVANT,
            val people: Boolean = false,
        ) : Screen
        data object Saved : Screen
        data object Notices : Screen
        /** A designer's page: their profile, then Models, Collections and Posts ([designers] holds what it shows). */
        data class Designer(val uid: Long, val name: String, val avatar: String?) : Screen
        /** One of a designer's public collections: read signed out, never one of yours (Saved doesn't hear of it). */
        data class TheirCollection(val id: Long, val title: String) : Screen
        /** One of your own lists, opened from Saved: LIKED, DOWNLOADED, PUBLISHED (your account) or PRINTED. */
        data class Mine(val list: String) : Screen
        /** One of your MakerWorld collections, opened from Saved. */
        data class Collection(val id: Long, val title: String) : Screen
        data class Model(
            val id: Long,
            val card: MwCard?,
            val from: dev.skye.orcahandy.core.taste.Surface = dev.skye.orcahandy.core.taste.Surface.OTHER,
            /** The print profile shown first (a link's `#profileId-…`); null: the best one for your printer. */
            val profile: Long? = null,
        ) : Screen
    }

    private val _stack = MutableStateFlow<List<Screen>>(listOf(Screen.Home))
    val stack: StateFlow<List<Screen>> = _stack

    /** The home's tab, by its list's key; a category picked from ▾ shows as a tab at the end. */
    private val _selected = MutableStateFlow("feed:FOR_YOU")
    val selected: StateFlow<String> = _selected
    private val _category = MutableStateFlow<MwCategory?>(null)
    val category: StateFlow<MwCategory?> = _category
    /** The site's seasonal and event tabs ("🎄Christmas"), from its own home, when there are any. */
    private val _events = MutableStateFlow<List<HomeTab>>(emptyList())
    val events: StateFlow<List<HomeTab>> = _events

    private val _listings = MutableStateFlow<Map<String, Listing>>(emptyMap())
    val listings: StateFlow<Map<String, Listing>> = _listings
    private val _models = MutableStateFlow<Map<Long, ModelState>>(emptyMap())
    val models: StateFlow<Map<Long, ModelState>> = _models
    private val _categories = MutableStateFlow<List<MwCategory>>(emptyList())
    val categories: StateFlow<List<MwCategory>> = _categories

    /** MakerWorld's code of your printer (`N7` for a P2S), for "For you" and "Only for my printer"; null without one. */
    @Volatile var printerCode: String? = null

    /** OrcaHandy's own For you (§6), when the recommendations are set to it; null or [forYouMode] other: the stand-in list. */
    @Volatile var keeper: TasteKeeper? = null
    @Volatile var forYouMode: dev.skye.orcahandy.core.taste.RecommendationsMode = dev.skye.orcahandy.core.taste.RecommendationsMode.PRIVATE
    /** "Ask MakerWorld for things like mine" and "My printers" on: your printer may name the stand-in list's search. */
    @Volatile var printerInSearches = true
    /** The pause switch's `recommendations` off: no For you of ours (§3.5). */
    @Volatile var recommendationsPaused = false
    private val ours get() = keeper != null && !recommendationsPaused && forYouMode == dev.skye.orcahandy.core.taste.RecommendationsMode.PRIVATE

    /** Mature models stay out of every list while the MakerWorld account's own setting isn't known (§2.5). */
    @Volatile var showMature: Boolean = false


    /** Each list's place in its grid, kept while you're on other screens and tabs. */
    private val grids = HashMap<String, androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridState>()
    fun grid(key: String) = grids.getOrPut(key) { androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridState() }

    /** For you · Trending · the site's events · New · Staff picks · a picked category. */
    fun homeTabs(events: List<HomeTab>, category: MwCategory?): List<HomeTab> =
        listOfNotNull(
            HomeTab(if (!ours && printerCode == null) "Popular" else Feed.FOR_YOU.label, "feed:FOR_YOU")
                .takeIf { forYouMode != dev.skye.orcahandy.core.taste.RecommendationsMode.OFF },
            HomeTab(Feed.TRENDING.label, "feed:TRENDING"),
        ) + listOfNotNull(HomeTab("Following", FOLLOWING).takeIf { account != null }) +
            events + listOf(HomeTab(Feed.NEW.label, "feed:NEW"), HomeTab(Feed.STAFF.label, "feed:STAFF")) +
            listOfNotNull(category?.let { HomeTab(it.name, "cat:${it.id}") })

    fun homeKey(): String = _selected.value
    fun searchKey(s: Screen.Search): String = "search:${if (s.mine) 1 else 0}:${s.order.name}:${s.query.trim()}"

    fun pickTab(key: String) { _selected.value = key; ensure(key) }
    fun pickCategory(c: MwCategory) { _category.value = c; pickTab("cat:${c.id}") }

    /** The site's events, once a session (kept 6 hours). */
    fun loadEvents() {
        if (_events.value.isNotEmpty()) return
        scope.launch {
            (client.navs() as? MwAnswer.Ok)?.let { a -> _events.value = a.value.filter { it.isEvent }.map { HomeTab(it.name, "nav:${it.key}") } }
        }
    }

    fun open(screen: Screen) {
        _stack.update { it + screen }
        when (screen) {
            is Screen.Model -> { loadModel(screen.id); if (_comments.value[screen.id] == null) moreComments(screen.id) }
            is Screen.Search -> ensure(searchKey(screen))
            is Screen.Collection -> saved?.openCollection(screen.id)
            is Screen.Mine -> Unit
            is Screen.Designer -> { ensure("designer:${screen.uid}"); designers.open(screen.uid) }
            is Screen.TheirCollection -> ensure("favorites:${screen.id}")
            Screen.Home, Screen.Saved, Screen.Notices -> Unit
        }
    }

    /** One screen back; false at the home (Back then leaves the tab as usual). */
    fun back(): Boolean {
        if (_stack.value.size <= 1) return false
        _stack.update { it.dropLast(1) }
        return true
    }

    /** Swaps the search on top for another (typing a new query on the search screen). */
    fun search(
        query: String,
        mine: Boolean,
        order: MakerWorldApi.Order = (_stack.value.lastOrNull() as? Screen.Search)?.order ?: MakerWorldApi.Order.RELEVANT,
        people: Boolean = (_stack.value.lastOrNull() as? Screen.Search)?.people ?: false,
    ) {
        val s = Screen.Search(query, mine, order, people)
        // A person's name says nothing about what you like to print: only model searches teach For you.
        if (!people && query.isNotBlank() && (_stack.value.lastOrNull() as? Screen.Search)?.query != query) keeper?.searched(query)
        _stack.update { st -> if (st.lastOrNull() is Screen.Search) st.dropLast(1) + s else st + s }
        if (!people && query.isNotBlank()) ensure(searchKey(s))
    }

    fun ensure(key: String) { if (_listings.value[key] == null) more(key) }

    /** Pulled down, or Try again: the first page asked anew; the cards shown stay until it's in. */
    fun refresh(key: String) {
        if (key == FOR_YOU && ours) { forYou(fresh = true); return }
        if (key == FOLLOWING) { _listings.update { it - key }; following(Listing()); return }
        val now = _listings.value[key]
        if (now == null || now.cards.isEmpty()) { _listings.update { it - key }; more(key); return }
        if (now.refreshing) return
        val url = address(key, 0) ?: return
        _listings.update { it + (key to now.copy(refreshing = true, problem = null)) }
        scope.launch {
            val a = client.page(url, freshFor = 0)
            _listings.update { all ->
                val cur = all[key] ?: Listing()
                all + (key to when (a) {
                    is MwAnswer.Ok -> Listing(
                        cards = a.value.cards.filter { showMature || !it.nsfw }.distinctBy { it.id },
                        end = a.value.cards.size < PAGE / 2,
                    )
                    MwAnswer.Offline -> cur.copy(refreshing = false, problem = MwProblem.OFFLINE)
                    MwAnswer.SlowDown -> cur.copy(refreshing = false, problem = MwProblem.SLOW_DOWN)
                })
            }
        }
    }

    fun more(key: String) {
        val now = _listings.value[key] ?: Listing()
        if (now.loading || now.end) return
        if (key == FOR_YOU && ours) { forYou(fresh = false); return }
        if (key == FOLLOWING) { following(now); return }
        if (now.cards.size >= MAX_CARDS) { _listings.update { it + (key to now.copy(end = true)) }; return }
        val url = address(key, now.cards.size) ?: return
        _listings.update { it + (key to now.copy(loading = true, problem = null)) }
        scope.launch {
            val a = client.page(url)
            _listings.update { all ->
                val cur = all[key] ?: Listing()
                val next = when (a) {
                    is MwAnswer.Ok -> {
                        val have = cur.cards.mapTo(HashSet()) { it.id }
                        val fresh = a.value.cards.filter { it.id !in have && (showMature || !it.nsfw) }
                        val total = a.value.total
                        cur.copy(
                            cards = cur.cards + fresh, loading = false, problem = null,
                            end = a.value.cards.size < PAGE / 2 || (total != null && cur.cards.size + a.value.cards.size >= total),
                        )
                    }
                    MwAnswer.Offline -> cur.copy(loading = false, problem = MwProblem.OFFLINE)
                    MwAnswer.SlowDown -> cur.copy(loading = false, problem = MwProblem.SLOW_DOWN)
                }
                all + (key to next)
            }
        }
    }

    /** For you from the engine: a page more, or ([fresh]) started over, the shown cards kept until it's in. */
    private fun forYou(fresh: Boolean) {
        val k = keeper ?: return
        val before = _listings.value[FOR_YOU] ?: Listing()
        if (before.loading || before.refreshing) return
        _listings.update { it + (FOR_YOU to if (fresh && before.cards.isNotEmpty()) before.copy(refreshing = true, problem = null) else before.copy(loading = true, problem = null)) }
        scope.launch {
            runCatching { loadCategoriesNow() }.logFailure("OrcaMakerWorld", "loading the categories for For you")
            val cats = _categories.value.map { dev.skye.orcahandy.core.taste.TasteCategory(TasteKeeper.MW + it.id, it.name) }
            val page = runCatching { k.page(fresh, cats) }.onFailure { android.util.Log.w("OrcaTaste", "For you failed", it) }.getOrNull()
            _listings.update { all ->
                val cur = all[FOR_YOU] ?: Listing()
                val shown = page.orEmpty().filter { showMature || !it.card.nsfw }
                all + (FOR_YOU to when {
                    page == null -> cur.copy(loading = false, refreshing = false, problem = MwProblem.OFFLINE)
                    fresh -> Listing(cards = shown.map { it.card }.distinctBy { it.id }, end = shown.isEmpty(), explore = shown.filter { it.exploration }.mapTo(HashSet()) { it.card.id })
                    else -> {
                        val have = cur.cards.mapTo(HashSet()) { it.id }
                        val add = shown.filter { it.card.id !in have }
                        cur.copy(
                            cards = cur.cards + add.map { it.card }, loading = false, problem = null,
                            end = add.isEmpty() || cur.cards.size + add.size >= MAX_CARDS,
                            explore = cur.explore + add.filter { it.exploration }.map { it.card.id },
                        )
                    }
                })
            }
        }
    }

    /** Following: through the signed-in page, read only when the tab is opened or scrolled. */
    private fun following(now: Listing) {
        val a = account ?: return
        _listings.update { it + (FOLLOWING to now.copy(loading = true, problem = null)) }
        scope.launch {
            val page = runCatching { a.following(now.cards.size) }.getOrNull()
            _listings.update { all ->
                val cur = all[FOLLOWING] ?: Listing()
                all + (FOLLOWING to if (page == null) cur.copy(loading = false, problem = MwProblem.OFFLINE) else {
                    val have = cur.cards.mapTo(HashSet()) { it.id }
                    val add = page.cards.filter { it.id !in have && (showMature || !it.nsfw) }
                    cur.copy(cards = cur.cards + add, loading = false, end = add.isEmpty())
                })
            }
        }
    }

    /** "Not interested": out of every list now, and the engine learns from it. */
    fun hide(card: MwCard) {
        keeper?.notInterested(card)
        _listings.update { all -> all.mapValues { (_, l) -> l.copy(cards = l.cards.filter { it.id != card.id }) } }
    }

    /** "Fewer from this designer": their cards leave For you now. */
    fun fewerFrom(card: MwCard) {
        keeper?.fewerFromDesigner(card)
        val uid = card.designer?.uid ?: return
        _listings.update { all -> all[FOR_YOU]?.let { l -> all + (FOR_YOU to l.copy(cards = l.cards.filter { it.designer?.uid != uid })) } ?: all }
    }

    /** Models saved on the phone (set by the app). */
    @Volatile var saved: SavedModels? = null
    /** The models you opened here, on this phone (set by the app). */
    @Volatile var history: ViewHistory? = null

    /** Your liked, downloaded, printed and own models (set by the app). */
    @Volatile var mine: MineStore? = null
    /** Your account, for Following (set by the app when the tab opens). */
    @Volatile var account: MakerWorldAccount? = null

    /** Designers' pages: their profile and posts (signed out), and through [account] whether you follow them, Follow itself, their pinned models and collections. */
    val designers = MakerWorldDesigners(client, scope, account = { account }, showMature = { showMature })

    /** Your MakerWorld notifications (set by the app). */
    @Volatile var notices: NoticeStore? = null

    /** What was liked or unliked from here this run (MakerWorld's own state is asked only on a tap). */
    private val _liked = MutableStateFlow<Map<Long, Boolean>>(emptyMap())
    val liked: StateFlow<Map<Long, Boolean>> = _liked
    fun likedNow(id: Long, state: Boolean, card: MwCard?) {
        val was = _liked.value[id]
        _liked.update { it + (id to state) }
        if (state && was != true) card?.let { keeper?.liked(it) }
    }

    /** The model the "Save to" sheet is open for. */
    private val _saving = MutableStateFlow<MwCard?>(null)
    val saving: StateFlow<MwCard?> = _saving
    fun askSave(card: MwCard) { _saving.value = card }
    fun closeSave() { _saving.value = null }
    /** Saved somewhere: For you learns from it. */
    fun savedNow(card: MwCard) { keeper?.saved(card) }

    /** Settings changed what For you is: it's made again next time it shows. */
    fun forYouChanged() { _listings.update { it - FOR_YOU } }

    private val _comments = MutableStateFlow<Map<Long, CommentsState>>(emptyMap())
    val comments: StateFlow<Map<Long, CommentsState>> = _comments

    /** The comments liked from this phone (set by the app): read signed out, MakerWorld never says. */
    @Volatile var commentLikes: CommentLikes? = null
    /**
     * A page of comments as shown: each once (the list's rows are keyed by it, and a page holding one twice crashed the
     * model page) and only real ones (a number above 0), with the likes kept here.
     */
    private fun marked(list: List<MwComment>): List<MwComment> =
        MwThreads.withLiked(list.filter { it.id > 0 }.distinctBy { MwThreads.key(it) }, commentLikes?.all().orEmpty())

    /** A model's comments: the first ones when its page opens, then more on "Show more" (signed out, like the model). */
    fun moreComments(id: Long) {
        val now = _comments.value[id] ?: CommentsState()
        if (now.loading || now.end) return
        _comments.update { it + (id to now.copy(loading = true)) }
        scope.launch {
            val a = client.comments(id, now.comments.size)
            _comments.update { all ->
                val cur = all[id] ?: CommentsState()
                all + (id to when (a) {
                    is MwAnswer.Ok -> {
                        // By kind and number: a rating and a comment can share a number.
                        val have = cur.comments.mapTo(HashSet()) { MwThreads.key(it) }
                        val add = marked(a.value.comments.filter { MwThreads.key(it) !in have })
                        // Only an empty page ends it: ratings without words are left out, so a full page can look short.
                        cur.copy(comments = cur.comments + add, total = a.value.total ?: cur.total, loading = false, end = add.isEmpty())
                    }
                    else -> cur.copy(loading = false, end = true)
                })
            }
        }
    }

    /** Something done here changed a model's comments: [change] gives the new list, [counted] moves the count shown. */
    fun changeComments(id: Long, counted: Int = 0, change: (List<MwComment>) -> List<MwComment>) {
        _comments.update { all ->
            val cur = all[id] ?: return@update all
            all + (id to cur.copy(comments = change(cur.comments), total = cur.total?.let { (it + counted).coerceAtLeast(0) }))
        }
    }

    /** The first page anew (after posting, when MakerWorld's answer didn't hold the new comment): what's new goes first. */
    suspend fun freshComments(id: Long): Boolean {
        val a = client.comments(id, 0, fresh = true)
        if (a !is MwAnswer.Ok || a.stale) return false
        _comments.update { all ->
            val cur = all[id] ?: CommentsState()
            val have = cur.comments.mapTo(HashSet()) { MwThreads.key(it) }
            all + (id to cur.copy(comments = marked(a.value.comments.filter { MwThreads.key(it) !in have }) + cur.comments, total = a.value.total ?: cur.total))
        }
        return true
    }

    /** Replies posted here (yours): a thread's rest is read after the last one MakerWorld sent, never after these. */
    private val addedHere = java.util.Collections.synchronizedSet(HashSet<String>())

    /** Your reply, just posted: at the end of its thread at once. */
    fun replyAdded(id: Long, topKey: String, reply: MwComment) {
        addedHere += MwThreads.key(reply)
        changeComments(id) { MwThreads.replied(it, topKey, reply) }
    }

    /** Threads whose rest of replies is on its way, and those read to the end (by [MwThreads.key]). */
    private val _threadsLoading = MutableStateFlow<Set<String>>(emptySet())
    val threadsLoading: StateFlow<Set<String>> = _threadsLoading
    private val _threadsEnded = MutableStateFlow<Set<String>>(emptySet())
    val threadsEnded: StateFlow<Set<String>> = _threadsEnded

    /**
     * The rest of a thread's replies, a page at a time after the last one shown (signed out). [fresh]: from the start and
     * not from what's kept (after replying, when MakerWorld's answer didn't hold the reply). False when they didn't come.
     */
    suspend fun moreReplies(id: Long, topKey: String, fresh: Boolean = false): Boolean {
        val top = _comments.value[id]?.comments?.let { MwThreads.find(it, topKey) } ?: return false
        if (topKey in _threadsLoading.value) return true
        _threadsLoading.update { it + topKey }
        try {
            val after = if (fresh) 0L else MwThreads.after(top, addedHere.toSet())
            val a = if (top.kind == MwCommentKind.RATING) client.ratingReplies(top.id, after, fresh) else client.commentReplies(top.id, after, fresh)
            if (a !is MwAnswer.Ok) return false
            changeComments(id) { MwThreads.moreReplies(it, topKey, marked(a.value)) }
            if (!fresh && a.value.size < REPLIES_PAGE) _threadsEnded.update { it + topKey }
            return true
        } finally {
            _threadsLoading.update { it - topKey }
        }
    }

    fun loadModel(id: Long, again: Boolean = false) {
        val now = _models.value[id]
        if (!again && (now?.model != null || now?.loading == true)) return
        _models.update { it + (id to (now ?: ModelState()).copy(loading = true, problem = null)) }
        scope.launch {
            val a = client.model(id)
            _models.update { all ->
                val cur = all[id] ?: ModelState()
                all + (id to when (a) {
                    is MwAnswer.Ok -> cur.copy(model = a.value, loading = false, problem = null).also { keeper?.details(a.value) }
                    MwAnswer.Offline -> cur.copy(loading = false, problem = MwProblem.OFFLINE)
                    MwAnswer.SlowDown -> cur.copy(loading = false, problem = MwProblem.SLOW_DOWN)
                })
            }
        }
    }

    fun loadCategories() { scope.launch { loadCategoriesNow() } }

    suspend fun loadCategoriesNow() {
        if (_categories.value.isNotEmpty()) return
        (client.categories() as? MwAnswer.Ok)?.let { _categories.value = it.value }
    }


    private fun address(key: String, offset: Int): String? {
        val code = printerCode
        return when {
            key == "feed:FOR_YOU" ->
                // Until OrcaHandy's own "For you" (Taste, §6) is in: popular lately among models made for your printer.
                if (code != null && printerInSearches) MakerWorldApi.search("", MakerWorldApi.Order.POPULAR, offset, PAGE, printerCode = code)
                else MakerWorldApi.search("", MakerWorldApi.Order.POPULAR, offset, PAGE)
            key == "feed:TRENDING" -> MakerWorldApi.nav("Trending", offset, PAGE)
            key == "feed:NEW" -> MakerWorldApi.newest(offset, PAGE)
            key == "feed:STAFF" -> MakerWorldApi.staffPicks(offset, PAGE)
            key.startsWith("nav:") -> MakerWorldApi.nav(key.removePrefix("nav:"), offset, PAGE)
            key.startsWith("designer:") -> key.removePrefix("designer:").toLongOrNull()?.let { MakerWorldApi.designer(it, offset, PAGE) }
            key.startsWith("favorites:") -> key.removePrefix("favorites:").toLongOrNull()?.let { MakerWorldApi.collectionModels(it, offset, PAGE) }
            key.startsWith("cat:") -> key.removePrefix("cat:").toIntOrNull()?.let { MakerWorldApi.search("", MakerWorldApi.Order.POPULAR, offset, PAGE, category = it) }
            key.startsWith("search:") -> {
                // search:<mine>:<order>:<words>
                val parts = key.removePrefix("search:").split(':', limit = 3)
                val mine = parts.getOrNull(0) == "1"
                val order = parts.getOrNull(1)?.let { o -> MakerWorldApi.Order.entries.firstOrNull { it.name == o } } ?: MakerWorldApi.Order.RELEVANT
                val q = parts.getOrNull(2).orEmpty()
                if (q.isBlank()) null else MakerWorldApi.search(q, order, offset, PAGE, printerCode = if (mine) code else null)
            }
            else -> null
        }
    }

    companion object {
        const val FOR_YOU = "feed:FOR_YOU"
        const val FOLLOWING = "feed:FOLLOWING"
        const val PAGE = 20
        /** MakerWorld's page of replies (its addresses' own limit). */
        const val REPLIES_PAGE = 20
        /** A list stops after this many: scrolling on and on would be crawling by another name (§0.1). */
        const val MAX_CARDS = 200
    }
}
