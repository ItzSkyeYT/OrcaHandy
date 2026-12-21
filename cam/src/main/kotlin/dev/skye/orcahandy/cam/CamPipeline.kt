package dev.skye.orcahandy.cam

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureFailure
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.MeteringRectangle
import android.media.Image
import android.media.ImageReader
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.util.Range
import android.util.Size
import android.view.Surface
import dev.skye.orcahandy.camcore.CamControls
import dev.skye.orcahandy.camcore.CamLens
import dev.skye.orcahandy.camcore.CamMotion
import dev.skye.orcahandy.camcore.CamStatus
import java.io.ByteArrayOutputStream
import java.io.Closeable
import kotlin.math.roundToInt

/** Where the pipeline's pictures go: the RTSP server, the HTTP server, and how many watch. */
internal interface CamSink {
    fun format(sps: ByteArray, pps: ByteArray)
    fun picture(annexB: ByteArray, presentationTimeUs: Long, keyFrame: Boolean)
    /** Someone wants JPEG pictures now (an MJPEG viewer or a snapshot). */
    val wantsJpeg: Boolean
    fun jpeg(jpeg: ByteArray, presentationTimeUs: Long)
    val viewers: Int
}

/**
 * The camera: Camera2 draws into the H.264 encoder, a small YUV reader for JPEG pictures, and the
 * screen's preview while it is open. Everything camera happens on its own thread; the controls
 * check the request, return at once and do the work there.
 */
