package dev.skye.orcahandy.app.slicer.gl

import android.util.Log
import dev.skye.orcahandy.core.slicer.preview.Preview
import dev.skye.orcahandy.core.slicer.preview.PreviewPaths
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel

/**
 * A preview's lines packed and sorted for the GPU, away from its thread. Started as soon as a slice is read ([begin]), not when
 * it's first drawn: sorting a million lines took a test phone 3.4 s, and turning it was slow until then.
 */
class PreviewPrep private constructor(of: Preview) {
    /** Let go once it's sorted: the packed lines are all that's needed then. */
    @Volatile private var preview: Preview? = of
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val paths: Deferred<PreviewPaths> = scope.async { PreviewPaths.of(of) }

    /** Null when every line is drawn anyway. */
    val split: Deferred<PreviewPaths.Split?> = scope.async {
        val paths = paths.await()
        val from = System.nanoTime()
        paths.split(preview ?: return@async null).also { preview = null }?.also {
            Log.i("OrcaSlicer3D", "preview: ${it.shell.from.last()} of ${paths.lineCount} lines can be seen, known after %.0f ms".format((System.nanoTime() - from) / 1e6))
        }
    }

    fun cancel() = scope.cancel()

    companion object {
        private var next: PreviewPrep? = null

        /** Begins on [preview], which is about to be shown. Only the newest waits here. */
        @Synchronized
        fun begin(preview: Preview) {
            if (next?.preview === preview) return
            next?.cancel()
            next = PreviewPrep(preview)
        }

        /** [preview]'s, begun already or now; the caller's from here on, to [cancel] when it's done with it. */
        @Synchronized
        fun take(preview: Preview): PreviewPrep {
            val ready = next?.takeIf { it.preview === preview } ?: return PreviewPrep(preview)
            next = null
            return ready
        }
    }
}
