package dev.skye.orcahandy.app.media

import dev.skye.orcahandy.core.log.OrcaLog
import dev.skye.orcahandy.app.ui.logName
import dev.skye.orcahandy.app.ui.newRtspClient
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import dev.skye.orcahandy.core.lan.LanPrinterConfig
import dev.skye.orcahandy.core.lan.camera.AccessUnit
import dev.skye.orcahandy.core.lan.camera.CameraException
import dev.skye.orcahandy.core.lan.camera.CameraListener
import dev.skye.orcahandy.core.lan.camera.RtspCameraClient
import dev.skye.orcahandy.core.lan.camera.VideoFormat
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * One picture from the printer's camera, as a JPEG: connect, wait for a
 * keyframe, decode it, disconnect. Used by OrcaHandy's own timelapses, which
 * take a picture now and then rather than keeping the stream open for hours.
 * Blocking: call it off the main thread.
 */
object FrameGrabber {
    /** The camera log's tag (as the live view's). */
    private const val LOG_TAG = "OrcaCamera"

    fun grabJpeg(config: LanPrinterConfig, quality: Int = 88, timeoutMs: Long = 15_000): ByteArray? =
        // With the live view on screen, its picture (CameraShare); otherwise the app's one connection to the camera.
        CameraShare.grab(config.serial.uppercase()) {
            grabShared(dev.skye.orcahandy.app.ui.CameraSource.Local(config), quality, timeoutMs)
        }

    /**
     * One picture through the app's one connection to [source] (CameraPool): at once when it is
     * open (it keeps the pictures since the last keyframe), otherwise once it connects. Never a
     * second connection: closing one stops the printer's stream to every viewer.
     */
    internal fun grabShared(source: dev.skye.orcahandy.app.ui.CameraSource, quality: Int = 88, timeoutMs: Long = 15_000): ByteArray? {
        val result = LinkedBlockingQueue<Any>(1)
        val listener = Decoder(quality) { result.offer(it) }
        val lease = dev.skye.orcahandy.app.ui.CameraPool.lease(source, listener) { next ->
            source.newRtspClient(next) ?: throw IllegalArgumentException("not an RTSP camera")
        }
        val began = android.os.SystemClock.uptimeMillis()
        var outcome: Any? = null
        return try {
            lease.begin()
            outcome = result.poll(timeoutMs, TimeUnit.MILLISECONDS)
            val took = android.os.SystemClock.uptimeMillis() - began
            OrcaLog.i(
                LOG_TAG,
                "[picture grab, ${source.logName}] " + when (val got = outcome) {
                    is ByteArray -> "picture of ${got.size} bytes in $took ms (shared connection)"
                    null -> "no picture within $timeoutMs ms"
                    is Throwable -> "failed after $took ms: ${got.javaClass.simpleName}: ${got.message}"
                    else -> "ended after $took ms without a picture"
                },
            )
            outcome as? ByteArray
        } finally {
            lease.release(reusable = outcome is ByteArray)
            listener.release()
        }
    }

    /** The same for any RTSP camera: [newClient] builds the client around the listener it is given. */
    fun grabJpeg(newClient: (CameraListener) -> RtspCameraClient, quality: Int = 88, timeoutMs: Long = 15_000): ByteArray? {
        val result = LinkedBlockingQueue<Any>(1)
        val listener = Decoder(quality) { result.offer(it) }
        val client = newClient(listener)
        val began = android.os.SystemClock.uptimeMillis()
        return try {
            client.start()
            val outcome = result.poll(timeoutMs, TimeUnit.MILLISECONDS)
            val took = android.os.SystemClock.uptimeMillis() - began
            OrcaLog.i(
                LOG_TAG,
                "[picture grab] " + when (outcome) {
                    is ByteArray -> "picture of ${outcome.size} bytes in $took ms"
                    null -> "no picture within $timeoutMs ms"
                    is Throwable -> "failed after $took ms: ${outcome.javaClass.simpleName}: ${outcome.message}"
                    else -> "ended after $took ms without a picture"
                },
            )
            outcome as? ByteArray
        } finally {
            runCatching { client.close() }
            listener.release()
        }
    }

    /** Runs on the camera client's thread: feeds pictures to a decoder until one comes out. */
    private class Decoder(private val quality: Int, private val done: (Any) -> Unit) : CameraListener {
        private var codec: MediaCodec? = null
        private var started = false
        private var finished = false
        private val info = MediaCodec.BufferInfo()

