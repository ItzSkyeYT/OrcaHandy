package dev.skye.orcahandy.core.sources.makerworld

/**
 * A model's comments and ratings as shown: each one at the top with its replies under it ([MwComment.firstReplies], and the
 * rest once loaded). What's done to them here (a like, a reply, an edit, a delete) changes the list in place, without
 * asking MakerWorld for it again.
 */
object MwThreads {
    /**
     * What tells [c] apart from everything else on the page, and keeps a like of it: a comment's replies are comments (they
     * share its addresses), a rating and a rating's reply each have their own.
     */
    fun key(c: MwComment): String = when (c.kind) {
        MwCommentKind.COMMENT, MwCommentKind.COMMENT_REPLY -> "c${c.id}"
        MwCommentKind.RATING -> "r${c.id}"
        MwCommentKind.RATING_REPLY -> "rr${c.id}"
    }

    /** The comment, rating or reply [key] names, wherever it is. */
    fun find(list: List<MwComment>, key: String): MwComment? {
        for (top in list) {
            if (key(top) == key) return top
            top.firstReplies.firstOrNull { key(it) == key }?.let { return it }
        }
        return null
    }

    /** The thread [key] is in: itself for a comment or rating, the one it hangs under for a reply. */
    fun topOf(list: List<MwComment>, key: String): MwComment? =
        list.firstOrNull { top -> key(top) == key || top.firstReplies.any { key(it) == key } }

    /** [key] liked or not; its count moves only when that changes. */
    fun liked(list: List<MwComment>, key: String, liked: Boolean): List<MwComment> = changed(list, key) { c ->
        if (c.liked == liked) c else c.copy(liked = liked, likes = (c.likes + if (liked) 1 else -1).coerceAtLeast(0))
    }

    /** Fresh from MakerWorld (read signed out, so never "liked"): those liked from this phone say so; their counts already hold it. */
    fun withLiked(list: List<MwComment>, keys: Set<String>): List<MwComment> {
        if (keys.isEmpty()) return list
        fun mark(c: MwComment) = if (!c.liked && key(c) in keys) c.copy(liked = true) else c
        return list.map { top -> mark(top).let { t -> if (t.firstReplies.isEmpty()) t else t.copy(firstReplies = t.firstReplies.map(::mark)) } }
    }

    /** A new comment or rating: first, as the newest. */
    fun added(list: List<MwComment>, c: MwComment): List<MwComment> = listOf(c) + list.filter { key(it) != key(c) }

    /** A new reply: at the end of its thread, which counts one more. */
    fun replied(list: List<MwComment>, topKey: String, reply: MwComment): List<MwComment> = list.map { top ->
        if (key(top) != topKey || top.firstReplies.any { it.id == reply.id }) top
        else top.copy(firstReplies = top.firstReplies + reply, replies = top.replies + 1)
    }

    /**
     * More of a thread's replies, read: those not shown yet, the thread in the order they were written (MakerWorld numbers
     * them in that order; a reply posted here may have come before older ones were read).
     */
    fun moreReplies(list: List<MwComment>, topKey: String, replies: List<MwComment>): List<MwComment> = list.map { top ->
        if (key(top) != topKey) top
        else {
            val have = top.firstReplies.mapTo(HashSet()) { it.id }
            val add = replies.filter { it.id !in have }
            if (add.isEmpty()) top
            else top.copy(firstReplies = (top.firstReplies + add).sortedBy { it.id }, replies = maxOf(top.replies, top.firstReplies.size + add.size))
        }
    }

    /** [key], changed by [change] (an edit, a like), wherever it is. */
    fun changed(list: List<MwComment>, key: String, change: (MwComment) -> MwComment): List<MwComment> = list.map { top ->
        when {
            key(top) == key -> change(top)
            top.firstReplies.any { key(it) == key } -> top.copy(firstReplies = top.firstReplies.map { if (key(it) == key) change(it) else it })
            else -> top
        }
    }

    /** [key] gone: a comment or rating with its replies, or a reply, its thread counting one fewer. */
    fun removed(list: List<MwComment>, key: String): List<MwComment> = list.mapNotNull { top ->
        when {
            key(top) == key -> null
            top.firstReplies.any { key(it) == key } ->
                top.copy(firstReplies = top.firstReplies.filter { key(it) != key }, replies = (top.replies - 1).coerceAtLeast(0))
            else -> top
        }
    }

    /**
     * The reply to read the rest of a thread after: its last one shown that MakerWorld sent (0: from the start). Not one
     * posted here ([skip]): that's the newest, and older ones not read yet would be skipped.
     */
    fun after(top: MwComment, skip: Set<String> = emptySet()): Long = top.firstReplies.lastOrNull { key(it) !in skip }?.id ?: 0L

    /** How many of a thread's replies aren't shown yet. */
    fun unshown(top: MwComment): Int = (top.replies - top.firstReplies.size).coerceAtLeast(0)
}
