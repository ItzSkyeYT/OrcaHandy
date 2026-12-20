package dev.skye.orcahandy.core.sources.makerworld

import dev.skye.orcahandy.core.JsonValue
import dev.skye.orcahandy.core.StrictJsonParser

/**
 * What our own MakerWorld way may do, as a file in a gist says: editing that one file pauses
 * any part of it for every copy of the app. Each is `true` only when the file says `true`; anything else pauses that part.
 */
data class PauseSwitches(
    /** Our own screens and their signed-out reads; off: the tab is the website. */
    val native: Boolean = false,
    /** Likes, Mine, notifications. */
    val signedIn: Boolean = false,
    /** Taking files through our own screens (the website's own downloads always work). */
    val downloads: Boolean = false,
    /** The recommendations fetching lists ("Ask MakerWorld for things like mine"). */
    val recommendations: Boolean = false,
    /** The small changes to the site's pages in the tab ("Open in OrcaHandy"). */
    val pageTweaks: Boolean = false,
    /** One plain line shown in the tab while anything is paused. */
    val note: String = "",
) {
    companion object {
        /** Everything paused: before the file was ever read, or when it hasn't been for too long. */
        val PAUSED = PauseSwitches()

        /** How long the last answer read holds when the file can't be read now. */
        const val HOLDS_MS = 7L * 24 * 60 * 60 * 1000

        /** The file's text; null when it isn't the file at all (then the last good answer stays). */
        fun parse(text: String): PauseSwitches? {
            if (text.length > 16 * 1024) return null
            val root = runCatching { StrictJsonParser.parse(text, 8) }.getOrNull() as? JsonValue.Obj ?: return null
            val mw = root.fields["makerworld"] as? JsonValue.Obj ?: return null
            fun on(key: String) = (mw.fields[key] as? JsonValue.Bool)?.value == true
            val note = (mw.fields["note"] as? JsonValue.Str)?.value.orEmpty()
                .filter { it >= ' ' }.take(200).trim()
            return PauseSwitches(on("native"), on("signedIn"), on("downloads"), on("recommendations"), on("pageTweaks"), note)
        }

        /**
         * What holds now: the last answer read ([last], read at [readAt]) while it's fresh enough, else everything paused.
         * [mine]: what the owner and the build allow; the file can only take away from that, never add.
         */
        fun now(last: PauseSwitches?, readAt: Long?, nowMs: Long, mine: PauseSwitches): PauseSwitches {
            val heard = if (last == null || readAt == null || nowMs - readAt > HOLDS_MS || readAt > nowMs + 60_000) PAUSED else last
            return PauseSwitches(
                native = heard.native && mine.native,
                signedIn = heard.signedIn && mine.signedIn,
                downloads = heard.downloads && mine.downloads,
                recommendations = heard.recommendations && mine.recommendations,
                pageTweaks = heard.pageTweaks && mine.pageTweaks,
                note = heard.note,
            )
        }
    }
}