        override fun onLog(line: String) {
            OrcaLog.i(LOG_TAG, "[picture grab] $line")
        }

        override fun onFormat(format: VideoFormat) {
            if (codec != null || finished) return
            codec = runCatching { createDecoder(format) }.getOrElse { error ->
                finish(error)
                null
            }
        }

        override fun onAccessUnit(unit: AccessUnit) {
            val decoder = codec ?: return
            if (finished) return
            if (!started && !unit.isKeyFrame) return
            started = true
            try {
                val index = decoder.dequeueInputBuffer(INPUT_TIMEOUT_US)
                if (index >= 0) {
                    val buffer = decoder.getInputBuffer(index) ?: return
                    if (unit.data.size > buffer.capacity()) return
                    buffer.clear()
                    buffer.put(unit.data)
                    decoder.queueInputBuffer(index, 0, unit.data.size, unit.presentationTimeUs, 0)
                }
                drain(decoder)
            } catch (error: Exception) {
                finish(error)
            }
        }

        override fun onError(error: CameraException) = finish(error)

        private fun drain(decoder: MediaCodec) {
            while (!finished) {
                val index = decoder.dequeueOutputBuffer(info, OUTPUT_TIMEOUT_US)
                if (index < 0) return
                val image = decoder.getOutputImage(index)
                val jpeg = image?.use { toJpeg(it) }
                decoder.releaseOutputBuffer(index, false)
                if (jpeg != null) finish(jpeg)
            }
        }

        private fun toJpeg(image: Image): ByteArray? {
            if (image.format != ImageFormat.YUV_420_888) return null
            val crop = image.cropRect
            val nv21 = nv21(image)
            val out = ByteArrayOutputStream()
            val ok = YuvImage(nv21, ImageFormat.NV21, image.width, image.height, null)
                .compressToJpeg(Rect(crop.left, crop.top, crop.right, crop.bottom), quality, out)
            return out.toByteArray().takeIf { ok }
        }

        private fun finish(outcome: Any) {
            if (finished) return
            finished = true
            done(outcome)
        }

        fun release() {
            finished = true
            codec?.let { decoder ->
                runCatching { decoder.stop() }
                runCatching { decoder.release() }
            }
            codec = null
        }

    }

    /** An H.264 decoder for [format] whose pictures come back as images (no surface). */
    private fun createDecoder(format: VideoFormat): MediaCodec {
        val mediaFormat = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, format.width ?: 1920, format.height ?: 1080).apply {
            setByteBuffer("csd-0", ByteBuffer.wrap(format.csd0()))
            setByteBuffer("csd-1", ByteBuffer.wrap(format.csd1()))
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 2 * 1024 * 1024)
        }
        val decoder = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        try {
            decoder.configure(mediaFormat, null, null, 0) // no surface: pictures come back as images
            decoder.start()
            return decoder
        } catch (error: Exception) {
            decoder.release()
            throw error
        }
    }

    /** YUV_420_888 (any strides) to NV21, which YuvImage can compress. */
    private fun nv21(image: Image): ByteArray {
        val width = image.width
        val height = image.height
        val out = ByteArray(width * height * 3 / 2)
        val (yPlane, uPlane, vPlane) = image.planes
        var position = 0
        // The brightness a row at a time when its pixels are side by side (they are on the phones seen): a timelapse picture
        // copies a frame each time a better one comes, and two million single reads made that slow.
        val yBuffer = yPlane.buffer.duplicate()
        if (yPlane.pixelStride == 1) {
            for (row in 0 until height) {
                yBuffer.position(row * yPlane.rowStride)
                yBuffer.get(out, position, width)
                position += width
            }
        } else {
            for (row in 0 until height) {
                val start = row * yPlane.rowStride
                for (column in 0 until width) out[position++] = yBuffer.get(start + column * yPlane.pixelStride)
            }
        }
        val uBuffer = uPlane.buffer
        val vBuffer = vPlane.buffer
        for (row in 0 until height / 2) {
            for (column in 0 until width / 2) {
                out[position++] = vBuffer.get(row * vPlane.rowStride + column * vPlane.pixelStride)
                out[position++] = uBuffer.get(row * uPlane.rowStride + column * uPlane.pixelStride)
            }
        }
        return out
    }

    private const val INPUT_TIMEOUT_US = 50_000L
    private const val OUTPUT_TIMEOUT_US = 20_000L
}
