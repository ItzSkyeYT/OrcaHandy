package dev.skye.orcahandy.core.sources.makerworld

import dev.skye.orcahandy.core.JsonValue
import dev.skye.orcahandy.core.render

/**
 * What OrcaHandy sends to MakerWorld for comments, replies, likes, ratings and reports: the same calls and bodies as the
 * site's own comment module (read from its scripts, 16 Dec 2026), sent through the signed-in page like a like is.
 * Paths are the page's own (`/api/v1/...`).
 */
object MakerWorldWrite {
    /** One call for the signed-in page. */
    data class Call(val method: String, val path: String, val body: String?)

    /**
     * What a post says. [content] has each mention as `@handle ` (MakerWorld turns those into mentions); [message] is
     * the text as shown, with `@Name`. Without mentions they are the same.
     */
    data class Words(val content: String, val message: String)

    /** Someone picked from the @ list while writing. */
    data class Picked(val name: String, val handle: String)

    const val MAX_PICTURES = 8
    const val MAX_CHARS = 2000
    /** Longer than any name: past it, an "@" far back isn't the one being typed. */
    private const val MENTION_MAX = 40

    private const val C = "/api/v1/comment-service"
    private const val DU = "/api/v1/design-user-service"
    private const val UPLOAD = "/api/v1/design-user-service/my/upload"
    private const val REPORT = "/api/v1/report-service/my/report"

    /** Report types: report-service's own codes. */
    private const val REPORT_COMMENT = 1
    private const val REPORT_RATING = 2

    /**
     * The @name being typed just before [cursor] in [text]: where its "@" is and what follows it, once there's a letter or
     * a digit; null when the cursor isn't in one ("name@host" isn't a mention, and a space ends one).
     */
    fun mentionAt(text: String, cursor: Int): Pair<Int, String>? {
        if (cursor !in 1..text.length) return null
        var at = cursor - 1
        while (at >= 0 && text[at] != '@') {
            if (text[at].isWhitespace() || cursor - at > MENTION_MAX) return null
            at--
        }
        if (at < 0 || (at > 0 && text[at - 1].isLetterOrDigit())) return null
        val typed = text.substring(at + 1, cursor)
        return if (typed.any { it.isLetterOrDigit() }) at to typed else null
    }

    /** [text] with what was typed from the "@" at [at] to [cursor] made "@[name] ", and where the cursor goes: after it. */
    fun withMention(text: String, at: Int, cursor: Int, name: String): Pair<String, Int> {
        val put = "@$name "
        val rest = text.substring(cursor.coerceIn(at, text.length)).removePrefix(" ")
        return text.substring(0, at) + put + rest to at + put.length
    }

    /**
     * What goes in the text for someone picked from the @ list: their name, or their handle when someone else already
     * picked has the same name (two "@Alex" can't be told apart when the post is sent, and both went to the first).
     */
    fun shownAs(picked: List<Picked>, name: String, handle: String): String =
        if (picked.any { it.name == name && it.handle != handle }) handle else name

    /** The most stars a print can get: 5, or 3 when it failed. */
    fun maxStars(printed: Boolean?): Int = if (printed == false) 3 else 5

    /** Your own print ratings (signed in): the pending ones MakerWorld made when you printed are among them. */
    fun myRatings(offset: Int = 0, limit: Int = 20): String = "$C/rating/my?offset=$offset&limit=$limit"

    /** The words for [text], with the people picked from the @ list. */
    fun words(text: String, picked: List<Picked> = emptyList()): Words {
        var content = text.trim()
        // Longest names first, so "@Bambu" never eats the start of "@Bambu Filament".
        picked.distinctBy { it.handle }.sortedByDescending { it.name.length }.forEach { p ->
            // Not inside a longer word ("@Bambu" in "@BambuFilament"); the space after it is the site's own.
            content = content.replace(Regex(Regex.escape("@" + p.name) + "(?!\\w) ?"), Regex.escapeReplacement("@" + p.handle + " "))
        }
        return Words(content.trimEnd(), text.trim())
    }

    /** A new comment on model [designId]. */
    fun comment(designId: Long, words: Words, pictures: List<String>): Call = Call(
        "POST", "$C/comment",
        obj("designId" to num(designId), "content" to str(words.content), "images" to strs(pictures), "message" to str(words.message)),
    )

    /**
     * A reply in the thread under [top] (a comment or a rating), answering [to]: [top] itself or one of its replies.
     * MakerWorld keeps what is answered with it ("repliedMessage").
     */
    fun reply(top: MwComment, to: MwComment, words: Words, pictures: List<String>): Call {
        val answering = if (to.id == top.id && !to.isReply) 0L else to.id
        val fields = listOf(
            "content" to str(words.content),
            "images" to strs(pictures),
            "message" to str(words.message),
            "repliedMessage" to str(to.original),
        )
        return if (top.kind == MwCommentKind.RATING) {
            Call("POST", "$C/rating/${top.id}/reply", obj(*(fields + ("replyId" to num(answering))).toTypedArray()))
        } else {
            Call("POST", "$C/comment/${top.id}/reply", obj(*(fields + ("atCommentId" to num(answering))).toTypedArray()))
        }
    }

    /**
     * Follows ([want]) or unfollows the designer [uid], as the Follow button on the site's profile page does (its code, read
     * 17 Dec): POST with `{}` to follow, DELETE with `{"uid":…}` to stop.
     */
    fun follow(uid: Long, want: Boolean): Call =
        if (want) Call("POST", "$DU/my/follow/$uid", "{}") else Call("DELETE", "$DU/my/follow/$uid", obj("uid" to num(uid)))

