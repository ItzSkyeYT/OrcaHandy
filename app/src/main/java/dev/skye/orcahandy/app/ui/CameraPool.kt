package dev.skye.orcahandy.app.ui

import dev.skye.orcahandy.core.log.OrcaLog
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import dev.skye.orcahandy.core.lan.camera.AccessUnit
import dev.skye.orcahandy.core.lan.camera.CameraException
import dev.skye.orcahandy.core.lan.camera.CameraListener
import dev.skye.orcahandy.core.lan.camera.RtspCameraClient
import dev.skye.orcahandy.core.lan.camera.VideoFormat

/**
 * One RTSP connection per camera, shared by everything in the app that wants its pictures: the
 * live views, a camera kept ready next to the one on screen, the previews and the timelapse.
 *
 * Why (measured on a P2S):
 * - When any viewer leaves the printer's camera (TEARDOWN or a dropped connection), the printer
 *   stops sending to every other viewer. Two connections from this app would freeze each other.
 * - A new connection costs the printer about half a second of TLS (it resumes no sessions and
 *   signs with a 4096-bit key), and it sends a keyframe only once a second.
 *
 * So a connection is opened once and shared. Everything it sends since the last keyframe is kept,
 * so a viewer that joins draws a picture at once. With nobody watching it keeps streaming for
 * [HOT_MS] (the next viewer is instant), then pauses (no bandwidth; the next viewer plays it again
 * and asks for a keyframe), and closes after [LINGER_MS], or as soon as the app leaves the screen.
 * The home screen opens one ahead of time ([prewarm]). Thread-safe.
 */
internal object CameraPool {
    private val connections = HashMap<CameraSource, Shared>()
    private val main = Handler(Looper.getMainLooper())

    /** Some screen of the app is visible; connections are only kept for later while it is. */
    @Volatile private var screenVisible = false

    /** Debug builds' headless test (DebugMediaReceiver) runs the pool with no screen. */
    @Volatile private var testing = false

    private val visible: Boolean get() = screenVisible || testing
    private var connectionNumber = 0

    fun setVisible(value: Boolean) {
        screenVisible = value
        if (!visible) closeIdle("the app left the screen")
    }

    /** Debug builds only: lets the headless test keep connections with no screen ([true]), then closes what it left. */
    fun setTesting(value: Boolean) {
        testing = value
        if (!visible) closeIdle("the test ended")
    }

    /**
     * A share of the connection to [source] for [listener] (opened with [newClient] when there is
     * none), to start with [Lease.begin] and give back with [Lease.release].
     */
    fun lease(source: CameraSource, listener: CameraListener, newClient: (CameraListener) -> RtspCameraClient): Lease {
        val shared = synchronized(this) {
            connections[source]?.takeIf { it.usable } ?: open(source, newClient).also { connections[source] = it }
        }
        return Lease(shared, shared.join(listener))
    }

    /**
     * Opens the connection to [source] ahead of time, kept as if a viewer had just left it: the
     * next viewer starts with a picture. Nothing happens when the app is not visible or one is open.
     */
    fun prewarm(source: CameraSource, newClient: (CameraListener) -> RtspCameraClient) {
        if (!visible) return
        val shared = synchronized(this) {
            if (connections[source]?.usable == true) return
            open(source, newClient).also { connections[source] = it }
        }
        shared.log("connecting ahead of time, to show it at once")
        shared.startIdle()
    }

    /** Must hold the pool's lock. */
    private fun open(source: CameraSource, newClient: (CameraListener) -> RtspCameraClient): Shared {
        connections.remove(source)?.closeNow("replaced by a new connection")
        return Shared(source, ++connectionNumber, newClient)
    }

    private fun forget(shared: Shared) = synchronized(this) {
        if (connections[shared.source] === shared) connections.remove(shared.source)
    }

    /** Closes every connection nobody is watching (a background grab in progress keeps its own). */
    private fun closeIdle(why: String) {
        val idle = synchronized(this) { connections.values.filter { it.idle } }
        idle.forEach { it.closeNow(why) }
    }

    /** A viewer's share of a connection. */
    class Lease internal constructor(private val shared: Shared, private val viewer: Viewer) {
        /** Starts receiving: the format and the pictures since the last keyframe at once, then the live ones. */
        fun begin() = shared.begin(viewer)

        /** Stops (false) or starts again (true) delivering to this viewer; the connection pauses when nobody plays. */
        fun setPlaying(playing: Boolean) = shared.setPlaying(viewer, playing)

