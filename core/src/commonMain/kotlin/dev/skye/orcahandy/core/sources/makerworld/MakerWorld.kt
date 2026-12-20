package dev.skye.orcahandy.core.sources.makerworld

import dev.skye.orcahandy.core.JsonValue
import dev.skye.orcahandy.core.StrictJsonParser

/** A designer as MakerWorld shows them with a model. */
data class MwDesigner(val uid: Long, val name: String, val avatar: String?)

/** A model as a card in a list: what a search or list hit carries, nothing more. */
data class MwCard(
    val id: Long,
    val title: String,
    /** The picture for a portrait card when there is one, else the cover (which can be a GIF). */
    val picture: String?,
    /** [picture] is MakerWorld's portrait cover, made for cards: 3:4. */
    val portrait: Boolean,
    val designer: MwDesigner?,
    val likes: Int,
    val downloads: Int,
    val prints: Int,
    val collections: Int,
    val boosts: Int,
    val nsfw: Boolean,
    val printable: Boolean,
    val staffPick: Boolean,
    val tags: List<String>,
    val licence: String?,
)

data class MwPage(val cards: List<MwCard>, val total: Int?)

data class MwFilament(val type: String, val colour: String?, val grams: Double?)

/** One of a model's print profiles (`instances`). */
data class MwProfile(
    val id: Long,
    val title: String,
    val seconds: Long?,
    val grams: Double?,
    val plates: Int,
    val needAms: Boolean,
    val colours: Int?,
    val filaments: List<MwFilament>,
    /** Bambu's code of the printer it was made for (`N7` = P2S), and the others it says it suits. */
    val printerCode: String?,
    val otherPrinterCodes: List<String>,
    val nozzle: Double?,
    /** Out of 5; null without ratings. */
    val rating: Double?,
    val ratings: Int,
    val downloads: Int,
    val prints: Int,
    val picture: String?,
    val pictures: List<String>,
    val isDefault: Boolean,
) {
    val printer: String? get() = printerCode?.let(BambuPrinterCodes::nameOf)
    fun madeFor(code: String): Boolean = printerCode == code
    fun suits(code: String): Boolean = printerCode == code || code in otherPrinterCodes
}

data class MwModel(
    val card: MwCard,
    /** The description, as plain text. */
    val summary: String,
    val pictures: List<String>,
    val profiles: List<MwProfile>,
    val categories: List<String>,
    /** The same categories' ids, in the same order. */
    val categoryIds: List<Int> = emptyList(),
    /** The description as MakerWorld's editor wrote it (HTML): pictures, links, lists, boxes ([MwRich]). */
    val summaryHtml: String = "",
    /** When it was published (ISO). */
    val createdAt: String? = null,
)

data class MwCategory(val id: Int, val name: String, val picture: String?, val children: List<MwCategory>)

/** What a comment is: MakerWorld likes, answers, edits, deletes and reports each kind at its own address. */
enum class MwCommentKind { COMMENT, RATING, COMMENT_REPLY, RATING_REPLY }

/** A comment on a model, a print rating ([stars] set), or a reply to either. */
data class MwComment(
    val id: Long,
    val who: String,
    val avatar: String?,
    val text: String,
    /** ISO time, as MakerWorld gives it. */
    val time: String?,
    val likes: Int,
    val replies: Int,
    val pictures: List<String>,
    val stars: Int?,
    val kind: MwCommentKind = MwCommentKind.COMMENT,
    /** Liked by you, as far as the answer knew (signed-out reads always say no). */
    val liked: Boolean = false,
    val uid: Long? = null,
    val handle: String? = null,
    /** As its writer wrote it ([text] may be MakerWorld's translation): what editing starts from and a reply quotes. */
    val original: String = text,
    val edited: Boolean = false,
    /** A reply: the comment or rating it hangs under. */
    val parentId: Long? = null,
    /** A reply to another reply: that reply, and its writer's name. */
    val answersId: Long? = null,
    val answers: String? = null,
    /** The first replies MakerWorld sends along with a comment or rating. */
    val firstReplies: List<MwComment> = emptyList(),
    /** A rating: whether the print worked (MakerWorld's `successPrinted`; a failed one gets 3 stars at most). */
    val printed: Boolean? = null,
) {
    val isReply: Boolean get() = kind == MwCommentKind.COMMENT_REPLY || kind == MwCommentKind.RATING_REPLY
}

/**
 * One of your own print ratings (comment-service `rating/my`, signed in). MakerWorld makes one when you print one of a model's
 * profiles; [pending] until you give it stars.
 */
data class MwMyRating(
    val id: Long,
    val designId: Long,
    val instanceId: Long?,
    val stars: Int?,
    /** False: the print failed (3 stars at most); null: not said. */
    val printed: Boolean?,
    /** The print profile's name, when the answer has it. */
    val profile: String?,
    val words: String,
    val pictures: List<String>,
    val uid: Long?,
) {
    val pending: Boolean get() = (stars ?: 0) <= 0
}

/** Someone to @mention. */
data class MwUser(val uid: Long, val handle: String, val name: String, val avatar: String?, val fans: Int? = null)

/** What a comment can be reported for (MakerWorld's own list). */
data class MwReason(val code: Int, val name: String)

data class MwComments(val comments: List<MwComment>, val total: Int?)

