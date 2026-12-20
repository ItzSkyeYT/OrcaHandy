package dev.skye.orcahandy.app

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import dev.skye.orcahandy.core.log.OrcaLog
import dev.skye.orcahandy.core.log.logFailure

/**
 * Safety net for the print watch: if Android closed the app, a print started elsewhere goes unseen.
 * Every few minutes an alarm wakes the app, waits a few seconds for the printers to report, and
 * starts [PrintWatchService] if one is printing. Nothing is shown when nothing prints.
 *
 * Android only lets an app start a foreground service from the background when the user has
 * turned off battery optimisation for it. Without that, the alarm is not set at all (it would
 * only cost battery). The alarm is inexact: no exact-alarm permission needed.
 * Only local-network printers report within the wait; account printers need the app's sign-in first.
 */
class PrintWatchProbe : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        schedule(context)
        if (!isExempt(context)) {
            OrcaLog.i(TAG, "probe: woke up, but battery optimisation is on for the app, so no check")
            return
        }
        OrcaLog.i(TAG, "probe: woke up, waiting ${WAIT_MS / 1000} s for the printers to report")
        val container = (context.applicationContext as OrcaHandyApplication).container
        val pending = goAsync()
        val main = Handler(Looper.getMainLooper())
        val done = java.util.concurrent.atomic.AtomicBoolean(false)
        var subscription: AutoCloseable? = null
        fun finish() {
            if (done.getAndSet(true)) return
            subscription?.close()
            main.removeCallbacksAndMessages(null)
            pending.finish()
        }
        main.postDelayed({
            if (!done.get()) OrcaLog.i(TAG, "probe: no print running after ${WAIT_MS / 1000} s, going back to sleep")
            finish()
        }, WAIT_MS)
        subscription = container.repository.observe { state ->
            if (done.get()) return@observe
            // Only what a printer says now: a status kept from before (a print long over) mustn't start the watch.
            val fresh = state.copy(statuses = state.statuses.filterValues { it.connection == dev.skye.orcahandy.core.ConnectionState.CONNECTED })
            if (PrintWatchService.hasActivePrint(fresh, container.ownPrinterIds(state))) {
                Log.i(TAG, "a print is running: the print watch asked to start")
                OrcaLog.i(TAG, "probe: a print is running, asking the print watch to start")
                PrintWatchService.ensureRunning(context.applicationContext)
                main.post(::finish)
            }
        }
    }

    companion object {
        private const val TAG = "OrcaPrintWatch"
        // Each check may start the whole app (plugin included) if Android closed it: every 10 min, not 5.
        private const val INTERVAL_MS = 10 * 60_000L
        private const val WAIT_MS = 8_000L
        private const val REQUEST_CODE = 7_002

        /** The switch exists on Android only (the iPhone app's stand-in says false). */
        const val available = true

        /**
         * Not exempt: the system's "let this app run unrestricted?" dialog. Exempt: the battery settings, to take it
         * back. Kept here so the shared settings screen names no Android intent.
         */
        fun openBatterySettings(context: Context, exempt: Boolean) {
            val intent = if (exempt) Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS) else exemptionRequest(context)
            runCatching { context.startActivity(intent) }
                .onFailure { android.util.Log.w(TAG, "opening the battery settings: ${it.javaClass.simpleName}") }
        }

        fun isExempt(context: Context): Boolean =
            context.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(context.packageName) == true

        /** The system's own "let this app run unrestricted?" dialog. The owner must agree to showing it. */
        fun exemptionRequest(context: Context): Intent =
            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}"))

        private fun pendingIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(
            context, REQUEST_CODE, Intent(context, PrintWatchProbe::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        /** Sets the next alarm (or removes it when the app is not exempt). Safe to call often. */
        fun schedule(context: Context) {
            val alarms = context.getSystemService(AlarmManager::class.java) ?: return
            if (!isExempt(context)) {
                alarms.cancel(pendingIntent(context))
                return
            }
            runCatching {
                alarms.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, android.os.SystemClock.elapsedRealtime() + INTERVAL_MS, pendingIntent(context))
            }.logFailure(TAG, "setting the print watch alarm").onFailure { Log.w(TAG, "no alarm for the print watch: ${it.javaClass.simpleName}") }
        }
    }
}
