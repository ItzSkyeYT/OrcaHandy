package dev.skye.orcahandy.app.ui

import dev.skye.orcahandy.core.log.logFailure
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Icon
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.foundation.background
import dev.skye.orcahandy.core.camera.LensAlignment
import dev.skye.orcahandy.core.camera.GrayImage
import android.graphics.Bitmap
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.geometry.Offset
import androidx.compose.runtime.withFrameNanos
import android.os.SystemClock
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.skye.orcahandy.core.camera.IpCameraControl
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Stopgap controls for the printer camera (an old phone running the "Android IP Camera" app):
 * lens, zoom, tap to focus and exposure, until OrcaHandy has its own camera app. Shown only for
 * a custom camera that answers the app's control address. Everything it sends goes off the
 * main thread, one request at a time.
 *
 * The zoom is the phone's own (the picture is scaled here, + and - glide in 0.2 s), and the view
 * is kept in the ultrawide's picture, so a lens switch keeps what you were looking at. To 1x,
 * if the main lens can't show all of the view, it first glides just far enough in; then the old
 * lens's last frame holds, frozen but still zoomable, and the new lens crossfades in over it on
 * its first frame. A lens's own button, pressed again, shows its whole picture.
 */
@Stable
class IpCameraController internal constructor(
    private val scope: CoroutineScope,
    /** Where the exposure, lens and focus spot are kept between visits (the exposure must stay). */
    private val prefs: android.content.SharedPreferences? = null,
) {
    private val sending = Mutex()
    private var control: CamControlPort? = null
    private var cameraId: String? = null

    /** The camera the controls are for, to look for them again ([lookAgain]). */
    private var source: CameraSource? = null
    private var lookingAgain: Job? = null
    private var lookedAgainAt = 0L
    private var exposureJob: Job? = null
    private var zoom: CameraZoom? = null
    private var handle: CameraHandle? = null
    private var pendingLens: IpCameraControl.Lens? = null

    /** Where the main lens sits in the ultrawide for this camera: the page's fit, then each switch's measurement. */
    private var main: LensFrame = FITTED_MAIN

    /** True once the camera answered the control address. */
    var available by mutableStateOf(false)
        private set

    /** The lens last chosen (remembered per camera for this run of the app), or null until one is. */
    var lens by mutableStateOf<IpCameraControl.Lens?>(null)
        private set

    /** The phone is changing lens: the old lens's frame holds; focus taps wait. */
    var switching by mutableStateOf(false)
        private set

    /** Exposure compensation last set for the lens (0 until one is). */
    var exposure by mutableIntStateOf(0)
        private set

    /**
     * OrcaHandy Cam's own lenses, every one it has (the telephoto too): one button each. Empty for
     * Android IP Camera, which keeps its two fixed buttons (0.5x and 1x).
     */
    var lensChoices by mutableStateOf<List<IpCameraControl.LensInfo>>(emptyList())
        private set

    /** The id of the Cam lens on show (with [lensChoices]). */
    var lensId by mutableStateOf<String?>(null)
        private set

    /** An OrcaHandy Cam's battery, heat and picture, in a few words ("Battery 85 %, charging"); null for others. */
    var health by mutableStateOf<String?>(null)
        private set
    private var healthJob: Job? = null

    /** Shows Cam's lens [id]; the picture restarts, as it does when Cam switches lenses itself. */
    /** When a lens was last chosen here: a status read just before still names the old one. */
    private var lensSentAt = 0L

    fun chooseLensId(id: String) {
        if (id == lensId) return
        dev.skye.orcahandy.core.log.OrcaLog.i("OrcaCamera", "lens $id tapped (was $lensId)")
        lensSentAt = android.os.SystemClock.uptimeMillis()
        lensId = id
        zoom?.reset()
        send { it.setLensId(id) }
    }

    private val lensChoice: IpCameraControl.LensInfo? get() = lensChoices.firstOrNull { it.id == lensId }

    /**
     * The torch: as the Cam's status says it, else as last sent. Read with the battery when the controls come up and
     * every [HEALTH_EVERY_MS] (reopened full screen, the button said off while the torch was on, so the first
     * tap did nothing).
     */
    var torch by mutableStateOf(false)
        private set

    /** When the torch was last switched here: a status read just before doesn't undo the tap. */
    private var torchSentAt = 0L

    /** White balance, as last sent: "auto" until changed. */
    var whiteBalance by mutableStateOf("auto")
        private set

    fun toggleTorch() {
        torchSentAt = android.os.SystemClock.uptimeMillis()
        torch = !torch
        val on = torch
        dev.skye.orcahandy.core.log.OrcaLog.i("OrcaCamera", "torch ${if (on) "on" else "off"} tapped (lens ${lensId ?: lens?.id})")
        send { it.setTorch(on) }
    }

    fun chooseWhiteBalance(mode: String) {
        whiteBalance = mode
        send { it.setWhiteBalance(mode) }
    }

    /** The lens the picture comes from, for the geometry: the ultrawide until one is chosen, as on the page. */
    private val shown get() = lens ?: IpCameraControl.Lens.ULTRAWIDE

    /** The most the zoom may go for the lens on show (the page's 8x of the ultrawide), or null for other cameras. */
    val maxScale: Float? get() = if (available) MAX_VIEW_ZOOM * frameOf(shown, main).size else null

    /**
     * Finds the camera's controls: over HTTP at whichever of its addresses answers here, else over the remote link. [fresh]
     * asks its addresses again instead of the last minute's answer: the phone changed network (lens taps away
     * from home still went to the home address, while the picture had moved to the remote link).
     */
    internal suspend fun detect(source: CameraSource, fresh: Boolean = false) {
        this.source = source
        available = false
        control = null
        val custom = (source as? CameraSource.Custom)?.camera ?: return
        cameraId = custom.id
        lens = LAST_LENS[custom.id] ?: savedLens()
        // Under the lens on show, as [changeExposure] saves it (the ultrawide while the lens is not known).
        exposure = savedExposure(shown) ?: 0
        main = CALIBRATED_MAIN[custom.id] ?: FITTED_MAIN
        // Over HTTP on this network; an OrcaHandy Cam away from home, over the remote link.
        val found: CamControlPort? = withContext(Dispatchers.IO) {
            if (fresh) dev.skye.orcahandy.core.log.OrcaLog.i("OrcaCamera", "camera controls: looking for them again")
            // A Cam at whichever of its addresses answers here (its Tailscale one too), else over the remote link.
            val here = if (custom.isOrcaHandyCam) camHere(custom, fresh) else custom
            here?.let { runCatching { IpCameraControl.detect(it) }.logFailure("OrcaCamera", "finding the camera's controls").getOrNull()?.let(::HttpControlPort) }
                ?: if (custom.isOrcaHandyCam && here == null) RemoteControlPort(custom) else null
        }
        // Which lens is streaming now, from the camera's own frames (the camera phone may have been left on either).
        val onShow = found?.let { withContext(Dispatchers.IO) { runCatching { it.lensOnShow() }.logFailure("OrcaCamera", "asking which lens is on").getOrNull() } }
        if (onShow != null) {
            lens = onShow
            rememberLens(onShow)
            exposure = savedExposure(onShow) ?: 0
        }
        // Cam lists its lenses (all of them): those become the buttons.
        withContext(Dispatchers.IO) { runCatching { found?.lensList() }.logFailure("OrcaCamera", "asking the camera for its lenses").getOrNull() }?.let { (choices, current) ->
            lensChoices = choices
            lensId = current
        }
        control = found
        available = found != null
        // The spare phone's state, as long as its controls are up (nobody looks at its own screen).
        healthJob?.cancel()
        dev.skye.orcahandy.core.log.OrcaLog.i("OrcaCamera", "camera controls: " + when (found) {
            null -> "none"
            is RemoteControlPort -> "over the remote link"
            else -> "on this network"
        })
        healthJob = found?.let { port ->
            scope.launch {
                var misses = 0
                while (true) {
                    val asked = withContext(Dispatchers.IO) { runCatching { port.health() }.logFailure("OrcaCamera", "asking the camera's phone how it is") }
                    val read = asked.getOrNull()
                    // Twice no answer at the address it had: the phone may have left that network without a word.
                    if (asked.isFailure) { if (++misses >= 2) lookAgain("its status didn't answer twice") } else misses = 0
                    health = read?.words()
                    // Which way up the Cam sits: its picture is turned on show, here and inline.
                    read?.let { h -> cameraId?.let { id -> CamTurns.note(id, h.rotation) } }
                    read?.torch?.let { on -> if (android.os.SystemClock.uptimeMillis() - torchSentAt > TORCH_SETTLE_MS) torch = on }
                    // The Cam on another lens than the buttons say (it moves to the lens with the light for the torch):
                    // the buttons follow, and the view's zoom starts over with it.
                    read?.lens?.let { id ->
                        val settled = android.os.SystemClock.uptimeMillis() - lensSentAt > TORCH_SETTLE_MS
                        if (settled && id != lensId && lensChoices.any { it.id == id }) { lensId = id; zoom?.reset() }
                    }
                    kotlinx.coroutines.delay(HEALTH_EVERY_MS)
                }
            }
        }
        // The camera app may have been restarted or reset since: say this lens's exposure again.
        savedExposure(shown)?.let { ev -> send { it.setExposure(ev) } }
    }

    private fun savedExposure(lens: IpCameraControl.Lens): Int? {
        val id = cameraId ?: return null
        val key = "ev_${id}_${lens.id}"
        return prefs?.takeIf { it.contains(key) }?.getInt(key, 0) ?: SESSION_EXPOSURES["$id/${lens.id}"]
    }

    private fun saveExposure(lens: IpCameraControl.Lens, ev: Int) {
        val id = cameraId ?: return
        SESSION_EXPOSURES["$id/${lens.id}"] = ev
        prefs?.edit()?.putInt("ev_${id}_${lens.id}", ev)?.apply()
    }

    private fun savedLens(): IpCameraControl.Lens? {
        val id = cameraId ?: return null
        val saved = prefs?.getString("lens_$id", null) ?: return null
        return IpCameraControl.Lens.entries.firstOrNull { it.id == saved }
    }

    private fun rememberLens(lens: IpCameraControl.Lens) {
        val id = cameraId ?: return
        LAST_LENS[id] = lens
        prefs?.edit()?.putString("lens_$id", lens.id)?.apply()
    }

    /** The fullscreen view's zoom and picture, which the lens switch moves and freezes. */
    fun attach(zoom: CameraZoom, handle: CameraHandle) {
        this.zoom = zoom
        this.handle = handle
    }

    private fun send(action: (CamControlPort) -> Unit) {
        val control = control ?: return
        scope.launch(Dispatchers.IO) {
            sending.withLock {
                val failed = runCatching { action(control) }.logFailure("OrcaCamera", "sending a control to the camera").isFailure
                if (failed) withContext(Dispatchers.Main) { lookAgain("a control didn't get through") }
            }
        }
    }

    /**
     * The controls on this network went quiet (a control or the status failed): looked for afresh, at most once every
     * [LOOK_AGAIN_EVERY_MS], so away from home they move to the remote link as the picture does. The remote link's own
     * failures aren't a reason: it waits for its connection itself.
     */
    private fun lookAgain(why: String) {
        if (control !is HttpControlPort) return
        val src = source ?: return
        val now = android.os.SystemClock.uptimeMillis()
        if (lookingAgain?.isActive == true || now - lookedAgainAt < LOOK_AGAIN_EVERY_MS) return
        lookedAgainAt = now
        dev.skye.orcahandy.core.log.OrcaLog.i("OrcaCamera", "camera controls: $why")
        lookingAgain = scope.launch { detect(src, fresh = true) }
    }

    /** The page's 0.5x / 1x buttons: switch to that lens keeping the view; on the lens already on show, its whole picture. */
    fun chooseLens(next: IpCameraControl.Lens) {
        if (switching) {
            pendingLens = next
            return
        }
        if (next == lens) {
            zoom?.fit()
            return
        }
        switchLens(next)
    }

    fun zoomIn() {
        zoom?.zoomBy(ZOOM_STEP)
    }

    fun zoomOut() {
        zoom?.zoomBy(1f / ZOOM_STEP)
    }

    /** The zoom as the lens buttons count it: the ultrawide's whole picture is 0.5x, the main lens's 1x. */
    fun zoomLabel(): String {
        val zoom = zoom ?: return "1.0x"
        val ofUltrawide = zoom.scale / frameOf(shown, main).size
        return "%.1fx".format(java.util.Locale.US, ofUltrawide * main.size)
    }

    private fun switchLens(to: IpCameraControl.Lens) {
        val from = shown
        lens = to
        rememberLens(to)
        exposure = savedExposure(to) ?: 0
        val zoom = zoom
        val handle = handle
        // The phone restarts its camera: the old lens's frames stop within 0.2 s, the new lens's first comes about 0.7 s after.
        val sentAt = SystemClock.uptimeMillis()
        send { it.setLens(to) }
        if (zoom == null || handle == null) return
        switching = true
        scope.launch {
            try {
                var glided = 0
                if (to == IpCameraControl.Lens.MAIN) {
                    // Keep the view; if the main lens can't show all of it, glide just far enough in.
                    val view = viewOf(zoom.scale, zoom.offset, from, zoom.picture, main)
                    val target = clampView(view, to, zoom.picture, zoom.viewport, main)
                    if (target != view) {
                        val (scale, offset) = place(target, from, zoom.picture, main)
                        zoom.animateTo(scale, offset, GLIDE_MS).join()
                        glided = GLIDE_MS
                    }
                }
                // Hold the old lens's last frame where it is, and put the live picture (the new lens from
                // its first frame) at the same view in its own framing, hidden until that frame comes.
                val view = viewOf(zoom.scale, zoom.offset, from, zoom.picture, main)
                val heldFrame = handle.fullPicture()
                heldFrame?.let { frame -> zoom.held = heldAt(frame, from, to, zoom, main) }
                zoom.liveAlpha = 0f
                zoom.stop()
                zoom.maxScale = MAX_VIEW_ZOOM * frameOf(to, main).size
                val (scale, offset) = place(clampView(view, to, zoom.picture, zoom.viewport, main), to, zoom.picture, main)
                zoom.scale = scale
                zoom.offset = offset
                waitForNewLens(handle, sentAt, (SETTLE_MS.getValue(to) - glided).toLong())
                // Line the lenses up from the pictures themselves: the fit holds for one bed depth only.
                if (heldFrame != null) alignNewLens(heldFrame, from, to, zoom, handle)
                // Crossfade from the held frame to the new lens.
                val fadeStart = withFrameNanos { it }
                while (true) {
                    val k = ((withFrameNanos { it } - fadeStart) / 1_000_000f / FADE_MS).coerceIn(0f, 1f)
                    zoom.liveAlpha = k
                    if (k >= 1f) break
                }
                // The phone keeps exposure and focus per lens but may have been restarted since: say them again.
                send { it.setExposure(savedExposure(to) ?: 0) }
                if (to == IpCameraControl.Lens.MAIN) {
                    val (x, y) = focusPoint()
                    send { it.focusAt(x, y) }
                }
            } finally {
                zoom.liveAlpha = 1f
                zoom.held = null
                switching = false
                val pending = pendingLens
                pendingLens = null
                if (pending != null && pending != lens) chooseLens(pending)
            }
        }
    }

    /** The old lens's frame, placed by the view the live picture (now [to]'s) shows. */
    private fun heldAt(frame: Bitmap, from: IpCameraControl.Lens, to: IpCameraControl.Lens, zoom: CameraZoom, main: LensFrame) =
        HeldPicture(frame.asImageBitmap()) { scale, offset ->
            place(viewOf(scale, offset, to, zoom.picture, main), from, zoom.picture, main)
        }

    /**
     * Measures where the main lens really is from the old lens's last frame and the new lens's
     * first ([LensAlignment]), then puts the new lens there, keeping the held frame exactly where
     * it is on screen, so the crossfade lands on the same picture. A weak match (a dark chamber)
     * keeps the geometry as it was.
     */
    private suspend fun alignNewLens(held: Bitmap, from: IpCameraControl.Lens, to: IpCameraControl.Lens, zoom: CameraZoom, handle: CameraHandle) {
        // A frame or two more, so the new lens's picture is the one on its view.
        val waitFrom = handle.lastPictureTime
        val waitStart = SystemClock.uptimeMillis()
        while (handle.lastPictureTime == waitFrom && SystemClock.uptimeMillis() - waitStart < ALIGN_FRAME_WAIT_MS) withFrameNanos { }
        val fresh = handle.fullPicture() ?: return
        val wideFrame = if (to == IpCameraControl.Lens.MAIN) held else fresh
        val mainFrame = if (to == IpCameraControl.Lens.MAIN) fresh else held
        val started = SystemClock.uptimeMillis()
        val found = withContext(Dispatchers.Default) {
            runCatching {
                LensAlignment.locate(grayOf(wideFrame), grayOf(mainFrame), LensAlignment.Frame(main.left, main.top, main.size))
            }.logFailure("OrcaCamera", "locating the main lens in the wide picture").getOrNull()
        }
        val measured = found?.frame?.let { LensFrame(it.left, it.top, it.size) }
        android.util.Log.i(
            "OrcaCamera",
            "lens alignment: " + (
                measured?.let { "main lens at (%.4f, %.4f) size %.4f, score %.2f".format(java.util.Locale.US, it.left, it.top, it.size, found.score) }
                    ?: "no clear match, fitted geometry kept"
                ) + " (${SystemClock.uptimeMillis() - started} ms)",
        )
        if (measured == null || !plausible(measured)) return
        // Where the held frame is on screen now, read back with the measured geometry: that is the view
        // to show the new lens at, so both pictures line up.
        val heldPlace = zoom.held?.place?.invoke(zoom.scale, zoom.offset) ?: return
        main = measured
        cameraId?.let { CALIBRATED_MAIN[it] = measured }
        val view = viewOf(heldPlace.first, heldPlace.second, from, zoom.picture, measured)
        val alpha = zoom.held?.alpha ?: 1f
        zoom.held = heldAt(held, from, to, zoom, measured).also { it.alpha = alpha }
        zoom.maxScale = MAX_VIEW_ZOOM * frameOf(to, measured).size
        val (scale, offset) = place(view, to, zoom.picture, measured)
        zoom.scale = scale
        zoom.offset = offset
    }

    /** A measurement far from the page's fit is a mismatch, not a new bed depth. */
    private fun plausible(frame: LensFrame): Boolean =
        kotlin.math.abs(frame.left - FITTED_MAIN.left) < 0.06f &&
            kotlin.math.abs(frame.top - FITTED_MAIN.top) < 0.06f &&
            kotlin.math.abs(frame.size / FITTED_MAIN.size - 1f) < 0.08f

    /** A frame as a grey picture about 480 pixels wide, for the alignment. */
    private fun grayOf(frame: Bitmap): GrayImage {
        val width = ALIGN_WIDTH
        val height = (ALIGN_WIDTH * frame.height.toFloat() / frame.width).toInt().coerceAtLeast(1)
        val small = Bitmap.createScaledBitmap(frame, width, height, true)
        val argb = IntArray(width * height)
        small.getPixels(argb, 0, width, 0, 0, width, height)
        if (small !== frame) small.recycle()
        return GrayImage(width, height, FloatArray(argb.size) { i ->
            val c = argb[i]
            0.299f * ((c shr 16) and 0xFF) + 0.587f * ((c shr 8) and 0xFF) + 0.114f * (c and 0xFF)
        })
    }

    /**
     * Waits for the new lens's first frame: the first picture after a pause in the stream (the
     * camera restarting), at least [MIN_SWITCH_MS] after the command; or, if none is seen,
     * until [fallbackMs] after it, the settling times measured on the page.
     */
    private suspend fun waitForNewLens(handle: CameraHandle, sentAt: Long, fallbackMs: Long) {
        var seen = handle.lastPictureTime
        while (SystemClock.uptimeMillis() - sentAt < fallbackMs) {
            withFrameNanos { }
            val latest = handle.lastPictureTime
            if (latest != seen) {
                if (latest - seen >= GAP_MS && latest - sentAt >= MIN_SWITCH_MS) return
                seen = latest
            }
        }
    }

    /** Sets the exposure; the camera hears it a moment after the slider stops moving. */
    fun changeExposure(ev: Int) {
        val next = ev.coerceIn(IpCameraControl.MIN_EV, IpCameraControl.MAX_EV)
        if (next == exposure) return
        exposure = next
        saveExposure(shown, next)
        exposureJob?.cancel()
        exposureJob = scope.launch {
            delay(150)
            send { it.setExposure(next) }
        }
    }

    enum class Focus { SENT, FIXED_FOCUS, NOT_NOW }

    /**
     * Tap to focus. [fx] and [fy] are fractions of the picture the camera sends (0 to 1, the top
     * left is 0,0), not of the zoomed part on screen. Nothing is sent mid-switch, for other
     * cameras, or on the 0.5x lens, whose focus is fixed ([Focus.FIXED_FOCUS]).
     */
    fun focusAt(fx: Float, fy: Float): Focus {
        if (!available || switching) return Focus.NOT_NOW
        val choice = lensChoice
        if (if (choice != null) !choice.canFocus else lens?.canFocus == false) return Focus.FIXED_FOCUS
        cameraId?.let { id ->
            FOCUS_POINTS[id] = fx to fy
            prefs?.edit()?.putString("focus_$id", "$fx,$fy")?.apply()
        }
        send { it.focusAt(fx, fy) }
        return Focus.SENT
    }

    private fun focusPoint(): Pair<Float, Float> {
        val id = cameraId ?: return 0.5f to 0.5f
        FOCUS_POINTS[id]?.let { return it }
        val saved = prefs?.getString("focus_$id", null)?.split(',')?.mapNotNull { it.toFloatOrNull() }
        return if (saved?.size == 2) saved[0] to saved[1] else 0.5f to 0.5f
    }

    /**
     * The page's AF button: the main lens focuses again at the spot it holds (the middle until one
     * is tapped), for when the bed has gone down during a long print. Returns where that spot is on
     * the screen, for the focus ring, or null when nothing was sent.
     */
    fun refocus(): Offset? {
        val choice = lensChoice
        if (!available || switching || (if (choice != null) !choice.canFocus else lens != IpCameraControl.Lens.MAIN)) return null
        send { it.refocus() }
        val zoom = zoom ?: return null
        val (x, y) = focusPoint()
        return screenOf(x, y, zoom.scale, zoom.offset, zoom.picture, zoom.viewport)
    }

    /** Where a lens's picture sits in the ultrawide's, as fractions of it. */
    internal data class LensFrame(val left: Float, val top: Float, val size: Float) {
        val middleX: Float get() = left + size / 2f
        val middleY: Float get() = top + size / 2f
    }

    /** The view: its middle ([u], [v]) in fractions of the ultrawide picture, and the zoom [m] (1 = the whole ultrawide picture). */
    internal data class View(val u: Float, val v: Float, val m: Float)

    internal companion object {
        /**
         * Fitted on a Galaxy S10+ with the print 18 cm away: the
         * main lens sees 2.028x closer, and its picture is the ultrawide's region from
         * (0.2568, 0.2195), 0.4930 wide and high. Each lens switch measures it again.
         */
        val FITTED_MAIN = LensFrame(0.2568f, 0.2195f, 0.4930f)
        private val WIDE = LensFrame(0f, 0f, 1f)

        fun frameOf(lens: IpCameraControl.Lens, main: LensFrame = FITTED_MAIN): LensFrame =
            if (lens == IpCameraControl.Lens.MAIN) main else WIDE

        /** The alignment's picture width, and how long it waits for the new lens's next frame. */
        const val ALIGN_WIDTH = 480
        const val ALIGN_FRAME_WAIT_MS = 120L

        /** For this run of the app: where each camera's main lens was last measured. */
        private val CALIBRATED_MAIN = java.util.concurrent.ConcurrentHashMap<String, LensFrame>()

        /** Times the whole ultrawide picture: the main lens at about 4x. */
        const val MAX_VIEW_ZOOM = 8f
        const val ZOOM_STEP = 1.4f

        /** The page's timings: the glide into the main lens, the crossfade, and the waits without a frame to go by. */
        const val GLIDE_MS = 300
        const val FADE_MS = 180
        val SETTLE_MS = mapOf(IpCameraControl.Lens.ULTRAWIDE to 1_500, IpCameraControl.Lens.MAIN to 1_800)

        /** A pause this long in the pictures is the camera restarting; the next picture is the new lens. */
        const val GAP_MS = 250L
        const val MIN_SWITCH_MS = 300L

        /** For this run of the app: the lens and focus point last set on each camera (the phone keeps them too). */
        private val LAST_LENS = java.util.concurrent.ConcurrentHashMap<String, IpCameraControl.Lens>()
        private val FOCUS_POINTS = java.util.concurrent.ConcurrentHashMap<String, Pair<Float, Float>>()

        /** Exposures set this run (camera id/lens id), for when there is nowhere to save them. */
        private val SESSION_EXPOSURES = java.util.concurrent.ConcurrentHashMap<String, Int>()

        /** The preferences file kept for the IP camera controls. */
        const val PREFS_NAME = "orcahandy_ip_cameras"

        /** How often a Cam's battery and heat are asked while its controls are up. */
        const val HEALTH_EVERY_MS = 30_000L

        /** The least time between two looks for the controls after failures ([lookAgain]). */
        const val LOOK_AGAIN_EVERY_MS = 10_000L

        /** A status read this soon after a torch tap may predate it: the tap's state stays. */
        const val TORCH_SETTLE_MS = 5_000L

        /**
         * Where a spot of the picture ([fx], [fy] fractions) is on the screen: the camera view's tap
         * mapping in reverse (the spot zoomed about the picture's middle, moved by the pan).
         */
        fun screenOf(fx: Float, fy: Float, scale: Float, offset: Offset, picture: IntSize, viewport: IntSize): Offset {
            val seen = if (viewport == IntSize.Zero) picture else viewport
            val inPicture = Offset(fx * picture.width, fy * picture.height) - Offset(picture.width / 2f, picture.height / 2f)
            return inPicture * scale + Offset(seen.width / 2f, seen.height / 2f) + offset
        }

        /** The view shown by [lens]'s picture at this zoom (the picture box is [picture] pixels before zoom). */
        fun viewOf(scale: Float, offset: Offset, lens: IpCameraControl.Lens, picture: IntSize, main: LensFrame = FITTED_MAIN): View {
            val f = frameOf(lens, main)
            val w = picture.width.toFloat().coerceAtLeast(1f)
            val h = picture.height.toFloat().coerceAtLeast(1f)
            val m = scale / f.size
            return View(f.middleX - offset.x / (w * m), f.middleY - offset.y / (h * m), m)
        }

        /** The zoom that shows [view] with [lens]'s picture. */
        fun place(view: View, lens: IpCameraControl.Lens, picture: IntSize, main: LensFrame = FITTED_MAIN): Pair<Float, Offset> {
            val f = frameOf(lens, main)
            val offset = Offset(picture.width * view.m * (f.middleX - view.u), picture.height * view.m * (f.middleY - view.v))
            return view.m * f.size to offset
        }

        /** Stays on [lens]'s picture, centred along a side it doesn't fill (the page's clampView). */
        fun clampView(view: View, lens: IpCameraControl.Lens, picture: IntSize, viewport: IntSize, main: LensFrame = FITTED_MAIN): View {
            val f = frameOf(lens, main)
            val m = view.m.coerceIn(1f / f.size, MAX_VIEW_ZOOM)
            val seen = if (viewport == IntSize.Zero) picture else viewport
            val w = picture.width.toFloat().coerceAtLeast(1f)
            val h = picture.height.toFloat().coerceAtLeast(1f)
            val hw = seen.width / (2f * m * w)
            val hh = seen.height / (2f * m * h)
            fun fit(c: Float, half: Float, lo: Float) =
                if (2f * half >= f.size) lo + f.size / 2f else c.coerceIn(lo + half, lo + f.size - half)
            return View(fit(view.u, hw, f.left), fit(view.v, hh, f.top), m)
        }
    }
}