/** One of the site's own home tabs ("🎄Christmas", "Trending", "category_400"...): its list is [MakerWorldApi.nav] of [key]. */
data class MwNav(val name: String, val key: String) {
    /** A seasonal or event list, not one of the fixed tabs or a category: the ones worth showing as their own tab. */
    val isEvent: Boolean get() = key !in FIXED && !key.startsWith("category_")
    private companion object { val FIXED = setOf("Following", "Foryou", "Trending") }
}

/** Where things are on MakerWorld (signed out). Addresses only: fetching is the app's. */
object MakerWorldApi {
    const val BASE = "https://api.bambulab.com/v1"

    enum class Order(val wire: String) { RELEVANT("score"), POPULAR("hotScore"), NEW("newUploads"), DOWNLOADS("downloadCount"), LIKES("likeCount") }

    fun search(keyword: String, order: Order = Order.RELEVANT, offset: Int = 0, limit: Int = 20, printerCode: String? = null, category: Int? = null): String =
        "$BASE/search-service/select/design2?" + (if (keyword.isBlank()) "" else "keyword=${encode(keyword.trim())}&") +
            "orderBy=${order.wire}&designType=0&offset=$offset&limit=$limit" +
            (printerCode?.let { "&devModelNames=${encode(it)}" } ?: "") + (category?.let { "&categories=$it" } ?: "")

    /** A list the site has: "Trending", or a category as "category_100". */
    fun nav(key: String, offset: Int = 0, limit: Int = 20): String = "$BASE/search-service/select/design/nav?navKey=${encode(key)}&offset=$offset&limit=$limit"

    /** MakerWorld's own "for you"; signed out it isn't personal. */
    fun forYou(offset: Int = 0, limit: Int = 20, seed: Int = 0): String = "$BASE/design-recommend-service/my/for-you?limit=$limit&offset=$offset&seed=$seed&acceptTypes=0"

    fun staffPicks(offset: Int = 0, limit: Int = 20): String = "$BASE/design-service/design/staffpick?offset=$offset&limit=$limit"

    fun newest(offset: Int = 0, limit: Int = 20): String = search("", Order.NEW, offset, limit)

    fun model(id: Long): String = "$BASE/design-service/design/$id"

    /** MakerWorld's own "related" list for a model. */
    fun related(id: Long, offset: Int = 0, limit: Int = 20): String = "$BASE/search-service/design/$id/relate?offset=$offset&limit=$limit&scene=1"

    /**
     * A designer's models, as their profile page lists them. (Not the search filtered by `designCreatorId`: MakerWorld ignores
     * that filter and answered random new uploads, 16 Dec.)
     */
    fun designer(uid: Long, offset: Int = 0, limit: Int = 20): String =
        "$BASE/design-service/published/$uid/design?offset=$offset&limit=$limit"

    /**
     * A designer's profile: banner, counts, bio, links, badges, pinned models. (The `user-service` one has an empty handle.)
     * Signed out its `isFollowed` is always false.
     */
    fun designerProfile(uid: Long): String = "$BASE/design-user-service/user/profile/$uid"

    /** A designer's posts, newest first (`{total, hasNext, hits}`). */
    fun designerPosts(uid: Long, offset: Int = 0, limit: Int = 20): String =
        "$BASE/community-service/user/$uid/post?offset=$offset&limit=$limit"

    /** The models in anyone's public collection (signed out, `{hits, total}`). */
    fun collectionModels(id: Long, offset: Int = 0, limit: Int = 20): String =
        "$BASE/design-service/favorites/$id/designs?offset=$offset&limit=$limit"

    /**
     * A designer's page on makerworld.com ([collections]: its Collections tab), as a path on the site: no API address takes a
     * uid for someone's collections, the site builds that list on its server. Read through the signed-in page with
     * [designerPageQuery].
     */
    fun designerPage(handle: String, collections: Boolean = false): String =
        "/en/@" + encode(handle.removePrefix("@")) + if (collections) "/collections" else ""

    /** The query a designer page's data is asked with (`handle=%40maker01`), as the site asks it. */
    fun designerPageQuery(handle: String): String = "handle=%40" + encode(handle.removePrefix("@"))

    /** A comment's replies, oldest first, after the reply [after] (0: from the start). */
    fun commentReplies(id: Long, after: Long = 0, limit: Int = 20): String =
        "$BASE/comment-service/comment/$id/reply?limit=$limit&after=$after&msgCommentReplyId=0"

    /** A print rating's replies, after the reply [after] (0: from the start). */
    fun ratingReplies(id: Long, after: Long = 0, limit: Int = 20): String = "$BASE/comment-service/rating/$id/reply?limit=$limit&after=$after"

    /** People whose name or handle starts like [keyword], for an @mention. */
    fun users(keyword: String, limit: Int = 8, offset: Int = 0): String =
        "$BASE/search-service/search/user?keyword=${encode(keyword)}&limit=$limit&offset=$offset"

    /** What things can be reported for (the comment list is the one for comments and ratings). */
    fun reportReasons(): String = "$BASE/report-service/report/classification"

    /** A model's comments and ratings, as the site lists them. */
    fun comments(id: Long, offset: Int = 0, limit: Int = 20): String =
        "$BASE/comment-service/commentandrating?designId=$id&offset=$offset&limit=$limit&type=0&sort=0"

    /** The site's home tabs, events among them. */
    fun homeNav(): String = "$BASE/search-service/homepage/nav"

    fun categories(): String = "$BASE/design-service/design/category"

