package dev.skye.orcahandy.app.media

import dev.skye.orcahandy.core.log.logFailure
import java.io.Closeable
import java.util.concurrent.ConcurrentHashMap

/**
 * One connection per camera at a time, inside OrcaHandy.
 *
 * Bambu's printer camera stops streaming to a viewer when a second viewer connects and leaves:
 * the timelapse's one-picture grab at a new layer (a short connection of its own) cut the live
 * view on the P2S for 5 to 7 s every time. So:
 *
 *  - while a live view of a camera is on screen, one-picture grabs of it (the timelapse, the
 *    previews) take the live view's picture instead of connecting ([grab], [LiveTap]);
 *  - a live view that starts while a grab is connected waits for that grab to finish
 *    ([whenFree]) rather than be cut off by it a moment later.
 *
 * Cameras are keyed like the camera view's last pictures: the printer's serial in capitals, or
 * "custom:" and the camera's id. Thread-safe.
 */
object CameraShare {
    /** A live view's current picture as a JPEG, or null when it has none within [timeoutMs]. Called off the main thread. */
    fun interface LiveTap {
        fun jpeg(timeoutMs: Long): ByteArray?
    }

    private val lock = Any()
    private val taps = HashMap<String, LiveTap>()
    private val grabs = HashMap<String, Int>()
    private val waiters = HashMap<String, MutableList<() -> Unit>>()

    /** A live view of [key] is on screen; closing the result says it is gone. */
    fun register(key: String, tap: LiveTap): Closeable {
        synchronized(lock) { taps[key] = tap }
        return Closeable {
            synchronized(lock) { if (taps[key] === tap) taps.remove(key) }
        }
    }

    /**
     * One picture of [key]'s camera: the live view's when one is on screen (never a second
     * connection then; null if it has no picture in [liveWaitMs]), otherwise [connect]'s, with
     * the camera marked busy meanwhile so a live view starting now waits for it.
     */
    fun grab(key: String, liveWaitMs: Long = LIVE_WAIT_MS, connect: () -> ByteArray?): ByteArray? {
        val tap = synchronized(lock) {
            taps[key] ?: run {
                grabs[key] = (grabs[key] ?: 0) + 1
                null
            }
        }
        if (tap != null) return tap.jpeg(liveWaitMs)
        try {
            return connect()
        } finally {
            val ready = synchronized(lock) {
                val left = (grabs[key] ?: 1) - 1
                if (left > 0) {
                    grabs[key] = left
                    emptyList()
                } else {
                    grabs.remove(key)
                    waiters.remove(key).orEmpty()
                }
            }
            ready.forEach { runCatching { it() }.logFailure("OrcaCamera", "a waiting task after a picture grab") }
        }
    }

    /** True while a one-picture grab of [key] is connected. */
    fun grabbing(key: String): Boolean = synchronized(lock) { (grabs[key] ?: 0) > 0 }

    /**
     * Runs [action] once no grab of [key] is connected: at once (on this thread) if none is,
     * otherwise on the grab's thread when it finishes. Returns true when it ran at once.
     */
    fun whenFree(key: String, action: () -> Unit): Boolean {
        val now = synchronized(lock) {
            if ((grabs[key] ?: 0) == 0) {
                true
            } else {
                waiters.getOrPut(key) { mutableListOf() } += action
                false
            }
        }
        if (now) action()
        return now
    }

    /** How long a grab waits for the live view's first picture (it may still be connecting). */
    const val LIVE_WAIT_MS = 6_000L
}
