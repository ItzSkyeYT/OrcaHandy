package dev.skye.orcahandy.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import dev.skye.orcahandy.core.BedCoolWatch
import dev.skye.orcahandy.core.PrintHeadsUp
import dev.skye.orcahandy.core.PrintMilestone
import dev.skye.orcahandy.core.PrinterId
import dev.skye.orcahandy.core.PrinterRepository
import dev.skye.orcahandy.core.PrinterRepositoryState
import dev.skye.orcahandy.core.PrinterStatus
import dev.skye.orcahandy.core.printHeadsUps
import dev.skye.orcahandy.core.log.LogWords
import dev.skye.orcahandy.core.log.OrcaLog
import dev.skye.orcahandy.core.log.logFailure
import dev.skye.orcahandy.core.printMilestone
import java.util.concurrent.ConcurrentHashMap

const val EXTRA_PRINTER_ID = "dev.skye.orcahandy.extra.PRINTER_ID"

/**
 * A page a notification opens (tapping a notification brings you to its own page): one of
 * [dev.skye.orcahandy.app.ui.OpenRequests]' pages.
 */
const val EXTRA_OPEN = "dev.skye.orcahandy.extra.OPEN"

/** With [EXTRA_OPEN] "timelapse": the video to play (a content URI). */
const val EXTRA_VIDEO = "dev.skye.orcahandy.extra.VIDEO"