    /** A profile's 3MF, asked from the signed-in site's own page (it's relative to makerworld.com). */
    fun threeMf(profileId: Long): String = "/api/v1/design-service/instance/$profileId/f3mf?type=download"

    /** The model's page on the website. */
    fun website(id: Long, profileId: Long? = null): String = "https://makerworld.com/en/models/$id" + (profileId?.let { "#profileId-$it" } ?: "")

    private fun encode(s: String): String = buildString {
        for (b in s.encodeToByteArray()) {
            val c = b.toInt() and 0xff
            if (c in 'a'.code..'z'.code || c in 'A'.code..'Z'.code || c in '0'.code..'9'.code || c == '-'.code || c == '_'.code || c == '.'.code || c == '~'.code) append(c.toChar())
            else append('%').append("0123456789ABCDEF"[c shr 4]).append("0123456789ABCDEF"[c and 15])
        }
    }
}

/**
 * makerworld.com links opened with OrcaHandy or shared to it: a model's page opens on our own
 * screens, any other page of the site in the tab's website. Only makerworld.com itself (and www.): a look-alike host or a
 * link that merely mentions it is no MakerWorld link.
 */
object MakerWorldLinks {
    // A share is often a sentence with the link in it; the link ends at a space, a quote or a bracket.
    private val IN_TEXT = Regex("""\bhttps?://(?:www\.)?makerworld\.com(?![A-Za-z0-9.-])(?:[/?#][^\s<>"'\[\]]*)?""", RegexOption.IGNORE_CASE)
    private val LANGUAGE = Regex("""[A-Za-z]{2,3}(?:-[A-Za-z]{2,4})?""")
    private val PROFILE = Regex("""profileId-(\d+)""", RegexOption.IGNORE_CASE)

    /** The first makerworld.com address in [text], without the full stop or bracket of the sentence around it. */
    fun find(text: String): String? = IN_TEXT.find(text)?.value?.trimEnd('.', ',', ';', ':', '!', '?', ')')

    /** A page of makerworld.com (https or http), whatever it is. */
    fun isMakerWorld(url: String): Boolean = host(url).let { it == "makerworld.com" || it == "www.makerworld.com" }

    /**
     * The model of a model page's link (`/models/<id>…` or `/<language>/models/<id>…`), and the print profile when the link
     * names one (`#profileId-<id>`, as the site's own profile links do); null for any other link.
     */
    fun modelOf(url: String): Pair<Long, Long?>? {
        if (!isMakerWorld(url.trim())) return null
        val afterHost = url.trim().substringAfter("://").dropWhile { it != '/' && it != '?' && it != '#' }
        val segments = afterHost.substringBefore('#').substringBefore('?').split('/').filter { it.isNotEmpty() }
        val at = when {
            segments.getOrNull(0) == "models" -> 1
            segments.getOrNull(1) == "models" && LANGUAGE.matches(segments[0]) -> 2
            else -> return null
        }
        // "1283144" or "1283144-laying-whippet-statue": the id is the number before the name.
        val segment = segments.getOrNull(at) ?: return null
        val digits = segment.takeWhile { it.isDigit() }
        if (digits.isEmpty() || (digits.length < segment.length && segment[digits.length] != '-')) return null
        val id = digits.toLongOrNull()?.takeIf { it > 0 } ?: return null
        val profile = PROFILE.find(afterHost.substringAfter('#', ""))?.groupValues?.get(1)?.toLongOrNull()?.takeIf { it > 0 }
        return id to profile
    }

    /** The host of an http(s) address, lower case, without a user or port; "" for anything else. */
    private fun host(link: String): String {
        val url = link.trim()
        val scheme = url.substringBefore("://", "").lowercase()
        if (scheme != "https" && scheme != "http") return ""
        val authority = url.substringAfter("://").takeWhile { it != '/' && it != '?' && it != '#' }
        return authority.substringAfterLast('@').substringBefore(':').lowercase().trimEnd('.')
    }
}

/**
 * MakerWorld's answers read leniently: every field optional, unknown ones ignored, a model without an
 * id or title dropped rather than the whole list. Never throws: something that doesn't read gives an empty answer.
 */
object MakerWorldJson {
    fun page(text: String): MwPage = pageOrNull(text) ?: MwPage(emptyList(), null)

    /**
     * The site's Following tab (search-service homepage/following): `{creatorWindow, feed: {total, hits}}`, the hits
     * ordinary model cards. Null when it isn't that. (17 Dec: the tab read the nav list with navKey=Following, which
     * answers nothing, so it showed "Nothing here".)
     */
    fun followingPage(text: String): MwPage? {
        val feed = parse(text)?.obj("feed") ?: return null
        if (feed.fields["hits"] !is JsonValue.Arr) return null
        val cards = feed.arr("hits").mapNotNull { h -> (h as? JsonValue.Obj)?.let { o -> card(o.obj("design") ?: o) } }
        return MwPage(cards, feed.int("total"))
    }

    /** Null when [text] isn't a list at all (not JSON, or no `hits`); an empty list is a real answer: the end. */
    fun pageOrNull(text: String): MwPage? {
        val root = parse(text) ?: return null
        if (root.fields["hits"] !is JsonValue.Arr) return null
        val hits = root.arr("hits")
        // Search and lists give the design itself; "for you" and staff picks wrap it in {design: …}.
        val cards = hits.mapNotNull { h -> (h as? JsonValue.Obj)?.let { o -> card(o.obj("design") ?: o) } }
        return MwPage(cards, root.int("total"))
    }

