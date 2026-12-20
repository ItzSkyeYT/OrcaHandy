package dev.skye.orcahandy.app

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import dev.skye.orcahandy.app.ui.isOrcaHandyCam
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import dev.skye.orcahandy.app.ui.formatDuration
import dev.skye.orcahandy.core.ConnectionState
import dev.skye.orcahandy.core.PrinterRepositoryState
import dev.skye.orcahandy.core.PrinterState
import dev.skye.orcahandy.core.PrinterStatus
import dev.skye.orcahandy.core.log.OrcaLog
import dev.skye.orcahandy.app.media.TimelapseRecorder

/**
 * Keeps the app alive while one of your printers is printing, so its
 * connection (local network or Bambu Cloud) stays open and "print finished" arrives with the app in the
 * background. It shows a quiet, ongoing progress notification and stops by
 * itself when no print is active. It opens no connections of its own.
 *
 * Android only lets an app start this while it is on screen; prints started
 * elsewhere are picked up the next time the app is opened. The one exception:
 * right after the app is updated, which ends its process, [UpdateReceiver]
 * starts it again if it was running, so an update never drops a print's
 * notification.
 */
class PrintWatchService : Service() {
    private var subscription: AutoCloseable? = null
    private var timelapse: TimelapseRecorder? = null
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private var lastPostedAt = 0L
    private var lastText: String? = null

    /** For the log: that the service has said it is stopping, and that the progress notification can't be shown. */
    private var stopLogged = false
    private var mutedLogged = false

