package dev.skye.orcahandy.app.makerworld

import android.util.Log
import dev.skye.orcahandy.core.log.OrcaLog
import dev.skye.orcahandy.core.log.logFailure
import dev.skye.orcahandy.core.sources.makerworld.MakerWorldApi
import dev.skye.orcahandy.core.sources.makerworld.MakerWorldJson
import dev.skye.orcahandy.core.sources.makerworld.MakerWorldWrite
import dev.skye.orcahandy.core.sources.makerworld.MwMyRating
import dev.skye.orcahandy.core.sources.makerworld.MwPage
import dev.skye.orcahandy.core.sources.makerworld.MwPublicCollection
import dev.skye.orcahandy.core.sources.makerworld.MwSiteProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import kotlin.coroutines.resume

/**
 * Your MakerWorld collections, through the signed-in page and only when you tap or open Saved.
 * The addresses and what they take are the site's own (from its code): the collections list and which is the default,
 * which collections a model is in, and setting them, as its own collect button does.
 */
/** One of your MakerWorld collections ("folders"), as its site shows them in the collect dialog. */
data class MwCollection(val id: Long, val title: String, val count: Int, val isDefault: Boolean, val private: Boolean, val cover: String?)

class MakerWorldAccount(internal val web: MakerWorldWeb) {
    /** All your collections, the default first; null signed out or unreachable. */
    suspend fun collections(): List<MwCollection>? {
        for (path in listOf("/my/favorites/search", "/my/favorites/listlite", "/my/favorites/search?query=")) {
            val (status, body) = call("GET", path)
            if (status != 200 || body == null) { Log.i(TAG, "MakerWorld's collections ($path): $status"); continue }
            val list = listOf(body).mapNotNull { b ->
                when (val root = runCatching { org.json.JSONTokener(b).nextValue() }.logFailure(TAG, "reading your collections").getOrNull()) {
                    is JSONArray -> root
                    is JSONObject -> root.optJSONArray("hits") ?: root.optJSONArray("list") ?: root.optJSONArray("favorites") ?: root.optJSONArray("data")
                    else -> null
                }
            }.firstOrNull() ?: continue
            val out = (0 until list.length()).mapNotNull { i ->
                val o = list.optJSONObject(i) ?: return@mapNotNull null
                val id = o.optLong("id", 0L).takeIf { it > 0 } ?: return@mapNotNull null
                MwCollection(
                    id = id,
                    title = o.optString("titleTranslated").ifBlank { o.optString("title").ifBlank { o.optString("name").ifBlank { "Collection" } } },
                    count = listOf("designCnt", "designCount", "count", "cnt").firstNotNullOfOrNull { k -> o.optInt(k, -1).takeIf { it >= 0 } } ?: 0,
                    isDefault = o.optBoolean("isDefault") || o.optInt("isDefault") == 1,
                    private = o.optBoolean("isPrivate"),
                    cover = listOf("cover", "coverUrl", "picUrl").firstNotNullOfOrNull { k -> o.optString(k).takeIf { it.startsWith("https://") } },
                )
            }
            if (out.isEmpty()) continue
            out.firstOrNull { it.isDefault }?.let { defaultId = it.id }
            return out.sortedByDescending { it.isDefault }
        }
        return null
    }

    private var defaultId: Long? = null

    private suspend fun call(method: String, path: String, body: String? = null): Pair<Int, String?> {
        val first = once(method, path, body)
        // No answer at all (cut off by the sign-in reloading the page): once more after a moment, reads only.
        if (first.first != 0 || method != "GET") return first
        kotlinx.coroutines.delay(3000)
        return once(method, path, body)
    }

    private suspend fun once(method: String, path: String, body: String?): Pair<Int, String?> = withContext(Dispatchers.Main) {
        suspendCancellableCoroutine { c -> web.signedIn(method, path, body) { s, b -> if (c.isActive) c.resume(s to b) } }
    }