internal class CamPipeline(
    context: Context,
    private val settings: CamSettings,
    private val sink: CamSink,
    /** The owner picked another lens: remember it for next time. */
    private val onLensChosen: (String) -> Unit,
    /** Something went wrong, in plain words; null once it works again. */
    private val onProblem: (String?) -> Unit,
) : CamControls, Closeable {
    private val manager = context.getSystemService(CameraManager::class.java)
    private val thread = HandlerThread("cam").apply { start() }
    private val handler = Handler(thread.looper)

    /**
     * A lens Cam offers. [cameraId] is the camera to open: the lens's own, or, for a lens a logical
     * camera hides (Samsung's telephoto, only inside the main camera), that camera, opened at
     * [startZoom] so the phone switches to the lens itself.
     */
    private class Lens(
        val info: CamLens,
        val characteristics: CameraCharacteristics,
        val cameraId: String = info.id,
        val startZoom: Float = 1f,
    )

    private val lenses: List<Lens> = findLenses()

    // Camera thread only (read from others for the status, hence volatile).
    @Volatile private var lens: Lens? = lenses.firstOrNull { it.info.id == settings.lens } ?: lenses.firstOrNull { it.info.relativeZoom == 1f } ?: lenses.firstOrNull()
    /** The lens chosen to watch with: [lens] differs only while a timelapse picture borrows another ([takeStillWith]). */
    @Volatile private var chosen: Lens? = lens
    /** The live view's zoom while a timelapse picture borrows another lens, put back after. */
    private var chosenZoom = zoomOf(chosen)
    @Volatile private var zoom = lens?.startZoom ?: 1f
    @Volatile private var exposure = 0
    @Volatile private var torch = false
    @Volatile private var whiteBalance = CameraMetadata.CONTROL_AWB_MODE_AUTO
    /** The spot focused on (fractions of the picture), or null for continuous focus. */
    @Volatile private var focusPoint: Pair<Float, Float>? = null

    /**
     * The timelapse's focus on the plate, the same for every picture of a print (without it, the 1x lens, borrowed for
     * each picture, focused anew each time, near then far). Found once by focusing
     * on the plate's middle ([findPlateFocus]), then set by hand for each picture ([request]): (lens id, dioptres; below
     * 0: not found, the lens's own focus as before). Forgotten after [PLATE_FOCUS_FORGET_MS] without a picture.
     */
    private var plateFocus: Pair<String, Float>? = null
    private var plateFocusUsedAt = 0L
    private var findingPlateFocus = false

    private var device: CameraDevice? = null
    @Volatile private var session: CameraCaptureSession? = null
    /** Bumped at each open and close: a camera that opens for an older request is closed at once. */
    private var generation = 0
    private var encoder: CamEncoder? = null
    private var jpegReader: ImageReader? = null
    private var preview: Surface? = null

    /** The timelapse's pictures at the camera's best ([takeStill]): in the session only while asked for lately. */
    private var stillReader: ImageReader? = null
    private var stillsWanted = false
    /** The camera would not take the still stream as well: the pictures come from the YUV ones instead. */
    private var stillsRefused = false
    private var stillInSession = false
    private var stillInFlight = false
    private var yuvStillWanted = false
    private var stillCaptures = 0
    /** A camera just opened sees dark and blurry until exposure and focus settle: no timelapse picture before this. */
    private var stillsNotBefore = 0L
    private val serveLater = Runnable { serveStills() }
    private class StillWaiter(val done: (ByteArray?) -> Unit) {
        @Volatile var abandoned = false
    }
    private val stillWaiters = ArrayDeque<StillWaiter>()
    /** The outputs the session was made with (it may have had to leave the preview out). */
    private var sessionTargets: List<Surface> = emptyList()
    private var lastJpegAt = 0L
    /** Set while a JPEG is being compressed off the camera thread; a picture arriving meanwhile is skipped. */
    private val jpegBusy = java.util.concurrent.atomic.AtomicBoolean(false)
    // How long the JPEG step takes, logged every 10 s while JPEGs are made.
    private var jpegSince = 0L
    private var jpegCount = 0
    private var jpegCopyNanos = 0L
    @Volatile private var closed = false

    fun start() = handler.post { open() }

    /**
     * The Cam sleeps while nobody needs it, and still answers OrcaHandy. Asleep, the camera is
     * closed (the phone's heaviest user by far: a phone lost charge on USB with it open around the clock); the
     * servers, the encoder and the relay link stay, so the first viewer, picture or alert wish opens it again
     * in about a second. A timelapse picture ([takeStill]) wakes it by itself. Set by the service.
     */
    fun setAwake(awake: Boolean) = handler.post {
        if (awake == awakeWanted) return@post
        awakeWanted = awake
        applyAwake()
    }

    /** Camera thread: whether the camera should be open now (the service's wish, or timelapse pictures lately). */
    private val cameraWanted: Boolean get() = awakeWanted || stillsWanted
    private var awakeWanted = true
    @Volatile private var sleeping = false
    private var openPending = false

    private fun applyAwake() {
        if (cameraWanted) {
            if (sleeping) Log.i(TAG, "camera awake")
            sleeping = false
            if (device == null && !openPending) open()
        } else if (!sleeping) {
            Log.i(TAG, "camera asleep: nobody needs it")
            sleeping = true
            closeCamera()
        }
    }

    /** A share of the highest bitrate (1 = all of it), for when the phone gets hot. */
    fun setBitrateShare(share: Float) = handler.post {
        bitrateShare = share.coerceIn(0.1f, 1f)
        encoder?.setBitrate((settings.maxBitrateKbps * 1_000 * bitrateShare).toInt())
    }

    private var bitrateShare = 1f

    /** A lower frame rate for adaptive quality ([frameRateCap]), or null for the phone's own setting. */
    fun setFrameRateCap(cap: Int?) = handler.post {
        if (cap == frameRateCap) return@post
        frameRateCap = cap
        repeat()
    }

    private var frameRateCap: Int? = null

    /**
     * Awake only for motion alerts (no viewer, no picture asked for, no screen): the slowest frame rate the camera
     * offers, as the checks look twice a second. A viewer arriving brings the full rate back at the next request.
     */
    fun setLookingOnly(on: Boolean) = handler.post {
        if (on == lookingOnly) return@post
        lookingOnly = on
        Log.i(TAG, if (on) "looking for motion only: slowest frame rate" else "full frame rate")
        repeat()
    }

    private var lookingOnly = false

    /** The screen's preview surface, or null when the screen closes. */
    fun setPreview(surface: Surface?) = handler.post {
        if (surface == preview) return@post
        preview = surface
        stillsRefused = false // the still stream may fit again without the preview
        startSession()
    }

    // ------------------------------------------------------------------ controls (any thread)

    override fun status(): CamStatus {
        val encoder = encoder
        val last = encoder?.lastPictureAt ?: 0L
        return CamStatus(
            streaming = session != null && last != 0L,
            sleeping = sleeping,
            viewers = sink.viewers,
            frameAgeMs = if (last == 0L) -1 else (System.nanoTime() - last) / 1_000_000,
            // The lens chosen, also while a timelapse picture borrows another for a moment.
            lens = (chosen ?: lens)?.info?.id,
            lenses = lenses.map { it.info },
            zoom = zoom,
            exposure = exposure,
            // Lit for real: by the lens's own light, or the flashlight switch for a lens without one.
            torch = torch && (hasLight(lens) || flashlightOn),
            width = encoder?.width ?: 0,
            height = encoder?.height ?: 0,
            fps = settings.fps,
            zoomMin = minZoom(),
            zoomMax = maxZoom(),
            canFocus = lens?.info?.canFocus == true,
            hasTorch = lens?.characteristics?.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true,
        )
    }

    override fun setLens(id: String): Boolean {
        Log.i(TAG, "lens $id asked (now ${lens?.info?.id})")
        val next = lenses.firstOrNull { it.info.id == id } ?: return false
        handler.post {
            chosen = next
            chosenZoom = next.startZoom
            if (lens == next && device != null) return@post
            lens = next
            zoom = next.startZoom
            focusPoint = null
            onLensChosen(id)
            closeCamera()
            open()
        }
        return true
    }

    /** Camera thread: opens [next] for a while (a timelapse picture), not saved as the lens chosen. */
    private fun borrow(next: Lens, zoomThen: Float) {
        if (lens == next && (device != null || openPending)) return
        lens = next
        zoom = zoomThen
        focusPoint = null
        closeCamera()
        open()
    }

    /**
     * One timelapse picture with lens [id] (a timelapse from each of the Cam's lenses). The lens in
     * use takes it at once; another is opened for the picture, then the chosen lens comes back at its zoom, so
     * the live view freezes about a second. Null when there was no picture.
     */
    fun takeStillWith(id: String, timeoutMs: Long = 12_000): ByteArray? {
        val wanted = lenses.firstOrNull { it.info.id == id } ?: return null
        if (lens == wanted && chosen == wanted) return takeStill(timeoutMs)
        handler.post {
            if (lens == chosen) chosenZoom = zoom // the live view's zoom, to put back
            borrow(wanted, wanted.startZoom)
        }
        try {
            return takeStill(timeoutMs)
        } finally {
            // Back to the lens chosen to watch with, unless the next picture wants this one (posted in order: the
            // next takeStillWith's borrow comes after this).
            handler.post { chosen?.let { if (lens != it) borrow(it, chosenZoom) } }
        }
    }

    override fun setZoom(ratio: Float): Boolean {
        if (!(ratio > 0f) || ratio > maxZoom()) return false
        zoom = ratio.coerceAtLeast(minZoom())
        handler.post { repeat() }
        return true
    }

    override fun setExposure(ev: Int): Boolean {
        if (ev !in -10..10) return false
        exposure = ev
        handler.post { repeat() }
        return true
    }

    override fun focusAt(x: Float, y: Float): Boolean {
        if (x !in 0f..1f || y !in 0f..1f || lens?.info?.canFocus != true) return false
        focusPoint = x to y
        handler.post { triggerFocus() }
        return true
    }

    override fun refocus(): Boolean {
        if (lens?.info?.canFocus != true) return false
        handler.post { triggerFocus() }
        return true
    }

    override fun setTorch(on: Boolean): Boolean {
        Log.i(TAG, "torch ${if (on) "on" else "off"} asked (lens ${lens?.info?.id})")
        if (hasLight(lens)) {
            torch = on
            handler.post { repeat() }
            return true
        }
        // A lens without a light of its own (a 0.5x lens on some phones): the LED lit through Android's flashlight
        // switch while this lens streams, never by opening another lens. Refused (a
        // phone that turns the flashlight off while a camera streams): it stays off.
        if (!on) { torch = false; flashlight(false); return true }
        if (!flashlight(true)) return false
        torch = true
        return true
    }

    private fun hasLight(l: Lens?) = l?.characteristics?.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true

    /** The camera whose LED Android's flashlight switch lights: the first at the back with one. */
    private val flashlightId: String? by lazy {
        runCatching {
            manager.cameraIdList.firstOrNull { id ->
                val c = manager.getCameraCharacteristics(id)
                c.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true && c.get(CameraCharacteristics.LENS_FACING) == CameraMetadata.LENS_FACING_BACK
            }
        }.getOrNull()
    }

    /** The LED on through the flashlight switch (for a lens without a light), as Android last said. */
    @Volatile private var flashlightOn = false

    /**
     * Android's own word on the flashlight. It switches it off by itself when another app opens the camera with the LED,
     * and [flashlightOn] would then say on for good while the LED is dark, the status lying and nothing lighting it
     * again. Still wanted with a lens without a light: lit again, once, a second later.
     */
    private val torchWatch = object : CameraManager.TorchCallback() {
        override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
            if (cameraId != flashlightId) return
            if (flashlightOn != enabled) Log.i(TAG, "flashlight ${if (enabled) "on" else "off"}, as Android says")
            flashlightOn = enabled
            if (!enabled && torch && !hasLight(lens) && session != null && !closed) {
                handler.postDelayed({ if (torch && !hasLight(lens) && !flashlightOn && session != null && !closed) flashlight(true) }, 1_000)
            }
        }

        override fun onTorchModeUnavailable(cameraId: String) {
            if (cameraId != flashlightId) return
            if (flashlightOn) Log.i(TAG, "flashlight taken by another app")
            flashlightOn = false
        }
    }

    init {
        runCatching { manager.registerTorchCallback(torchWatch, handler) }.onFailure { Log.w(TAG, "flashlight: Android's word on it not available (${it.javaClass.simpleName})") }
    }

    /** Android's flashlight switched [on] or off; true when it took. */
    private fun flashlight(on: Boolean): Boolean {
        if (!on && !flashlightOn) return true
        val id = flashlightId ?: return false
        return runCatching { manager.setTorchMode(id, on) }
            .onSuccess { flashlightOn = on; Log.i(TAG, "flashlight ${if (on) "on" else "off"} (lens ${lens?.info?.id} has no light of its own)") }
            .onFailure { Log.w(TAG, "flashlight ${if (on) "on" else "off"} with lens ${lens?.info?.id} streaming: refused (${it.javaClass.simpleName}: ${it.message})") }
            .isSuccess
    }

    override fun setWhiteBalance(mode: String): Boolean {
        whiteBalance = when (mode) {
            "auto" -> CameraMetadata.CONTROL_AWB_MODE_AUTO
            "daylight" -> CameraMetadata.CONTROL_AWB_MODE_DAYLIGHT
            "cloudy" -> CameraMetadata.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT
            "incandescent" -> CameraMetadata.CONTROL_AWB_MODE_INCANDESCENT
            "fluorescent" -> CameraMetadata.CONTROL_AWB_MODE_FLUORESCENT
            else -> return false
        }
        handler.post { repeat() }
        return true
    }

    // ------------------------------------------------------------------ the camera (camera thread)

    @SuppressLint("MissingPermission") // CamService checks it before starting
    private fun open() {
        if (closed || !cameraWanted) return // asleep: the lens and settings wait for the next wake
        val lens = lens ?: return onProblem("This phone has no back camera Cam can use")
        val mine = ++generation
        val retry = Runnable { if (generation == mine && device == null) open() }
        openPending = true
        try {
            manager.openCamera(lens.cameraId, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    if (generation == mine) openPending = false
                    if (closed || generation != mine || !cameraWanted) return camera.close()
                    device = camera
                    // Woken for a picture, or a lens borrowed for one (13 Dec): exposure and focus first.
                    stillsNotBefore = android.os.SystemClock.uptimeMillis() + SETTLE_MS
                    startSession()
                }

                override fun onDisconnected(camera: CameraDevice) {
                    // Another app took the camera: try again in a while.
                    if (generation == mine) openPending = false
                    camera.close()
                    if (device != camera) return
                    device = null
                    session = null
                    onProblem("Another app is using the camera")
                    handler.postDelayed(retry, RETRY_MS)
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    if (generation == mine) openPending = false
                    camera.close()
                    if (device != camera && device != null) return
                    device = null
                    session = null
                    onProblem("The camera stopped (error $error)")
                    handler.postDelayed(retry, RETRY_MS)
                }
            }, handler)
        } catch (error: Exception) {
            openPending = false
            Log.w(TAG, "camera not opened", error)
            onProblem("The camera could not be opened")
            handler.postDelayed(retry, RETRY_MS)
        }
    }

    private fun startSession() {
        val camera = device ?: return
        val lens = lens ?: return
        runCatching { session?.close() }
        session = null
        sessionTargets = emptyList()
        stillInSession = false
        val size = videoSize(lens.characteristics)
        // Another lens may not draw at the encoder's size: then a new encoder (and new parameter sets).
        if (encoder != null && (encoder?.width != size.width || encoder?.height != size.height)) {
            encoder?.close()
            encoder = null
            runCatching { jpegReader?.close() }
            jpegReader = null
        }
        if (encoder == null) {
            encoder = CamEncoder(size.width, size.height, settings.fps, (settings.maxBitrateKbps * 1_000 * bitrateShare).toInt(), sink::format, sink::picture)
            jpegReader = jpegSize(lens.characteristics, size).let { jpeg ->
                ImageReader.newInstance(jpeg.width, jpeg.height, ImageFormat.YUV_420_888, 2).apply {
                    setOnImageAvailableListener({ reader -> onYuv(reader) }, handler)
                }
            }
        }
        val targets = listOfNotNull(encoder?.surface, jpegReader?.surface, preview)
        val still = if (stillsWanted && !stillsRefused) stillReaderFor(lens.characteristics, size)?.surface else null
        // No JPEG stream on this lens: the pictures come from the YUV ones, instead of waiting for nothing.
        if (stillsWanted && still == null) stillsRefused = true
        configure(camera, targets, still, withPreview = preview != null)
    }

    /** The still reader for this lens and video shape, made (again) when it doesn't match. */
    private fun stillReaderFor(c: CameraCharacteristics, video: Size): ImageReader? {
        val wanted = stillSize(c, video) ?: return null
        stillReader?.let { if (it.width == wanted.width && it.height == wanted.height) return it }
        runCatching { stillReader?.close() }
        stillReader = runCatching {
            ImageReader.newInstance(wanted.width, wanted.height, ImageFormat.JPEG, 2).apply {
                setOnImageAvailableListener({ reader -> onStill(reader) }, handler)
            }
        }.getOrNull()
        return stillReader
    }

    /** Camera thread: which set-up is the latest; an older one's answer, coming after a newer was asked for, counts for nothing. */
    private var configureGeneration = 0

    @Suppress("DEPRECATION") // the List<Surface> form works back to Android 6
    private fun configure(camera: CameraDevice, targets: List<Surface>, still: Surface?, withPreview: Boolean) {
        val mine = ++configureGeneration
        try {
            camera.createCaptureSession(targets + listOfNotNull(still), object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(created: CameraCaptureSession) {
                    if (closed || device != camera || mine != configureGeneration) return created.close()
                    session = created
                    // The still stream is never in the repeating request: it only takes the pictures asked for.
                    sessionTargets = targets
                    stillInSession = still != null
                    onProblem(null)
                    repeat()
                    // The torch wanted on a lens without a light (after a lens switch or waking): the flashlight switch.
                    if (torch && !hasLight(lens) && !flashlightOn) flashlight(true)
                    encoder?.requestKeyFrame()
                    serveStills()
                }

                override fun onConfigureFailed(failed: CameraCaptureSession) {
                    // A newer set-up was asked for meanwhile (a new preview, a lens): this one's failure says nothing about
                    // the still stream, and setting up again with its old outputs would undo the newer one (18 Dec).
                    if (mine != configureGeneration) return
                    // The screen's preview gone while the camera set up (the screen rebuilt or switched off): without it,
                    // before blaming the still stream (18 Dec: the timelapse fell back to the small YUV pictures for that).
                    if (dropDeadPreview(targets)) return
                    if (still != null) {
                        // The timelapse gives way first: its pictures then come from the YUV ones.
                        Log.w(TAG, "the still stream refused, timelapse pictures from the YUV ones")
                        stillsRefused = true
                        configure(camera, targets, null, withPreview)
                    } else if (withPreview) {
                        // Some phones cannot feed three outputs at once: drop the preview, keep serving.
                        Log.w(TAG, "three outputs refused, serving without the preview")
                        configure(camera, targets.filter { it != preview }, null, withPreview = false)
                    } else {
                        onProblem("The camera refused the video settings")
                    }
                }
            }, handler)
        } catch (error: Exception) {
            if (dropDeadPreview(targets)) return
            Log.w(TAG, "session not created", error)
            onProblem("The camera could not start")
            // Tried again by itself: before, it waited for something else to set the camera up again.
            handler.postDelayed({ if (session == null && device === camera) startSession() }, RETRY_MS)
        }
    }

    /** Camera thread: the preview among [targets] went away (no longer valid): dropped, and the session set up again. */
    private fun dropDeadPreview(targets: List<Surface>): Boolean {
        val dead = preview?.takeIf { it in targets && !it.isValid } ?: return false
        Log.w(TAG, "the screen's preview went away while the camera set up: again without it")
        if (preview === dead) preview = null
        stillsRefused = false
        startSession()
        return true
    }

    private fun request(template: Int = CameraDevice.TEMPLATE_RECORD): CaptureRequest.Builder? {
        val camera = device ?: return null
        val lens = lens ?: return null
        val c = lens.characteristics
        val builder = runCatching { camera.createCaptureRequest(template) }.getOrNull() ?: return null
        if (sessionTargets.isEmpty()) return null
        sessionTargets.forEach(builder::addTarget)
        fpsRange(c)?.let { builder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, it) }
        // Exposure: Android IP Camera's -10..10, spread over the lens's own compensation range.
        val range = c.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)
        if (range != null && range.upper > 0) {
            builder.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, (exposure * range.upper / 10f).roundToInt().coerceIn(range.lower, range.upper))
        }
        builder.set(CaptureRequest.CONTROL_AWB_MODE, whiteBalance)
        builder.set(CaptureRequest.FLASH_MODE, if (torch) CameraMetadata.FLASH_MODE_TORCH else CameraMetadata.FLASH_MODE_OFF)
        applyZoom(builder, c)
        val point = focusPoint
        // The plate's focus for timelapse pictures: on a lens borrowed for one, or the one watched with when nobody tapped.
        val plate = plateFocus?.takeIf { (id, d) ->
            id == lens.info.id && d >= 0f && !findingPlateFocus && (lens != chosen || (stillsWanted && point == null))
        }
        if (lens.info.canFocus && plate != null) {
            builder.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_OFF)
            builder.set(CaptureRequest.LENS_FOCUS_DISTANCE, plate.second)
        } else if (lens.info.canFocus && point != null) {
            builder.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_AUTO)
            focusRegion(c, point)?.let { builder.set(CaptureRequest.CONTROL_AF_REGIONS, arrayOf(it)) }
        } else if (lens.info.canFocus) {
            builder.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
        }
        return builder
    }

    /** The repeating request, again, with the controls as they are now. */
    private fun repeat() {
        val session = session ?: return
        val builder = request() ?: return
        runCatching { session.setRepeatingRequest(builder.build(), focusWatch, handler) }
            .onFailure { Log.w(TAG, "repeating request refused", it) }
    }

    /** Camera thread: the plate's focus, once the lens has locked on it ([findPlateFocus]). */
    private val focusWatch = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(s: CameraCaptureSession, r: CaptureRequest, result: TotalCaptureResult) {
            if (!findingPlateFocus) return
            val state = result.get(CaptureResult.CONTROL_AF_STATE) ?: return
            if (state != CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED && state != CaptureResult.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED) return
            plateFocusFound(result.get(CaptureResult.LENS_FOCUS_DISTANCE), sharp = state == CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED)
        }
    }

    /** The plate's focus for [lens], when it's this print's (a picture in the last [PLATE_FOCUS_FORGET_MS]). */
    private fun plateFocusFor(lens: Lens): Pair<String, Float>? {
        val known = plateFocus ?: return null
        if (known.first != lens.info.id) return null
        if (android.os.SystemClock.uptimeMillis() - plateFocusUsedAt > PLATE_FOCUS_FORGET_MS) return null
        return known
    }

    /** Camera thread: focuses once on the plate's middle (below the toolhead, as the picture stands upright) to learn it. */
    private fun findPlateFocus(lens: Lens) {
        findingPlateFocus = true
        plateFocus = null
        focusPoint = rawPoint(PLATE_POINT, CamTilt.rotation)
        Log.i(TAG, "timelapse: finding the plate's focus (lens ${lens.info.id})")
        triggerFocus()
        handler.removeCallbacks(plateFocusGiveUp)
        handler.postDelayed(plateFocusGiveUp, PLATE_FOCUS_FIND_MS)
    }

    private val plateFocusGiveUp = Runnable { if (findingPlateFocus) plateFocusFound(null, sharp = false) }

    private fun plateFocusFound(dioptres: Float?, sharp: Boolean) {
        handler.removeCallbacks(plateFocusGiveUp)
        findingPlateFocus = false
        focusPoint = null
        val id = lens?.info?.id ?: return
        val d = dioptres?.takeIf { it >= 0f && !it.isNaN() }
        plateFocus = id to (d ?: -1f)
        plateFocusUsedAt = android.os.SystemClock.uptimeMillis()
        Log.i(TAG, if (d == null) "timelapse: the plate's focus not found (lens $id): its own focus as before" else
            "timelapse: the plate's focus is %.2f dioptres (%s), lens %s%s, kept for this print".format(
                d, if (d > 0f) "%.2f m".format(1f / d) else "infinity", id, if (sharp) "" else ", not sharp"))
        repeat()
        // A moment for the lens to move there, then the picture.
        stillsNotBefore = android.os.SystemClock.uptimeMillis() + LENS_MOVE_MS
        serveStills()
    }

    /** A point of the picture as it stands upright, in the camera's own, for a Cam turned [rotation]° clockwise to stand up. */
    private fun rawPoint(upright: Pair<Float, Float>, rotation: Int): Pair<Float, Float> {
        val (u, v) = upright
        return when (((rotation % 360) + 360) % 360) {
            90 -> v to 1f - u
            180 -> 1f - u to 1f - v
            270 -> 1f - v to u
            else -> u to v
        }
    }

    private fun triggerFocus() {
        val session = session ?: return
        repeat()
        val builder = request() ?: return
        builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_CANCEL)
        runCatching { session.capture(builder.build(), null, handler) }
        builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_START)
        runCatching { session.capture(builder.build(), null, handler) }
    }

    private fun applyZoom(builder: CaptureRequest.Builder, c: CameraCharacteristics, zoom: Float = this.zoom) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && c.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE) != null) {
            builder.set(CaptureRequest.CONTROL_ZOOM_RATIO, zoom)
            return
        }
        val active = c.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: return
        if (zoom <= 1f) {
            // Back to the whole sensor (a still after a zoomed live view would otherwise keep its crop).
            @Suppress("DEPRECATION")
            builder.set(CaptureRequest.SCALER_CROP_REGION, active)
            return
        }
        val w = (active.width() / zoom).toInt()
        val h = (active.height() / zoom).toInt()
        val left = active.left + (active.width() - w) / 2
        val top = active.top + (active.height() - h) / 2
        @Suppress("DEPRECATION")
        builder.set(CaptureRequest.SCALER_CROP_REGION, Rect(left, top, left + w, top + h))
    }

    private fun focusRegion(c: CameraCharacteristics, point: Pair<Float, Float>): MeteringRectangle? {
        val active = c.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: return null
        // The zoomed picture is the middle 1/zoom of the sensor.
        val shown = 1f / zoom.coerceAtLeast(1f)
        val x = active.left + active.width() * (0.5f + (point.first - 0.5f) * shown)
        val y = active.top + active.height() * (0.5f + (point.second - 0.5f) * shown)
        val half = (minOf(active.width(), active.height()) * 0.05f).toInt().coerceAtLeast(16)
        val left = (x.toInt() - half).coerceIn(active.left, active.right - 2 * half)
        val top = (y.toInt() - half).coerceIn(active.top, active.bottom - 2 * half)
        return MeteringRectangle(left, top, 2 * half, 2 * half, MeteringRectangle.METERING_WEIGHT_MAX)
    }

    private fun minZoom(): Float =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) lens?.characteristics?.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)?.lower ?: 1f else 1f

    private fun maxZoom(): Float {
        val c = lens?.characteristics ?: return 1f
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) c.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)?.let { return it.upper }
        return c.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM) ?: 1f
    }

    // ------------------------------------------------------------------ stills (Cam's own timelapse)

    /**
     * One JPEG at the camera's best for a timelapse (#45), or null. Blocks up to [timeoutMs]. The first
     * one adds a still stream to the session (a short pause in the video); it stays while pictures keep
     * being asked for and leaves after [STILLS_IDLE_MS] without one. Where the camera won't take the extra
     * stream, the picture is made from the YUV ones instead (at most 1280 wide).
     */
    /** The lens the last timelapse picture was taken with (its id), for keeping a video to one lens. */
    @Volatile var lastStillLens: String? = null
        private set

    fun takeStill(timeoutMs: Long = 10_000): ByteArray? {
        val done = java.util.concurrent.CountDownLatch(1)
        val result = java.util.concurrent.atomic.AtomicReference<ByteArray?>()
        val waiter = StillWaiter { jpeg ->
            result.set(jpeg)
            done.countDown()
        }
        handler.post {
            stillWaiters.addLast(waiter)
            handler.removeCallbacks(stillsIdle)
            handler.postDelayed(stillsIdle, STILLS_IDLE_MS)
            if (!stillsWanted) {
                stillsWanted = true
                applyAwake() // asleep: the camera opens, and its session serves the picture
                startSession() // serves the picture once the session is up again
            } else {
                serveStills()
            }
        }
        if (!done.await(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)) {
            waiter.abandoned = true
            Log.w(TAG, "timelapse picture: none within $timeoutMs ms")
            return null
        }
        return result.get()
    }

    private val stillsIdle = Runnable {
        stillsWanted = false
        stillsRefused = false
        if (stillInSession) startSession() // the still stream leaves the session
        applyAwake() // and the camera sleeps if nothing else wants it
    }

    /** Camera thread: takes the next picture asked for, if the session is ready for it. */
    private fun serveStills() {
        while (stillWaiters.firstOrNull()?.abandoned == true) stillWaiters.removeFirst()
        if (stillWaiters.isEmpty() || stillInFlight) return
        val wait = stillsNotBefore - android.os.SystemClock.uptimeMillis()
        if (wait > 0) {
            handler.removeCallbacks(serveLater)
            handler.postDelayed(serveLater, wait)
            return
        }
        val session = session ?: return
        // The plate's focus first, once a print, on a lens that focuses (19 Dec).
        lens?.takeIf { it.info.canFocus }?.let { current ->
            if (findingPlateFocus) return
            if (plateFocusFor(current) == null) return findPlateFocus(current)
            plateFocusUsedAt = android.os.SystemClock.uptimeMillis()
        }
        val reader = stillReader
        if (stillInSession && reader != null && !stillsRefused) {
            val builder = request(CameraDevice.TEMPLATE_VIDEO_SNAPSHOT) ?: run {
                // LEGACY cameras refuse the snapshot-while-recording template: the YUV pictures it is.
                Log.w(TAG, "no snapshot template here, timelapse pictures from the YUV ones")
                stillsRefused = true
                yuvStillWanted = true
                return
            }
            builder.addTarget(reader.surface)
            builder.set(CaptureRequest.JPEG_QUALITY, STILL_QUALITY)
            // The timelapse jumped with whatever the live view was zoomed to. Its pictures are always
            // the lens's own view; the live view keeps its zoom.
            lens?.let { applyZoom(builder, it.characteristics, it.startZoom) }
            lastStillLens = lens?.info?.id
            stillInFlight = true
            val capture = ++stillCaptures
            // A capture that never answers (no picture, no failure) must not hold up every later one.
            handler.postDelayed({
                if (stillInFlight && stillCaptures == capture) {
                    Log.w(TAG, "timelapse picture: no answer from the camera")
                    stillInFlight = false
                    completeStill(null)
                }
            }, STILL_ANSWER_MS)
            val sent = runCatching {
                session.capture(builder.build(), object : CameraCaptureSession.CaptureCallback() {
                    override fun onCaptureFailed(s: CameraCaptureSession, r: CaptureRequest, failure: CaptureFailure) {
                        Log.w(TAG, "timelapse picture failed (${failure.reason})")
                        stillInFlight = false
                        completeStill(null)
                    }
                }, handler)
            }.isSuccess
            if (!sent) {
                stillInFlight = false
                completeStill(null)
            }
        } else if (!stillsWanted || stillsRefused) {
            yuvStillWanted = true // onYuv makes it from the next picture
        }
    }

    private fun onStill(reader: ImageReader) {
        val image = runCatching { reader.acquireNextImage() }.getOrNull() ?: return
        val jpeg = image.use {
            val buffer = it.planes[0].buffer
            ByteArray(buffer.remaining()).also(buffer::get)
        }
        // A picture from a capture already given up on (after STILL_ANSWER_MS) belongs to nobody now.
        if (!stillInFlight) return
        stillInFlight = false
        completeStill(jpeg)
    }

    // ------------------------------------------------------------------ what the camera saw around a timelapse picture

    /**
     * Where the moments around each timelapse picture are written, one line each, to make ours as smooth as Bambu's.
     * Kept in a file: the system log holds only a few hours. Read it to learn when the printer parks its head at
     * a layer (the change between pictures drops to near nothing) and how late our still comes, before tuning the moment.
     */
    @Volatile var traceLog: java.io.File? = null
    private var traceStartNs = 0L
    private var traceLabel = ""
    private var traceWoke = false
    private var tracePrevious: IntArray? = null
    private var traceStillMs = -1L
    private var traceLens: String? = null
    private val traceSteps = StringBuilder()

    /** A timelapse picture is asked for now ([label]: its layer): the next [TRACE_MS] are traced. */
    fun traceMotion(label: String) = handler.post {
        if (traceStartNs != 0L) writeTrace()
        traceStartNs = System.nanoTime()
        traceLabel = label
        traceWoke = sleeping
        tracePrevious = null
        traceStillMs = -1L
        traceLens = lens?.info?.id
        traceSteps.setLength(0)
        // Only this trace's: a picture under 4 s later starts another, which this timer must not cut short.
        val mine = traceStartNs
        handler.postDelayed({ if (traceStartNs == mine) writeTrace() }, TRACE_MS + 1_000)
    }

    private fun traceFrame(image: android.media.Image, nowNs: Long) {
        if (traceStartNs == 0L) return
        val ms = (nowNs - traceStartNs) / 1_000_000
        if (ms > TRACE_MS) return writeTrace()
        val grid = lumaGrid(image, TRACE_COLUMNS, TRACE_ROWS)
        // Another lens (the wide one's picture can come right after): marked, and not compared across.
        val lensNow = lens?.info?.id
        if (lensNow != traceLens) {
            traceLens = lensNow
            traceSteps.append("lens:").append(lensNow ?: "?").append(' ')
            tracePrevious = null
        }
        tracePrevious?.let { before ->
            var sum = 0L
            for (i in grid.indices) sum += kotlin.math.abs(grid[i] - before[i])
            traceSteps.append(ms).append(':').append(sum / grid.size).append(' ')
        }
        tracePrevious = grid
    }

    private fun writeTrace() {
        val line = "${java.text.SimpleDateFormat("MM-dd HH:mm:ss", java.util.Locale.ROOT).format(java.util.Date())} $traceLabel" +
            " camera ${if (traceWoke) "woke for it" else "awake"}, still at ${if (traceStillMs >= 0) "+$traceStillMs ms" else "none in the window"}," +
            " change ms:level ${traceSteps.toString().trim().ifEmpty { "(no pictures)" }}"
        traceStartNs = 0L
        Log.i(TAG, "timelapse moment: $line")
        val file = traceLog ?: return
        runCatching {
            // At most about 300 kB: the older half goes when it's full.
            if (file.length() > 300_000) file.writeText(file.readText().takeLast(150_000))
            file.appendText(line + "\n")
        }.onFailure { Log.w(TAG, "timelapse moment not kept: ${it.javaClass.simpleName}") }
    }

    private fun completeStill(jpeg: ByteArray?) {
        if (traceStartNs != 0L && traceStillMs < 0 && jpeg != null) traceStillMs = (System.nanoTime() - traceStartNs) / 1_000_000
        while (true) {
            val waiter = stillWaiters.removeFirstOrNull() ?: break
            if (waiter.abandoned) continue
            waiter.done(jpeg)
            break
        }
        serveStills()
    }

    /** A JPEG picture for the HTTP server, at most [JPEG_EVERY_MS] apart and only while someone wants one. */
    /**
     * The remote link's video ([CamRemote]): each YUV picture, at most [TAP_EVERY_MS] apart, on the
     * camera thread, while set. The picture is only valid during the call.
     */
    @Volatile var frameTap: ((Image) -> Unit)? = null
    private var lastTapAt = 0L

    /**
     * Motion alerts (#45): a picture's brightness grid ([CamMotion]) at most every [MOTION_EVERY_MS], on
     * the camera thread, while set. Its second argument makes a small JPEG of that picture: call it
     * during the call only.
     */
    @Volatile var motionTap: ((grid: IntArray, thumbnail: () -> ByteArray?) -> Unit)? = null
    private var lastMotionAt = 0L

    private var yuvSince = 0L
    private var yuvCount = 0

    private fun onYuv(reader: ImageReader) {
        val image = runCatching { reader.acquireLatestImage() }.getOrNull() ?: return
        image.use {
            val now = System.nanoTime()
            traceFrame(image, now)
            if (yuvStillWanted) {
                // A timelapse picture where the camera has no still stream: this one, at good quality (with the live
                // view's zoom: these cameras give no other picture).
                yuvStillWanted = false
                lastStillLens = lens?.info?.id
                val nv21 = toNv21(image)
                val width = image.width
                val height = image.height
                jpegWorker.execute {
                    val jpeg = nv21?.let { compressNv21(it, width, height, quality = STILL_QUALITY.toInt()) }
                    handler.post { completeStill(jpeg) }
                }
            }
            if (frameTap != null) {
                // While the remote link watches: how often the camera hands over a YUV picture.
                if (yuvSince == 0L) yuvSince = now
                yuvCount++
                if (now - yuvSince >= 10_000_000_000L) {
                    Log.i(TAG, "YUV pictures: ${yuvCount / 10.0}/s at ${image.width}x${image.height}")
                    yuvSince = now
                    yuvCount = 0
                }
            }
            frameTap?.let { tap ->
                // Half the gap is enough: each copy takes about 30 ms, so the next picture often comes in
                // right after it; a 50 ms (or 40 ms) gate then skipped every other one and the link got 10
                // a second out of the camera's 20 (measured on a test phone).
                if (now - lastTapAt >= TAP_EVERY_MS * 500_000) {
                    lastTapAt = now
                    runCatching { tap(image) }.onFailure { Log.w(TAG, "remote picture not taken", it) }
                }
            }
            motionTap?.let { tap ->
                if (now - lastMotionAt >= MOTION_EVERY_MS * 1_000_000) {
                    lastMotionAt = now
                    runCatching { tap(lumaGrid(image, CamMotion.COLUMNS, CamMotion.ROWS)) { thumbnail(image) } }
                        .onFailure { Log.w(TAG, "motion check failed", it) }
                }
            }
            if (!sink.wantsJpeg || now - lastJpegAt < JPEG_EVERY_MS * 1_000_000) return
            // Only the copy happens here, on the camera thread; the compression on its own thread. Both on this
            // thread held the camera's picture for about 0.3 s each time (a byte-by-byte copy, then the JPEG),
            // and with 2 slots in this reader the camera then dropped pictures from the video stream too
            // (the live view lagged while JPEGs were being pulled).
            if (!jpegBusy.compareAndSet(false, true)) return
            lastJpegAt = now
            val copyStarted = System.nanoTime()
            val nv21 = toNv21(image)
            if (nv21 == null) {
                jpegBusy.set(false)
                return
            }
            noteJpegCopy(System.nanoTime() - copyStarted, now)
            val width = image.width
            val height = image.height
            val stamp = image.timestamp / 1_000
            jpegWorker.execute {
                try {
                    compressNv21(nv21, width, height)?.let { sink.jpeg(it, stamp) }
                } finally {
                    jpegBusy.set(false)
                }
            }
        }
    }

    private fun noteJpegCopy(nanos: Long, now: Long) {
        if (jpegSince == 0L) jpegSince = now
        jpegCount++
        jpegCopyNanos += nanos
        if (now - jpegSince >= 10_000_000_000L) {
            Log.i(TAG, "JPEG pictures: ${jpegCount / 10.0}/s, copy ${jpegCopyNanos / jpegCount / 1_000_000} ms on the camera thread")
            jpegSince = now
            jpegCount = 0
            jpegCopyNanos = 0
        }
    }

    // ------------------------------------------------------------------ choosing lenses and sizes

    private fun zoomOf(lens: Lens?): Float = lens?.startZoom ?: 1f

    /**
     * The lenses a timelapse takes a picture with: the main one (1x) and the widest, when the phone has one wider. One
     * lens: just that.
     */
    fun timelapseLenses(): List<String> {
        val main = lenses.firstOrNull { it.info.relativeZoom == 1f } ?: chosen ?: return emptyList()
        val widest = lenses.minByOrNull { it.info.relativeZoom }?.takeIf { it.info.relativeZoom < main.info.relativeZoom }
        // The lens watched with first: no switch for its picture, and its video is the main one.
        return listOfNotNull(main.info.id, widest?.info?.id).sortedByDescending { it == chosen?.info?.id }
    }

    /** The lens chosen to watch with (another one may be taking a timelapse's picture just now). */
    fun chosenLens(): String? = chosen?.info?.id

    /** "wide", "normal" or "zoom": what a lens is, for naming its timelapse. */
    fun lensKind(id: String): String? = lenses.firstOrNull { it.info.id == id }?.info?.relativeZoom?.let { relative ->
        when {
            relative < 1f -> "wide"
            relative == 1f -> "normal"
            else -> "zoom"
        }
    }

    private fun findLenses(): List<Lens> {
        val found = manager.cameraIdList.mapNotNull { id ->
            val c = runCatching { manager.getCameraCharacteristics(id) }.getOrNull() ?: return@mapNotNull null
            if (c.get(CameraCharacteristics.LENS_FACING) != CameraMetadata.LENS_FACING_BACK) return@mapNotNull null
            val caps = c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: return@mapNotNull null
            if (CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_BACKWARD_COMPATIBLE !in caps) return@mapNotNull null
            val focal = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.minOrNull() ?: return@mapNotNull null
            val sensor = c.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE) ?: return@mapNotNull null
            id to (c to equivalentFocalLength(focal, sensor.width, sensor.height))
        }
        if (found.isEmpty()) return emptyList()
        val mainEquivalent = (found.firstOrNull { it.first == "0" } ?: found.first()).second.second
        val listed = found.map { (id, pair) ->
            val (c, equivalent) = pair
            val relative = relativeZoom(equivalent, mainEquivalent)
            Lens(CamLens(id, lensLabel(relative), relative, canFocus(c)), c)
        }
        // Lenses only reachable by zooming a logical camera (a Galaxy S10+'s telephoto), unless listed already.
        val hidden = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            found.flatMap { (id, pair) -> hiddenLenses(id, pair.first, pair.second, mainEquivalent) }
                .filter { h -> listed.none { kotlin.math.abs(it.info.relativeZoom - h.info.relativeZoom) < 0.15f } }
        } else {
            emptyList()
        }
        // A phone can list the same lens twice (a logical camera and its physical one): keep the first.
        return (listed + hidden)
            .distinctBy { it.info.relativeZoom }
            .sortedBy { it.info.relativeZoom }
    }

    /**
     * The lenses inside a logical camera that it reaches by zooming: each becomes a lens of its own,
     * which opens the logical camera at that zoom (the phone then switches to the lens itself).
     */
    @androidx.annotation.RequiresApi(Build.VERSION_CODES.R)
    private fun hiddenLenses(logicalId: String, c: CameraCharacteristics, logicalEquivalent: Float, mainEquivalent: Float): List<Lens> {
        val caps = c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: return emptyList()
        if (CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA !in caps) return emptyList()
        val range = c.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE) ?: return emptyList()
        return c.physicalCameraIds.mapNotNull { physicalId ->
            val p = runCatching { manager.getCameraCharacteristics(physicalId) }.getOrNull() ?: return@mapNotNull null
            val focal = p.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.minOrNull() ?: return@mapNotNull null
            val sensor = p.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE) ?: return@mapNotNull null
            val equivalent = equivalentFocalLength(focal, sensor.width, sensor.height)
            val ratio = relativeZoom(equivalent, logicalEquivalent)
            if (!hiddenLensReachable(ratio, range.lower, range.upper)) return@mapNotNull null
            val relative = relativeZoom(equivalent, mainEquivalent)
            // Focus requests go to the logical camera, so it is its focus that counts.
            Lens(CamLens("$logicalId@$ratio", lensLabel(relative), relative, canFocus(c)), c, cameraId = logicalId, startZoom = ratio)
        }
    }

    private fun canFocus(c: CameraCharacteristics) = (c.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f) > 0f

    /** 16:9 at the height asked for, or the nearest below it. */
    private fun videoSize(c: CameraCharacteristics): Size {
        val sizes = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)?.getOutputSizes(MediaRecorder::class.java).orEmpty()
        val wide = sizes.filter { it.width * 9 == it.height * 16 && it.height <= settings.height && it.width <= 1920 }
        return wide.maxByOrNull { it.height } ?: sizes.filter { it.height <= settings.height }.maxByOrNull { it.width * it.height } ?: Size(1280, 720)
    }

    /** The timelapse's pictures: the camera's largest JPEG of the video's shape, 4K at most (as the video Cam makes of them). */
    private fun stillSize(c: CameraCharacteristics, video: Size): Size? {
        val sizes = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)?.getOutputSizes(ImageFormat.JPEG).orEmpty()
            .filter { it.width <= 3840 && it.height <= 3840 }
        return sizes.filter { it.width * video.height == it.height * video.width }.maxByOrNull { it.width }
            ?: sizes.maxByOrNull { it.width * it.height }
    }

    /** The JPEG pictures: the same shape as the video, at most 1280 wide (enough for snapshots, light to make). */
    private fun jpegSize(c: CameraCharacteristics, video: Size): Size {
        val sizes = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)?.getOutputSizes(ImageFormat.YUV_420_888).orEmpty()
        return sizes.filter { it.width * video.height == it.height * video.width && it.width <= 1280 }.maxByOrNull { it.width }
            ?: sizes.filter { it.width <= 1280 }.maxByOrNull { it.width * it.height }
            ?: Size(640, 480)
    }

    private fun fpsRange(c: CameraCharacteristics): Range<Int>? {
        val ranges = c.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES) ?: return null
        if (lookingOnly && !stillsWanted) ranges.minByOrNull { it.upper }?.let { return it }
        val fps = frameRateCap?.let { minOf(it, settings.fps) } ?: settings.fps
        return ranges.firstOrNull { it.lower == fps && it.upper == fps }
            ?: ranges.filter { it.upper == fps }.maxByOrNull { it.lower }
            // A capped rate the camera doesn't list: the fastest range that stays under the cap, else as before.
            ?: ranges.filter { frameRateCap != null && it.upper <= fps }.maxByOrNull { it.upper }
            ?: ranges.maxByOrNull { it.upper }
    }

    // ------------------------------------------------------------------ closing

    private fun closeCamera() {
        generation++
        openPending = false
        if (flashlightOn) flashlight(false)
        runCatching { session?.close() }
        session = null
        runCatching { device?.close() }
        device = null
    }

    override fun close() {
        closed = true
        runCatching { manager.unregisterTorchCallback(torchWatch) }
        handler.post {
            closeCamera()
            encoder?.close()
            encoder = null
            runCatching { jpegReader?.close() }
            jpegReader = null
            runCatching { stillReader?.close() }
            stillReader = null
            while (stillWaiters.isNotEmpty()) stillWaiters.removeFirst().done(null)
        }
        thread.quitSafely()
        thread.join(2_000)
    }

    internal companion object {
        const val TAG = "CamPipeline"
        const val RETRY_MS = 5_000L
        const val JPEG_EVERY_MS = 150L

        /** The still stream leaves the session after this long without a timelapse picture. */
        const val STILLS_IDLE_MS = 30 * 60 * 1000L
        const val STILL_QUALITY: Byte = 92
        const val STILL_ANSWER_MS = 5_000L

        /** How long a camera just opened gets to set its exposure and focus before a timelapse picture. */
        const val SETTLE_MS = 1_000L

        /** Where the timelapse focuses to find the plate's distance: the middle, below the toolhead, as the picture stands upright. */
        val PLATE_POINT = 0.5f to 0.58f

        /** How long the lens may take to lock on the plate before the picture is taken with its own focus. */
        const val PLATE_FOCUS_FIND_MS = 3_000L

        /** The lens moving to the plate's focus before a picture. */
        const val LENS_MOVE_MS = 300L

        /** No timelapse picture for this long: the next print finds the plate's focus again (the camera may have moved). */
        const val PLATE_FOCUS_FORGET_MS = 2 * 60 * 60 * 1000L

        /** Motion is looked for twice a second. */
        const val MOTION_EVERY_MS = 500L

        /** How long after a timelapse picture is asked for the camera's pictures are traced, and the grid they're read at. */
        const val TRACE_MS = 3_000L
        const val TRACE_COLUMNS = 32
        const val TRACE_ROWS = 18

        /** Each cell's mean brightness (a few dozen pixels each, on the camera thread: well under a millisecond). */
        internal fun lumaGrid(image: Image, columns: Int, rows: Int): IntArray {
            val plane = image.planes[0]
            val buffer = plane.buffer
            val rowStride = plane.rowStride
            val pixelStride = plane.pixelStride
            val cellWidth = image.width / columns
            val cellHeight = image.height / rows
            val step = maxOf(1, minOf(cellWidth, cellHeight) / 6)
            val grid = IntArray(columns * rows)
            for (r in 0 until rows) {
                for (c in 0 until columns) {
                    var sum = 0
                    var count = 0
                    var y = r * cellHeight + step / 2
                    while (y < (r + 1) * cellHeight) {
                        var x = c * cellWidth + step / 2
                        while (x < (c + 1) * cellWidth) {
                            sum += buffer.get(y * rowStride + x * pixelStride).toInt() and 0xFF
                            count++
                            x += step
                        }
                        y += step
                    }
                    grid[r * columns + c] = if (count > 0) sum / count else 0
                }
            }
            return grid
        }

        /** A small JPEG of the picture (about 430 wide from 1280), for a motion alert: it goes through the relays, 24 KB at most. */
        internal fun thumbnail(image: Image, maxWidth: Int = 480): ByteArray? {
            val step = maxOf(1, (image.width + maxWidth - 1) / maxWidth)
            val width = (image.width / step) and 1.inv()
            val height = (image.height / step) and 1.inv()
            if (width < 2 || height < 2) return null
            val (yPlane, uPlane, vPlane) = image.planes
            val y = yPlane.buffer
            val u = uPlane.buffer
            val v = vPlane.buffer
            val nv21 = ByteArray(width * height * 3 / 2)
            var at = 0
            for (row in 0 until height) {
                val base = row * step * yPlane.rowStride
                for (col in 0 until width) nv21[at++] = y.get(base + col * step * yPlane.pixelStride)
            }
            for (row in 0 until height / 2) {
                val uBase = row * step * uPlane.rowStride
                val vBase = row * step * vPlane.rowStride
                for (col in 0 until width / 2) {
                    nv21[at++] = v.get(vBase + col * step * vPlane.pixelStride)
                    nv21[at++] = u.get(uBase + col * step * uPlane.pixelStride)
                }
            }
            // Sealed and base64'd twice on the way, 24 KB becomes about 43 KB: public relays take 64 KB events.
            return compressNv21(nv21, width, height, quality = 70)?.takeIf { it.size <= 24_000 }
                ?: compressNv21(nv21, width, height, quality = 45)?.takeIf { it.size <= 34_000 }
                ?: compressNv21(nv21, width, height, quality = 25)
        }

        /** The remote link gets at most 20 pictures a second. */
        const val TAP_EVERY_MS = 50L

        /** JPEG compression, off the camera thread (one picture at a time; the camera thread skips while busy). */
        private val jpegWorker = java.util.concurrent.Executors.newSingleThreadExecutor { task ->
            Thread(task, "cam-jpeg").apply { isDaemon = true; priority = Thread.NORM_PRIORITY - 1 }
        }

        /** A YUV_420_888 picture as JPEG (through NV21, which YuvImage takes), honouring row and pixel strides. */
        internal fun toJpeg(image: Image): ByteArray? {
            val nv21 = toNv21(image) ?: return null
            return compressNv21(nv21, image.width, image.height)
        }

        /**
         * A YUV_420_888 picture copied as NV21, quickly enough for the camera thread: whole rows at a time
         * into arrays, then interleaved there. Reading the chroma byte by byte from the buffers took most of
         * the 0.3 s the JPEG step held the camera for.
         */
        internal fun toNv21(image: Image): ByteArray? {
            val width = image.width
            val height = image.height
            val (yPlane, uPlane, vPlane) = image.planes.takeIf { it.size == 3 } ?: return null
            val nv21 = ByteArray(width * height * 3 / 2)
            var at = 0
            val y = yPlane.buffer
            for (row in 0 until height) {
                y.position(row * yPlane.rowStride)
                y.get(nv21, at, width)
                at += width
            }
            val u = uPlane.buffer
            val v = vPlane.buffer
            val uStep = uPlane.pixelStride
            val vStep = vPlane.pixelStride
            val uRow = ByteArray(uPlane.rowStride)
            val vRow = ByteArray(vPlane.rowStride)
            for (row in 0 until height / 2) {
                u.position(row * uPlane.rowStride)
                u.get(uRow, 0, minOf(uRow.size, u.remaining()))
                v.position(row * vPlane.rowStride)
                v.get(vRow, 0, minOf(vRow.size, v.remaining()))
                var ui = 0
                var vi = 0
                for (col in 0 until width / 2) {
                    nv21[at++] = vRow[vi]
                    nv21[at++] = uRow[ui]
                    ui += uStep
                    vi += vStep
                }
            }
            return nv21
        }

        internal fun compressNv21(nv21: ByteArray, width: Int, height: Int, quality: Int = 80): ByteArray? {
            val out = ByteArrayOutputStream(width * height / 4)
            return if (YuvImage(nv21, ImageFormat.NV21, width, height, null).compressToJpeg(Rect(0, 0, width, height), quality, out)) out.toByteArray() else null
        }
    }
}

