package dev.skye.orcahandy.app.slicer.gl

import android.opengl.GLES30

/**
 * How long the GPU itself takes over a frame (EXT_disjoint_timer_query), read a few frames later so nothing waits for it.
 * The GL thread's own time says nothing of it: 0.1 ms here while the GPU was busy for 30.
 */
internal class GpuTime {
    private val queries = IntArray(4)
    private val asked = BooleanArray(queries.size)
    private var next = 0
    private var running = false
    private var can = false

    fun start() {
        can = GLES30.glGetString(GLES30.GL_EXTENSIONS).orEmpty().contains("GL_EXT_disjoint_timer_query")
        asked.fill(false)
        running = false
        if (can) GLES30.glGenQueries(queries.size, queries, 0)
    }

    fun begin() {
        if (!can || asked[next]) return
        GLES30.glBeginQuery(TIME_ELAPSED, queries[next])
        running = true
    }

    /** Ends this frame's, and gives an earlier one's time in ms if there's one ready. */
    fun end(): Float? {
        if (!can) return null
        if (running) {
            GLES30.glEndQuery(TIME_ELAPSED)
            asked[next] = true
            next = (next + 1) % queries.size
            running = false
        }
        var ms: Float? = null
        val out = IntArray(1)
        // The GPU changed its clock or was taken away meanwhile: what it counted then means nothing.
        GLES30.glGetIntegerv(DISJOINT, out, 0)
        val broken = out[0] != 0
        for (i in queries.indices) {
            if (!asked[i]) continue
            GLES30.glGetQueryObjectuiv(queries[i], GLES30.GL_QUERY_RESULT_AVAILABLE, out, 0)
            if (out[0] == 0) continue
            GLES30.glGetQueryObjectuiv(queries[i], GLES30.GL_QUERY_RESULT, out, 0)
            asked[i] = false
            if (!broken) ms = (out[0].toLong() and 0xFFFFFFFFL) / 1e6f
        }
        return ms
    }

    private companion object {
        const val TIME_ELAPSED = 0x88BF
        const val DISJOINT = 0x8FBB
    }
}
