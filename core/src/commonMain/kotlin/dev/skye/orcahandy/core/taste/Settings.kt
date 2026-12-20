package dev.skye.orcahandy.core.taste

/** Settings › MakerWorld › Recommendations (§6.11). */
enum class RecommendationsMode(val wire: String) {
    /** OrcaHandy's, made on the phone (Taste). */
    PRIVATE("private"),

    /** MakerWorld's own, signed in: Taste plans nothing. */
    MAKERWORLD("makerworld"),

    /** No For you at all: only Trending and New. */
    OFF("off");

    companion object {
        fun of(wire: String?): RecommendationsMode? = entries.firstOrNull { it.wire == wire }
    }
}

/** "Learn from" (§6.11): each kind of event on its own. */
enum class LearnSwitch(val wire: String) {
    LIKES("likes"), DOWNLOADS("downloads"), PRINTS("prints"),

    /** What I open and for how long; also the seen table, the Seen rule and the learned weights (they come from it). */
    OPENS("opens"),
    NOT_INTERESTED("not_interested"),

    /** What I search for: a search's words, as a short-lived interest. */
    SEARCHES("searches"),
}

/** "My things" (§6.11): each kind of thing on its own. */
enum class ThingSwitch(val wire: String) {
    PRINTERS("printers"), AMS("ams"), CAMS("cams"), SPOOLS("spools"), PHONE("phone"), GEAR("gear"), BLUETOOTH("bluetooth"),
}

/**
 * Every switch of Settings › MakerWorld that Taste reads (§6.11). All on by default except Bluetooth, and mature models are
 * hidden by default (§10).
 */
data class TasteSettings(
    val mode: RecommendationsMode = RecommendationsMode.PRIVATE,
    val learnFrom: Set<LearnSwitch> = LearnSwitch.entries.toSet(),
    val myThings: Set<ThingSwitch> = ThingSwitch.entries.toSet() - ThingSwitch.BLUETOOTH,
    /** "Ask MakerWorld for things like mine": off, only general lists are asked for (§6, §6.2). */
    val askForThingsLikeMine: Boolean = true,
    val showMature: Boolean = false,
) {
    /** The switch as set (what's saved and shown), whatever the mode. */
    fun learns(s: LearnSwitch): Boolean = s in learnFrom

    /**
     * Whether the engine learns from [s] now: its switch on, and only with OrcaHandy's own For you (Settings says
     * "Nothing is learned on this phone" for the others). What was learned before is kept and counts again once it's
     * back, and the switches stay as set (16 Dec: gating [learns] itself saved them all off).
     */
    fun learning(s: LearnSwitch): Boolean = mode == RecommendationsMode.PRIVATE && learns(s)
    fun uses(t: ThingSwitch): Boolean = t in myThings
    fun withLearn(s: LearnSwitch, on: Boolean): TasteSettings = copy(learnFrom = if (on) learnFrom + s else learnFrom - s)
    fun withThing(t: ThingSwitch, on: Boolean): TasteSettings = copy(myThings = if (on) myThings + t else myThings - t)
}

/**
 * An interest you set yourself in Settings: a topic ("cable management") or one
 * of the site's categories, with a strength from −1 (less of it) to 1. It counts like a strong, lasting like.
 */
data class ExplicitInterest(val label: String, val strength: Float = 1f, val categoryId: String? = null) {
    /** The interest's key, shared with what is learned: `"tag:<folded label>"` or `"cat:<category id>"`. */
    val key: String get() = if (categoryId != null) "cat:$categoryId" else "tag:" + Words.key(label)
}