    /** The same picture whatever size or format the address asks for (MakerWorld adds `?x-oss-process=…`). */
    internal fun samePicture(a: String, b: String): Boolean = a.substringBefore('?') == b.substringBefore('?')

    fun model(text: String): MwModel? {
        val d = parse(text) ?: return null
        val card = card(d) ?: return null
        val ext = d.obj("designExtension")
        val gallery = ext?.arr("design_pictures").orEmpty().mapNotNull { (it as? JsonValue.Obj)?.str("url") }
        // The cover first, as MakerWorld's own page shows it: the gallery often leaves it out. Its full shape, not the
        // 3:4 card crop; never twice.
        val cover = d.str("coverUrl")?.takeIf { it.isNotBlank() } ?: d.str("cover")?.takeIf { it.isNotBlank() } ?: card.picture
        val pictures = if (cover != null && gallery.none { samePicture(it, cover) }) listOf(cover) + gallery else gallery
        return MwModel(
            card = card,
            summary = plain(d.str("summaryTranslated")?.takeIf { it.isNotBlank() } ?: d.str("summary").orEmpty()),
            summaryHtml = d.str("summaryTranslated")?.takeIf { it.isNotBlank() } ?: d.str("summary").orEmpty(),
            createdAt = d.str("createTime")?.takeIf { it.isNotBlank() },
            pictures = pictures.ifEmpty { listOfNotNull(card.picture) },
            profiles = d.arr("instances").mapNotNull { (it as? JsonValue.Obj)?.let(::profile) },
            categories = d.arr("categories").mapNotNull { (it as? JsonValue.Obj)?.takeIf { c -> c.int("id") != null }?.str("name") },
            categoryIds = d.arr("categories").mapNotNull { (it as? JsonValue.Obj)?.takeIf { c -> c.str("name") != null }?.int("id") },
        )
    }

    /** Comments and ratings: each hit holds a `comment` or a `ratingItem`. Null when it isn't a list at all. */
    fun comments(text: String): MwComments? {
        val root = parse(text) ?: return null
        if (root.fields["hits"] !is JsonValue.Arr) return null
        val out = root.arr("hits").mapNotNull { h ->
            val o = h as? JsonValue.Obj ?: return@mapNotNull null
            o.obj("comment")?.let { return@mapNotNull comment(it, MwCommentKind.COMMENT) }
            o.obj("ratingItem")?.let { comment(it, MwCommentKind.RATING) }
        }
        return MwComments(out, root.int("commentCount") ?: root.int("total"))
    }

    /** A comment's replies (comment/{id}/reply): `{comment, replies}`. Null when it isn't that. */
    fun commentReplies(text: String, commentId: Long): List<MwComment>? {
        val root = parse(text) ?: return null
        if (root.fields["replies"] !is JsonValue.Arr) return null
        return root.arr("replies").mapNotNull { r -> (r as? JsonValue.Obj)?.let { comment(it, MwCommentKind.COMMENT_REPLY, commentId) } }
    }

    /** A print rating's replies (rating/{id}/reply): `{hits, total}`. Null when it isn't that. */
    fun ratingReplies(text: String, ratingId: Long): List<MwComment>? {
        val root = parse(text) ?: return null
        if (root.fields["hits"] !is JsonValue.Arr) return null
        return root.arr("hits").mapNotNull { r -> (r as? JsonValue.Obj)?.let { comment(it, MwCommentKind.RATING_REPLY, ratingId) } }
    }

    /**
     * What MakerWorld sends back for a new comment or reply, when it sends the comment itself (at the top, or inside a
     * `comment`, `reply` or `data`: its answer wasn't seen yet, 16 Dec).
     */
    fun posted(text: String, kind: MwCommentKind, parentId: Long? = null): MwComment? {
        val root = parse(text) ?: return null
        return comment(root, kind, parentId)
            ?: listOf("comment", "reply", "commentReply", "ratingReply", "ratingItem", "data").firstNotNullOfOrNull { k -> root.obj(k)?.let { comment(it, kind, parentId) } }
    }

    /** People matching an @mention as typed (search-service search/user). */
    fun users(text: String): List<MwUser> = parse(text)?.arr("hits").orEmpty().mapNotNull { u ->
        val o = u as? JsonValue.Obj ?: return@mapNotNull null
        val uid = o.long("uid")?.takeIf { it > 0 } ?: return@mapNotNull null
        val handle = o.str("handle")?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
        MwUser(uid, handle, o.str("name")?.trim()?.takeIf { it.isNotEmpty() } ?: handle, o.str("avatar")?.takeIf { it.isNotBlank() }, o.int("fanCount"))
    }

    /** What a comment or rating can be reported for: the "comment" list of report-service's classification. */
    fun reportReasons(text: String): List<MwReason> = parse(text)?.arr("comment").orEmpty().mapNotNull { r ->
        val o = r as? JsonValue.Obj ?: return@mapNotNull null
        MwReason(o.int("code") ?: return@mapNotNull null, o.str("name")?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null)
    }

