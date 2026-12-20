package dev.skye.orcahandy.core.lan.camera

import kotlinx.io.IOException

/**
 * One H.264 access unit (one picture), ready for a decoder.
 *
 * [data] is an Annex-B byte stream: every NAL unit starts with `00 00 00 01`.
 * Keyframes always carry the current SPS and PPS in front of the picture, so
 * a decoder can start (or restart) on any keyframe.
 */
class AccessUnit(
    val data: ByteArray,
    /** Presentation time in microseconds, counted from the first picture of the stream. */
    val presentationTimeUs: Long,
    /** True when the picture is an IDR picture, which decodes without earlier pictures. */
    val isKeyFrame: Boolean,
    /**
     * Decode it but do not show it: an older picture handed over only so the ones after it decode
     * (a viewer joining mid-stream gets the pictures since the last keyframe; only the newest shows).
     */
    val hidden: Boolean = false,
) {
    /** The same picture, to be decoded but not shown. */
    fun asHidden() = AccessUnit(data, presentationTimeUs, isKeyFrame, hidden = true)

    override fun toString(): String = "AccessUnit(${data.size} bytes, pts=${presentationTimeUs}us, key=$isKeyFrame)"
}

/**
 * The stream's parameter sets and what could be read from them.
 *
 * [sps] and [pps] are single NAL units without start codes. [width] and
 * [height] are the displayed size after cropping, or null when the SPS could
 * not be parsed (a decoder still learns the size itself).
 */
class VideoFormat(
    val sps: ByteArray,
    val pps: ByteArray,
    val width: Int?,
    val height: Int?,
    /** Frames per second from the SPS timing information, when the encoder wrote it. */
    val frameRate: Double?,
    /** Width of one pixel relative to its height (sample aspect ratio); 1 for square pixels. */
    val pixelAspectRatio: Float = 1f,
) {
    /** SPS with a start code, as Android's MediaCodec expects for "csd-0". */
    fun csd0(): ByteArray = H264.START_CODE + sps

    /** PPS with a start code, as Android's MediaCodec expects for "csd-1". */
    fun csd1(): ByteArray = H264.START_CODE + pps

    fun hasSameParameterSets(other: VideoFormat?): Boolean =
        other != null && sps.contentEquals(other.sps) && pps.contentEquals(other.pps)

    /** Display aspect ratio (width / height), or null when the size is unknown. */
    val displayAspectRatio: Float?
        get() = if (width != null && height != null && height > 0) width * pixelAspectRatio / height else null

    override fun toString(): String = "VideoFormat(${width ?: "?"}x${height ?: "?"}, fps=${frameRate ?: "?"})"
}

/** Where a camera session is. Errors are reported separately through [CameraListener.onError]. */
enum class CameraState {
    /** Opening the connection and negotiating the stream. */
    CONNECTING,

    /** The printer accepted PLAY; pictures follow. */
    PLAYING,

    /** The session is over, because of an error or because the printer ended it. Never sent after close(). */
    ENDED,
}

/**
 * A camera failure. [message] is user-facing and never contains the access
 * code, an Authorization header, or anything else secret.
 */
class CameraException(
    message: String,
    val reason: Reason,
    cause: Throwable? = null,
    /**
     * Above 0: the source paces its own asks (Bambu Cloud after a refusal) and will try again by itself
     * after this long. The view waits that long, saying [message], without counting it as a failure.
     */
    val retryInMs: Long = 0L,
) : IOException(message, cause) {
    enum class Reason {
        /** The printer rejected the access code. */
        WRONG_ACCESS_CODE,

        /** The certificate is not the pinned one, or names another serial number. Retrying will not help. */
        PRINTER_IDENTITY,

        /** No network path to the printer. */
        UNREACHABLE,

        /** The printer refused the camera port: usually LAN live view is turned off. */
        REFUSED,

        /** The printer answered but offers no usable stream. */
        NOT_AVAILABLE,

        /** The printer is serving too many viewers or is not ready. */
        BUSY,

        /** The printer stopped answering. */
        TIMEOUT,

        /** The stream ended (the printer closed it, or the connection dropped). */
        STREAM_ENDED,

        /** The printer sent something this client cannot use. */
        PROTOCOL,
    }

    /** False when retrying cannot help until the user changes something (the code or the printer). */
    val isRetryable: Boolean get() = reason != Reason.PRINTER_IDENTITY && reason != Reason.WRONG_ACCESS_CODE
}

/**
 * Receives a camera session's events. Every call arrives on the client's own
 * reader thread, in order, and must return quickly: a slow listener stalls the
 * stream. No calls follow [RtspCameraClient.close] except, at most, one that was
 * already running when close() was called.
 */
interface CameraListener {
    fun onStateChanged(state: CameraState) {}

    /** The parameter sets are known (from the SDP or in-band), or they changed. Always arrives before the access units that use them. */
    fun onFormat(format: VideoFormat) {}

    fun onAccessUnit(unit: AccessUnit) {}

    /** The camera answered PAUSE with a refusal, so it keeps streaming while paused (see RtspCameraClient.setPlaying). */
    fun onPauseRefused() {}

    /** The session failed or ended on its own; [CameraState.ENDED] follows. */
    fun onError(error: CameraException) {}

    /**
     * One line for the camera log: each step of the connection and how long it took, the video's
     * details, the data rate, losses and silences, and exactly where and why it failed. Never holds
     * a password or an Authorization header. Called on the client's threads.
     */
    fun onLog(line: String) {}
}
