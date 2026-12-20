package dev.skye.orcahandy.app.makerworld

import dev.skye.orcahandy.core.log.OrcaLog
import dev.skye.orcahandy.core.log.logFailure
import dev.skye.orcahandy.core.sources.makerworld.MakerWorldWrite
import dev.skye.orcahandy.core.sources.makerworld.MwCard
import dev.skye.orcahandy.core.sources.makerworld.MwDesignerProfile
import dev.skye.orcahandy.core.sources.makerworld.MwPost
import dev.skye.orcahandy.core.sources.makerworld.MwPublicCollection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** A designer page's tabs. */
enum class DesignerTab(val label: String) { MODELS("Models"), COLLECTIONS("Collections"), POSTS("Posts") }

/**
 * Designers' pages, like Bambu Handy's. The profile and the posts are read signed out, like the rest of
 * browsing. Whether you follow them and their pinned models come from their page on the website, read once on opening it
 * (at most every 10 minutes), and their public collections the same way when that tab opens: both through the signed-in
 * page, as no API address gives them. Follow and Unfollow are writes, under the pause switch, the 24-hour rest and the
 * writes' turn (one every 3 seconds, 30 an hour), as comments are.
 */
class MakerWorldDesigners(
    private val client: MakerWorldClient,
    private val scope: CoroutineScope,
    /** Your account through the signed-in page, once the tab has set it up. */
    private val account: () -> MakerWorldAccount?,
    /** Mature models shown (the browser's setting). */
    private val showMature: () -> Boolean = { false },
    private val clock: () -> Long = System::currentTimeMillis,
) {
    data class Designer(
        val profile: MwDesignerProfile? = null,
        val loading: Boolean = false,
        val problem: MwProblem? = null,
        val tab: DesignerTab = DesignerTab.MODELS,
        /** Whether you follow them, from their page on the site (signed in); null while not known. */
        val followed: Boolean? = null,
        /** It's you: no Follow. */
        val self: Boolean = false,
        /** A follow or an unfollow on its way. */
        val following: Boolean = false,
        /** Followers moved by follows from here until MakerWorld's own count is read again. */
        val followersDelta: Int = 0,
        /** Their pinned models as their page on the site gave them; null until it has. */
        val pinned: List<MwCard>? = null,
        val siteReading: Boolean = false,
        /** Their page on the site couldn't be read (paused, not ready, offline): Follow is offered all the same. */
        val siteFailed: Boolean = false,
        val siteAt: Long = 0L,
        val collections: List<MwPublicCollection>? = null,
        val collectionsLoading: Boolean = false,
        val collectionsFailed: Boolean = false,
        val posts: List<MwPost> = emptyList(),
        /** MakerWorld's own items read so far (posts with nothing to show are left out, so the next page counts these). */
        val postsRead: Int = 0,
        val postsLoading: Boolean = false,
        val postsEnd: Boolean = false,
        val postsProblem: MwProblem? = null,
        /** Pulled down on Posts: the first page asked anew (queued while a page was on its way). */
        val postsRefreshing: Boolean = false,
    ) {
        val followers: Int? get() = profile?.let { (it.followers + followersDelta).coerceAtLeast(0) }
    }

    private val _all = MutableStateFlow<Map<Long, Designer>>(emptyMap())
    val all: StateFlow<Map<Long, Designer>> = _all
    /** Short notes for the screen ("MakerWorld didn't take it. Signed in?"). */
    private val _notes = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val notes: SharedFlow<String> = _notes

    private fun change(uid: Long, f: (Designer) -> Designer) = _all.update { m -> m + (uid to f(m[uid] ?: Designer())) }

    /** Whether their page on the site can be read now (an account page set up, the pause switch and MakerWorld allowing). */
    fun canReadSite(): Boolean = account()?.web?.writeGate() == MakerWorldWeb.WriteGate.OPEN

    /** Their page opened: the profile (kept 10 minutes), then what their page on the site says. */
    fun open(uid: Long) {
        val now = _all.value[uid]
        when {
            now?.profile != null -> readSite(uid, again = false)
            now?.loading != true -> loadProfile(uid, fresh = false)
        }
    }

    /** Pulled down: the profile and their page on the site anew, and the tab that shows. */
    fun refresh(uid: Long) {
        loadProfile(uid, fresh = true)
        when (_all.value[uid]?.tab) {
            DesignerTab.COLLECTIONS -> collections(uid, again = true)
            DesignerTab.POSTS -> refreshPosts(uid)
            else -> Unit
        }
    }

    fun pickTab(uid: Long, tab: DesignerTab) {
        change(uid) { it.copy(tab = tab) }
        when (tab) {
            DesignerTab.COLLECTIONS -> collections(uid)
            DesignerTab.POSTS -> if (_all.value[uid]?.posts.isNullOrEmpty()) morePosts(uid)
            DesignerTab.MODELS -> Unit
        }
    }

    private fun loadProfile(uid: Long, fresh: Boolean) {
        if (_all.value[uid]?.loading == true) return
        change(uid) { it.copy(loading = true, problem = null) }
        scope.launch {
            val a = client.designerProfile(uid, fresh)
            change(uid) { d ->
                when (a) {
                    // A count read anew holds the follows made from here.
                    is MwAnswer.Ok -> d.copy(profile = a.value, loading = false, problem = null, followersDelta = if (fresh && !a.stale) 0 else d.followersDelta)
                    MwAnswer.Offline -> d.copy(loading = false, problem = MwProblem.OFFLINE)
                    MwAnswer.SlowDown -> d.copy(loading = false, problem = MwProblem.SLOW_DOWN)
                }
            }
            if (a is MwAnswer.Ok) {
                readSite(uid, again = fresh)
                // The Collections tab was open before the handle was known.
                if (_all.value[uid]?.tab == DesignerTab.COLLECTIONS) collections(uid)
            }
        }
    }

    /** Whether you follow them and their pinned models, from their page on the site, at most every 10 minutes ([again]: now). */
    private fun readSite(uid: Long, again: Boolean) {
        val d = _all.value[uid] ?: return
        val profile = d.profile ?: return
        // No handle, no page to read: Follow is offered all the same.
        val handle = profile.handle ?: run { change(uid) { it.copy(siteFailed = true) }; return }
        if (d.siteReading || (!again && d.siteAt > 0 && clock() - d.siteAt < SITE_EVERY_MS)) return
        val a = account()
        if (a == null || !canReadSite()) { change(uid) { it.copy(siteFailed = true) }; return }
        change(uid) { it.copy(siteReading = true) }
        scope.launch {
            val s = runCatching { a.designerPage(handle) }.logFailure(TAG, "reading a designer's page").getOrNull()
            change(uid) { cur ->
                if (s == null) cur.copy(siteReading = false, siteFailed = true)
                else cur.copy(
                    siteReading = false, siteFailed = false, siteAt = clock(),
                    // A follow on its way stands until MakerWorld has answered it.
                    followed = if (cur.following) cur.followed else s.followed ?: cur.followed ?: false,
                    self = s.self,
                    pinned = s.pinned.filter { showMature() || !it.nsfw },
                )
            }
        }
    }

    /** Their public collections, once (the tab opened); [again]: pulled down or Try again. */
    fun collections(uid: Long, again: Boolean = false) {
        val d = _all.value[uid] ?: return
        val profile = d.profile ?: return
        val handle = profile.handle ?: run { change(uid) { it.copy(collectionsFailed = true) }; return }
        if (d.collectionsLoading || (!again && d.collections != null)) return
        val a = account()
        if (a == null || !canReadSite()) { change(uid) { it.copy(collectionsFailed = true) }; return }
        change(uid) { it.copy(collectionsLoading = true, collectionsFailed = false) }
        scope.launch {
            val list = runCatching { a.designerCollections(handle) }.logFailure(TAG, "reading a designer's collections").getOrNull()
            change(uid) { cur -> cur.copy(collectionsLoading = false, collections = list ?: cur.collections, collectionsFailed = list == null) }
        }
    }

    /** The next page of their posts (signed out), as the list's end comes on screen. */
    fun morePosts(uid: Long) {
        val d = _all.value[uid] ?: Designer()
        if (d.postsLoading || d.postsEnd) return
        if (d.posts.size >= MAX_POSTS) { change(uid) { it.copy(postsEnd = true) }; return }
        change(uid) { it.copy(postsLoading = true, postsProblem = null) }
        scope.launch {
            val a = client.posts(uid, d.postsRead)
            change(uid) { cur ->
                when (a) {
                    is MwAnswer.Ok -> {
                        val have = cur.posts.mapTo(HashSet()) { it.id }
                        val add = a.value.posts.filter { it.id !in have }
                        val read = cur.postsRead + a.value.read
                        val total = a.value.total
                        cur.copy(
                            posts = cur.posts + add, postsRead = read, postsLoading = false, postsProblem = null,
                            postsEnd = a.value.more == false || a.value.read == 0 || (total != null && read >= total),
                        )
                    }
                    MwAnswer.Offline -> cur.copy(postsLoading = false, postsProblem = MwProblem.OFFLINE)
                    MwAnswer.SlowDown -> cur.copy(postsLoading = false, postsProblem = MwProblem.SLOW_DOWN)
                }
            }
            // Pulled down while this page was on its way: the refresh it waited for.
            if (_all.value[uid]?.postsRefreshing == true) refreshPosts(uid)
        }
    }

    /** Pulled down on Posts: the first page anew; the posts shown stay until it's in. */
    fun refreshPosts(uid: Long) {
        // A page on its way: the refresh waits for it (morePosts starts it when it's in), rather than being dropped.
        if (_all.value[uid]?.postsLoading == true) { change(uid) { it.copy(postsRefreshing = true) }; return }
        change(uid) { it.copy(postsLoading = true, postsProblem = null, postsRefreshing = true) }
        scope.launch {
            val a = client.posts(uid, 0, fresh = true)
            change(uid) { cur ->
                when (a) {
                    is MwAnswer.Ok -> {
                        val total = a.value.total
                        cur.copy(
                            posts = a.value.posts, postsRead = a.value.read, postsLoading = false, postsProblem = null, postsRefreshing = false,
                            postsEnd = a.value.more == false || a.value.read == 0 || (total != null && a.value.read >= total),
                        )
                    }
                    MwAnswer.Offline -> cur.copy(postsLoading = false, postsProblem = MwProblem.OFFLINE, postsRefreshing = false)
                    MwAnswer.SlowDown -> cur.copy(postsLoading = false, postsProblem = MwProblem.SLOW_DOWN, postsRefreshing = false)
                }
            }
        }
    }

    /** Follow, or stop following (a tap): shown at once, taken back when MakerWorld doesn't take it. */
    fun follow(uid: Long) {
        val d = _all.value[uid] ?: return
        if (d.following || d.self) return
        val a = account() ?: run { note(NOT_READY); return }
        val web = a.web
        when (web.writeGate()) {
            MakerWorldWeb.WriteGate.PAUSED -> { note("MakerWorld actions are paused for now."); return }
            MakerWorldWeb.WriteGate.RESTING -> { note("MakerWorld says slow down. Try tomorrow."); return }
            MakerWorldWeb.WriteGate.OPEN -> Unit
        }
        val want = d.followed != true
        val step = if (want) 1 else -1
        change(uid) { it.copy(following = true, followed = want, followersDelta = it.followersDelta + step) }
        scope.launch(Dispatchers.Main) {
            val wait = web.writeSlot()
            val status = if (wait == null) TURN_USED else {
                if (wait > 0) delay(wait)
                runCatching { a.send(MakerWorldWrite.follow(uid, want)).first }.logFailure(TAG, "following a designer").getOrDefault(0)
            }
            val ok = status in 200..299
            change(uid) { cur -> if (ok) cur.copy(following = false) else cur.copy(following = false, followed = !want, followersDelta = cur.followersDelta - step) }
            OrcaLog.i(TAG, "${if (want) "follow" else "unfollow"} of designer $uid: " + if (ok) "taken" else "not taken ($status)")
            if (!ok) note(if (status == TURN_USED) "Too many this hour. Try later." else MakerWorldComments.problemOf(status))
        }
    }

    private fun note(text: String) { _notes.tryEmit(text) }

    companion object {
        private const val TAG = "OrcaMakerWorld"
        private const val SITE_EVERY_MS = 10 * 60_000L
        /** Posts read at most on one page: scrolling on and on would be crawling by another name (as the model lists). */
        const val MAX_POSTS = 200
        private const val TURN_USED = -1
        private const val NOT_READY = "MakerWorld isn't ready. Try again soon."
    }
}