    /** Likes ([want]) or unlikes [c]: POST to like, DELETE to unlike, as the site does. */
    fun like(c: MwComment, want: Boolean): Call {
        val path = when (c.kind) {
            MwCommentKind.COMMENT, MwCommentKind.COMMENT_REPLY -> "$C/comment/${c.id}/like"
            MwCommentKind.RATING -> "$C/rating/${c.id}/like"
            MwCommentKind.RATING_REPLY -> "$C/ratingreply/${c.id}/like"
        }
        return Call(if (want) "POST" else "DELETE", path, obj("id" to num(c.id)))
    }

    /** Your own [c], changed. A rating keeps its stars unless [stars] says otherwise. */
    fun edit(c: MwComment, words: Words, pictures: List<String>, stars: Int? = null): Call = when (c.kind) {
        MwCommentKind.COMMENT, MwCommentKind.COMMENT_REPLY -> Call(
            "PUT", "$C/comment/${c.id}",
            obj("content" to str(words.content), "images" to strs(pictures), "message" to str(words.message)),
        )
        MwCommentKind.RATING -> rate(c.id, stars ?: c.stars ?: 5, words, pictures)
        MwCommentKind.RATING_REPLY -> Call(
            "PUT", "$C/rating/reply/${c.id}",
            obj("content" to str(words.content), "images" to strs(pictures), "message" to str(words.message)),
        )
    }

    /** Your own [c], gone. */
    fun delete(c: MwComment): Call = Call(
        "DELETE",
        when (c.kind) {
            MwCommentKind.COMMENT, MwCommentKind.COMMENT_REPLY -> "$C/comment/${c.id}"
            MwCommentKind.RATING -> "$C/rating/${c.id}"
            MwCommentKind.RATING_REPLY -> "$C/rating/reply/${c.id}"
        },
        obj("id" to num(c.id)),
    )

    /** Whether [c] can be reported from here (a rating's replies have no report type we know). */
    fun reportable(c: MwComment): Boolean = c.kind != MwCommentKind.RATING_REPLY

    /** [c] reported for [reason] (one of [MakerWorldJson.reportReasons]), with the reporter's own [words]. */
    fun report(c: MwComment, reason: Int, words: String): Call = Call(
        "POST", REPORT,
        obj(
            "type" to num((if (c.kind == MwCommentKind.RATING) REPORT_RATING else REPORT_COMMENT).toLong()),
            "subType" to num(reason.toLong()),
            "commonId" to num(c.id),
            "content" to str(words.trim()),
            "images" to strs(emptyList()),
        ),
    )

    /**
     * A print's rating, filled in: MakerWorld makes the rating when a profile is printed, and [stars] can be 1 to 5 for a
     * good print, 1 to 3 for a failed one.
     */
    fun rate(ratingId: Long, stars: Int, words: Words, pictures: List<String>): Call = Call(
        "PUT", "$C/rating/$ratingId",
        obj(
            "score" to num(stars.coerceIn(1, 5).toLong()),
            "content" to str(words.content),
            "images" to strs(pictures),
            "ratingExtension" to JsonValue.Obj(mapOf("lowScoreDetails" to JsonValue.Arr(emptyList()))),
        ),
    )

    /** Where to upload pictures for a comment: one signed address per file name. */
    fun uploadSlots(fileNames: List<String>): Call = Call(
        "POST", UPLOAD, obj("useType" to str("makerworld/comment"), "fileNames" to strs(fileNames)),
    )

    /** The upload addresses and the picture host from [uploadSlots]'s answer, or null. */
    fun slots(text: String): Pair<List<String>, String?>? {
        val root = runCatching { dev.skye.orcahandy.core.StrictJsonParser.parse(text, 16) }.getOrNull() as? JsonValue.Obj ?: return null
        val urls = (root.fields["urls"] as? JsonValue.Arr)?.items.orEmpty().mapNotNull { (it as? JsonValue.Str)?.value?.takeIf { u -> u.startsWith("https://") } }
        if (urls.isEmpty()) return null
        return urls to (root.fields["cdnPrefix"] as? JsonValue.Str)?.value?.takeIf { it.startsWith("http") }
    }

    /**
     * Where an uploaded picture is seen: the upload address on the picture host, without its signature (as the site
     * does it). Without a host, the upload address without its query.
     */
    fun pictureUrl(uploadUrl: String, cdnPrefix: String?): String {
        val bare = uploadUrl.substringBefore('?')
        val prefix = cdnPrefix ?: return bare
        val scheme = prefix.substringBefore("://", "https")
        val host = prefix.substringAfter("://").substringBefore('/').substringBefore('?')
        val path = bare.substringAfter("://").let { rest -> rest.indexOf('/').let { i -> if (i < 0) "/" else rest.substring(i) } }
        return "$scheme://$host$path"
    }

    /** A file name MakerWorld is used to ("2026-12-16_1a2b3c4d5e6f7.jpg"): the date and 13 hex digits from [random]. */
    fun fileName(dateIso: String, random: Long, extension: String = "jpg"): String =
        dateIso.take(10) + "_" + (random and 0xFFFFFFFFFFFFFL).toString(16).padStart(13, '0') + "." + extension

    private fun obj(vararg fields: Pair<String, JsonValue>): String = JsonValue.Obj(linkedMapOf(*fields)).render()
    private fun str(s: String) = JsonValue.Str(s)
    private fun num(n: Long) = JsonValue.Num(n.toString())
    private fun strs(list: List<String>) = JsonValue.Arr(list.map { JsonValue.Str(it) })
}
