package dev.skye.orcahandy.cam

import android.view.Surface
import dev.skye.orcahandy.camcore.CamStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** What the service tells the screens. */
data class CamState(
    /** The camera is running and serving. */
    val running: Boolean = false,
    /** Why it is not, in plain words ("Camera permission needed", "Another app is using the camera"). */
    val problem: String? = null,
    /** The camera's own status (lens, zoom, exposure, viewers...), once it opened. */
    val status: CamStatus? = null,
    /** Where viewers reach it now: local network addresses first, then Tailscale ones. */
    val addresses: List<String> = emptyList(),
    /** RTSP and MJPEG viewers now. */
    val rtspViewers: Int = 0,
    val mjpegViewers: Int = 0,
    /** Viewers through the internet (the remote link). */
    val remoteViewers: Int = 0,
)

/**
 * The link between the screens and [CamService]: the service publishes its state here, and the
 * screen hands it a preview surface while it is open (null when it closes). Main thread only.
 */
object CamLink {
    val state: StateFlow<CamState> get() = mutableState
    internal val mutableState = MutableStateFlow(CamState())

    /** Set by the screen; the service draws the camera's preview into it while it is not null. */
    @Volatile
    var previewSurface: Surface? = null
        set(value) {
            field = value
            onPreviewChanged?.invoke(value)
        }

    /** Set by the service while it runs. */
    @Volatile
    internal var onPreviewChanged: ((Surface?) -> Unit)? = null

    /** Cam's own timelapses while the camera runs (debug builds drive them from adb, CamDebugReceiver). */
    @Volatile
    internal var timelapse: dev.skye.orcahandy.camcore.CamTimelapse? = null

    /** Debug builds: until when the motion checks are logged, as if a phone wanted alerts (CamDebugReceiver). */
    @Volatile
    internal var debugMotionUntil = 0L

    /** The controls of the running camera (lens, zoom, focus...), or null while it is stopped. */
    @Volatile
    var controls: dev.skye.orcahandy.camcore.CamControls? = null
        internal set
}
