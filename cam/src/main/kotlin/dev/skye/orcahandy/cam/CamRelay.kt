package dev.skye.orcahandy.cam

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Build
import android.util.Log
import android.view.Surface
import dev.skye.orcahandy.core.lan.camera.AccessUnit
import dev.skye.orcahandy.core.lan.camera.VideoFormat
import java.io.Closeable
import java.nio.ByteBuffer
import org.webrtc.CapturerObserver
import org.webrtc.EglBase
import org.webrtc.SurfaceTextureHelper

/**
 * Option 2 ("the Cam relays the printer's camera"), its video half: H.264 from another
 * camera on the home network (the printer's own, read by an RTSP client) decoded on this phone and handed
 * to the Cam's internet link as its pictures, in place of the phone's own camera.
 *
 * [CamPrinterRelay] runs it: OrcaHandy's printer camera client hands over the stream's [VideoFormat],
 * then whole access units ([feed]); the decoder draws into a SurfaceTexture that WebRTC reads
 * ([SurfaceTextureHelper]), so the pictures never pass through the CPU.
 */
internal class CamRelay(
    egl: EglBase.Context,
    /** The relay's video source (CamRemote's printer track), which takes these pictures as if from a camera. */
    private val observer: CapturerObserver,
    format: VideoFormat,
    /** The first picture went to WebRTC (on the SurfaceTexture's thread). */
    private val onFirstPicture: () -> Unit = {},
) : Closeable {
    private val helper: SurfaceTextureHelper = SurfaceTextureHelper.create("cam-relay", egl)
    private val surface: Surface
    private val decoder: MediaCodec
    @Volatile private var closed = false
    private var sawKeyFrame = false

    /** Pictures decoded and handed on, and access units dropped (decoder busy, or before a keyframe). */
    @Volatile var decoded = 0L
        private set
    @Volatile var dropped = 0L
        private set

    @Volatile private var pictures = 0L

    init {
        val width = format.width ?: FALLBACK_WIDTH
        val height = format.height ?: FALLBACK_HEIGHT
        helper.setTextureSize(width, height)
        surface = Surface(helper.surfaceTexture)
        helper.startListening { frame ->
            if (closed) return@startListening
            observer.onFrameCaptured(frame)
            if (pictures++ == 0L) runCatching(onFirstPicture)
        }
        val mediaFormat = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setByteBuffer("csd-0", ByteBuffer.wrap(format.csd0()))
            setByteBuffer("csd-1", ByteBuffer.wrap(format.csd1()))
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, MAX_INPUT_BYTES)
        }
        decoder = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        // A live relay: each picture out as soon as it's decoded, where the decoder can (as OrcaHandy's own view).
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            decoder.codecInfo.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC).isFeatureSupported(MediaCodecInfo.CodecCapabilities.FEATURE_LowLatency)
        ) {
            mediaFormat.setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
        }
        decoder.configure(mediaFormat, surface, null, 0)
        decoder.start()
    }

    /**
     * One access unit (Annex B, start codes included). Never blocks for long: when the decoder has no room,
     * the unit is dropped and pictures resume at the next keyframe, as the Cam's own viewers do.
     */
    fun feed(unit: AccessUnit) = feed(unit.data, unit.presentationTimeUs, unit.isKeyFrame)

    fun feed(annexB: ByteArray, presentationTimeUs: Long, keyFrame: Boolean) {
        if (closed) return
        if (!sawKeyFrame && !keyFrame) {
            dropped++
            return
        }
        try {
            val index = decoder.dequeueInputBuffer(INPUT_WAIT_US)
            if (index < 0) {
                dropped++
                sawKeyFrame = false // a gap breaks the pictures after it: wait for the next keyframe
                return
            }
            val input = decoder.getInputBuffer(index) ?: return
            input.clear()
            if (annexB.size > input.remaining()) {
                decoder.queueInputBuffer(index, 0, 0, presentationTimeUs, 0)
                dropped++
                sawKeyFrame = false
                return
            }
            input.put(annexB)
            decoder.queueInputBuffer(index, 0, annexB.size, presentationTimeUs, if (keyFrame) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
            if (keyFrame) sawKeyFrame = true
            drain()
        } catch (failure: IllegalStateException) {
            Log.w(TAG, "relay decoder: ${failure.javaClass.simpleName}")
        }
    }

    /** Every picture the decoder has ready goes to the SurfaceTexture, and so to WebRTC. */
    private fun drain() {
        val info = MediaCodec.BufferInfo()
        while (!closed) {
            val index = decoder.dequeueOutputBuffer(info, 0)
            if (index < 0) return
            decoder.releaseOutputBuffer(index, true)
            decoded++
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        runCatching { decoder.stop() }
        runCatching { decoder.release() }
        helper.stopListening()
        surface.release()
        helper.dispose()
    }

    private companion object {
        const val TAG = "CamRelay"
        const val INPUT_WAIT_US = 5_000L
        const val MAX_INPUT_BYTES = 2 * 1024 * 1024
        const val FALLBACK_WIDTH = 1920
        const val FALLBACK_HEIGHT = 1080
    }
}