    /**
     * Your own ratings (comment-service `rating/my`). Its answer wasn't seen when this was written (16 Dec), so it's read
     * the most forgiving way: a list at the top or under hits/list/ratings/items/data, each a rating or something holding
     * one (`ratingItem`), with the fields a rating has in the model's list. Null when no list is there at all.
     */
    fun myRatings(text: String): List<MwMyRating>? {
        val root = runCatching { StrictJsonParser.parse(text, 32) }.getOrNull() ?: return null
        val names = listOf("hits", "list", "ratings", "items", "data")
        val list = when (root) {
            is JsonValue.Arr -> root.items
            is JsonValue.Obj -> names.firstNotNullOfOrNull { (root.fields[it] as? JsonValue.Arr)?.items }
                ?: root.obj("data")?.let { d -> names.firstNotNullOfOrNull { (d.fields[it] as? JsonValue.Arr)?.items } }
            else -> null
        } ?: return null
        return list.mapNotNull { (it as? JsonValue.Obj)?.let(::myRating) }
    }

    private fun myRating(outer: JsonValue.Obj): MwMyRating? {
        val o = outer.obj("ratingItem") ?: outer.obj("rating") ?: outer
        val id = (o.long("id") ?: o.long("ratingId"))?.takeIf { it > 0 } ?: return null
        val design = (o.long("designId") ?: o.obj("designInfo")?.long("id") ?: o.obj("design")?.long("id"))?.takeIf { it > 0 } ?: return null
        val instance = o.obj("instInfo") ?: o.obj("instance")
        return MwMyRating(
            id = id, designId = design,
            instanceId = (o.long("instanceId") ?: instance?.long("id"))?.takeIf { it > 0 },
            stars = o.int("score") ?: o.int("starRating"),
            printed = o.bool("successPrinted"),
            profile = instance?.str("titleTranslated")?.trim()?.takeIf { it.isNotEmpty() } ?: instance?.str("title")?.trim()?.takeIf { it.isNotEmpty() },
            words = o.str("content").orEmpty().trim(),
            pictures = o.arr("images").mapNotNull { p -> (p as? JsonValue.Str)?.value ?: (p as? JsonValue.Obj)?.str("url") }.filter { it.isNotBlank() },
            uid = (o.long("uid") ?: o.obj("creator")?.long("uid") ?: o.obj("user")?.long("uid"))?.takeIf { it > 0 },
        )
    }

    /** The signed-in account's own uid in an answer about itself (its preferences or profile): at the top or under user/data/profile. */
    fun uidOf(text: String): Long? {
        val root = parse(text) ?: return null
        fun of(o: JsonValue.Obj?): Long? = o?.long("uid")?.takeIf { it > 0 } ?: o?.long("uidStr")?.takeIf { it > 0 }
        return of(root) ?: of(root.obj("user")) ?: of(root.obj("data")) ?: of(root.obj("profile")) ?: of(root.obj("data")?.obj("user"))
    }

    /**
     * A designer's profile (design-user-service `user/profile/{uid}`, seen 17 Dec): `{uid, name, handle, avatar, fanCount,
     * followCount, likeCount, downloadCount, isFollowed, favoritesCount, certificated, MWCount: {designCount}, personal: {bio,
     * bioTranslated, links, backgroundUrl, userLevel: {level}, pinnedDesigns}, badges: [{id, title, presentation, icon}]}`.
     * Null when it isn't one.
     */
    fun designerProfile(text: String): MwDesignerProfile? {
        val o = parse(text) ?: return null
        val uid = o.long("uid")?.takeIf { it > 0 } ?: return null
        val personal = o.obj("personal")
        val handle = (o.str("handle")?.takeIf { it.isNotBlank() } ?: personal?.str("handle"))?.trim()?.removePrefix("@")?.takeIf { it.isNotEmpty() }
        val name = o.str("name")?.trim()?.takeIf { it.isNotEmpty() } ?: handle ?: return null
        return MwDesignerProfile(
            uid = uid, name = name, handle = handle,
            avatar = o.str("avatar")?.takeIf { it.startsWith("https://") },
            banner = (personal?.str("backgroundUrl") ?: o.str("backgroundUrl"))?.takeIf { it.startsWith("https://") && !isDefaultBanner(it) },
            level = personal?.obj("userLevel")?.int("level") ?: o.int("level"),
            followers = o.int("fanCount") ?: 0, following = o.int("followCount") ?: 0,
            likes = o.int("likeCount") ?: 0, downloads = o.int("downloadCount") ?: 0,
            models = o.obj("MWCount")?.int("designCount"), collections = o.int("favoritesCount"),
            bio = (personal?.str("bioTranslated")?.takeIf { it.isNotBlank() } ?: personal?.str("bio")).orEmpty().trim(),
            links = personal?.arr("links").orEmpty().mapNotNull { (it as? JsonValue.Str)?.value?.trim() }
                .filter { it.startsWith("https://") || it.startsWith("http://") }.distinct(),
            badges = o.arr("badges").mapNotNull { b ->
                val x = b as? JsonValue.Obj ?: return@mapNotNull null
                val title = x.str("title")?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                MwBadge(
                    x.int("id") ?: 0, title, x.str("icon")?.takeIf { it.startsWith("https://") },
                    x.str("presentation")?.trim()?.takeIf { it.isNotEmpty() } ?: x.str("description")?.trim()?.takeIf { it.isNotEmpty() },
                )
            },
            pinned = personal?.arr("pinnedDesigns").orEmpty().mapNotNull { (it as? JsonValue.Num)?.asLongOrNull() ?: (it as? JsonValue.Str)?.value?.toLongOrNull() }
                .filter { it > 0 }.distinct(),
            followed = o.bool("isFollowed") == true,
            certified = o.bool("certificated") == true,
        )
    }

