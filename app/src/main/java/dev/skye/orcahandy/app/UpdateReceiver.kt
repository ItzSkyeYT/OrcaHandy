package dev.skye.orcahandy.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dev.skye.orcahandy.core.log.OrcaLog

/**
 * Android ends an app's process when it installs a new version of it: there is no updating in
 * place. This brings back what matters at once: if a print was being watched (its progress
 * notification was up), the watch starts again right away instead of when the app is next opened.
 * Cams' motion alerts start again too, and after the phone starts.
 */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_MY_PACKAGE_REPLACED -> {
                OrcaLog.i("OrcaNotify", "app updated: print watch ${if (PrintWatchService.wasRunning(context)) "was running, starting it again" else "wasn't running"}")
                if (PrintWatchService.wasRunning(context)) PrintWatchService.startAfterUpdate(context)
                CamAlertService.sync(context)
            }
            // The phone started: motion alerts listen again without waiting for the app to be opened.
            Intent.ACTION_BOOT_COMPLETED -> {
                OrcaLog.i("OrcaNotify", "phone started: motion alerts listen again")
                CamAlertService.sync(context)
            }
        }
    }
}
