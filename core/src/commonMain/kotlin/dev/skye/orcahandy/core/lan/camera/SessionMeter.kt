package dev.skye.orcahandy.core.lan.camera

import dev.skye.orcahandy.core.fixed

/**
 * The numbers behind the camera log while a session plays: when the first packet, picture and
 * keyframe came, the data rate, lost packets, and silences. Each call returns a line for the log,
 * or null when there is nothing worth saying. Times are System.nanoTime() values. One thread only
 * (the RTSP client's reader).
 */
internal class SessionMeter(
    private val summaryEveryNanos: Long = 10_000 * MS,
    /** A silence this long is worth a line (and its end another). */
    private val quietNanos: Long = 1_500 * MS,
) {
    private var begun = false
    private var begunAt = 0L
    private var firstPacketSeen = false
    private var firstPictureSeen = false
    private var firstKeySeen = false
    private var picturesBeforeKey = 0
    private var lastSequence = -1
    private var lastLossLineAt = 0L
    private var lastPictureAt = 0L
    private var lastKeyAt = 0L
    private var lastDataAt = 0L
    private var quietSaid = false

    // This period's numbers, for the summary line.
    private var periodStart = 0L
    private var pictures = 0
    private var keyframes = 0
    private var bytes = 0L
    private var lost = 0L
    private var longestPictureGap = 0L
    private var longestSilence = 0L
    private var keyIntervalSum = 0L
    private var keyIntervals = 0

    /** PLAY was answered (the first time, or again after a pause): the firsts start over. */
    fun begin(now: Long) {
        begun = true
        begunAt = now
        firstPacketSeen = false
        firstPictureSeen = false
        firstKeySeen = false
        picturesBeforeKey = 0
        lastSequence = -1
        lastPictureAt = 0L
        lastKeyAt = 0L
        lastDataAt = now
        quietSaid = false
        resetPeriod(now)
    }

    /** The last packet given to [rtp] came after a gap: packets went missing just before it. */
    var lostJustNow = false
        private set

    /** A video RTP packet of [length] bytes. Says so for the first one, and when packets went missing. */
    fun rtp(sequence: Int, length: Int, now: Long): String? {
        lostJustNow = false
        if (!begun) return null
        bytes += length + INTERLEAVED_HEADER
        val lines = ArrayList<String>(2)
        if (!firstPacketSeen) {
            firstPacketSeen = true
            lines += "first video packet ${ms(now - begunAt)} ms after PLAY"
        }
        if (lastSequence >= 0) {
            val missing = (sequence - lastSequence - 1) and 0xFFFF
            // A huge jump is a restarted sequence, not a loss.
            if (missing in 1..MAX_COUNTED_LOSS) {
                lost += missing
                lostJustNow = true
                if (lastLossLineAt == 0L || now - lastLossLineAt >= LOSS_LINE_EVERY) {
                    lastLossLineAt = now
                    lines += "$missing packets missing (sequence $lastSequence to $sequence): the camera dropped them, " +
                        "usually because the network could not keep up; the picture waits for the next keyframe"
                }
            }
        }
        lastSequence = sequence
        return lines.takeIf { it.isNotEmpty() }?.joinToString("; ")
    }

    /** A whole picture: the first one, the first keyframe, and long gaps between pictures get a line. */
    fun picture(unit: AccessUnit, now: Long): String? {
        if (!begun) return null
        pictures++
        val lines = ArrayList<String>(2)
        if (lastPictureAt != 0L) {
            val gap = now - lastPictureAt
            if (gap > longestPictureGap) longestPictureGap = gap
            if (gap >= quietNanos) lines += "no picture for ${ms(gap)} ms"
        }
        lastPictureAt = now
        if (!firstPictureSeen) {
            firstPictureSeen = true
            lines += "first picture ${ms(now - begunAt)} ms after PLAY (${unit.data.size} bytes, " +
                (if (unit.isKeyFrame) "a keyframe" else "not a keyframe: the screen waits for one") + ")"
        }
        if (unit.isKeyFrame) {
            keyframes++
            if (lastKeyAt != 0L) {
                keyIntervalSum += now - lastKeyAt
                keyIntervals++
            }
            lastKeyAt = now
            if (!firstKeySeen) {
                firstKeySeen = true
                if (picturesBeforeKey > 0) {
                    lines += "first keyframe ${ms(now - begunAt)} ms after PLAY, after $picturesBeforeKey pictures that cannot be shown without it"
                }
            }
        } else if (!firstKeySeen) {
            picturesBeforeKey++
        }
        return lines.takeIf { it.isNotEmpty() }?.joinToString("; ")
    }

    /** Nothing arrived this tick (and the session is not paused). Says so once a silence gets long. */
    fun quiet(now: Long): String? {
        if (!begun || quietSaid || now - lastDataAt < quietNanos) return null
        quietSaid = true
        return "nothing from the camera for ${ms(now - lastDataAt)} ms"
    }

    /** Something arrived. Says so when it ends a silence that was logged. */
    fun data(now: Long): String? {
        if (!begun) return null
        val silence = now - lastDataAt
        if (silence > longestSilence) longestSilence = silence
        lastDataAt = now
        if (!quietSaid) return null
        quietSaid = false
        return "data again after ${ms(silence)} ms of silence"
    }

    /** Every [summaryEveryNanos] (or at once when [final]): pictures, rate, losses and gaps since the last one. */
    fun summary(now: Long, final: Boolean = false): String? {
        if (!begun) return null
        val span = now - periodStart
        if (!final && span < summaryEveryNanos) return null
        if (span <= 0) return null
        val seconds = span / 1e9
        val keyEvery = if (keyIntervals > 0) "a keyframe every ${ms(keyIntervalSum / keyIntervals)} ms" else "$keyframes keyframes"
        val line = (if (final) "before that, " else "") +
            "last ${seconds.fixed(1)} s: $pictures pictures (${(pictures / seconds).fixed(1)} fps), $keyEvery, " +
            "${(bytes / 1e6).fixed(2)} MB (${(bytes * 8 / 1e6 / seconds).fixed(2)} Mbit/s), $lost packets lost, " +
            "longest gap between pictures ${ms(longestPictureGap)} ms, longest silence ${ms(longestSilence)} ms"
        resetPeriod(now)
        return line
    }

    private fun resetPeriod(now: Long) {
        periodStart = now
        pictures = 0
        keyframes = 0
        bytes = 0
        lost = 0
        longestPictureGap = 0
        longestSilence = 0
        keyIntervalSum = 0
        keyIntervals = 0
    }

    private fun ms(nanos: Long) = nanos / MS

    private companion object {
        const val MS = 1_000_000L
        const val INTERLEAVED_HEADER = 4
        const val MAX_COUNTED_LOSS = 3_000
        const val LOSS_LINE_EVERY = 1_000 * MS
    }
}