        /**
         * Done. [reusable] false says the connection failed this viewer (a stall, no picture): it is
         * closed so the next try gets a new one. Otherwise it stays for the others, or for later.
         */
        fun release(reusable: Boolean) = shared.leave(viewer, reusable)
    }

    internal class Viewer(val listener: CameraListener) {
        var started = false
        var playing = true

        /** Waits for a keyframe before getting pictures (joined mid-stream with nothing kept, or played again). */
        var needsKeyFrame = true
        val joinedAt = SystemClock.uptimeMillis()
    }

    /** One connection and its viewers. Its listener methods run on the client's thread. */
    internal class Shared(
        val source: CameraSource,
        private val number: Int,
        newClient: (CameraListener) -> RtspCameraClient,
    ) : CameraListener {
        private val lock = Any()
        private val viewers = ArrayList<Viewer>()
        private var format: VideoFormat? = null
        private val sinceKeyFrame = ArrayList<AccessUnit>()
        private var sinceKeyFrameBytes = 0
        private var started = false
        private var finished = false
        @Volatile private var canPause = true

        /** Asked to pause: what still arrives is not kept (it would be stale by the next viewer). */
        private var connectionPaused = false
        private val client: RtspCameraClient = newClient(this)
        private val cool = Runnable { coolDown() }
        private val expire = Runnable { expireNow() }

        /** New viewers may join (it has not failed or closed). */
        val usable: Boolean get() = synchronized(lock) { !finished }

        /** Nobody is watching. */
        val idle: Boolean get() = synchronized(lock) { viewers.isEmpty() }

        fun log(text: String) {
            OrcaLog.i(TAG, "[${source.logName} connection $number] $text")
        }

        fun join(listener: CameraListener): Viewer = Viewer(listener).also { viewer ->
            synchronized(lock) { viewers += viewer }
            main.removeCallbacks(cool)
            main.removeCallbacks(expire)
        }

        fun begin(viewer: Viewer) {
            val firstStart: Boolean
            synchronized(lock) {
                if (finished) {
                    viewer.listener.onError(CameraException("The camera stream stopped.", CameraException.Reason.STREAM_ENDED))
                    return
                }
                viewer.started = true
                firstStart = !started
                started = true
                if (!firstStart) log("a viewer joins (${viewers.size} now): ${catchUpWords()}")
                format?.let { viewer.listener.onFormat(it) }
                if (viewer.playing) catchUp(viewer)
            }
            if (firstStart) client.start()
            updatePlaying()
        }

        fun setPlaying(viewer: Viewer, playing: Boolean) {
            synchronized(lock) {
                if (viewer.playing == playing) return
                viewer.playing = playing
                if (playing && viewer.started) catchUp(viewer)
            }
            updatePlaying()
        }

        fun leave(viewer: Viewer, reusable: Boolean) {
            val left: Int
            synchronized(lock) {
                if (!viewers.remove(viewer)) return
                left = viewers.size
            }
            if (!reusable) {
                // A stall or no picture for this viewer: the next try must not get the same connection.
                closeNow("a viewer gave up on it")
                return
            }
            if (left > 0) {
                updatePlaying()
                return
            }
            if (!visible || !canPause) {
                closeNow(if (!visible) "nobody watching and the app is not on screen" else "nobody watching and the camera will not pause")
                return
            }
            startIdle()
        }

        /** Nobody watches: stream on unseen for [HOT_MS] (keeping what the next viewer needs), then pause, then close. */
        fun startIdle() {
            val firstStart = synchronized(lock) { (!started).also { started = true } }
            if (firstStart) client.start()
            playConnection()
            main.removeCallbacks(cool)
            main.removeCallbacks(expire)
            main.postDelayed(cool, HOT_MS)
            main.postDelayed(expire, LINGER_MS)
            log("kept for the next viewer: streaming unseen for ${HOT_MS / 1000} s, then paused, closed after ${LINGER_MS / 1000} s")
        }

        private fun coolDown() {
            if (!idle || !usable) return
            pauseConnection()
            log("nobody came: paused (no bandwidth) until a viewer comes or it closes")
        }

        private fun expireNow() {
            if (idle) closeNow("nobody came back in ${LINGER_MS / 1000} s")
        }

        /** Plays while a viewer plays, pauses while every viewer is kept ready unseen. */
        private fun updatePlaying() {
            val (anyViewer, anyPlaying) = synchronized(lock) { viewers.isNotEmpty() to viewers.any { it.started && it.playing } }
            if (anyPlaying) {
                main.removeCallbacks(cool)
                playConnection()
            } else if (anyViewer) {
                pauseConnection()
            }
        }

        private fun playConnection() {
            synchronized(lock) { connectionPaused = false }
            client.setPlaying(true)
        }

        /** Pauses the connection; the pictures kept so far are dropped (the next ones start at a keyframe). */
        private fun pauseConnection() {
            synchronized(lock) {
                connectionPaused = true
                sinceKeyFrame.clear()
                sinceKeyFrameBytes = 0
            }
            client.setPlaying(false)
        }

        /** Must hold [lock]: hands [viewer] the pictures since the last keyframe, or makes it wait for the next. */
        private fun catchUp(viewer: Viewer) {
            if (sinceKeyFrame.isEmpty()) {
                viewer.needsKeyFrame = true
                // Asking costs nothing; the printer sends one within a second either way.
                client.requestKeyFrame("a viewer is waiting for a picture")
                return
            }
            viewer.needsKeyFrame = false
            // All decode, only the newest shows: the viewer starts at the live picture, not a second back.
            sinceKeyFrame.forEachIndexed { i, unit ->
                viewer.listener.onAccessUnit(if (i < sinceKeyFrame.lastIndex) unit.asHidden() else unit)
            }
        }

        private fun catchUpWords() =
            if (sinceKeyFrame.isEmpty()) {
                "nothing kept, it waits for the next keyframe"
            } else {
                "handed the ${sinceKeyFrame.size} pictures since the last keyframe (${sinceKeyFrameBytes / 1024} KB) at once"
            }

        fun closeNow(why: String) {
            val left: List<Viewer>
            synchronized(lock) {
                if (finished) return
                finished = true
                left = viewers.toList()
                viewers.clear()
                sinceKeyFrame.clear()
            }
            main.removeCallbacks(cool)
            main.removeCallbacks(expire)
            forget(this)
            log("closing: $why")
            // Anyone still on it hears it ended, and tries again.
            left.forEach { it.listener.onError(CameraException("The camera connection was reset.", CameraException.Reason.STREAM_ENDED)) }
            // close() waits for the TEARDOWN answer (up to about two seconds): never on the main thread.
            Thread({ client.close() }, "camera-pool-close").apply { isDaemon = true }.start()
        }

        // CameraListener: the client's thread.

        override fun onFormat(format: VideoFormat) = synchronized(lock) {
            this.format = format
            viewers.forEach { if (it.started) it.listener.onFormat(format) }
        }

        override fun onAccessUnit(unit: AccessUnit) = synchronized(lock) {
            if (unit.isKeyFrame) {
                sinceKeyFrame.clear()
                sinceKeyFrameBytes = 0
            }
            if (!connectionPaused && (unit.isKeyFrame || sinceKeyFrame.isNotEmpty()) && sinceKeyFrameBytes + unit.data.size <= MAX_KEPT_BYTES) {
                sinceKeyFrame += unit
                sinceKeyFrameBytes += unit.data.size
            }
            viewers.forEach { viewer ->
                if (!viewer.started || !viewer.playing) return@forEach
                if (viewer.needsKeyFrame) {
                    if (!unit.isKeyFrame) return@forEach
                    viewer.needsKeyFrame = false
                }
                viewer.listener.onAccessUnit(unit)
            }
        }

        override fun onPauseRefused() {
            canPause = false
            synchronized(lock) { viewers.toList() }.forEach { it.listener.onPauseRefused() }
        }

        override fun onError(error: CameraException) {
            val left: List<Viewer>
            synchronized(lock) {
                if (finished) return
                finished = true
                left = viewers.toList()
                viewers.clear()
                sinceKeyFrame.clear()
            }
            main.removeCallbacks(cool)
            main.removeCallbacks(expire)
            forget(this)
            log("ended: ${error.message}${if (left.isNotEmpty()) " (telling its ${left.size} viewer(s))" else ""}")
            left.forEach { it.listener.onError(error) }
        }

        override fun onLog(line: String) = log(line)
    }

    /** How long a connection nobody watches waits for its next viewer. */
    const val LINGER_MS = 120_000L

    /** How long it keeps streaming unseen first (about 2 Mbit/s from a printer, on the local network). */
    const val HOT_MS = 30_000L

    /** The pictures kept for a viewer that joins: a printer's second of pictures is about 0.3 MB. */
    private const val MAX_KEPT_BYTES = 8 * 1024 * 1024
    private const val TAG = "OrcaCamera"
}
