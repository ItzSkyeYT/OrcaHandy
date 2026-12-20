package dev.skye.orcahandy.core.taste

/** Models and times for Taste's tests. */
internal object TasteFixtures {
    const val DAY = 86_400_000L

    /** 15 Jan 2027, a fixed "now". */
    const val NOW = 1_800_000_000_000L

    fun item(
        id: String,
        title: String,
        tags: List<String> = emptyList(),
        designer: String? = null,
        categories: List<TasteCategory> = emptyList(),
        likes: Int = 100,
        downloads: Int = 200,
        prints: Int = 50,
        collections: Int = 10,
        boosts: Int = 0,
        staffPick: Boolean = false,
        nsfw: Boolean = false,
        createdMs: Long? = null,
        fetchedWith: FetchedWith = FetchedWith.NONE,
        details: TasteDetails? = null,
    ): TasteItem = TasteItem(
        id = if (':' in id) id else "makerworld:$id",
        title = title,
        tags = tags,
        designerId = designer?.let { "makerworld:$it" },
        designerName = designer,
        categories = categories,
        likes = likes,
        collections = collections,
        downloads = downloads,
        prints = prints,
        boosts = boosts,
        staffPick = staffPick,
        nsfw = nsfw,
        createdMs = createdMs,
        fetchedWith = fetchedWith,
        details = details,
    )

    fun mw(id: String) = "makerworld:$id"

    val TOOLS = TasteCategory("makerworld:300", "Tools")
    val DECOR = TasteCategory("makerworld:500", "Decor")
    val GAMES = TasteCategory("makerworld:700", "Toys & Games")

    /** A varied pool: cable things, desk things, decor, toys, gaming accessories, by several designers. */
    fun pool(): List<TasteItem> {
        val out = ArrayList<TasteItem>()
        val topics = listOf(
            Triple("Cable clip", listOf("cable management", "clip", "desk"), TOOLS),
            Triple("Cable tray under desk", listOf("cable management", "tray", "desk"), TOOLS),
            Triple("Wall hook", listOf("hook", "wall", "organizer"), TOOLS),
            Triple("Dragon figure", listOf("dragon", "figure", "fantasy"), DECOR),
            Triple("Flexi cat", listOf("flexi", "cat", "toy"), GAMES),
            Triple("Plant pot", listOf("plant", "pot", "garden"), DECOR),
            Triple("Steam Deck stand", listOf("steam deck", "stand", "gaming"), GAMES),
            Triple("Headphone holder", listOf("headphones", "holder", "desk"), TOOLS),
            Triple("Vase spiral", listOf("vase", "spiral", "decor"), DECOR),
            Triple("Dice tower", listOf("dice", "tabletop", "games"), GAMES),
        )
        var n = 0
        for (round in 0 until 6) for ((k, t) in topics.withIndex()) {
            val (title, tags, cat) = t
            out += item(
                id = "p$n",
                title = "$title v$round",
                tags = tags,
                designer = "designer${(k + round) % 7}",
                categories = listOf(cat),
                likes = 50 + (n * 37) % 900,
                downloads = 100 + (n * 53) % 2000,
                prints = 10 + (n * 29) % 400,
                boosts = (n * 7) % 30,
            )
            n++
        }
        return out
    }

    fun taste(items: List<TasteItem> = pool()): Taste = Taste.empty().also { it.addToPool(items, null, NOW) }
}