/** The controller for [source]: it checks (off the main thread) whether the camera answers the control address. */
@Composable
fun rememberIpCameraController(source: CameraSource): IpCameraController {
    val scope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val controller = remember(source) {
        IpCameraController(scope, context.getSharedPreferences(IpCameraController.PREFS_NAME, android.content.Context.MODE_PRIVATE))
    }
    // Asked again, afresh, when the phone changes network: walking out of the Wi-Fi with the camera open.
    val network = rememberNetworkChanges()
    LaunchedEffect(controller, network) { controller.detect(source, fresh = network > 0) }
    return controller
}

/** The buttons and the exposure slider, down the side of the fullscreen picture. Nothing for other cameras. */
@Composable
fun IpCameraControls(
    source: CameraSource,
    modifier: Modifier = Modifier,
    controller: IpCameraController = rememberIpCameraController(source),
    /** AF was pressed: show the focus ring here (screen pixels). */
    onRefocus: (Offset) -> Unit = {},
) {
    if (!controller.available) return
    Column(
        modifier,
        verticalArrangement = Arrangement.spacedBy(6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (controller.lensChoices.size > 1) {
            // Every lens the camera has, the telephoto too (Cam lists them), widest first.
            controller.lensChoices.sortedBy { it.relativeZoom }.chunked(3).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    row.forEach { choice ->
                        LensButton(choice.label, controller.lensId == choice.id, "${choice.label} lens") { controller.chooseLensId(choice.id) }
                    }
                }
            }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                LensButton("0.5x", controller.lens == IpCameraControl.Lens.ULTRAWIDE, "Wide lens") { controller.chooseLens(IpCameraControl.Lens.ULTRAWIDE) }
                LensButton("1x", controller.lens == IpCameraControl.Lens.MAIN, "Main lens") { controller.chooseLens(IpCameraControl.Lens.MAIN) }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            LensButton("-", false, "Zoom out") { controller.zoomOut() }
            LensButton("+", false, "Zoom in") { controller.zoomIn() }
        }
        // Only lenses that focus get AF (the ultrawide's focus is fixed).
        val focusable = controller.lensChoices.firstOrNull { it.id == controller.lensId }?.canFocus
            ?: (controller.lens == IpCameraControl.Lens.MAIN)
        if (focusable) {
            LensButton("AF", false, "Focus again where it is locked") { controller.refocus()?.let(onRefocus) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Named(if (controller.torch) "Turn the torch off" else "Turn the torch on") { FilledIconButton(
                onClick = { controller.toggleTorch() },
                colors = IconButtonDefaults.filledIconButtonColors(
                    containerColor = if (controller.torch) Color.White.copy(alpha = 0.85f) else Color.Black.copy(alpha = 0.45f),
                    contentColor = if (controller.torch) Color.Black else Color.White,
                ),
                modifier = Modifier.size(40.dp),
            ) {
                Icon(OrcaIcons.Flashlight, contentDescription = if (controller.torch) "Turn the torch off" else "Turn the torch on", modifier = Modifier.size(20.dp))
            } }
            var balanceMenu by remember { mutableStateOf(false) }
            Box {
                LensButton("WB", controller.whiteBalance != "auto", "White balance") { balanceMenu = true }
                AppMenu(expanded = balanceMenu, onDismissRequest = { balanceMenu = false }) {
                    listOf("auto" to "Auto", "daylight" to "Daylight", "cloudy" to "Cloudy", "incandescent" to "Warm light", "fluorescent" to "Tube light")
                        .forEach { (mode, label) ->
                            DropdownMenuItem(
                                text = { Text(label) },
                                leadingIcon = { RadioButton(selected = controller.whiteBalance == mode, onClick = null) },
                                onClick = {
                                    balanceMenu = false
                                    controller.chooseWhiteBalance(mode)
                                },
                            )
                        }
                }
            }
        }
        Text(
            "Zoom " + controller.zoomLabel(),
            color = Color.White,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
        )
        controller.health?.let { words ->
            Text(words, color = Color.White.copy(alpha = 0.85f), fontSize = 10.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        }
        ExposureSlider(controller.exposure) { controller.changeExposure(it) }
    }
}

@Composable
private fun LensButton(label: String, selected: Boolean, description: String, enabled: Boolean = true, onClick: () -> Unit) {
    FilledIconButton(
        onClick = onClick,
        enabled = enabled,
        colors = IconButtonDefaults.filledIconButtonColors(
            containerColor = if (selected) Color.White.copy(alpha = 0.85f) else Color.Black.copy(alpha = 0.45f),
            contentColor = if (selected) Color.Black else Color.White,
            disabledContainerColor = Color.Black.copy(alpha = 0.25f),
            disabledContentColor = Color.White.copy(alpha = 0.4f),
        ),
        modifier = Modifier.size(40.dp),
    ) {
        Text(label, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    }
}

/** A tall slider (left to right turned to bottom to top) from darker to brighter. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ExposureSlider(value: Int, onChange: (Int) -> Unit) {
    Box(
        Modifier
            .size(40.dp, 110.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(Color.Black.copy(alpha = 0.45f)),
        contentAlignment = Alignment.Center,
    ) {
        Slider(
            value = value.toFloat(),
            onValueChange = { onChange(it.toInt()) },
            valueRange = IpCameraControl.MIN_EV.toFloat()..IpCameraControl.MAX_EV.toFloat(),
            steps = IpCameraControl.MAX_EV - IpCameraControl.MIN_EV - 1,
            colors = SliderDefaults.colors(
                thumbColor = Color.White,
                activeTrackColor = Color.White,
                inactiveTrackColor = Color.White.copy(alpha = 0.3f),
                activeTickColor = Color.Transparent,
                inactiveTickColor = Color.Transparent,
            ),
            modifier = Modifier.requiredSize(90.dp, 40.dp).graphicsLayer(rotationZ = -90f),
        )
    }
}

/** What the lens, exposure and focus buttons ask of a camera, wherever it is. Blocking: off the main thread. */
interface CamControlPort {
    fun setLens(lens: IpCameraControl.Lens)
    fun setExposure(ev: Int)
    fun focusAt(x: Float, y: Float)
    fun refocus()
    fun setTorch(on: Boolean)
    fun setWhiteBalance(mode: String)
    fun lensOnShow(): IpCameraControl.Lens?

    /** Cam's lenses and the one on show; null for a camera that doesn't list them (Android IP Camera). */
    fun lensList(): Pair<List<IpCameraControl.LensInfo>, String?>?
    fun setLensId(id: String)

    /** An OrcaHandy Cam's battery, heat and picture quality; null for other cameras. */
    fun health(): IpCameraControl.CamHealth? = null
}

/** On this network: the camera's HTTP control API (Android IP Camera's, which Cam speaks too). */
class HttpControlPort(private val control: IpCameraControl) : CamControlPort {
    override fun setLens(lens: IpCameraControl.Lens) = control.setLens(lens)
    override fun setExposure(ev: Int) = control.setExposure(ev)
    override fun focusAt(x: Float, y: Float) = control.focusAt(x, y)
    override fun refocus() = control.refocus()
    override fun setTorch(on: Boolean) = control.setTorch(on)
    override fun setWhiteBalance(mode: String) = control.setWhiteBalance(mode)
    override fun lensOnShow(): IpCameraControl.Lens? = control.lensOnShow()
    override fun lensList(): Pair<List<IpCameraControl.LensInfo>, String?>? =
        control.status()?.takeIf { it.lensList.isNotEmpty() }?.let { it.lensList to it.lens }
    override fun setLensId(id: String) = control.setLensId(id)
    override fun health(): IpCameraControl.CamHealth? = control.status()?.health
}

/** An OrcaHandy Cam away from home: the same controls over the remote link's data channel. */
class RemoteControlPort(private val camera: dev.skye.orcahandy.core.camera.CustomCamera) : CamControlPort {
    @Volatile private var ids: Map<IpCameraControl.Lens, String> = emptyMap()

    private fun <T> call(block: suspend (RemoteCamSession) -> T?): T? {
        val session = RemoteCams.acquire(camera) ?: return null
        return try {
            kotlinx.coroutines.runBlocking {
                kotlinx.coroutines.withTimeoutOrNull(15_000) {
                    while (session.state.value != RemoteCamSession.State.CONNECTED) {
                        if (session.state.value == RemoteCamSession.State.FAILED) return@withTimeoutOrNull null
                        kotlinx.coroutines.delay(250)
                    }
                    block(session)
                }
            }
        } finally {
            RemoteCams.release(camera, session)
        }
    }

    private fun status() = call { it.status() }?.also { status ->
        ids = IpCameraControl.lensIdsOf(status.lenses.map { it.id to it.relativeZoom })
    }

    override fun health(): IpCameraControl.CamHealth? = status()?.let { s ->
        IpCameraControl.CamHealth(s.battery, s.charging, s.thermal, s.quality, s.qualityReason, s.falling, s.torch, s.lens, rotation = s.rotation)
            .takeIf { it.battery != null || it.thermal != null || it.quality != null }
    }

    override fun setLens(lens: IpCameraControl.Lens) {
        if (ids.isEmpty()) status()
        call { it.request("lens", "lens" to (ids[lens] ?: lens.id)) }
    }

    override fun setExposure(ev: Int) {
        call { it.request("exposure", "value" to ev) }
    }

    override fun focusAt(x: Float, y: Float) {
        call { it.request("focus", "x" to x, "y" to y) }
    }

    override fun refocus() {
        call { it.request("refocus") }
    }

    override fun setTorch(on: Boolean) {
        call { it.request("torch", "on" to on) }
    }

    override fun setWhiteBalance(mode: String) {
        call { it.request("wb", "mode" to mode) }
    }

    override fun lensOnShow(): IpCameraControl.Lens? {
        val status = status() ?: return null
        return ids.entries.firstOrNull { it.value == status.lens }?.key
    }

    override fun lensList(): Pair<List<IpCameraControl.LensInfo>, String?>? = status()?.let { status ->
        status.lenses.map { IpCameraControl.LensInfo(it.id, it.label, it.relativeZoom, it.canFocus) } to status.lens
    }

    override fun setLensId(id: String) {
        call { it.request("lens", "lens" to id) }
    }
}
