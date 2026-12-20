package dev.skye.orcahandy.core.taste

import kotlin.math.pow

/**
 * The kinds of things you do with a model (§6.4), with their weight, half-life and the "Learn from" switch that governs
 * them. [OPENED]'s weight depends on how long you stayed ([TasteEvent.weight]).
 */
enum class TasteEventKind(val wire: String, val weight: Double, val halfLifeDays: Double?, val learn: LearnSwitch?, val verb: String) {
    PRINTED("printed", 5.0, 180.0, LearnSwitch.PRINTS, "printed"),
    DOWNLOADED("downloaded", 3.0, 90.0, LearnSwitch.DOWNLOADS, "downloaded"),
    OPENED_IN_SLICER("slicer", 3.0, 90.0, LearnSwitch.DOWNLOADS, "opened in the Slicer"),
    LIKED("liked", 3.0, 120.0, LearnSwitch.LIKES, "liked"),
    COLLECTED("collected", 3.0, 120.0, LearnSwitch.LIKES, "saved"),

    /** Opened its page: 8–30 s +0.5, over 30 s +1, left within 3 s −0.3, in between nothing. */
    OPENED("opened", 0.0, 30.0, LearnSwitch.OPENS, "opened"),

    /**
     * Opened and looked closely: zoomed into a picture, stayed on one a while, or did several things on the page.
     * More than a long look, less than taking it. Instead of [OPENED], never with it.
     */
    STUDIED("studied", 1.8, 45.0, LearnSwitch.OPENS, "looked closely at"),

    /**
     * A search you typed: its words as a short-lived interest (faded by half in two weeks). Its item is the search itself
     * (`"search:<words>"`), never a model: it is never shown, had or related.
     */
    SEARCHED("searched", 0.8, 14.0, LearnSwitch.SEARCHES, "searched for"),

    /** −4 for it; −1.5 for its first 3 tags, its categories and its designer. No half-life: until undone. */
    NOT_INTERESTED("not_interested", -4.0, null, LearnSwitch.NOT_INTERESTED, "hid"),

    /** "Fewer from this designer" (§6.9): −3 for the designer, no half-life. */
    FEWER_FROM_DESIGNER("fewer_from_designer", -3.0, null, LearnSwitch.NOT_INTERESTED, "turned down"),

    /** An interest picked at the start (§6.4): +2 for that category, half-life 60 days. No switch. */
    INTEREST_PICKED("interest_picked", 2.0, 60.0, null, "picked");

    /** Counts as having the model (the "already had" filter, §6.7). */
    val had: Boolean get() = this == PRINTED || this == DOWNLOADED || this == OPENED_IN_SLICER || this == LIKED || this == COLLECTED

    companion object {
        fun of(wire: String?): TasteEventKind? = entries.firstOrNull { it.wire == wire }
    }
}

/** One thing you did. [itemId] is null only for [TasteEventKind.INTEREST_PICKED], which has a [categoryId] instead. */
data class TasteEvent(
    val kind: TasteEventKind,
    val itemId: String?,
    val atMs: Long,
    val dwellMs: Long = 0,
    val surface: Surface = Surface.OTHER,
    val categoryId: String? = null,
) {
    /** An open of either kind: [OPENED] or [STUDIED]. */
    val isOpen: Boolean get() = kind == TasteEventKind.OPENED || kind == TasteEventKind.STUDIED

    /** The event's own weight, before decay. */
    val weight: Double
        get() = if (kind != TasteEventKind.OPENED) kind.weight else when {
            dwellMs < 3_000 -> -0.3
            dwellMs > 30_000 -> 1.0
            dwellMs >= 8_000 -> 0.5
            else -> 0.0
        }

    /** The weight after decay at [nowMs]: halved every half-life, never for kinds without one. */
    fun weightAt(nowMs: Long): Double {
        val half = kind.halfLifeDays ?: return weight
        val days = (nowMs - atMs).coerceAtLeast(0L) / DAY_MS.toDouble()
        return weight * 0.5.pow(days / half)
    }
}

/** A card that was on screen for at least a second (§6.4): kept apart from the events. */
data class SeenEntry(
    /** Times shown since it was last opened. */
    val times: Int,
    val firstMs: Long,
    val lastMs: Long,
    /** Its position on the page when last shown in For you (0 first), or -1 if never shown there. */
    val position: Int = -1,
    val inForYou: Boolean = false,
    /** Opened at least once after being shown. */
    val opened: Boolean = false,
)

internal const val HOUR_MS = 3_600_000L
internal const val DAY_MS = 86_400_000L

/** The caps of §6.4. */
object TasteLimits {
    const val MAX_EVENTS = 5_000
    const val MAX_AGE_MS = 548 * DAY_MS // 18 months
    const val MAX_SEEN = 3_000
    const val SEEN_DROP_AFTER = 3
    const val SEEN_DROP_FOR_MS = 14 * DAY_MS
    const val POOL_CAP = 600
    const val POOL_STALE_MS = 30 * DAY_MS
    const val TOP_UP_BELOW_UNSEEN = 100
    const val TOP_UP_AFTER_MS = 6 * HOUR_MS
    const val MAX_REQUESTS = 6
    const val REQUEST_LIMIT = 100
}
