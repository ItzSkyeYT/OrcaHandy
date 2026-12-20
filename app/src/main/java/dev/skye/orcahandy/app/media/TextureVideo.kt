package dev.skye.orcahandy.app.media

import dev.skye.orcahandy.core.log.OrcaLog
import dev.skye.orcahandy.core.log.logFailure
import android.content.Context
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.net.Uri
import android.view.Surface
import android.view.TextureView
import kotlin.math.roundToInt

/**
 * One video, looping, as large as fits in its own shape. Android's VideoView draws on a surface of its own behind the window,
 * which is cut loose while it's scaled: zoomed in and let go, it went black. This one is a picture in the
 * window like any other, so it zooms, moves and shrinks with what it's in. It never asks for the sound: timelapses have
 * none, and asking stopped the music playing on the phone. Main thread only.
 */
class TextureVideo(context: Context) : TextureView(context), TextureView.SurfaceTextureListener {
    var onReady: (MediaPlayer) -> Unit = {}
    var onFailed: () -> Unit = {}

    private var player: MediaPlayer? = null
    private var surface: Surface? = null
    private var prepared = false
    private var videoWidth = 0
    private var videoHeight = 0

    init { surfaceTextureListener = this }

    fun open(uri: Uri) {
        stopPlayback()
        val player = MediaPlayer().also { player = it }
        player.setOnVideoSizeChangedListener { _, w, h ->
            if (w > 0 && h > 0 && (w != videoWidth || h != videoHeight)) { videoWidth = w; videoHeight = h; requestLayout() }
        }
        player.setOnPreparedListener {
            prepared = true
            it.isLooping = true
            onReady(it)
        }
        player.setOnErrorListener { _, what, extra ->
            OrcaLog.w("OrcaMedia", "video player error $what/$extra")
            prepared = false
            onFailed()
            true
        }
        try {
            player.setDataSource(context, uri)
            surface?.let(player::setSurface)
            player.prepareAsync()
        } catch (error: Exception) {
            OrcaLog.failed("OrcaMedia", "opening a video", error)
            post { onFailed() }
        }
    }

    val isPlaying: Boolean get() = prepared && player?.isPlaying == true
    /** In ms; 0 until it's known. */
    val duration: Int get() = if (prepared) player?.duration ?: 0 else 0
    val currentPosition: Int get() = if (prepared) player?.currentPosition ?: 0 else 0

    fun start() { if (prepared) player?.start() }
    fun pause() { if (prepared && player?.isPlaying == true) player?.pause() }

    fun seekTo(ms: Int) { if (prepared) player?.seekTo(ms) }

    fun stopPlayback() {
        prepared = false
        player?.release()
        player = null
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val w = MeasureSpec.getSize(widthSpec)
        val h = MeasureSpec.getSize(heightSpec)
        if (videoWidth == 0 || videoHeight == 0 || w == 0 || h == 0) return setMeasuredDimension(w, h)
        val scale = minOf(w.toFloat() / videoWidth, h.toFloat() / videoHeight)
        setMeasuredDimension((videoWidth * scale).roundToInt(), (videoHeight * scale).roundToInt())
    }

    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
        surface = Surface(texture)
        runCatching { player?.setSurface(surface) }.logFailure("OrcaMedia", "giving the video its surface")
    }

    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        runCatching { player?.setSurface(null) }
        surface?.release()
        surface = null
        return true
    }

    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = Unit
    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit
}
