package dev.skye.orcahandy.app.media

import dev.skye.orcahandy.core.log.OrcaLog
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Paint
import android.graphics.Rect
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File

/**
 * Turns a timelapse's pictures into an MP4 with the phone's hardware encoder:
 * each JPEG is drawn onto the encoder's input surface, one picture per frame.
 * Blocking: call it off the main thread.
 */
object TimelapseEncoder {
    fun encode(frames: List<File>, output: File, framesPerSecond: Int = 30): Boolean {
        if (frames.size < 2) return false
        val first = BitmapFactory.decodeFile(frames.first().path) ?: run {
            OrcaLog.e("OrcaTimelapse", "encoding: the first picture can't be read")
            return false
        }
        // Encoders want even sizes; 1080p is plenty for a timelapse.
        val scale = minOf(1f, MAX_WIDTH / first.width.toFloat(), MAX_HEIGHT / first.height.toFloat())
        val width = (first.width * scale).toInt() and 1.inv()
        val height = (first.height * scale).toInt() and 1.inv()
        first.recycle()

        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, BIT_RATE)
            setInteger(MediaFormat.KEY_FRAME_RATE, framesPerSecond)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            // No B-frames: frames come out in the order they go in, so their times can be set here.
            setInteger("max-bframes", 0)
        }
        val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        var muxer: MediaMuxer? = null
        try {
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            val input = encoder.createInputSurface()
            encoder.start()
            output.parentFile?.mkdirs()
            muxer = MediaMuxer(output.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val state = MuxState(muxer, framesPerSecond)
            val paint = Paint(Paint.FILTER_BITMAP_FLAG)
            val target = Rect(0, 0, width, height)
            for (frame in frames) {
                val picture: Bitmap = BitmapFactory.decodeFile(frame.path) ?: continue
                val canvas = input.lockHardwareCanvas()
                try {
                    canvas.drawBitmap(picture, null, target, paint)
                } finally {
                    input.unlockCanvasAndPost(canvas)
                    picture.recycle()
                }
                drain(encoder, state, endOfStream = false)
            }
            encoder.signalEndOfInputStream()
            drain(encoder, state, endOfStream = true)
            input.release()
            if (state.written <= 0) OrcaLog.e("OrcaTimelapse", "encoding: the encoder wrote no frames (${frames.size} pictures, ${width}x$height)")
            return state.written > 0
        } catch (error: Exception) {
            OrcaLog.failed("OrcaTimelapse", "encoding ${frames.size} pictures at ${width}x$height", error, OrcaLog.Level.ERROR)
            output.delete()
            return false
        } finally {
            runCatching { encoder.stop() }
            runCatching { encoder.release() }
            runCatching { muxer?.stop() }
            runCatching { muxer?.release() }
        }
    }

    private class MuxState(val muxer: MediaMuxer, val framesPerSecond: Int) {
        var track = -1
        var written = 0
    }

    private fun drain(encoder: MediaCodec, state: MuxState, endOfStream: Boolean) {
        val info = MediaCodec.BufferInfo()
        var idleTries = 0
        while (true) {
            val index = encoder.dequeueOutputBuffer(info, DRAIN_TIMEOUT_US)
            when {
                index == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    // Not at the end yet: come back after the next picture.
                    if (!endOfStream || ++idleTries > MAX_IDLE_TRIES) return
                }
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    state.track = state.muxer.addTrack(encoder.outputFormat)
                    state.muxer.start()
                }
                index >= 0 -> {
                    val data = encoder.getOutputBuffer(index)
                    val config = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                    if (data != null && info.size > 0 && !config && state.track >= 0) {
                        // Even spacing whatever the wall clock did while drawing.
                        info.presentationTimeUs = state.written * 1_000_000L / state.framesPerSecond
                        state.muxer.writeSampleData(state.track, data, info)
                        state.written++
                    }
                    encoder.releaseOutputBuffer(index, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                }
            }
        }
    }

    private const val MAX_WIDTH = 1920f
    private const val MAX_HEIGHT = 1080f
    private const val BIT_RATE = 8_000_000
    private const val DRAIN_TIMEOUT_US = 10_000L
    private const val MAX_IDLE_TRIES = 300
}
