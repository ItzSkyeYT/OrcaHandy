package dev.skye.orcahandy.core.sources.makerworld

/** A badge a designer earned ("Popular Creator"): its title, its picture, and what it's for in MakerWorld's words. */
data class MwBadge(val id: Int, val title: String, val icon: String?, val about: String?)

/**
 * A designer's profile (design-user-service `user/profile/{uid}`, signed out), as their page shows it: banner, level,
 * counts, bio, links, badges and pinned models (17 Dec 2026, after Bambu Handy's profile page).
 */
data class MwDesignerProfile(
    val uid: Long,
    val name: String,
    /** Without the "@". */
    val handle: String?,
    val avatar: String?,
    /** Their own banner; null when MakerWorld's default stands in. */
    val banner: String?,
    val level: Int?,
    val followers: Int,
    val following: Int,
    val likes: Int,
    val downloads: Int,
    /** Published models (`MWCount.designCount`) and public collections (`favoritesCount`); null when not said. */
    val models: Int?,
    val collections: Int?,
    val bio: String,
    val links: List<String>,
    val badges: List<MwBadge>,
    /** Their pinned models, in their order. */
    val pinned: List<Long>,
    /** Followed, as far as the read knew: a signed-out read always says no. */
    val followed: Boolean,
    /** MakerWorld's own check mark (Bambu Lab's accounts and the like). */
    val certified: Boolean,
)

/**
 * What a designer's page on makerworld.com knows (its `pageProps`, read through the signed-in page): whether you follow
 * them ([followed], null when the page didn't say), whether it's you, and their pinned models as cards.
 */
data class MwSiteProfile(val followed: Boolean?, val followers: Int?, val self: Boolean, val pinned: List<MwCard>)

/** One of a designer's posts (community-service): the words, pictures, and the model it's about. */
data class MwPost(
    val id: Long,
    val uid: Long?,
    val name: String,
    val handle: String?,
    val avatar: String?,
    val text: String,
    val pictures: List<String>,
    /** Videos in it (not played here): how many. */
    val videos: Int,
    val model: MwCard?,
    val likes: Int,
    val comments: Int,
    /** ISO time, as MakerWorld gives it ("2026-11-06T20:05:42+08:00"). */
    val time: String?,
)

/**
 * A page of posts; [more]: MakerWorld's `hasNext` (null when it didn't say); [read]: the items MakerWorld sent, those left
 * out with them (where the next page starts).
 */
data class MwPosts(val posts: List<MwPost>, val total: Int?, val more: Boolean?, val read: Int = posts.size)

/** One of a designer's public collections, as their Collections page lists it. */
data class MwPublicCollection(
    val id: Long,
    val title: String,
    val models: Int,
    /** Likes the collection itself got (Handy's number under it). */
    val likes: Int,
    /** The collection's own cover, when it has one. */
    val cover: String?,
    /** The first models' pictures. */
    val pictures: List<String>,
    val about: String,
) {
    /** The big picture on its card: its cover, else its first model's. */
    val picture: String? get() = cover ?: pictures.firstOrNull()
}

/** A designer's models with the pinned ones first. */
object MwPinned {
    /**
     * [pinnedIds] first, in the designer's order, as cards from [all] when there (so they look like the rest) or else from
     * [pinnedCards] (the site's own list of them); then the rest of [all], each model once. Without ids, [pinnedCards]' own
     * order is the order. A pinned model that isn't in either is left out until it is.
     */
    fun split(pinnedIds: List<Long>, pinnedCards: List<MwCard>?, all: List<MwCard>): Pair<List<MwCard>, List<MwCard>> {
        val byId = LinkedHashMap<Long, MwCard>()
        pinnedCards.orEmpty().forEach { byId[it.id] = it }
        all.forEach { byId[it.id] = it }
        val ids = pinnedIds.ifEmpty { pinnedCards.orEmpty().map { it.id } }.distinct()
        val first = ids.mapNotNull { byId[it] }
        val firstIds = first.mapTo(HashSet()) { it.id }
        return first to all.filter { it.id !in firstIds }.distinctBy { it.id }
    }
}