    /** After an update the printers have not reported yet: until then, no print seen is no reason to stop. */
    private var graceUntil = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val container = (application as OrcaHandyApplication).container
        OrcaLog.i(TAG, "watch: start command (${if (subscription == null) "starting" else "already running"}${if (intent?.getBooleanExtra(EXTRA_AFTER_UPDATE, false) == true) ", after an app update" else ""})")
        if (intent?.getBooleanExtra(EXTRA_AFTER_UPDATE, false) == true) {
            graceUntil = SystemClock.elapsedRealtime() + AFTER_UPDATE_GRACE_MS
            // Look again once the grace is over, in case nothing changes meanwhile.
            main.postDelayed({ onState(container.repository.snapshot(), container) }, AFTER_UPDATE_GRACE_MS + 500)
        }
        if (subscription == null) {
            createChannel(this)
            val active = container.repository.snapshot().let { activePrints(it, container.ownPrinterIds(it)) }
            OrcaLog.i(TAG, "watch: foreground service up, ${active.size} active print(s): ${active.joinToString { "${it.printerName} ${it.status.state.name}" }.ifEmpty { "none yet" }}")
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                buildNotification(this, active),
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0,
            )
            running = true
            rememberRunning(this, true)
            timelapse = TimelapseRecorder(
                this,
                settings = { container.settings.cameraSettings.value },
                configOf = container::lanPrinter,
                media = container.media,
                // A video being made keeps the service alive; once done, see whether it can stop.
                onIdle = { main.post { onState(container.repository.snapshot(), container) } },
                // The stats show it with its print.
                onSaved = container.prints::attachTimelapse,
                // Its cameras facing the bed make one each too (a Cam with each lens), and the user picks.
                camerasOf = { id ->
                    container.cameraStore.config.value.camerasOfPrinter(id).filter { it.usedForTimelapses(isCam = it.isOrcaHandyCam) }
                },
                // The printer's own timelapse (the print's "Timelapse" on), offered beside ours.
                printerVideos = container::printerTimelapsesNow,
                printerVideoTo = container::printerFileAtHomeTo,
                // A print joined late finds its video by its start in Bambu's history.
                printStartOf = { id, at -> dev.skye.orcahandy.app.media.PrinterOwnTimelapse.startFromHistory(container.prints.fromCloud.value, id, at) },
                refreshPrintHistory = container.prints::refreshCloud,
                // Away with no Cam: the printer's own video through Bambu's tunnel.
                cloudFiles = { serial, block -> container.cloud.withPrinterFiles(serial, waitIfBusy = true, block = block) },
            )
            subscription = container.repository.observe { state -> onState(state, container) }
        }
        return START_NOT_STICKY
    }

    @SuppressLint("MissingPermission") // checked by notificationsAllowed()
    private fun onState(state: PrinterRepositoryState, container: AppContainer) {
        timelapse?.onState(state)
        val active = activePrints(state, container.ownPrinterIds(state))
        if (active.isEmpty()) {
            if (SystemClock.elapsedRealtime() < graceUntil) return
            if (timelapse?.busy != true) {
                if (!stopLogged) {
                    stopLogged = true
                    OrcaLog.i(TAG, "watch: stopping, no print is active and no timelapse is being made")
                }
                stopSelf()
            }
            return
        }
        stopLogged = false
        // Reports arrive every second; the notification changes at most every few seconds.
        val now = SystemClock.elapsedRealtime()
        val text = describe(active)
        if (text == lastText && now - lastPostedAt < REFRESH_UNCHANGED_MS) return
        if (now - lastPostedAt < MIN_UPDATE_MS) return
        lastPostedAt = now
        lastText = text
        if (notificationsAllowed(this)) {
            mutedLogged = false
            NotificationManagerCompat.from(this).notify(NOTIFICATION_ID, buildNotification(this, active))
        } else if (!mutedLogged) {
            mutedLogged = true
            OrcaLog.w(TAG, "watch: the progress notification can't be shown (notifications are off or not permitted)")
        }
    }

    override fun onDestroy() {
        OrcaLog.i(TAG, "watch: service stopped")
        subscription?.close()
        subscription = null
        timelapse?.close()
        timelapse = null
        running = false
        rememberRunning(this, false)
        main.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    /** One active print: what the notification shows about it. */
    private data class ActivePrint(val printerId: String, val printerName: String, val status: PrinterStatus)

    companion object {
        private const val TAG = "OrcaPrintWatch"
        private const val NOTIFICATION_ID = 7_001
        private const val CHANNEL_ID = "print_progress"
        private const val MIN_UPDATE_MS = 3_000L
        private const val REFRESH_UNCHANGED_MS = 30_000L
        private val ACTIVE = setOf(PrinterState.PREPARING, PrinterState.PRINTING, PrinterState.PAUSED)

        /** A print still counts while its printer is connected, or out of touch for less than this. */
        private const val OUT_OF_TOUCH_MS = 15 * 60_000L

        @Volatile
        private var running = false

        private const val EXTRA_AFTER_UPDATE = "after_update"

        /** How long the service waits after an update for the printers to report a print. */
        private const val AFTER_UPDATE_GRACE_MS = 90_000L
        private const val PREFS = "orcahandy_print_watch"
        private const val KEY_RUNNING = "running"

        /**
         * Kept in preferences: an update ends the process without onDestroy, so a true here after an
         * update means a print was being watched when it happened.
         */
        private fun rememberRunning(context: Context, value: Boolean) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_RUNNING, value).apply()
        }

        fun wasRunning(context: Context): Boolean =
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_RUNNING, false)

        /** From [UpdateReceiver]: Android lets an app start a foreground service right after its update. */
        fun startAfterUpdate(context: Context) {
            try {
                ContextCompat.startForegroundService(
                    context,
                    Intent(context, PrintWatchService::class.java).putExtra(EXTRA_AFTER_UPDATE, true),
                )
            } catch (refused: Exception) {
                // Refused after all: the next time the app is opened starts it, as before.
                OrcaLog.failed(TAG, "watch: starting the service after an update", refused)
            }
        }

        /** True when one of the user's printers has a print in progress. */
        fun hasActivePrint(state: PrinterRepositoryState, ownPrinterIds: Set<String>): Boolean =
            activePrints(state, ownPrinterIds).isNotEmpty()

        /** Starts watching if needed. Call while the app is visible; Android refuses otherwise. */
        fun ensureRunning(context: Context) {
            if (running) return
            try {
                ContextCompat.startForegroundService(context, Intent(context, PrintWatchService::class.java))
            } catch (refused: Exception) {
                // Not allowed right now (for example the app just went to the background). Try again next time.
                android.util.Log.i("OrcaPrintWatch", "print watch not started: ${refused.javaClass.simpleName}")
                OrcaLog.failed(TAG, "watch: starting the service", refused)
            }
        }

        private fun activePrints(state: PrinterRepositoryState, ownPrinterIds: Set<String>): List<ActivePrint> {
            val now = System.currentTimeMillis()
            return state.statuses.values
                .filter { it.printerId.value in ownPrinterIds && it.state in ACTIVE }
                // A printer gone quiet for long (switched off mid-print?) stops the watch rather
                // than leaving a stale progress bar up for hours.
                .filter { it.connection == ConnectionState.CONNECTED || now - it.observedAtEpochMs < OUT_OF_TOUCH_MS }
                .map { ActivePrint(it.printerId.value, state.printers[it.printerId]?.name ?: "Printer", it) }
        }

        private fun describe(active: List<ActivePrint>): String = active.joinToString("|") {
            "${it.printerName}:${it.status.connection}:${it.status.state}:${it.status.progressPercent}:${(it.status.remainingSeconds ?: 0) / 60}:${it.status.controlsAvailable}"
        }

        private fun createChannel(context: Context) {
            val channel = NotificationChannel(CHANNEL_ID, "Print progress", NotificationManager.IMPORTANCE_LOW).apply {
                description = "A running print"
                setShowBadge(false)
            }
            context.getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
        }

        private fun buildNotification(context: Context, active: List<ActivePrint>): android.app.Notification {
            val first = active.firstOrNull()
            val open = Intent(context, MainActivity::class.java)
                .apply { first?.let { putExtra(EXTRA_PRINTER_ID, it.printerId) } }
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            val builder = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_print)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setCategory(NotificationCompat.CATEGORY_PROGRESS)
                .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
                .setContentIntent(PendingIntent.getActivity(context, NOTIFICATION_ID, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            when {
                first == null -> builder.setContentTitle("Watching your printer")
                active.size == 1 -> {
                    val status = first.status
                    val job = status.jobName ?: "Print"
                    val percent = status.progressPercent
                    builder.setContentTitle(if (percent != null) "$job · $percent%" else job)
                    builder.setContentText(
                        if (status.connection != ConnectionState.CONNECTED) {
                            "Can’t reach ${first.printerName} right now. Still trying."
                        } else {
                            listOfNotNull(
                                when (status.state) {
                                    PrinterState.PAUSED -> "Paused"
                                    PrinterState.PREPARING -> status.message ?: "Preparing"
                                    else -> status.remainingSeconds?.takeIf { it > 0 }?.let { "${formatDuration(it)} left" }
                                },
                                first.printerName,
                            ).joinToString(" · ")
                        },
                    )
                    if (percent != null) builder.setProgress(100, percent, false) else builder.setProgress(0, 0, true)
                    // Issue #21: Pause or Resume from here, when the printer is in touch and can take it.
                    val controllable = status.connection == ConnectionState.CONNECTED && status.controlsAvailable != false
                    val action = when (status.state) {
                        PrinterState.PRINTING -> PrintActionReceiver.ACTION_PAUSE to "Pause"
                        PrinterState.PAUSED -> PrintActionReceiver.ACTION_RESUME to "Resume"
                        else -> null
                    }
                    // Straight to the camera, fullscreen (the page opens if this printer has none).
                    val camera = Intent(context, MainActivity::class.java)
                        .setAction("dev.skye.orcahandy.action.OPEN_CAMERA")
                        .putExtra(EXTRA_PRINTER_ID, first.printerId)
                        .putExtra(EXTRA_OPEN_CAMERA, true)
                        .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    builder.addAction(0, "Camera", PendingIntent.getActivity(context, NOTIFICATION_ID + 1, camera, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
                    if (controllable && action != null) {
                        builder.addAction(
                            0,
                            action.second,
                            PendingIntent.getBroadcast(
                                context,
                                first.printerId.hashCode(),
                                PrintActionReceiver.intent(context, action.first, first.printerId),
                                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                            ),
                        )
                    }
                    // Issue #27: on Android 16 a Live Update, its status bar chip showing what Appearance says.
                    val chip = (context.applicationContext as OrcaHandyApplication).container.settings.appearanceSettings.value.chipText
                    builder.setRequestPromotedOngoing(true)
                    chipText(
                        chip,
                        status.state,
                        percent,
                        status.remainingSeconds,
                        System.currentTimeMillis(),
                        java.time.ZoneId.systemDefault(),
                        android.text.format.DateFormat.is24HourFormat(context),
                    )?.let { builder.setShortCriticalText(it) }
                    builder.setStyle(
                        NotificationCompat.ProgressStyle()
                            .setProgressSegments(listOf(NotificationCompat.ProgressStyle.Segment(100)))
                            .setProgress(percent ?: 0)
                            .setProgressIndeterminate(percent == null),
                    )
                }
                else -> {
                    builder.setContentTitle("${active.size} prints running")
                    builder.setContentText(active.joinToString(" · ") { "${it.status.jobName ?: it.printerName} ${it.status.progressPercent ?: 0}%" })
                }
            }
            return builder.build()
        }
    }
}