    /** Your default collection (the one a plain "collect" uses), or the first; null signed out or unreachable. */
    suspend fun defaultCollection(): Long? {
        defaultId?.let { return it }
        // The site's collect dialog asks the first; the second is the plain list (both its own addresses).
        for (path in listOf("/my/favorites/search?query=", "/my/favorites/listlite")) {
            val (status, body) = call("GET", path)
            if (status != 200 || body == null) { Log.i(TAG, "MakerWorld's collections ($path): $status"); continue }
            pick(body)?.let { defaultId = it; return it }
            // Its shape, without names: the keys only.
            Log.i(TAG, "MakerWorld's collections ($path) came as: " + shape(body))
        }
        return null
    }

    /** The default collection's id in an answer, wherever its list is (hits, list, or the top level). */
    private fun pick(body: String): Long? {
        val root = runCatching { org.json.JSONTokener(body).nextValue() }.logFailure(TAG, "reading your default collection").getOrNull()
        val list = when (root) {
            is JSONArray -> root
            is JSONObject -> root.optJSONArray("hits") ?: root.optJSONArray("list") ?: root.optJSONArray("favorites") ?: root.optJSONArray("data")
            else -> null
        } ?: return null
        var first: Long? = null
        for (i in 0 until list.length()) {
            val o = list.optJSONObject(i) ?: continue
            val id = (o.optLong("id", 0L).takeIf { it > 0 } ?: o.optLong("favoritesId", 0L).takeIf { it > 0 }) ?: continue
            if (first == null) first = id
            if (o.optBoolean("isDefault") || o.optInt("isDefault") == 1 || o.optBoolean("default")) return id
        }
        return first
    }

    private fun shape(body: String): String = runCatching {
        when (val root = org.json.JSONTokener(body).nextValue()) {
            is JSONObject -> root.keys().asSequence().joinToString(",") { k ->
                val v = root.opt(k)
                if (v is JSONArray) "$k[${v.length()}]" + (v.optJSONObject(0)?.keys()?.asSequence()?.joinToString("|", "{", "}") ?: "") else k
            }
            is JSONArray -> "[${root.length()}]" + (root.optJSONObject(0)?.keys()?.asSequence()?.joinToString("|", "{", "}") ?: "")
            else -> "not an object or list, ${body.length} chars"
        }
    }.logFailure(TAG, "reading an answer's shape").getOrDefault("unreadable, ${body.length} chars")

    /** The collections [designId] is in; null when it couldn't be asked. */
    suspend fun collectionsOf(designId: Long): List<Long>? {
        val (status, body) = call("GET", "/my/design/favoriteslist?designId=$designId")
        if (status != 200 || body == null) return null
        val ids = runCatching { JSONObject(body).optJSONArray("favoritesIds") }.logFailure(TAG, "reading a model's collections").getOrNull() ?: return emptyList()
        return (0 until ids.length()).mapNotNull { ids.optLong(it, 0L).takeIf { v -> v > 0 } }
    }

    /** Puts [designId] in exactly [collections], as the site's collect dialog does. */
    suspend fun setCollections(designId: Long, collections: List<Long>): Boolean {
        val body = JSONObject().put("designId", designId).put("favoritesIds", JSONArray(collections)).toString()
        val (status, _) = call("PUT", "/my/design/favoriteslist", body)
        if (status !in 200..299) { Log.i(TAG, "MakerWorld didn't take the save: $status"); OrcaLog.w(TAG, "MakerWorld didn't take the save of model $designId: $status") }
        return status in 200..299
    }

    /**
     * A new collection, as the site's own form makes one: the title (32 characters at most), MakerWorld's default visibility
     * (the form's own starting status, 2), nothing else. Its id, or null.
     */
    suspend fun createCollection(title: String): Long? {
        val body = JSONObject().put("title", title.trim().take(32)).put("status", 2).put("description", "").put("cover", "")
            .put("tags", JSONArray()).put("setAsDefault", false).toString()
        val (status, answer) = call("POST", "/my/favorites", body)
        if (status !in 200..299 || answer == null) { Log.i(TAG, "MakerWorld didn't make the collection: $status"); OrcaLog.w(TAG, "MakerWorld didn't make the collection: $status"); return null }
        return runCatching { JSONObject(answer).optLong("id", 0L).takeIf { it > 0 } }.logFailure(TAG, "reading the new collection's answer").getOrNull()
    }

