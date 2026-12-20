package dev.skye.orcahandy.cam

/**
 * Adaptive quality (issue #45): what the phone's state allows the encoder, as a share of the highest
 * bitrate. Each reason has its own limit and the lowest wins, so a hot phone on a low battery with
 * five viewers gets the softest picture of the three, never a product of them.
 */
internal data class QualityInputs(
    /** PowerManager's thermal status (0 none ... 6 shutdown). */
    val thermalStatus: Int = 0,
    /** The battery's charge, or null when Android hasn't said yet. */
    val batteryPercent: Int? = null,
    /** On a charger that keeps up: the battery doesn't count. */
    val charging: Boolean = true,
    /** On a charger, but the battery goes down all the same ([BatteryTrend]): it counts as not charging. */
    val falling: Boolean = false,
    /** Cam's own phone on mobile data, without Wi-Fi: every viewer costs data. */
    val onMobileData: Boolean = false,
    /** Everyone watching now (RTSP, the web page, away from home): the phone sends the picture to each. */
    val viewers: Int = 0,
)

internal fun bitrateShare(q: QualityInputs): Float =
    minOf(bitrateShareFor(q.thermalStatus), batteryShare(q.batteryPercent, q.charging), if (q.onMobileData) MOBILE_DATA_SHARE else 1f, viewerShare(q.viewers))

/** The battery's limit: none while charging; less as it runs down, to keep the camera going longer. */
internal fun batteryShare(percent: Int?, charging: Boolean): Float = when {
    charging || percent == null -> 1f
    percent <= 10 -> 0.3f
    percent <= 20 -> 0.5f
    percent <= 35 -> 0.75f
    else -> 1f
}

/** The viewers' limit: one picture goes out to each, so many viewers share the phone's upload. */
internal fun viewerShare(viewers: Int): Float = when {
    viewers <= 2 -> 1f
    viewers <= 4 -> 0.75f
    else -> 0.5f
}

/**
 * The frame rate goes down too once the picture is this soft (very hot, battery at 10 %, mobile data):
 * 15 frames a second, half the work for the camera and the encoder; null keeps the phone's setting.
 * The resolution stays, so viewers already watching never see the stream change shape.
 */
internal fun frameRateCap(q: QualityInputs): Int? = if (bitrateShare(q) <= MOBILE_DATA_SHARE) LOW_FRAME_RATE else null

internal const val LOW_FRAME_RATE = 15

/** On mobile data: about 2.8 Mbit/s of the default 8, still a clear 1080p of a printer. */
internal const val MOBILE_DATA_SHARE = 0.35f

/** Why the picture is softer, in a few words for the log ("battery 18 %"), or null at full quality. */
internal fun qualityReason(q: QualityInputs): String? {
    val share = bitrateShare(q)
    if (share >= 1f) return null
    return when (share) {
        bitrateShareFor(q.thermalStatus) -> "hot (thermal ${q.thermalStatus})"
        batteryShare(q.batteryPercent, q.charging) -> "battery ${q.batteryPercent} %"
        MOBILE_DATA_SHARE -> "mobile data"
        else -> "${q.viewers} viewers"
    }
}

/**
 * Plugged in but losing charge: a phone on a computer's USB port went from 68 % to 61 % in under two hours
 * while "charging", the port giving less than 1080p streaming takes. Android still says charging,
 * so the trend decides: down by [DROP] points or more over the last [windowMs] on the charger, and the last
 * change a drop. Off the charger, or once the level climbs, it's not falling.
 */
internal class BatteryTrend(private val windowMs: Long = 60 * 60_000L) {
    private val levels = ArrayDeque<Pair<Long, Int>>()
    private var lastStep = 0

    fun offer(now: Long, percent: Int?, plugged: Boolean): Boolean {
        if (!plugged || percent == null) {
            levels.clear()
            lastStep = 0
            return false
        }
        val last = levels.lastOrNull()?.second
        if (last != percent) {
            if (last != null) lastStep = percent - last
            levels.addLast(now to percent)
        }
        // The oldest level kept is the one in force at the window's start.
        while (levels.size > 1 && levels[1].first <= now - windowMs) levels.removeFirst()
        return lastStep < 0 && levels.first().second - percent >= DROP
    }

    companion object {
        const val DROP = 2
    }
}

/**
 * What to tell the phones about the Cam's power (a notification), or null when all is well: on
 * the charger but losing charge ("falling"), off the charger at [LOW_BATTERY] % or less ("low"), or taken off
 * a charger it was on ("unplugged"). Off the charger from the start (a Cam running on its battery by choice) is
 * only said when low.
 */
internal fun powerProblem(percent: Int?, plugged: Boolean, falling: Boolean, wasPlugged: Boolean): String? = when {
    plugged -> if (falling) "falling" else null
    percent != null && percent <= LOW_BATTERY -> "low"
    wasPlugged -> "unplugged"
    else -> null
}

internal const val LOW_BATTERY = 20