    /** MakerWorld's banner for those who never set one. */
    private fun isDefaultBanner(url: String): Boolean = url.substringBefore('?').contains("/default/background")

    /**
     * A designer's posts (community-service `user/{uid}/post`, seen 17 Dec): `{total, hasNext, hits: [{id: "1-1921028", post:
     * {post: {id, user, content, images, videos, fileVideos, design, relatedDesign, likeCount, commentCount, publishTime}}}]}`.
     * A post with nothing to show (no words, pictures, model or video) is left out. Null when it isn't a list.
     */
    fun posts(text: String): MwPosts? {
        val root = parse(text) ?: return null
        if (root.fields["hits"] !is JsonValue.Arr) return null
        val hits = root.arr("hits")
        val posts = hits.mapNotNull { h -> (h as? JsonValue.Obj)?.let(::post) }.distinctBy { it.id }
        return MwPosts(posts, root.int("total"), root.bool("hasNext"), read = hits.size)
    }

    private fun post(hit: JsonValue.Obj): MwPost? {
        val p = hit.obj("post")?.obj("post") ?: hit.obj("post") ?: hit
        val id = p.long("id")?.takeIf { it > 0 } ?: hit.str("id")?.substringAfterLast('-')?.toLongOrNull()?.takeIf { it > 0 } ?: return null
        fun words(o: JsonValue.Obj) = postText(o.str("contentTranslated")?.takeIf { it.isNotBlank() } ?: o.str("content").orEmpty())
        fun pictures(o: JsonValue.Obj?) = o?.arr("images").orEmpty()
            .mapNotNull { (it as? JsonValue.Str)?.value ?: (it as? JsonValue.Obj)?.str("url") }.filter { it.startsWith("https://") }
        var text = words(p)
        var pictures = pictures(p)
        // A share of someone's post with nothing of its own: theirs, as the site shows it.
        val shared = p.obj("refRootPost")?.let { it.obj("post") ?: it }
        if (text.isEmpty() && pictures.isEmpty() && shared != null) { text = words(shared); pictures = pictures(shared) }
        if (pictures.isEmpty()) pictures = pictures(p.obj("rating"))
        p.obj("article")?.let { a ->
            if (text.isEmpty()) text = a.str("title")?.trim().orEmpty()
            if (pictures.isEmpty()) pictures = listOfNotNull(a.str("cover")?.takeIf { it.startsWith("https://") })
        }
        val model = listOfNotNull(p.obj("design"), p.obj("relatedDesign")).firstNotNullOfOrNull { d -> d.takeIf { (it.long("id") ?: 0L) > 0 }?.let(::card) }
        val videos = p.arr("fileVideos").size + p.arr("videos").size
        if (text.isEmpty() && pictures.isEmpty() && model == null && videos == 0) return null
        val user = p.obj("user")
        val handle = user?.str("handle")?.trim()?.removePrefix("@")?.takeIf { it.isNotEmpty() }
        return MwPost(
            id = id, uid = (user?.long("uid") ?: p.long("uid"))?.takeIf { it > 0 },
            name = user?.str("name")?.trim()?.takeIf { it.isNotEmpty() } ?: handle ?: "Someone", handle = handle,
            avatar = user?.str("avatar")?.takeIf { it.startsWith("https://") },
            text = text, pictures = pictures, videos = videos, model = model,
            likes = p.int("likeCount") ?: 0, comments = p.int("commentCount") ?: 0,
            time = p.str("publishTime")?.takeIf { it.isNotBlank() } ?: p.str("createTime")?.takeIf { it.isNotBlank() },
        )
    }

    /**
     * A post's words. MakerWorld keeps them as JSON in a string, a list of pieces: `{"content":[{"type":"text","text":"Hi"},
     * {"type":"text","text":"\n"},{"type":"tag","text":"#Newmodel","id":"280"},{"type":"at","text":"@maker","id":"123"}]}`;
     * read back to the text as written, tags and mentions as they were typed. Anything else is taken as it is.
     */
    fun postText(content: String): String {
        val s = content.trim()
        if (!s.startsWith("{")) return s
        val root = runCatching { StrictJsonParser.parse(s, 16) }.getOrNull() as? JsonValue.Obj ?: return s
        val parts = (root.fields["content"] as? JsonValue.Arr)?.items ?: return ""
        return parts.joinToString("") { (it as? JsonValue.Obj)?.str("text").orEmpty() }
            .lines().joinToString("\n") { it.trimEnd() }.replace(Regex("\n{3,}"), "\n\n").trim()
    }

    /**
     * What a designer's page on makerworld.com says (its `pageProps`, from `_next/data` or the page's `__NEXT_DATA__`, cut to
     * `userInfo`, `selfFlag` and `pinnedDesigns`): whether you follow them, whether it's you, their pinned models. Null when
     * it isn't that page's data.
     */
    fun siteProfile(text: String): MwSiteProfile? {
        val pp = pageProps(text) ?: return null
        val user = pp.obj("userInfo")
        if (user == null && pp.fields["pinnedDesigns"] !is JsonValue.Arr) return null
        return MwSiteProfile(
            followed = user?.bool("isFollowed"),
            followers = user?.int("fanCount"),
            self = pp.bool("selfFlag") == true,
            pinned = pp.arr("pinnedDesigns").mapNotNull { (it as? JsonValue.Obj)?.let(::card) }.distinctBy { it.id },
        )
    }

