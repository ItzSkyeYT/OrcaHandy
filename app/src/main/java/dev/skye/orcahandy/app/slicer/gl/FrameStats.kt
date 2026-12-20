package dev.skye.orcahandy.app.slicer.gl

import android.os.SystemClock
import android.util.Log

/**
 * How smoothly the 3D view draws, for the log. The view draws only when something changes, so a gesture is a
 * burst of frames; when a burst ends (nothing drawn for [QUIET_MS]) one line goes to the log: frames, the time
 * between them (median, 95th percentile, worst) and the GL thread's own time per frame. Read it with
 * `adb logcat -s OrcaSlicer3D`. GL thread only.
 */
class FrameStats {
    private val intervals = FloatArray(MAX)
    private val work = FloatArray(MAX)
    private var count = 0
    private val gpuTimes = FloatArray(MAX)
    private var gpuCount = 0
    private var lastStart = 0L
    private var started = 0L
    private var what = ""

    /** Call at the start of a frame; returns the start time for [end]. */
    fun begin(): Long {
        val now = SystemClock.elapsedRealtimeNanos()
        if (lastStart != 0L && now - lastStart > QUIET_MS * 1_000_000) flush()
        if (count in 1 until MAX) intervals[count - 1] = (now - lastStart) / 1e6f
        lastStart = now
        started = now
        return now
    }

    /** A frame's time on the GPU, when it's known. */
    fun gpu(ms: Float) {
        if (gpuCount < MAX) gpuTimes[gpuCount++] = ms
    }

    /** Call at the end of the frame; [scene] says what was drawn ("preview 41230 moves", "plate"). */
    fun end(scene: String) {
        if (count < MAX) work[count] = (SystemClock.elapsedRealtimeNanos() - started) / 1e6f
        count++
        what = scene
    }

    private fun flush() {
        val n = minOf(count, MAX)
        if (n >= MIN_FRAMES) {
            val gaps = intervals.copyOf(n - 1).sorted()
            val gl = work.copyOf(n).sorted()
            Log.i(
                TAG,
                "frames: $n ($what), between frames median %.1f ms, 95%% %.1f ms, worst %.1f ms; GL thread median %.1f ms, worst %.1f ms%s"
                    .format(gaps[gaps.size / 2], gaps[(gaps.size * 95) / 100], gaps.last(), gl[gl.size / 2], gl.last(),
                        if (gpuCount == 0) "" else gpuTimes.copyOf(gpuCount).sorted().let { "; GPU median %.1f ms, 95%% %.1f ms".format(it[it.size / 2], it[it.size * 95 / 100]) }),
            )
        }
        count = 0
        gpuCount = 0
    }

    private companion object {
        const val TAG = "OrcaSlicer3D"
        const val MAX = 2000
        const val MIN_FRAMES = 4
        /** Over the time of one very slow frame: at 400 a million lines on a test phone looked like no movement at all. */
        const val QUIET_MS = 1500L
    }
}