/** An intent opening OrcaHandy on [page] ([dev.skye.orcahandy.app.ui.OpenRequests]), for a notification's tap. */
fun openPageIntent(context: Context, page: String, video: String? = null): Intent =
    Intent(context, MainActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        .putExtra(EXTRA_OPEN, page)
        .apply { video?.let { putExtra(EXTRA_VIDEO, it) } }

/** With [EXTRA_PRINTER_ID]: open its camera fullscreen (the running print's notification, issue #21). */
const val EXTRA_OPEN_CAMERA = "dev.skye.orcahandy.extra.OPEN_CAMERA"

/** With [EXTRA_OPEN_CAMERA]: which of the printer's cameras (a camera id; the motion alert's Cam, #45). */
const val EXTRA_CAMERA_ID = "dev.skye.orcahandy.extra.CAMERA_ID"

/** With [EXTRA_PRINTER_ID]: open its queue's "Is the plate clear?" for the next print (issue #26). */
const val EXTRA_START_NEXT = "dev.skye.orcahandy.extra.START_NEXT"

/** Pauses asked for from this phone: the printer pausing then isn't news, so no loud heads-up (issue #21). */
object LocalPauses {
    private val at = ConcurrentHashMap<String, Long>()

    fun note(printerId: String) {
        at[printerId] = System.currentTimeMillis()
    }

    fun recent(printerId: String): Boolean = System.currentTimeMillis() - (at[printerId] ?: 0L) < 60_000L

    /** The pause was refused: a pause the printer makes next is news again. */
    fun clear(printerId: String) {
        at.remove(printerId)
    }
}

/** Print starts sent and not yet seen printing (printer to when), for the whole app (see PrintersViewModel.startPrint). */
object PrintStarts {
    val pending = ConcurrentHashMap<PrinterId, Long>()
}

/** True when this app may post notifications right now. */
fun notificationsAllowed(context: Context): Boolean {
    val permitted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    return permitted && NotificationManagerCompat.from(context).areNotificationsEnabled()
}

/**
 * Posts "print finished / failed" notifications from repository state.
 *
 * It runs for the life of the process, so it works while the app is in the
 * background but not after Android kills the process. A foreground service
 * for long prints comes with the real printer connection.
 */
class PrintNotifier(
    context: Context,
    private val repository: PrinterRepository,
    /** The print queue (issue #26): finished prints mention the next one, started ones leave it. */
    private val queue: PrintQueueStore? = null,
    /** Issue #21: which heads-ups the user wants, read at each report. */
    private val headsUps: () -> SettingsStore.HeadsUps = { SettingsStore.HeadsUps() },
) {
    private val bedCool = BedCoolWatch()
    private val context = context.applicationContext
    private val lastStatus = ConcurrentHashMap<PrinterId, PrinterStatus>()

    /** The alert codes each printer has already been notified for; a code that clears can notify again later. */
    private val notifiedAlerts = ConcurrentHashMap<PrinterId, Set<String>>()
    private var subscription: AutoCloseable? = null

    fun start() {
        if (subscription != null) return
        OrcaLog.i(TAG, "notifier: started (notifications ${if (notificationsAllowed(context)) "allowed" else "NOT allowed"})")
        createChannel()
        subscription = repository.observe(::onState)
    }

    /** Heads-ups already told for each printer's print (see HeadsUpMemory). */
    private val told = dev.skye.orcahandy.core.HeadsUpMemory()

    // One report at a time: the repository calls from the LAN, cloud and main threads, and an older report
    // handled after a newer one would replay a change (and its notification).
    @Synchronized
    private fun onState(state: PrinterRepositoryState) {
        // The home screen widget follows every report (it redraws only when what it shows changed).
        runCatching { PrinterWidget.refresh(context, state) }.logFailure(TAG, "refreshing the home screen widget")
        for (status in state.statuses.values) {
            val known = lastStatus[status.printerId]
            if (known === status) continue
            if (known != null && status.observedAtEpochMs < known.observedAtEpochMs) continue
            val previous = lastStatus.put(status.printerId, status)
            val name = state.printers[status.printerId]?.name ?: "your printer"
            // Issue #20: this printer's own choice. Nothing: keep following it (the queue, the bed watch) but say nothing.
            val mode = headsUps().modeFor(status.printerId.value)
            // Followed even when muted, so switching it back on doesn't tell the old ones again.
            val problemTold = alerts(name, previous, status, post = mode != dev.skye.orcahandy.core.PrinterAlertMode.NONE)
            startedFromQueue(previous, status)
            val notifications = NotificationManagerCompat.from(context)
            val id = status.printerId.value.hashCode()
            // A new print: the last one's "finished" (and its Start next button) and its heads-up are out of date.
            if (previous != null && !isRunning(previous.state) && previous.state != dev.skye.orcahandy.core.PrinterState.PAUSED && isRunning(status.state)) {
                notifications.cancel(id)
                notifications.cancel(HEADS_UP_TAG, id)
                told.newPrint(status.printerId)
            }
            // Resumed: "paused, check the printer" no longer holds.
            if (previous?.state == dev.skye.orcahandy.core.PrinterState.PAUSED && isRunning(status.state)) notifications.cancel(HEADS_UP_TAG, id)
            val milestone = printMilestone(previous, status)
            val wanted = headsUps()
            val small = printHeadsUps(previous, status, wanted.almostDoneMinutes).toMutableSet()
            if (bedCool.update(milestone, status)) small += PrintHeadsUp.BED_COOLED
            // Not a moment of a print: said apart from the once-per-print memory below.
            val heated = Preheats.watch.update(status)
            // A pause the printer made for a fatal or serious problem: the problem's own notification rings
            // already (now or when it came up), so no second sound for the same thing.
            if (problemTold || status.alerts.any { it.level == dev.skye.orcahandy.core.AlertLevel.FATAL || it.level == dev.skye.orcahandy.core.AlertLevel.SERIOUS }) {
                small -= PrintHeadsUp.PAUSED
            }
            // Once per print (a pause excepted: each one is news; a low spool once per slot).
            small.retainAll(told.firstTimes(status, small))
            if (LocalPauses.recent(status.printerId.value) && PrintHeadsUp.PAUSED in small) {
                small -= PrintHeadsUp.PAUSED
                OrcaLog.i(TAG, "notification skipped: $name paused, but the pause was asked for from this phone")
            }
            if (mode != dev.skye.orcahandy.core.PrinterAlertMode.ALL) {
                if (small.isNotEmpty()) OrcaLog.i(TAG, "notification skipped: ${small.joinToString { it.name }} for $name (alert mode ${mode.name})")
                small.clear()
            }
            small.filterNot { it in wanted.on }.takeIf { it.isNotEmpty() }?.let { off ->
                OrcaLog.i(TAG, "notification skipped: ${off.joinToString { it.name }} for $name (turned off in the settings)")
            }
            small.filter { it in wanted.on }.forEach {
                headsUp(name, status, it, wanted.almostDoneMinutes, silent = quietNow(wanted) && !dev.skye.orcahandy.core.QuietHours.rings(it))
            }
            if (heated && mode == dev.skye.orcahandy.core.PrinterAlertMode.ALL && PrintHeadsUp.HEATING_DONE in wanted.on) {
                headsUp(name, status, PrintHeadsUp.HEATING_DONE, wanted.almostDoneMinutes, silent = quietNow(wanted))
            }
            if (milestone != null && mode != dev.skye.orcahandy.core.PrinterAlertMode.NONE) {
                // "Almost done" or "paused" next to "finished" would be stale.
                notifications.cancel(HEADS_UP_TAG, id)
                post(name, status, milestone, quietNow(wanted) && milestone == PrintMilestone.FINISHED)
            } else if (milestone != null) {
                OrcaLog.i(TAG, "notification skipped: ${milestone.name} for $name (alert mode ${mode.name})")
            }
        }
    }

    /** Issue #21: inside the user's quiet hours now (local time). */
    private fun quietNow(wanted: SettingsStore.HeadsUps): Boolean =
        wanted.quiet?.contains(java.time.LocalTime.now().hour) == true

    @SuppressLint("MissingPermission") // checked by notificationsAllowed()
    private fun post(printerName: String, status: PrinterStatus, milestone: PrintMilestone, silent: Boolean = false) {
        if (!notificationsAllowed(context)) {
            OrcaLog.w(TAG, "notification skipped: ${milestone.name} for $printerName (notifications are off or not permitted)")
            return
        }
        val job = status.jobName ?: "The print"
        val next = queue?.queue?.value?.next(status.printerId.value)
        val (title, text) = when (milestone) {
            PrintMilestone.FINISHED -> "Print finished" to "$job is done on $printerName." +
                (next?.let { " Next: ${queueName(it.fileName)}. Clear the plate first." } ?: "")
            PrintMilestone.FAILED -> "Print failed" to "$job stopped with an error on $printerName."
        }
        val open = Intent(context, MainActivity::class.java)
            .putExtra(EXTRA_PRINTER_ID, status.printerId.value)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val requestCode = status.printerId.value.hashCode()
        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_print)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setSilent(silent)
            .setAutoCancel(true)
            .setContentIntent(
                PendingIntent.getActivity(
                    context,
                    requestCode,
                    open,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                ),
            )
        // Issue #26: straight to the queue's plate question for the next print.
        if (milestone == PrintMilestone.FINISHED && next != null) {
            val startNext = Intent(context, MainActivity::class.java)
                .putExtra(EXTRA_PRINTER_ID, status.printerId.value)
                .putExtra(EXTRA_START_NEXT, true)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            builder.addAction(0, "Start next", PendingIntent.getActivity(context, requestCode + 1, startNext, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        }
        if (milestone == PrintMilestone.FINISHED) {
            // The print's timelapses join this one once they're made (TimelapseChoices).
            builder.addExtras(android.os.Bundle().apply { putString(dev.skye.orcahandy.app.media.TimelapseChoices.EXTRA_FINISHED_TEXT, text) })
        }
        val notification = builder.build()
        try {
            NotificationManagerCompat.from(context).notify(requestCode, notification)
            OrcaLog.i(TAG, "notification posted: \"$title\" for $printerName${if (silent) " (silent: quiet hours)" else ""}${if (milestone == PrintMilestone.FINISHED && next != null) ", with Start next" else ""}")
        } catch (denied: SecurityException) {
            // Permission was revoked between the check and the post; nothing to do.
            OrcaLog.w(TAG, "notification not posted: \"$title\" for $printerName (permission revoked)", denied)
        }
    }

    /**
     * Issue #21: one of the smaller moments of a print. Paused comes loud (the printer may need someone);
     * the others are quiet updates. Each replaces the last one for that printer, as the milestones do.
     */
    @SuppressLint("MissingPermission") // checked by notificationsAllowed()
    private fun headsUp(printerName: String, status: PrinterStatus, kind: PrintHeadsUp, almostDoneMinutes: Int, silent: Boolean = false) {
        if (!notificationsAllowed(context)) {
            OrcaLog.w(TAG, "notification skipped: ${kind.name} for $printerName (notifications are off or not permitted)")
            return
        }
        val job = status.jobName ?: "The print"
        val (title, text) = when (kind) {
            PrintHeadsUp.PAUSED -> "Print paused" to "$job paused on $printerName." +
                (status.alerts.firstOrNull()?.let { alert -> " Problem: ${listOfNotNull(alert.part, alert.code).joinToString(" · ")}." }
                    ?: " Check the printer.")
            PrintHeadsUp.FIRST_LAYER -> "First layer done" to "$job on $printerName: check it stuck."
            PrintHeadsUp.ALMOST_DONE -> "Almost done" to "$job on $printerName finishes in about ${
                ((status.remainingSeconds ?: (almostDoneMinutes * 60L)) + 59) / 60} min."
            PrintHeadsUp.BED_COOLED -> "Bed cooled" to "$printerName: ready to take the print off."
            // The targets, not the readings: it's said within 3° of them ("bed 77°" read odd after asking for 80°).
            PrintHeadsUp.HEATING_DONE -> "$printerName is hot" to listOfNotNull(
                status.nozzleTargetCelsius?.takeIf { it > 0 }?.let { "nozzle $it°" },
                status.bedTargetCelsius?.takeIf { it > 0 }?.let { "bed $it°" },
            ).joinToString(", ").replaceFirstChar { it.uppercase() }.ifEmpty { "Heated" } + ": ready."
            // Said elsewhere: the weekly summary, and spools running low (SpoolWarnings).
            PrintHeadsUp.WEEKLY, PrintHeadsUp.LOW_SPOOL -> return
        }
        val open = Intent(context, MainActivity::class.java)
            .putExtra(EXTRA_PRINTER_ID, status.printerId.value)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val requestCode = status.printerId.value.hashCode()
        val loud = kind == PrintHeadsUp.PAUSED
        val notification = NotificationCompat.Builder(context, if (loud) ALERT_CHANNEL_ID else CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_print)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setCategory(if (loud) NotificationCompat.CATEGORY_ALARM else NotificationCompat.CATEGORY_STATUS)
            .setPriority(if (loud) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_DEFAULT)
            .setSilent(silent)
            .setAutoCancel(true)
            .setContentIntent(PendingIntent.getActivity(context, requestCode, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .build()
        try {
            // Its own id per printer: a heads-up doesn't push the finished/failed one away, and the next
            // heads-up for the same printer replaces this one.
            NotificationManagerCompat.from(context).notify(HEADS_UP_TAG, requestCode, notification)
            OrcaLog.i(TAG, "notification posted: \"$title\" (${kind.name}) for $printerName${if (silent) " (silent: quiet hours)" else if (loud) " (loud)" else ""}")
        } catch (denied: SecurityException) {
            // Permission was revoked between the check and the post; nothing to do.
            OrcaLog.w(TAG, "notification not posted: \"$title\" for $printerName (permission revoked)", denied)
        }
    }

    /**
     * Issue #25: a new fatal or serious health message from the printer, with Bambu's explanation one tap
     * away. Not for the alerts already there when the app first hears from the printer (each start would
     * repeat them); only those it raises while the app watches.
     */
    /** True when it posted a new problem for [status]. */
    private fun alerts(printerName: String, previous: PrinterStatus?, status: PrinterStatus, post: Boolean = true): Boolean {
        // Only a connected printer's report says what is clear: an offline or reconnecting status (no list yet)
        // must not forget the alerts already told, or each reconnect would tell them again.
        if (status.connection != dev.skye.orcahandy.core.ConnectionState.CONNECTED) return false
        val known = notifiedAlerts[status.printerId]
        val current = status.alerts.map { it.code }.toSet()
        if (previous == null || known == null) {
            notifiedAlerts[status.printerId] = current
            if (current.isNotEmpty()) OrcaLog.i(TAG, "notification skipped: $printerName already had ${current.size} HMS alert(s) when the app first heard from it")
            return false
        }
        val fresh = dev.skye.orcahandy.core.alertsToNotify(known, status.alerts)
        notifiedAlerts[status.printerId] = known.intersect(current) + fresh.map { it.code }
        if (!post && fresh.isNotEmpty()) OrcaLog.i(TAG, "notification skipped: ${fresh.size} new HMS alert(s) for $printerName (alert mode Nothing)")
        if (post) fresh.forEach { postAlert(printerName, status.printerId, it) }
        return post && fresh.isNotEmpty()
    }

    @SuppressLint("MissingPermission") // checked by notificationsAllowed()
    private fun postAlert(printerName: String, printerId: PrinterId, alert: dev.skye.orcahandy.core.PrinterAlert) {
        if (!notificationsAllowed(context)) {
            OrcaLog.w(TAG, "notification skipped: HMS ${alert.code} for $printerName (notifications are off or not permitted)")
            return
        }
        val id = (printerId.value + alert.code).hashCode()
        val open = Intent(context, MainActivity::class.java)
            .putExtra(EXTRA_PRINTER_ID, printerId.value)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        // "What it means" opens the printer's page, whose alert card finds the wiki page first and says so when
        // Bambu's wiki has none (the bare link landed on the wiki's home).
        val help = Intent(open)
        val level = if (alert.level == dev.skye.orcahandy.core.AlertLevel.FATAL) "needs you now" else "reports a serious problem"
        // Bambu's own words when its list is on the phone (HmsTexts), the part and code otherwise.
        val serial = (context.applicationContext as? OrcaHandyApplication)?.container?.serialOf(printerId.value)
        val words = HmsTexts.explain(serial, alert)
        val text = words?.let { "$it (${alert.code})" } ?: listOfNotNull(alert.part, alert.code).joinToString(" · ")
        val notification = NotificationCompat.Builder(context, ALERT_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_print)
            .setContentTitle("$printerName $level")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setCategory(NotificationCompat.CATEGORY_ERROR)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(PendingIntent.getActivity(context, id, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .addAction(0, "What it means", PendingIntent.getActivity(context, id + 1, help, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .build()
        try {
            // Tagged by printer, so removing the printer can take its problems back (forgetPrinter).
            NotificationManagerCompat.from(context).notify(ALERT_TAG_PREFIX + printerId.value, id, notification)
            OrcaLog.i(TAG, "notification posted: $printerName $level, ${LogWords.alert(alert, words)}")
        } catch (denied: SecurityException) {
            // Permission was revoked between the check and the post; nothing to do.
            OrcaLog.w(TAG, "notification not posted: HMS ${alert.code} for $printerName (permission revoked)", denied)
        }
    }

    /**
     * Issue #26: the queue's next print for this printer leaves the queue once the printer starts printing it
     * (its job name is the file's name), so a start that was refused keeps its place. Only on the start
     * itself: queueing another copy of the file that's printing now must not take it straight back off.
     */
    private fun startedFromQueue(previous: PrinterStatus?, status: PrinterStatus) {
        val store = queue ?: return
        if (!isRunning(status.state)) return
        val job = status.jobName?.let(::queueName) ?: return
        // A start is idle, finished or failed before and running now. Anything else (a resume, a reconnect's
        // half report, a first sighting) isn't, or a second queued copy of the running file would go.
        if (previous == null || previous.state !in setOf(
                dev.skye.orcahandy.core.PrinterState.IDLE,
                dev.skye.orcahandy.core.PrinterState.FINISHED,
                dev.skye.orcahandy.core.PrinterState.FAILED,
            )
        ) return
        val next = store.queue.value.next(status.printerId.value) ?: return
        if (queueName(next.fileName).equals(job, ignoreCase = true)) {
            OrcaLog.i(TAG, "queue: \"${next.fileName}\" started, it leaves the queue")
            store.update { it.remove(next.id) }
        }
    }

    private fun isRunning(state: dev.skye.orcahandy.core.PrinterState) =
        state == dev.skye.orcahandy.core.PrinterState.PREPARING || state == dev.skye.orcahandy.core.PrinterState.PRINTING

    private fun createChannel() {
        val channel = NotificationChannel(CHANNEL_ID, "Print updates", NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = "When a print finishes or fails"
        }
        val alerts = NotificationChannel(ALERT_CHANNEL_ID, "Printer problems", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Serious printer problems"
        }
        context.getSystemService(NotificationManager::class.java)?.createNotificationChannels(listOf(channel, alerts))
    }

    internal companion object {
        const val TAG = "OrcaNotify"
        const val CHANNEL_ID = "print_updates"
        const val HEADS_UP_TAG = "heads_up"
        const val ALERT_TAG_PREFIX = "problem:"

        /**
         * [printerId] was removed from (or hidden on) the phone: its print notifications go too (finished or
         * failed, the heads-up, its problems), as they named a printer no longer here.
         */
        fun forgetPrinter(context: Context, printerId: String) {
            val code = printerId.hashCode()
            val manager = NotificationManagerCompat.from(context)
            manager.cancel(code)
            manager.cancel(HEADS_UP_TAG, code)
            OrcaLog.i(TAG, "notifications of a removed printer taken back")
            runCatching {
                context.getSystemService(NotificationManager::class.java)?.activeNotifications
                    ?.filter { it.tag == ALERT_TAG_PREFIX + printerId }
                    ?.forEach { manager.cancel(it.tag, it.id) }
            }.logFailure(TAG, "taking back a removed printer's problem notifications")
        }
        const val ALERT_CHANNEL_ID = "printer_problems"
    }
}


/** A print's name as the printer and the queue show it: without .3mf and .gcode. */
internal fun queueName(fileName: String): String = fileName.removeSuffix(".3mf").removeSuffix(".gcode")

/** Preheats started from OrcaHandy (#heating-done), shared by the printer page and the notifier. */
object Preheats {
    val watch = dev.skye.orcahandy.core.PreheatWatch()
}

