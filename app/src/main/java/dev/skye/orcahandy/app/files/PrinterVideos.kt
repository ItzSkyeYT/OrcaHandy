package dev.skye.orcahandy.app.files

import java.time.LocalDateTime
import java.time.ZoneOffset

/**
 * Which of a printer's own timelapses shows a print. They're named by when they began, on the printer's clock, which a
 * P2S keeps in China's time whatever the owner's: "video_2026-12-13_18-23-54" began at 10:23 UTC, nine minutes after
 * its print started, once it had warmed up.
 */
object PrinterVideos {
    private val NAME = Regex("""(\d{4})-(\d\d)-(\d\d)_(\d\d)-(\d\d)-(\d\d)""")
    private val CLOCK = ZoneOffset.ofHours(8)
    /** From a print's start until its first picture: heating, levelling, cleaning. */
    private const val WARM_UP_MS = 45 * 60_000L
    private const val SLACK_MS = 3 * 60_000L

    fun beganAt(name: String): Long? = NAME.find(name)?.destructured?.let { (y, mo, d, h, mi, s) ->
        runCatching { LocalDateTime.of(y.toInt(), mo.toInt(), d.toInt(), h.toInt(), mi.toInt(), s.toInt()).toInstant(CLOCK).toEpochMilli() }.getOrNull()
    }

    /** The one of [names] that a print from [startedAt] to [endedAt] left, or null when none or more than one fits. */
    fun of(startedAt: Long, endedAt: Long?, names: List<String>): String? = names.filter { name ->
        val began = beganAt(name) ?: return@filter false
        began >= startedAt - SLACK_MS && began <= startedAt + WARM_UP_MS && (endedAt == null || began <= endedAt)
    }.singleOrNull()
}