    /** Your account's own "show mature content" setting; null when it couldn't be read. */
    suspend fun showsMature(): Boolean? {
        val body = preference() ?: return null
        val o = runCatching { JSONObject(body) }.logFailure(TAG, "reading your preferences").getOrNull() ?: return null
        return if (o.has("isNSFWShown")) o.optBoolean("isNSFWShown") else { Log.i(TAG, "your MakerWorld preferences came as: " + shape(body)); null }
    }

    /** Your preferences' answer, read once a run (the mature setting and your uid both come from it). */
    @Volatile private var preferenceBody: String? = null
    private suspend fun preference(): String? {
        preferenceBody?.let { return it }
        val (status, body) = call("GET", "/api/v1/design-user-service/my/preference")
        if (status != 200 || body == null) { Log.i(TAG, "your MakerWorld preferences: $status"); return null }
        preferenceBody = body
        MakerWorldJson.uidOf(body)?.let { learnedUid(it) }
        return body
    }

    /**
     * The signed-in account's uid (your own comments are the ones with it), read once a run: from your preferences, else your
     * profile; null when neither says (their keys are logged, never the values).
     */
    @Volatile var uid: Long? = null
        private set

    fun learnedUid(value: Long) { if (value > 0) uid = value }

    suspend fun myUid(): Long? {
        uid?.let { return it }
        preference()?.let { body -> MakerWorldJson.uidOf(body)?.let { learnedUid(it); return it } ?: Log.i(TAG, "no uid in your preferences: " + shape(body)) }
        val (status, body) = call("GET", "/api/v1/user-service/my/profile")
        if (status != 200 || body == null) { Log.i(TAG, "your profile: $status"); return null }
        return MakerWorldJson.uidOf(body)?.also { learnedUid(it) } ?: run { Log.i(TAG, "no uid in your profile: " + shape(body)); null }
    }

    /**
     * Your print ratings (MakerWorld makes one, empty, when you print a profile): the first page, newest first as far as is
     * known. Null signed out or unreadable. Its shape wasn't seen when this was written: the first answer of a run is logged.
     */
    suspend fun myRatings(): List<MwMyRating>? {
        val (status, body) = call("GET", MakerWorldWrite.myRatings())
        if (status != 200 || body == null) { Log.i(TAG, "your ratings: $status"); return null }
        if (!ratingsLogged) { ratingsLogged = true; Log.i(TAG, "your ratings came as: " + shape(body)) }
        val list = MakerWorldJson.myRatings(body) ?: run { Log.i(TAG, "your ratings: no list in " + shape(body)); return null }
        list.firstNotNullOfOrNull { it.uid }?.let { if (uid == null) learnedUid(it) }
        return list
    }
    @Volatile private var ratingsLogged = false

    /** One write, as the site's own page makes it: never sent twice (a comment mustn't go up twice), whatever came back. */
    suspend fun send(call: MakerWorldWrite.Call): Pair<Int, String?> = once(call.method, call.path, call.body)

    /** Some of a site page's data ([MakerWorldWeb.pageData]); like a read, once more after a moment when nothing answered. */
    private suspend fun pageCall(page: String, query: String, keys: List<String>): Pair<Int, String?> {
        suspend fun ask(): Pair<Int, String?> = withContext(Dispatchers.Main) {
            suspendCancellableCoroutine<Pair<Int, String?>> { c -> web.pageData(page, query, keys) { s, b -> if (c.isActive) c.resume(s to b) } }
        }
        val first = ask()
        if (first.first != 0) return first
        kotlinx.coroutines.delay(3000)
        return ask()
    }

    /**
     * A designer's page on makerworld.com as it shows to you (their page as on Handy): whether you follow them
     * (the API's own profile always says no to a signed-out read) and their pinned models. Null when it couldn't be read.
     */
    suspend fun designerPage(handle: String): MwSiteProfile? {
        val (status, body) = pageCall(
            MakerWorldApi.designerPage(handle), MakerWorldApi.designerPageQuery(handle),
            listOf("userInfo.uid", "userInfo.isFollowed", "userInfo.fanCount", "selfFlag", "pinnedDesigns"),
        )
        if (status != 200 || body == null) { Log.i(TAG, "a designer's page: $status"); return null }
        return MakerWorldJson.siteProfile(body) ?: run { Log.i(TAG, "a designer's page came as: " + shape(body)); null }
    }

