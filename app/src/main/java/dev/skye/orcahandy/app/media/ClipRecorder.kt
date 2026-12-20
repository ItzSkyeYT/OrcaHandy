package dev.skye.orcahandy.app.media

import dev.skye.orcahandy.core.log.OrcaLog
import dev.skye.orcahandy.core.log.logFailure
import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaMuxer
import dev.skye.orcahandy.core.lan.camera.AccessUnit
import dev.skye.orcahandy.core.lan.camera.VideoFormat
import java.io.File
import java.nio.ByteBuffer

/**
 * Records the camera's H.264 stream into an MP4 exactly as it arrives (no
 * re-encoding, so no quality loss and almost no battery). Recording starts
 * at the next keyframe. Fed from the camera's network thread.
 */
class ClipRecorder(
    private val output: File,
    private val maxBytes: Long = MAX_CLIP_BYTES,
    /** Degrees the picture is turned on show (an OrcaHandy Cam upside down in its mount): players turn the clip too. */
    private val orientation: Int = 0,
) {
    private var muxer: MediaMuxer? = null
    private var track = -1
    private var startedAtUs = -1L
    private var lastUs = -1L
    private var written = 0L
    private var finished = false

    /** Seconds recorded so far (for the on-screen timer). */
    @Volatile var seconds: Long = 0
        private set

    /** True once the size cap was reached; the clip stops growing. */
    @Volatile var full: Boolean = false
        private set

    @Synchronized
    fun onFormat(format: VideoFormat) {
        if (muxer != null || finished) return
        val mediaFormat = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, format.width ?: 1920, format.height ?: 1080).apply {
            setByteBuffer("csd-0", ByteBuffer.wrap(format.csd0()))
            setByteBuffer("csd-1", ByteBuffer.wrap(format.csd1()))
        }
        output.parentFile?.mkdirs()
        val created = MediaMuxer(output.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        if (orientation % 90 == 0 && orientation != 0) created.setOrientationHint(orientation)
        track = created.addTrack(mediaFormat)
        muxer = created
        OrcaLog.i(TAG, "clip: recording starts at the next keyframe (${format.width ?: "?"}x${format.height ?: "?"})")
    }

    @Synchronized
    fun onAccessUnit(unit: AccessUnit) {
        val target = muxer ?: return
        if (finished || full) return
        if (startedAtUs < 0) {
            if (!unit.isKeyFrame) return // a clip must open on a whole picture
            target.start()
            startedAtUs = unit.presentationTimeUs
        }
        // MP4 wants rising timestamps from zero; the camera's may jump after a hiccup.
        val us = (unit.presentationTimeUs - startedAtUs).coerceAtLeast(lastUs + 1)
        lastUs = us
        val info = MediaCodec.BufferInfo().apply {
            set(0, unit.data.size, us, if (unit.isKeyFrame) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
        }
        target.writeSampleData(track, ByteBuffer.wrap(unit.data), info)
        written += unit.data.size
        seconds = us / 1_000_000
        if (written >= maxBytes && !full) {
            full = true
            OrcaLog.w(TAG, "clip: size cap reached after ${seconds} s ($written bytes), recording stops growing")
        }
    }

    /** Ends the file. Returns true when it holds at least one picture. */
    @Synchronized
    fun finish(): Boolean {
        if (finished) return false
        finished = true
        val target = muxer ?: return false
        val any = startedAtUs >= 0
        runCatching { if (any) target.stop() }.logFailure(TAG, "clip: closing the file")
        runCatching { target.release() }
        muxer = null
        if (!any) output.delete()
        OrcaLog.i(TAG, if (any) "clip: finished, $seconds s, $written bytes" else "clip: finished with no picture, file dropped")
        return any
    }

    private companion object {
        const val TAG = "OrcaMedia"

        /** About 25 minutes of the P2S's 1080p stream; a clip is not meant to be a whole print. */
        const val MAX_CLIP_BYTES = 1_500L * 1024 * 1024
    }
}
