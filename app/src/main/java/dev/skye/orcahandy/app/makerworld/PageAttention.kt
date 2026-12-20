package dev.skye.orcahandy.app.makerworld

/**
 * What you did on one model's page, as a signal for For you: zooming in a lot or staying on a picture says more than a
 * plain open. Read once, when you leave: one open, plain or "looked closely" (`STUDIED`), or nothing at all.
 */
class PageAttention(private val clock: () -> Long = System::currentTimeMillis) {
    /** Time on the page while the app was on screen: a phone left lying on a model doesn't make it a favourite. */
    private var shownMs = 0L
    private var since: Long? = clock()
    val foreground: Boolean get() = since != null

    /** The model's own page had come (a back-out while it was still loading says nothing about the model). */
    var loaded = false
    val pictures = HashSet<Int>()
    var openedViewer = false
    var zoomed = false
    /** Stayed on one picture, the page still, for a while. */
    var stared = false
    var readMore = false
    var pickedProfile = false
    /** Profiles picked one after another: comparing them, planning a print. */
    val profilesPicked = HashSet<Long>()
    /** A screenshot while here (Android 14+ says that one was taken, nothing of what's in it). */
    var screenshot = false
    var shared = false
    var reachedProfiles = false
    var website = false

    fun pause() { since?.let { shownMs += clock() - it }; since = null }
    fun resume() { if (since == null) since = clock() }

    /** How long it was really looked at, at most 3 minutes. */
    fun dwellMs(): Long = (shownMs + (since?.let { clock() - it } ?: 0L)).coerceAtMost(MAX_DWELL)

    /** Several small things, or one strong one: looked at closely. */
    fun studied(): Boolean {
        if (zoomed || stared || screenshot || shared || profilesPicked.size >= 2) return true
        val small = listOf(pictures.size >= 3, openedViewer, readMore, pickedProfile, reachedProfiles, website).count { it }
        return small >= 3
    }

    /** Nothing to learn: left before the page had come, within 3 seconds. */
    fun saysNothing(): Boolean = !loaded && dwellMs() < 3_000

    companion object {
        const val MAX_DWELL = 3 * 60_000L
        const val STARE_MS = 6_000L
    }
}
