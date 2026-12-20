package dev.skye.orcahandy.core.taste

/**
 * What Taste needs to know about one model, from any site. The sources' adapters fill it;
 * Taste never reads a site's JSON.
 *
 * Ids are opaque strings; the convention is `"<source>:<id>"` for models, designers and categories alike
 * (`"makerworld:1234567"`), so that a second site fits in beside the first without collisions.
 *
 * Stage 1 (every hit in the pool) has the title, tags, designer, counts, licence, nsfw and staff pick, and [fetchedWith];
 * stage 2 ([details], fetched only for the cards about to be shown) adds profiles, ratings, the summary and every category.
 */
data class TasteItem(
    val id: String,
    val title: String,
    val tags: List<String> = emptyList(),
    val designerId: String? = null,
    val designerName: String? = null,
    /** Stage 1: the category list it was fetched from, if any; stage 2: all of them. */
    val categories: List<TasteCategory> = emptyList(),
    val likes: Int = 0,
    val collections: Int = 0,
    val downloads: Int = 0,
    val prints: Int = 0,
    val comments: Int = 0,
    val boosts: Int = 0,
    val staffPick: Boolean = false,
    val nsfw: Boolean = false,
    val licence: String? = null,
    /** When it was published, if known (stage 1 hits usually don't say). */
    val createdMs: Long? = null,
    /** The filters of the search it came from: all stage 1 knows about whether it fits. */
    val fetchedWith: FetchedWith = FetchedWith.NONE,
    val details: TasteDetails? = null,
) {
    val source: String get() = id.substringBefore(':', "")
}

data class TasteCategory(val id: String, val name: String)

/** The search filters a hit was fetched with, and the Related lists it was in (merged when it comes again). */
data class FetchedWith(
    /** Printer codes the search was filtered to (`devModelNames`). */
    val printerCodes: Set<String> = emptySet(),
    /** `multiColor`: true for multicolour only, false for single colour only. */
    val multiColour: Boolean? = null,
    /** The upper end of a `print_duration` filter, in seconds. */
    val maxSeconds: Long? = null,
    /** Item id → its rank (0 first) in that item's Related list. */
    val relatedTo: Map<String, Int> = emptyMap(),
) {
    companion object {
        val NONE = FetchedWith()
    }
}

/** Stage 2: what a model's own page adds. */
data class TasteDetails(
    val profiles: List<TastePrintProfile> = emptyList(),
    /** The description as plain text; only its first 300 characters are used. */
    val summary: String = "",
    /** The model's raw files can be downloaded and sliced (for when no profile fits). */
    val rawFiles: Boolean = false,
    /** Prints shared as makes (the count of `type=2` ratings), if known. */
    val makes: Int? = null,
)

/** One print profile of a model (stage 2). */
data class TastePrintProfile(
    val printerCode: String? = null,
    val otherPrinterCodes: List<String> = emptyList(),
    val nozzle: Double? = null,
    val needAms: Boolean = false,
    val colours: Int? = null,
    val filamentTypes: List<String> = emptyList(),
    val seconds: Long? = null,
    val grams: Double? = null,
    /** The sum of its ratings' scores (out of 5 each), and how many there are. */
    val ratingTotal: Double = 0.0,
    val ratingCount: Int = 0,
    /** Bambu's own (`isOfficial`). */
    val official: Boolean = false,
)

/** A printer you have (§6.6): Bambu's code ("N7" for a P2S) and the nozzle in it. */
data class TastePrinter(val code: String, val nozzle: Double? = null)

/**
 * What you have, as the app knows it right now (§6.6). Not kept by Taste: the app gives it again each time it starts.
 * The gear list you type is the exception: it is part of Taste's state ([Taste.gear]).
 */
data class TasteThings(
    val printers: List<TastePrinter> = emptyList(),
    /** AMS units by name ("AMS 2 Pro", "AMS lite"). */
    val ams: List<String> = emptyList(),
    /** Slots across all AMS units. */
    val amsSlots: Int = 0,
    /** The external spool holder counts as one more colour (§6.6). */
    val externalSpool: Boolean = true,
    /** Filament types in your Spools ("PLA", "PETG HF"). */
    val spoolTypes: Set<String> = emptySet(),
    /** The phones used as Cams, by model ("Galaxy S9+"). */
    val cams: List<String> = emptyList(),
    /** This phone's model ("Galaxy S24 Ultra"). */
    val phone: String? = null,
    /** Paired Bluetooth devices' names as Android gives them; cleaned before use. Read only with the switch on. */
    val bluetooth: List<String> = emptyList(),
) {
    companion object {
        val NONE = TasteThings()
    }
}

/** Where a card was when something happened to it. */
enum class Surface(val wire: String) {
    FOR_YOU("for_you"), TRENDING("trending"), NEW("new"), SEARCH("search"), OTHER("other");

    companion object {
        fun of(wire: String?): Surface = entries.firstOrNull { it.wire == wire } ?: OTHER
    }
}
