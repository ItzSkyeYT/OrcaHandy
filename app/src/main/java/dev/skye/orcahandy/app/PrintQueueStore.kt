package dev.skye.orcahandy.app

import android.content.Context
import dev.skye.orcahandy.core.PrintQueue
import dev.skye.orcahandy.core.log.OrcaLog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Issue #26: the print queue, kept on this phone (file names and paths on the printer only). */
class PrintQueueStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("orcahandy_queue", Context.MODE_PRIVATE)
    private val state = MutableStateFlow(PrintQueue.fromJson(prefs.getString(KEY, null)))

    val queue: StateFlow<PrintQueue> = state.asStateFlow()

    @Synchronized
    fun update(change: (PrintQueue) -> PrintQueue) {
        state.update { old ->
            val next = change(old)
            if (next != old) {
                OrcaLog.i("OrcaQueue", "queue: ${old.items.size} -> ${next.items.size} print(s)")
                prefs.edit().putString(KEY, next.toJson()).apply()
            }
            next
        }
    }

    private companion object {
        const val KEY = "queue"
    }
}
