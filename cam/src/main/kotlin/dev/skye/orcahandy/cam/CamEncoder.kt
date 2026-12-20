package dev.skye.orcahandy.cam

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Bundle
import android.util.Log
import android.view.Surface
import java.io.Closeable

/**
 * The H.264 encoder: the camera draws into [surface], the encoder hands each picture, in Annex B,
 * to [onPicture], and its parameter sets to [onFormat] (before the first picture and whenever they
 * change). One keyframe a second, so a new viewer waits at most that long.
 */
internal class CamEncoder(
    val width: Int,
    val height: Int,
    fps: Int,
    bitrate: Int,
    private val onFormat: (sps: ByteArray, pps: ByteArray) -> Unit,
    private val onPicture: (annexB: ByteArray, presentationTimeUs: Long, keyFrame: Boolean) -> Unit,
) : Closeable {
    private val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
    val surface: Surface

    @Volatile private var running = true
    private val thread: Thread

    /** System.nanoTime() of the last picture out, or 0 before the first. */
    @Volatile var lastPictureAt = 0L
        private set

    init {
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            // A still printer gives the encoder nothing new: repeat the last picture so viewers keep getting frames.
            setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 200_000L)
            // A live camera: each picture out as soon as it's encoded (no frames held back for look-ahead,
            // no B-frames to reorder), at realtime priority. Hints: an encoder that can't do one ignores it.
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) setInteger(MediaFormat.KEY_LATENCY, 1)
            setInteger(MediaFormat.KEY_PRIORITY, 0)
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
        }
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        surface = codec.createInputSurface()
        codec.start()
        thread = Thread(::drain, "cam-encoder").apply { start() }
    }

    /** A keyframe now (a viewer joined, or the lens changed). */
    fun requestKeyFrame() {
        runCatching { codec.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) }) }
    }

    /** A lower or higher bitrate, on the fly (the phone got hot, or the network slow). */
    fun setBitrate(bitrate: Int) {
        runCatching { codec.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, bitrate) }) }
    }

    private fun drain() {
        val info = MediaCodec.BufferInfo()
        while (running) {
            val index = try {
                codec.dequeueOutputBuffer(info, 100_000)
            } catch (stopped: IllegalStateException) {
                break
            }
            if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                val format = codec.outputFormat
                val sps = format.getByteBuffer("csd-0")?.let { buffer -> ByteArray(buffer.remaining()).also { buffer.get(it) } }
                val pps = format.getByteBuffer("csd-1")?.let { buffer -> ByteArray(buffer.remaining()).also { buffer.get(it) } }
                if (sps != null && pps != null) parameterSets(annexBNals(sps) + annexBNals(pps))
                continue
            }
            if (index < 0) continue
            val buffer = codec.getOutputBuffer(index)
            if (buffer == null || info.size == 0) {
                codec.releaseOutputBuffer(index, false)
                continue
            }
            val bytes = ByteArray(info.size)
            buffer.position(info.offset)
            buffer.get(bytes)
            codec.releaseOutputBuffer(index, false)
            if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) {
                parameterSets(annexBNals(bytes))
            } else {
                lastPictureAt = System.nanoTime()
                try {
                    onPicture(bytes, info.presentationTimeUs, info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0)
                } catch (error: Exception) {
                    Log.w(TAG, "a picture could not be sent", error)
                }
            }
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
        }
    }

    private fun parameterSets(nals: List<ByteArray>) {
        val sps = nals.firstOrNull { nalType(it) == 7 } ?: return
        val pps = nals.firstOrNull { nalType(it) == 8 } ?: return
        onFormat(sps, pps)
    }

    override fun close() {
        running = false
        thread.join(1_000)
        runCatching { codec.stop() }
        runCatching { codec.release() }
        runCatching { surface.release() }
    }

    private companion object {
        const val TAG = "CamEncoder"
    }
}
