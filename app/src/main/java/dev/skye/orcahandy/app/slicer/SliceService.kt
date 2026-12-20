package dev.skye.orcahandy.app.slicer

import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import dev.skye.orcahandy.app.EXTRA_TAB
import dev.skye.orcahandy.app.MainActivity
import dev.skye.orcahandy.app.OrcaHandyApplication
import dev.skye.orcahandy.app.R
import dev.skye.orcahandy.app.ui.formatDuration
import dev.skye.orcahandy.core.log.OrcaLog
import dev.skye.orcahandy.core.log.logFailure
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Keeps a slice going while the app is off screen, with a notification that shows its
 * progress, and says when the slice is ready.
 */
class SliceService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var watch: Job? = null
    private var shownPercent = -1
    private var shownAt = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            slicer(this).cancel()
            return START_NOT_STICKY
        }
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            progressNotification(this, 0, "Starting"),
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0,
        )
        if (watch == null) {
            watch = scope.launch {
                slicer(this@SliceService).state.collectLatest { state ->
                    when (val job = state.job) {
                        is SliceJob.Running -> {
                            // Android drops a package's notification updates past a few a second.
                            val now = System.currentTimeMillis()
                            if (job.percent != shownPercent && now - shownAt >= UPDATE_EVERY_MS) {
                                shownPercent = job.percent
                                shownAt = now
                                notificationManager(this@SliceService)
                                    ?.notify(NOTIFICATION_ID, progressNotification(this@SliceService, job.percent, job.text))
                            }
                        }
                        else -> {
                            ServiceCompat.stopForeground(this@SliceService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                            stopSelf()
                        }
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_PROGRESS = "slicing"
        private const val CHANNEL_DONE = "slice_ready"
        private const val NOTIFICATION_ID = 4310
        private const val DONE_ID = 4311
        private const val ACTION_CANCEL = "dev.skye.orcahandy.slicer.CANCEL"
        private const val UPDATE_EVERY_MS = 700L

        private fun slicer(context: Context) = (context.applicationContext as OrcaHandyApplication).container.slicer

        private fun notificationManager(context: Context) = context.getSystemService(NotificationManager::class.java)

        fun start(context: Context) {
            ensureChannels(context)
            runCatching { ContextCompat.startForegroundService(context, Intent(context, SliceService::class.java)) }
                .logFailure("OrcaSlicer", "starting the slicing service")
        }

        /** "Slice ready" (or why it failed), when the app isn't the one showing it. */
        fun finished(context: Context, job: SliceJob) {
            // On screen, the Slicer tab shows it; the notification is for when the app is away.
            val me = ActivityManager.RunningAppProcessInfo().also(ActivityManager::getMyMemoryState)
            if (me.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND) return
            ensureChannels(context)
            val (title, text) = when (job) {
                is SliceJob.Done -> "Slice ready: ${job.record.modelName}" to
                    "${formatDuration(job.record.printSeconds)} print, ${"%.1f".format(job.record.weightGrams)} g"
                is SliceJob.Failed -> "Slicing failed" to job.error.take(140)
                else -> return
            }
            val notification = NotificationCompat.Builder(context, CHANNEL_DONE)
                .setSmallIcon(R.drawable.ic_stat_print)
                .setContentTitle(title)
                .setContentText(text)
                .setAutoCancel(true)
                .setContentIntent(openSlicer(context))
                .build()
            runCatching { notificationManager(context)?.notify(DONE_ID, notification) }.logFailure("OrcaSlicer", "showing the slice-done notice")
        }

        private fun progressNotification(context: Context, percent: Int, text: String): Notification {
            val cancel = PendingIntent.getService(
                context, 1, Intent(context, SliceService::class.java).setAction(ACTION_CANCEL),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            return NotificationCompat.Builder(context, CHANNEL_PROGRESS)
                .setSmallIcon(R.drawable.ic_stat_print)
                .setContentTitle("Slicing")
                .setContentText(text)
                .setProgress(100, percent, percent == 0)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(openSlicer(context))
                .addAction(0, "Stop", cancel)
                .build()
        }

        private fun openSlicer(context: Context): PendingIntent = PendingIntent.getActivity(
            context, 2,
            Intent(context, MainActivity::class.java).putExtra(EXTRA_TAB, "slicer")
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        private fun ensureChannels(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            val manager = notificationManager(context) ?: return
            manager.createNotificationChannel(NotificationChannel(CHANNEL_PROGRESS, "Slicing", NotificationManager.IMPORTANCE_LOW))
            manager.createNotificationChannel(NotificationChannel(CHANNEL_DONE, "Slice ready", NotificationManager.IMPORTANCE_DEFAULT))
        }
    }
}
