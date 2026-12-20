package dev.skye.orcahandy.app.ui

import dev.skye.orcahandy.core.log.OrcaLog
import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.Surface
import dev.skye.orcahandy.app.media.ClipRecorder
import dev.skye.orcahandy.core.camera.CameraKind
import dev.skye.orcahandy.core.camera.CameraUrl
import dev.skye.orcahandy.core.camera.CustomCamera
import dev.skye.orcahandy.core.camera.HttpCameraClient
import dev.skye.orcahandy.core.camera.MjpegStream
import dev.skye.orcahandy.core.lan.camera.CameraException
import dev.skye.orcahandy.core.lan.camera.DigestAuth
import java.util.concurrent.atomic.AtomicBoolean

/** One way of putting a camera's pictures on a surface; the camera view runs at most one at a time. */
internal interface Playback {
    fun start()

    /** Stops in the background, then calls [onStopped] on some thread. */
    fun stop(onStopped: () -> Unit)

    /** Clips only exist for H.264 streams; the others ignore this. */
    fun attach(recorder: ClipRecorder?) = Unit

    /**
     * Pauses (false) or plays again (true) a camera kept ready off screen. Only RTSP sessions
     * pause; the camera view never keeps the others running while they are not shown.
     */
    fun setPlaying(playing: Boolean) = Unit

    /** Hands over [texture] to release once the playback is gone; false when it is gone already. */
    fun releaseTextureWhenDone(texture: SurfaceTexture): Boolean

    /** It failed (a stall, no answer): its connection must not be kept for the next viewer. */
    fun markBroken() = Unit

    /** When it last handed a picture to its surface (uptime ms), 0 if it can't tell: a view that shows none is broken. */
    val lastDrawnAt: Long get() = 0L
}

/** Plain words for a failed RTSP or RTSPS camera of the user's own (the client's own words talk about the printer). */
internal fun customCameraMessage(error: CameraException): String = when (error.reason) {
    CameraException.Reason.WRONG_ACCESS_CODE -> "Wrong user name or password."
    CameraException.Reason.UNREACHABLE -> "Can't reach the camera. Check the address and Wi-Fi."
    CameraException.Reason.REFUSED -> "The camera refused the connection. Check the port."
    CameraException.Reason.NOT_AVAILABLE -> "No H.264 video there. Check the path."
    CameraException.Reason.BUSY -> "The camera is busy. Try again in a moment."
    CameraException.Reason.TIMEOUT -> "The camera did not answer in time."
    CameraException.Reason.STREAM_ENDED -> "The camera stream stopped."
    CameraException.Reason.PRINTER_IDENTITY, CameraException.Reason.PROTOCOL ->
        "Can't read the stream. For rtsps://, accept its certificate."
}

/** Owns the end of a playback's surface: released when the work is done, and the texture too if the view gave it up meanwhile. */
internal class SurfaceHandoff(private val surface: Surface) {
    private val lock = Any()
    private var finished = false
    private var texture: SurfaceTexture? = null

    fun finish() {
        runCatching { surface.release() }
        val pending = synchronized(lock) {
            finished = true
            texture.also { texture = null }
        }
        pending?.release()
    }

    fun adopt(candidate: SurfaceTexture): Boolean = synchronized(lock) {
        if (finished) {
            false
        } else {
            texture = candidate
            true
        }
    }
}

/**
 * MJPEG streams and snapshot addresses: decodes each JPEG and draws it on the
 * surface, fitted inside it. A snapshot address is fetched every second and a
 * half; an MJPEG stream draws pictures as they arrive. No recording.
 */