    /** A designer's public collections, as their page's Collections tab lists them; null when it couldn't be read. */
    suspend fun designerCollections(handle: String): List<MwPublicCollection>? {
        val (status, body) = pageCall(MakerWorldApi.designerPage(handle, collections = true), MakerWorldApi.designerPageQuery(handle), listOf("favoritesList"))
        if (status != 200 || body == null) { Log.i(TAG, "a designer's collections: $status"); return null }
        return MakerWorldJson.siteCollections(body) ?: run { Log.i(TAG, "a designer's collections came as: " + shape(body)); null }
    }

    /** Your MakerWorld notifications, by kind, as the site's notification pages ask for them (its code). */
    enum class Notice(val type: Int, val title: String, val countName: String) {
        COMMENTS(1, "Comments", "commentCount"),
        MODELS(2, "Your models", "designCount"),
        SYSTEM(3, "System", "systemCount"),
    }

    /** Unread notifications by kind; null signed out. */
    suspend fun noticeCounts(): Map<Notice, Int>? {
        val (status, body) = call("GET", "/api/v1/user-service/my/message/count")
        if (status != 200 || body == null) { Log.i(TAG, "your notification count: $status"); return null }
        val o = runCatching { JSONObject(body) }.logFailure(TAG, "reading your notification count").getOrNull() ?: return null
        return Notice.entries.associateWith { o.optInt(it.countName, 0) }
    }

    /** One notification as shown: who or what, the words, when, a picture, and the model it's about. */
    data class NoticeItem(
        val id: String, val who: String?, val avatar: String?, val text: String, val time: String?, val picture: String?,
        val designId: Long?, val unread: Boolean,
        /** The model a comment is on. */
        val about: String? = null,
        /** What happened, as MakerWorld names it (`commentReplied`, `instanceRatingRemind`…). */
        val what: String = "",
    )

    /** A page of one kind of notification; null when it couldn't be read (its shape is logged). */
    suspend fun notices(kind: Notice, offset: Int, limit: Int = 20): List<NoticeItem>? {
        val (status, body) = call("GET", "/api/v1/user-service/my/messages?type=${kind.type}&offset=$offset&limit=$limit")
        if (status != 200 || body == null) { Log.i(TAG, "your ${kind.title} notifications: $status"); return null }
        val root = runCatching { org.json.JSONTokener(body).nextValue() }.logFailure(TAG, "reading your ${kind.title} notifications").getOrNull()
        val list = when (root) {
            is JSONArray -> root
            is JSONObject -> root.optJSONArray("hits") ?: root.optJSONArray("list") ?: root.optJSONArray("messages") ?: root.optJSONArray("data")
            else -> null
        } ?: run { Log.i(TAG, "your ${kind.title} notifications came as: " + shape(body)); return null }
        if (list.length() > 0) list.optJSONObject(0)?.let { o ->
            // Its shape, names only (never the words): what's inside each part.
            Log.i(TAG, "a ${kind.title} notification has: " + o.keys().asSequence().joinToString(",") { k ->
                val v = o.opt(k)
                if (v is JSONObject) k + v.keys().asSequence().joinToString("|", "{", "}") { kk -> (v.opt(kk) as? JSONObject)?.let { inner -> kk + inner.keys().asSequence().joinToString("|", "{", "}") } ?: kk } else k
            })
        }
        return (0 until list.length()).mapNotNull { i -> noticeOf(list.optJSONObject(i) ?: return@mapNotNull null, i) }
    }

