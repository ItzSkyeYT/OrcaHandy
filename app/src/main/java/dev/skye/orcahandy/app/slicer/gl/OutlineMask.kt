package dev.skye.orcahandy.app.slicer.gl

import android.opengl.GLES30

/** A picture of its own, half the view's size, with only the shapes of what's picked in it: the outline is traced from it. */
internal class OutlineMask {
    var texture = 0
        private set
    private var buffer = 0
    private var w = 0
    private var h = 0
    var ready = false
        private set

    /** The context is a new one: what was made in the old one is gone. */
    fun lost() { texture = 0; buffer = 0; w = 0; h = 0; ready = false }

    /** Draws go here from now on; false when the GPU won't have it, and there's no outline then. */
    fun bind(width: Int, height: Int): Boolean {
        val mw = maxOf(width / 2, 1)
        val mh = maxOf(height / 2, 1)
        if (texture == 0) {
            val id = IntArray(1)
            GLES30.glGenTextures(1, id, 0); texture = id[0]
            GLES30.glGenFramebuffers(1, id, 0); buffer = id[0]
        }
        if (mw != w || mh != h) {
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture)
            GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_R8, mw, mh, 0, GLES30.GL_RED, GLES30.GL_UNSIGNED_BYTE, null)
            for (p in intArrayOf(GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_TEXTURE_MAG_FILTER)) GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, p, GLES30.GL_LINEAR)
            for (p in intArrayOf(GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_TEXTURE_WRAP_T)) GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, p, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, buffer)
            GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, texture, 0)
            ready = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) == GLES30.GL_FRAMEBUFFER_COMPLETE
            w = mw; h = mh
        } else {
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, buffer)
        }
        if (!ready) { GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0); return false }
        GLES30.glViewport(0, 0, w, h)
        return true
    }

    fun unbind(width: Int, height: Int) {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, width, height)
    }
}
