package dev.skye.orcahandy.camcore

/*
 * OrcaHandy Cam (issue #45): an app that turns a spare phone into the
 * printer's camera. This file is the contract between the camera (the Cam app's Camera2
 * pipeline) and what serves it to viewers:
 *
 *  - CamRtspServer (RTSP, H.264 over TCP-interleaved RTP, Digest authentication): what
 *    OrcaHandy plays. Port CAM_RTSP_PORT, path CAM_RTSP_PATH.
 *  - CamHttpServer: the web page (any browser, OrcaSlicer's custom camera source), MJPEG at
 *    /video/mjpeg, a snapshot at /snapshot.jpg, and the control API, which is the Android IP
 *    Camera app's (GET /control/status, GET /?camera=, ?zoom=, ?exposure=, ?focus_point=x,y,
 *    ?focus_refocus=1), so OrcaHandy's existing IP camera controls work with Cam as they are.
 *    Port CAM_HTTP_PORT.
 *  - CamPairing: the pairing link OrcaHandy reads from Cam's QR code.
 *
 * Secure by default: every stream and control needs the pairing password (CamAccess), unless
 * the owner turns on "open on my home network" for tools such as OrcaSlicer.
 */

/** Android IP Camera's ports, so cameras added for that app and Cam are found the same way. */
const val CAM_RTSP_PORT = 8554
const val CAM_HTTP_PORT = 4444
const val CAM_RTSP_PATH = "/live"

/** A lens the phone offers. [id] is the value of `?camera=` (Camera2's id, as Android IP Camera uses it). */
data class CamLens(
    val id: String,
    /** As the lens buttons show it: "0.5x", "1x", "3x". */
    val label: String,
    /** How much closer it sees than the main lens (0.5 for an ultrawide, 1 for the main lens). */
    val relativeZoom: Float,
    /** False for fixed-focus lenses (most ultrawides). */
    val canFocus: Boolean,
)

/** What the camera says about itself: control/status and the web page show it. */
data class CamStatus(
    val streaming: Boolean,
    val viewers: Int,
    /** Milliseconds since the camera's last frame, or -1 before the first. */
    val frameAgeMs: Long,
    /** The lens streaming now ([CamLens.id]), or null before the camera opened. */
    val lens: String?,
    val lenses: List<CamLens>,
    /** The zoom ratio on the lens (1 = no zoom). */
    val zoom: Float,
    /** Exposure compensation on Android IP Camera's scale, -10 to 10. */
    val exposure: Int,
    val torch: Boolean,
    /** The encoded picture, and frames per second the camera aims for. */
    val width: Int,
    val height: Int,
    val fps: Int,
    /** How far the lens on show zooms (1 to 1 when it cannot). */
    val zoomMin: Float = 1f,
    val zoomMax: Float = 1f,
    /** The lens on show can focus on a spot, and the phone has a torch. */
    val canFocus: Boolean = false,
    val hasTorch: Boolean = false,
    /** The spare phone's own state, for OrcaHandy to show (Cam has no screen anyone looks at): its battery... */
    val battery: Int? = null,
    val charging: Boolean? = null,
    /** ...plugged in but losing charge all the same (a weak USB port while streaming)... */
    val falling: Boolean? = null,
    /** ...Android's thermal status (0 cool ... 6 about to shut down)... */
    val thermal: Int? = null,
    /** ...and the picture's quality now, a percentage of the full bitrate, with why it is lower. */
    val quality: Int? = null,
    val qualityReason: String? = null,
    /** The camera is closed while nobody needs it: it opens again for the next viewer or picture. */
    val sleeping: Boolean = false,
    /**
     * Degrees clockwise to turn the picture so it's upright, from how the phone is mounted (0, 90, 180 or 270; [CamTurn]).
     * Some cameras can't turn their own picture, so OrcaHandy turns it on show.
     */
    val rotation: Int = 0,
)

/**
 * Which way up a mounted phone's picture is, from its accelerometer: Android's own orientation math (as its
 * OrientationEventListener and the JPEG orientation example), with a dead zone between the quarters so a phone at an
 * angle doesn't flap between two.
 */
object CamTurn {
    /**
     * The phone's orientation, 0 (natural, top up), 90 (left side up), 180 (upside down) or 270 (right side up), from one
     * accelerometer reading ([x], [y], [z] in m/s²), or null when it lies too flat to tell or sits between two quarters.
     */
    fun deviceOrientation(x: Float, y: Float, z: Float): Int? {
        val gx = -x
        val gy = -y
        val gz = -z
        if ((gx * gx + gy * gy) * 4 < gz * gz) return null
        val angle = kotlin.math.atan2(-gy.toDouble(), gx.toDouble()) * 180 / kotlin.math.PI
        val orientation = ((90 - kotlin.math.round(angle).toInt()) % 360 + 360) % 360
        val quarter = (orientation + 45) / 90 % 4
        val off = kotlin.math.abs(orientation - quarter * 90).let { minOf(it, 360 - it) }
        return if (off <= 30) quarter * 90 else null
    }

    /** Degrees clockwise to turn a back camera's picture upright: its sensor's own turn plus the phone's ([deviceOrientation]). */
    fun pictureTurn(sensorOrientation: Int, deviceOrientation: Int): Int = ((sensorOrientation + deviceOrientation) % 360 + 360) % 360
}

/**
 * What viewers may ask of the camera. The Cam app implements it; the HTTP server calls it.
 * Every call returns at once (the camera does the work on its own thread) and says whether
 * the request was taken: false for an unknown lens, a value out of range, or a lens that
 * cannot do it (focus on a fixed-focus lens).
 */
interface CamControls {
    fun status(): CamStatus

    fun setLens(id: String): Boolean

    fun setZoom(ratio: Float): Boolean

    /** -10 to 10. */
    fun setExposure(ev: Int): Boolean

    /** Focus and lock on a spot: fractions of the picture, 0 to 1, the top left is 0,0. */
    fun focusAt(x: Float, y: Float): Boolean

    /** Focus again on the spot held. */
    fun refocus(): Boolean

    fun setTorch(on: Boolean): Boolean

    /** "auto", "daylight", "cloudy", "incandescent" or "fluorescent". */
    fun setWhiteBalance(mode: String): Boolean

    /**
     * The TURN relay for the link away from home, set from OrcaHandy (Cam has no screen for it):
     * "turn:host:port" with its user and password, or an empty [url] for none. A setting, so the
     * HTTP server only takes it with the pairing password, even when open on the home network.
     */
    fun setTurnRelay(url: String, user: String, password: String): Boolean = false
}

/**
 * Who may watch and control. [password] is the pairing password (shown only in Cam's QR code
 * and settings, never logged). With [open], the home network needs no password (for
 * OrcaSlicer and the like); nothing ever listens beyond the local network and Tailscale.
 */
class CamAccess(val password: String, val username: String = CAM_USERNAME, val open: Boolean = false) {
    init {
        require(password.length >= 12) { "the pairing password is too short" }
    }

    override fun toString(): String = "CamAccess(username=$username, open=$open, password=<redacted>)"
}

const val CAM_USERNAME = "orcahandy"
