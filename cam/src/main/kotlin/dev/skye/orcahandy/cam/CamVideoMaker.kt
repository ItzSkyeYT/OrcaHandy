package dev.skye.orcahandy.cam

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Paint
import android.graphics.Rect
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.MediaMuxer
import android.util.Log
import java.io.File

/**
 * Makes a timelapse's video on the Cam ([dev.skye.orcahandy.camcore.CamTimelapseStore]): each picture is
 * drawn onto the phone's H.264 encoder, one per frame (30 a second, fewer for a short print). Up to 4K when the encoder takes it
 * (the pictures are the camera's best, at full quality), else 1080p. OrcaHandy's own timelapses use
 * the same method (its TimelapseEncoder). Blocking: call it off the main thread.
 */
internal object CamVideoMaker {
    /** [rotation]: degrees clockwise to turn the pictures upright, how the phone sits in its mount ([CamTilt]). */
    fun make(frames: List<File>, output: File, framesPerSecond: Int = 30, rotation: Int = CamTilt.rotation): Boolean {
        if (frames.size < 2) return false
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(frames.first().path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return false
        // A quarter turn makes the video stand up: its width and height swap.
        val quarter = rotation % 180 != 0
        // The largest size the encoder says it takes first; a smaller one when it still refuses (the encoder
        // Android hands out may not be the one asked about), so a print's pictures are never thrown away.
        for ((width, height) in if (quarter) sizes(bounds.outHeight, bounds.outWidth) else sizes(bounds.outWidth, bounds.outHeight)) {
            if (encode(frames, output, framesPerSecond, bounds, width, height, rotation)) return true
            Log.w(TAG, "timelapse video: ${width}x$height refused, trying smaller")
        }
        return false
    }

    private fun encode(frames: List<File>, output: File, framesPerSecond: Int, bounds: BitmapFactory.Options, width: Int, height: Int, rotation: Int): Boolean {
        val bitRate = (width.toLong() * height * framesPerSecond * BITS_PER_PIXEL).toInt().coerceIn(MIN_BIT_RATE, MAX_BIT_RATE)
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, bitRate)
            setInteger(MediaFormat.KEY_FRAME_RATE, framesPerSecond)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            // No B-frames: frames come out in the order they go in, so their times can be set here.
            setInteger("max-bframes", 0)
        }
        Log.i(TAG, "timelapse video: ${frames.size} pictures of ${bounds.outWidth}x${bounds.outHeight}, at ${width}x$height, ${bitRate / 1000} kbit/s" + (if (rotation != 0) ", turned $rotation°" else ""))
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
            // The picture drawn at its own shape, then turned into the video's frame.
            val quarter = rotation % 180 != 0
            val drawWidth = if (quarter) height else width
            val drawHeight = if (quarter) width else height
            val target = Rect(0, 0, drawWidth, drawHeight)
            val decode = BitmapFactory.Options().apply {
                // Decode no bigger than needed: a quarter of the memory when the pictures are twice the video.
                var sample = 1
                while (bounds.outWidth / (sample * 2) >= drawWidth && bounds.outHeight / (sample * 2) >= drawHeight) sample *= 2
                inSampleSize = sample
            }
            for (frame in frames) {
                val picture: Bitmap = BitmapFactory.decodeFile(frame.path, decode) ?: continue
                val canvas = input.lockHardwareCanvas()
                try {
                    canvas.save()
                    when (rotation) {
                        90 -> { canvas.translate(width.toFloat(), 0f); canvas.rotate(90f) }
                        180 -> canvas.rotate(180f, width / 2f, height / 2f)
                        270 -> { canvas.translate(0f, height.toFloat()); canvas.rotate(270f) }
                    }
                    canvas.drawBitmap(picture, null, target, paint)
                    canvas.restore()
                } finally {
                    input.unlockCanvasAndPost(canvas)
                    picture.recycle()
                }
                drain(encoder, state, endOfStream = false)
            }
            encoder.signalEndOfInputStream()
            drain(encoder, state, endOfStream = true)
            input.release()
            return state.written > 0
        } catch (error: Exception) {
            Log.w(TAG, "timelapse video not made", error)
            output.delete()
            return false
        } finally {
            runCatching { encoder.stop() }
            runCatching { encoder.release() }
            runCatching { muxer?.stop() }
            runCatching { muxer?.release() }
        }
    }

    /** The pictures' shape, no bigger than they are: 4K at most, then smaller, largest first (even sizes). */
    private fun sizes(pictureWidth: Int, pictureHeight: Int): List<Pair<Int, Int>> {
        val capabilities = runCatching {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
                .firstOrNull { it.isEncoder && MediaFormat.MIMETYPE_VIDEO_AVC in it.supportedTypes.map(String::lowercase) }
                ?.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC)?.videoCapabilities
        }.getOrNull()
        val all = listOf(3840 to 2160, 2560 to 1440, 1920 to 1080, 1280 to 720).map { (maxWidth, maxHeight) ->
            val landscape = pictureWidth >= pictureHeight
            val (boundW, boundH) = if (landscape) maxWidth to maxHeight else maxHeight to maxWidth
            val scale = minOf(1f, boundW / pictureWidth.toFloat(), boundH / pictureHeight.toFloat())
            ((pictureWidth * scale).toInt() and 1.inv()) to ((pictureHeight * scale).toInt() and 1.inv())
        }.distinct()
        val supported = all.filter { (w, h) -> capabilities == null || runCatching { capabilities.isSizeSupported(w, h) }.getOrDefault(false) }
        // The smallest is always tried last, even when no encoder said yes to it.
        return (supported + all.last()).distinct()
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

    private const val TAG = "CamTimelapse"
    private const val BITS_PER_PIXEL = 0.07
    private const val MIN_BIT_RATE = 6_000_000
    private const val MAX_BIT_RATE = 24_000_000
    private const val DRAIN_TIMEOUT_US = 10_000L
    private const val MAX_IDLE_TRIES = 300
}