    /**
     * One notification, as MakerWorld sends them: `from` (who), `isread`, `createTime`, and one part named by
     * what happened (`commentReplied`, `instanceRatingRemind`, `newBadgeReceived`…) holding the model (`designInfo`), the
     * comment and so on.
     */
    private fun noticeOf(o: JSONObject, i: Int): NoticeItem? {
        val (what, ev) = o.keys().asSequence().filter { it != "from" }.mapNotNull { k -> o.optJSONObject(k)?.let { k to it } }.firstOrNull() ?: return null
        fun words(part: String) = ev.optJSONObject(part)?.optString("content")?.takeIf { it.isNotBlank() && it != "null" }
        val design = ev.optJSONObject("designInfo")
        val instance = ev.optJSONObject("instanceInfo")
        val title = design?.optString("title")?.takeIf { it.isNotBlank() } ?: instance?.optString("title")?.takeIf { it.isNotBlank() }
        val from = o.optJSONObject("from")
        val said = words("commentReply") ?: words("commentAtReply") ?: words("commentInfo") ?: words("comment")
        val text = when {
            said != null -> said
            ev.optString("badgeTitle").isNotBlank() -> "New badge: " + ev.optString("badgeTitle")
            what == "instanceRatingRemind" -> "Rate your print" + (instance?.optString("title")?.takeIf { it.isNotBlank() }?.let { ": $it" } ?: "")
            else -> what.replace(Regex("([a-z])([A-Z])"), "$1 $2").lowercase().replaceFirstChar { it.uppercase() } + (title?.let { ": $it" } ?: "")
        }
        val time = o.optString("createTime").takeIf { it.isNotBlank() && it != "null" }
        return NoticeItem(
            id = o.optString("id").ifBlank { "$i" },
            who = from?.optString("name")?.takeIf { it.isNotBlank() },
            avatar = from?.optString("avatar")?.takeIf { it.startsWith("https://") },
            text = text,
            time = time,
            picture = (design?.optString("cover") ?: instance?.optString("cover") ?: ev.optString("badgeIcon")).takeIf { it?.startsWith("https://") == true },
            designId = design?.optLong("id", 0L)?.takeIf { it > 0 },
            unread = o.optInt("isread", 1) == 0 || (o.opt("isread") as? Boolean) == false,
            about = title,
            what = what,
        )
    }

    /** Marks one kind as read, as the site does when its page is opened. */
    suspend fun readNotices(kind: Notice) {
        call("POST", "/api/v1/user-service/my/message/read", JSONObject().put("type", kind.type).toString())
    }

    /** The newest models from designers you follow (the site's "Following" tab); null signed out. */
    suspend fun following(offset: Int, limit: Int = 20): MwPage? {
        val (status, body) = call("GET", "/api/v1/search-service/homepage/following?offset=$offset&limit=$limit")
        if (status != 200 || body == null) { Log.i(TAG, "your Following: $status"); return null }
        return MakerWorldJson.followingPage(body) ?: run { Log.i(TAG, "your Following came as: " + shape(body)); null }
    }

    /** Your own lists on MakerWorld: what you liked, downloaded, and published. */
    enum class Mine(val path: String, val title: String) {
        LIKED("/my/design/like", "Liked"),
        DOWNLOADED("/my/favorites/download/designs", "Downloaded"),
        PUBLISHED("/my/design/published", "My models"),
    }

    /** A page of one of your lists; null when it couldn't be read (signed out), or came in a shape not read (logged). */
    suspend fun mine(list: Mine, offset: Int, limit: Int = 20): MwPage? {
        val (status, body) = call("GET", "${list.path}?offset=$offset&limit=$limit")
        if (status != 200 || body == null) { Log.i(TAG, "your ${list.title}: $status"); return null }
        return MakerWorldJson.pageOrNull(body) ?: run { Log.i(TAG, "your ${list.title} came as: " + shape(body)); null }
    }

    /** A page of a collection's models. */
    suspend fun designsIn(collection: Long, offset: Int, limit: Int = 20): MwPage? {
        val (status, body) = call("GET", "/favorites/$collection/designs?offset=$offset&limit=$limit")
        if (status != 200 || body == null) { Log.i(TAG, "a collection's models: $status"); return null }
        return MakerWorldJson.pageOrNull(body) ?: run { Log.i(TAG, "a collection's models came in a shape not read: ${shape(body)}"); null }
    }

    /** Saves ([save]) or unsaves [designId] in the default collection, leaving any other collection as it is. */
    suspend fun setSaved(designId: Long, save: Boolean): Boolean {
        val cid = defaultCollection() ?: return false
        val now = collectionsOf(designId) ?: return false
        val next = if (save) (now + cid).distinct() else now - cid
        if (next.toSet() == now.toSet()) return true
        return setCollections(designId, next)
    }

    private companion object { const val TAG = "OrcaMakerWorld" }
}
