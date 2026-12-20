// iOS version of SpoolWarnings.kt ("Spool running low" notifications): the same calls; on iOS the warning shows as
// a message in the app until local notifications are wired. (OrcaHandy on iOS.)
package dev.skye.orcahandy.app.filament

import android.content.Context

object SpoolWarnings {
    fun post(@Suppress("UNUSED_PARAMETER") context: Context, @Suppress("UNUSED_PARAMETER") printerId: String, printerName: String, low: List<SpoolStore.LowSpool>, quiet: Boolean) {
        if (quiet || low.isEmpty()) return
        dev.skye.orcahandy.ios.UiMessages.post("A spool on $printerName is running low")
    }

    fun cancel(@Suppress("UNUSED_PARAMETER") context: Context, @Suppress("UNUSED_PARAMETER") printerId: String) = Unit
}