internal class StillPlayback(
    private val camera: CustomCamera,
    private val surface: Surface,
    private val onVideoSize: (Playback, Float) -> Unit,
    private val onFailure: (Playback, String) -> Unit,
) : Playback {
    private val main = Handler(Looper.getMainLooper())
    private val stopped = AtomicBoolean(false)
    private val client = HttpCameraClient(camera)
    private val handoff = SurfaceHandoff(surface)
    private val worker = Thread({ run() }, "camera-still").apply { isDaemon = true }
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private var reportedRatio = 0f

    override fun start() = worker.start()

    override fun stop(onStopped: () -> Unit) {
        if (!stopped.compareAndSet(false, true)) return
        Thread({
            client.abort()
            worker.join(STOP_WAIT_MS)
            onStopped()
        }, "camera-still-stop").apply { isDaemon = true }.start()
    }

    override fun releaseTextureWhenDone(texture: SurfaceTexture): Boolean = handoff.adopt(texture)

    private fun run() {
        try {
            if (camera.kind == CameraKind.SNAPSHOT) snapshots() else stream()
        } catch (error: Exception) {
            if (!stopped.get()) {
                OrcaLog.failed("OrcaCamera", "[${camera.name.take(24)}] ${camera.kind.name.lowercase()} camera stream", error)
                fail(HttpCameraClient.describe(error))
            }
        } finally {
            handoff.finish()
        }
    }

    private fun snapshots() {
        var failures = 0
        while (!stopped.get()) {
            val started = System.nanoTime()
            try {
                draw(client.snapshot())
                failures = 0
            } catch (error: CameraException) {
                // A wrong password will not get better; a hiccup might.
                OrcaLog.w("OrcaCamera", "[${camera.name.take(24)}] snapshot failed (try $failures): ${error.message} (${error.reason})")
                if (error.reason == CameraException.Reason.WRONG_ACCESS_CODE || ++failures >= MAX_FAILURES) throw error
            }
            val wait = SNAPSHOT_INTERVAL_MS - (System.nanoTime() - started) / 1_000_000
            var slept = 0L
            while (slept < wait && !stopped.get()) {
                Thread.sleep(SLEEP_STEP_MS)
                slept += SLEEP_STEP_MS
            }
        }
    }

    private fun stream() {
        client.get().use { response ->
            if (response.header("content-type").orEmpty().lowercase().startsWith("image/")) {
                throw CameraException("One picture at a time here. Use the Snapshot type.", CameraException.Reason.PROTOCOL)
            }
            val reader = MjpegStream(response.body, boundaryHint = MjpegStream.boundaryFrom(response.header("content-type")))
            while (!stopped.get()) {
                val frame = reader.nextFrame() ?: throw CameraException("The camera stream stopped.", CameraException.Reason.STREAM_ENDED)
                draw(frame)
            }
        }
    }

    private fun draw(jpeg: ByteArray) {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw CameraException("Can't read the camera's picture.", CameraException.Reason.PROTOCOL)
        }
        var sample = 1
        while (bounds.outWidth / sample > MAX_SIDE || bounds.outHeight / sample > MAX_SIDE) sample *= 2
        val bitmap = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return
        try {
            val ratio = bitmap.width.toFloat() / bitmap.height
            if (ratio != reportedRatio) {
                reportedRatio = ratio
                main.post { if (!stopped.get()) onVideoSize(this, ratio) }
            }
            val canvas = try {
                surface.lockCanvas(null)
            } catch (gone: Exception) {
                return
            }
            try {
                canvas.drawColor(Color.BLACK)
                val scale = minOf(canvas.width.toFloat() / bitmap.width, canvas.height.toFloat() / bitmap.height)
                val w = bitmap.width * scale
                val h = bitmap.height * scale
                val left = (canvas.width - w) / 2f
                val top = (canvas.height - h) / 2f
                canvas.drawBitmap(bitmap, null, RectF(left, top, left + w, top + h), paint)
            } finally {
                surface.unlockCanvasAndPost(canvas)
            }
        } finally {
            bitmap.recycle()
        }
    }

    private fun fail(error: CameraException) {
        main.post { if (!stopped.get()) onFailure(this, error.message ?: "The camera stopped.") }
    }

    private companion object {
        const val SNAPSHOT_INTERVAL_MS = 1_500L
        const val SLEEP_STEP_MS = 100L
        const val MAX_FAILURES = 3
        const val MAX_SIDE = 2048
        const val STOP_WAIT_MS = 3_000L
    }
}

/** HLS (.m3u8) through the phone's own media player. Sound is off. Sign-in is Basic only. No recording. */
internal class HlsPlayback(
    private val camera: CustomCamera,
    private val context: Context,
    private val surface: Surface,
    private val onVideoSize: (Playback, Float) -> Unit,
    private val onFailure: (Playback, String) -> Unit,
) : Playback {
    private val stopped = AtomicBoolean(false)
    private val handoff = SurfaceHandoff(surface)
    private val address = (CameraUrl.parse(camera.url, CameraKind.HLS) as? CameraUrl.Result.Ok)?.url
        ?: throw IllegalArgumentException("not a usable camera address")
    private var player: MediaPlayer? = null

    /** Main thread, like the controller that calls it. */
    override fun start() {
        val user = camera.username.ifEmpty { address.username.orEmpty() }
        val password = if (camera.username.isNotEmpty()) camera.password else address.password ?: camera.password
        val headers = HashMap<String, String>()
        headers["User-Agent"] = "OrcaHandy"
        if (user.isNotEmpty()) headers["Authorization"] = DigestAuth.basic(user, password)
        val next = MediaPlayer()
        player = next
        try {
            next.setSurface(surface)
            next.setVolume(0f, 0f)
            next.setOnVideoSizeChangedListener { _, w, h -> if (w > 0 && h > 0 && !stopped.get()) onVideoSize(this, w.toFloat() / h) }
            next.setOnPreparedListener { if (!stopped.get()) it.start() }
            next.setOnErrorListener { _, what, extra ->
                if (!stopped.get()) OrcaLog.w("OrcaCamera", "[${camera.name.take(24)}] HLS player error $what/$extra")
                if (!stopped.get()) onFailure(this, "Can't play that HLS stream. Check the address and sign-in.")
                true
            }
            next.setDataSource(context, Uri.parse(address.withoutUserInfo()), headers)
            next.prepareAsync()
        } catch (error: Exception) {
            OrcaLog.failed("OrcaCamera", "[${camera.name.take(24)}] opening an HLS stream", error)
            onFailure(this, "Can't open that HLS stream.")
        }
    }

    override fun stop(onStopped: () -> Unit) {
        if (!stopped.compareAndSet(false, true)) return
        Thread({
            player?.let { runCatching { it.release() } }
            player = null
            handoff.finish()
            onStopped()
        }, "camera-hls-stop").apply { isDaemon = true }.start()
    }

    override fun releaseTextureWhenDone(texture: SurfaceTexture): Boolean = handoff.adopt(texture)
}