/** The 35 mm equivalent focal length, to compare lenses with different sensors (sizes in mm). */
internal fun equivalentFocalLength(focalMm: Float, sensorWidthMm: Float, sensorHeightMm: Float): Float =
    focalMm * 43.27f / kotlin.math.hypot(sensorWidthMm, sensorHeightMm)

/**
 * Whether a lens inside a logical camera, [ratio] times closer than the camera's own lens, is worth
 * a button: not the camera's own lens again (0.8 to 1.5), and within the zoom the camera allows.
 */
internal fun hiddenLensReachable(ratio: Float, zoomMin: Float, zoomMax: Float): Boolean =
    (ratio < 0.8f || ratio > 1.5f) && ratio >= zoomMin && ratio <= zoomMax

/** How much closer a lens sees than the main one, to a tenth (0.5, 1, 3). */
internal fun relativeZoom(equivalent: Float, mainEquivalent: Float): Float = ((equivalent / mainEquivalent) * 10).roundToInt() / 10f

/** As the lens buttons show it: "0.5x", "1x", "3x" (from 2x on, whole numbers, as phones name them). */
internal fun lensLabel(relative: Float): String = when {
    relative >= 2f -> "${relative.roundToInt()}x"
    relative == relative.toInt().toFloat() -> "${relative.toInt()}x"
    else -> "${relative}x"
}

/** How much of the highest bitrate the phone can afford at an Android thermal status (PowerManager.THERMAL_STATUS_*). */
internal fun bitrateShareFor(thermalStatus: Int): Float = when {
    thermalStatus <= 1 -> 1f // none, light
    thermalStatus == 2 -> 0.6f // moderate
    thermalStatus == 3 -> 0.35f // severe
    else -> 0.2f // critical and worse: keep a picture, just a soft one
}