    /**
     * A designer's public collections, from their Collections page's data on makerworld.com (`pageProps.favoritesList`: {id,
     * title, titleTranslated, cover, description, designCnt, likeCount, designCover: [pictures]}). Null when that list isn't
     * there at all; empty when they have none.
     */
    fun siteCollections(text: String): List<MwPublicCollection>? {
        val pp = pageProps(text) ?: return null
        val list = pp.fields["favoritesList"] as? JsonValue.Arr ?: return null
        return list.items.mapNotNull { c ->
            val o = c as? JsonValue.Obj ?: return@mapNotNull null
            val id = o.long("id")?.takeIf { it > 0 } ?: return@mapNotNull null
            val title = (o.str("titleTranslated")?.takeIf { it.isNotBlank() } ?: o.str("title"))?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            MwPublicCollection(
                id = id, title = title, models = o.int("designCnt") ?: 0, likes = o.int("likeCount") ?: 0,
                cover = o.str("cover")?.takeIf { it.startsWith("https://") },
                pictures = o.arr("designCover").mapNotNull { (it as? JsonValue.Str)?.value?.takeIf { u -> u.startsWith("https://") } },
                about = (o.str("descriptionTranslated")?.takeIf { it.isNotBlank() } ?: o.str("description")).orEmpty().trim(),
            )
        }.distinctBy { it.id }
    }

    /** A site page's `pageProps`: at the top of `_next/data`'s answer, or under `props` in `__NEXT_DATA__`. */
    private fun pageProps(text: String): JsonValue.Obj? {
        val root = parse(text) ?: return null
        return root.obj("pageProps") ?: root.obj("props")?.obj("pageProps")
    }

    private fun comment(c: JsonValue.Obj, kind: MwCommentKind, parentId: Long? = null): MwComment? {
        val id = c.long("id") ?: return null
        val user = c.obj("user") ?: c.obj("creator")
        val original = (c.str("content") ?: c.str("remark")).orEmpty().trim()
        val text = c.str("contentTranslated")?.trim()?.takeIf { it.isNotEmpty() } ?: original
        val pictures = (c.arr("images") + c.arr("pictures"))
            .mapNotNull { p -> (p as? JsonValue.Str)?.value ?: (p as? JsonValue.Obj)?.str("url") }.filter { it.isNotBlank() }
        if (text.isEmpty() && pictures.isEmpty()) return null
        // A reply's "atUser" is blank (uid 0) when it answers the comment itself.
        val at = c.obj("atUser")?.takeIf { (it.long("uid") ?: 0L) != 0L }
        val replyKind = if (kind == MwCommentKind.RATING) MwCommentKind.RATING_REPLY else MwCommentKind.COMMENT_REPLY
        val inline = when (kind) {
            MwCommentKind.COMMENT -> c.arr("commentReply")
            MwCommentKind.RATING -> c.arr("instRatingReply")
            else -> emptyList()
        }.mapNotNull { r -> (r as? JsonValue.Obj)?.let { comment(it, replyKind, id) } }
        return MwComment(
            id = id, who = user?.str("name")?.takeIf { it.isNotBlank() } ?: "Someone", avatar = user?.str("avatar")?.takeIf { it.isNotBlank() },
            text = text, time = c.str("createTime"), likes = c.int("likeCount") ?: 0, replies = c.int("replyCount") ?: 0,
            pictures = pictures,
            stars = if (kind == MwCommentKind.RATING) (c.int("score") ?: c.int("starRating"))?.takeIf { it in 1..5 } else null,
            kind = kind, liked = c.bool("hasLiked") == true,
            uid = user?.long("uid")?.takeIf { it > 0 } ?: c.long("uid")?.takeIf { it > 0 },
            handle = user?.str("handle")?.takeIf { it.isNotBlank() },
            original = original, edited = c.bool("hasEdited") == true,
            parentId = parentId ?: c.long("ratingId")?.takeIf { kind == MwCommentKind.RATING_REPLY },
            answersId = (c.long("atCommentId") ?: c.long("replyId"))?.takeIf { it > 0 },
            answers = at?.str("name")?.takeIf { it.isNotBlank() },
            firstReplies = inline,
            printed = if (kind == MwCommentKind.RATING) c.bool("successPrinted") else null,
        )
    }

    fun navs(text: String): List<MwNav> = parse(text)?.arr("navs").orEmpty().mapNotNull { n ->
        val o = n as? JsonValue.Obj ?: return@mapNotNull null
        val name = o.str("name")?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
        val key = o.str("key")?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
        MwNav(name, key)
    }

    fun categories(text: String): List<MwCategory> {
        val root = runCatching { StrictJsonParser.parse(text, 32) }.getOrNull() ?: return emptyList()
        // An array of categories, or (as MakerWorld answers today) one nameless root holding them as its children.
        val list = (root as? JsonValue.Arr)?.items
            ?: (root as? JsonValue.Obj)?.let { o -> if (o.str("name").isNullOrBlank()) o.arr("children") else listOf(o) }
            ?: return emptyList()
        fun category(o: JsonValue.Obj): MwCategory? {
            val id = o.int("id") ?: return null
            val name = o.str("name")?.takeIf { it.isNotBlank() } ?: return null
            return MwCategory(id, name, o.str("picUrl")?.takeIf { it.isNotBlank() }, o.arr("children").mapNotNull { (it as? JsonValue.Obj)?.let(::category) })
        }
        return list.mapNotNull { (it as? JsonValue.Obj)?.let(::category) }
    }

