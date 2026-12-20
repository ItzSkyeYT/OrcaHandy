package dev.skye.orcahandy.app.slicer.gl

import android.content.Context
import android.opengl.GLSurfaceView
import dev.skye.orcahandy.app.slicer.view.SceneFrame
import javax.microedition.khronos.egl.EGL10
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.egl.EGLDisplay

/** The 3D view's surface: OpenGL ES 3.0, drawn only when [show] gives it a new frame. */
class SceneSurfaceView(context: Context) : GLSurfaceView(context) {
    val renderer = SceneRenderer()

    init {
        setEGLContextClientVersion(3)
        setEGLConfigChooser(ConfigChooser())
        preserveEGLContextOnPause = true
        renderer.outlinePx = 1.6f * context.resources.displayMetrics.density
        renderer.wantFrame = { requestRender() }
        setRenderer(renderer)
        renderMode = RENDERMODE_WHEN_DIRTY
    }

    fun show(frame: SceneFrame) {
        val was = renderer.frame
        // Cut open by a slider, a big slice is drawn with less of its inside while it moves: once it's still, with all of it.
        val old = was?.preview
        val new = frame.preview
        if (old != null && new != null && old.preview === new.preview && (was.camera != frame.camera || old.minLayer != new.minLayer ||
                old.maxLayer != new.maxLayer || old.movesInTopLayer != new.movesInTopLayer)) {
            renderer.moving = true
            removeCallbacks(settle)
            postDelayed(settle, SETTLE_MS)
        } else if (new == null) {
            renderer.moving = false
        }
        renderer.frame = frame
        requestRender()
    }

    private val settle = Runnable { renderer.moving = false; requestRender() }

    /** 4× multisampling; plainer configs if the GPU refuses. */
    private class ConfigChooser : EGLConfigChooser {
        override fun chooseConfig(egl: EGL10, display: EGLDisplay): EGLConfig {
            val tries = listOf(
                intArrayOf(8, 8, 8, 24, 0, 4),
                intArrayOf(8, 8, 8, 16, 0, 4),
                intArrayOf(8, 8, 8, 24, 0, 0),
                intArrayOf(8, 8, 8, 16, 0, 0),
                intArrayOf(5, 6, 5, 16, 0, 0),
            )
            for ((r, g, b, depth, stencil, samples) in tries.map { Six(it) }) {
                val attrs = mutableListOf(
                    EGL10.EGL_RED_SIZE, r, EGL10.EGL_GREEN_SIZE, g, EGL10.EGL_BLUE_SIZE, b,
                    EGL10.EGL_DEPTH_SIZE, depth, EGL10.EGL_STENCIL_SIZE, stencil,
                    EGL10.EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT,
                )
                if (samples > 0) attrs += listOf(EGL10.EGL_SAMPLE_BUFFERS, 1, EGL10.EGL_SAMPLES, samples)
                attrs += EGL10.EGL_NONE
                val configs = arrayOfNulls<EGLConfig>(1)
                val count = IntArray(1)
                if (egl.eglChooseConfig(display, attrs.toIntArray(), configs, 1, count) && count[0] > 0) {
                    configs[0]?.let { return it }
                }
            }
            throw IllegalStateException("No OpenGL ES 3 configuration on this device")
        }

        private class Six(val a: IntArray) {
            operator fun component1() = a[0]
            operator fun component2() = a[1]
            operator fun component3() = a[2]
            operator fun component4() = a[3]
            operator fun component5() = a[4]
            operator fun component6() = a[5]
        }

        companion object {
            private const val EGL_OPENGL_ES3_BIT = 0x40
        }
    }

    private companion object {
        const val SETTLE_MS = 180L
    }
}