    private fun card(o: JsonValue.Obj): MwCard? {
        val id = o.long("id") ?: return null
        val title = (o.str("titleTranslated")?.takeIf { it.isNotBlank() } ?: o.str("title"))?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val designer = o.obj("designCreator")?.let { c ->
            val name = c.str("name")?.takeIf { it.isNotBlank() } ?: return@let null
            MwDesigner(c.long("uid") ?: 0L, name, c.str("avatar")?.takeIf { it.isNotBlank() })
        }
        return MwCard(
            id = id, title = title,
            picture = o.str("coverPortrait")?.takeIf { it.isNotBlank() } ?: o.str("cover")?.takeIf { it.isNotBlank() } ?: o.str("coverUrl")?.takeIf { it.isNotBlank() },
            portrait = !o.str("coverPortrait").isNullOrBlank(),
            designer = designer,
            likes = o.int("likeCount") ?: 0, downloads = o.int("downloadCount") ?: 0, prints = o.int("printCount") ?: 0,
            collections = o.int("collectionCount") ?: 0, boosts = o.int("boostCnt") ?: o.obj("boostInfo")?.int("boostCnt") ?: 0,
            nsfw = o.bool("nsfw") == true,
            printable = o.bool("is_printable") ?: o.bool("isPrintable") ?: true,
            staffPick = o.bool("isStaffPicked") == true,
            tags = o.arr("tags").mapNotNull { (it as? JsonValue.Str)?.value },
            licence = o.str("license")?.takeIf { it.isNotBlank() },
        )
    }

    private fun profile(i: JsonValue.Obj): MwProfile? {
        val id = i.long("id") ?: return null
        val info = i.obj("extention")?.obj("modelInfo")
        val compat = info?.obj("compatibility")
        val total = i.double("ratingScoreTotal")
        val count = i.int("ratingCount") ?: 0
        return MwProfile(
            id = id, title = i.str("title")?.trim().orEmpty().ifEmpty { "Profile" },
            seconds = i.long("prediction")?.takeIf { it > 0 }, grams = i.double("weight")?.takeIf { it > 0 },
            plates = info?.arr("plates")?.size ?: 0,
            needAms = i.bool("needAms") == true, colours = i.int("materialColorCnt"),
            filaments = i.arr("instanceFilaments").mapNotNull { f ->
                (f as? JsonValue.Obj)?.let { MwFilament(it.str("type") ?: return@let null, it.str("color"), it.double("usedG") ?: it.str("usedG")?.toDoubleOrNull()) }
            },
            printerCode = compat?.str("devModelName")?.takeIf { it.isNotBlank() },
            otherPrinterCodes = info?.arr("otherCompatibility").orEmpty().mapNotNull { (it as? JsonValue.Obj)?.str("devModelName") },
            nozzle = compat?.double("nozzleDiameter"),
            rating = if (count > 0 && total != null) total / count else null, ratings = count,
            downloads = i.int("downloadCount") ?: 0, prints = i.int("printCount") ?: 0,
            picture = i.str("cover")?.takeIf { it.isNotBlank() },
            pictures = i.arr("pictures").mapNotNull { (it as? JsonValue.Obj)?.str("url") },
            isDefault = i.bool("isDefault") == true,
        )
    }

    /** HTML to plain text: paragraphs and line breaks kept, tags dropped, the common entities undone. */
    fun plain(html: String): String = html
        .replace(Regex("(?i)<br\\s*/?>"), "\n").replace(Regex("(?i)</(p|div|li|h[1-6])>"), "\n")
        .replace(Regex("(?i)<li[^>]*>"), "• ").replace(Regex("<[^>]*>"), "")
        .replace("&nbsp;", " ").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'").replace("&amp;", "&")
        .lines().map { it.trim() }.joinToString("\n").replace(Regex("\n{3,}"), "\n\n").trim()

    private fun parse(text: String): JsonValue.Obj? = runCatching { StrictJsonParser.parse(text, 32) }.getOrNull() as? JsonValue.Obj

    private fun JsonValue.Obj.obj(k: String) = fields[k] as? JsonValue.Obj
    private fun JsonValue.Obj.arr(k: String) = (fields[k] as? JsonValue.Arr)?.items.orEmpty()
    private fun JsonValue.Obj.str(k: String) = (fields[k] as? JsonValue.Str)?.value
    private fun JsonValue.Obj.bool(k: String) = (fields[k] as? JsonValue.Bool)?.value
    private fun JsonValue.Obj.long(k: String): Long? = when (val v = fields[k]) {
        is JsonValue.Num -> v.asLongOrNull() ?: v.literal.toDoubleOrNull()?.toLong()
        is JsonValue.Str -> v.value.toLongOrNull()
        else -> null
    }
    private fun JsonValue.Obj.int(k: String): Int? = long(k)?.let { if (it in Int.MIN_VALUE..Int.MAX_VALUE) it.toInt() else null }
    private fun JsonValue.Obj.double(k: String): Double? = when (val v = fields[k]) {
        is JsonValue.Num -> v.literal.toDoubleOrNull()
        is JsonValue.Str -> v.value.toDoubleOrNull()
        else -> null
    }
}
