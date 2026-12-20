@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.coroutines.DelicateCoroutinesApi::class)

// PrintNotifier.kt on iOS: the same moments, decided by the same shared code (printMilestone, printHeadsUps,
// HeadsUpMemory, BedCoolWatch, PreheatWatch, alertsToNotify) and in the same words, posted with UserNotifications.
// iOS suspends an app soon after it leaves the screen, so these come while OrcaHandy is open or just left; Android's
// foreground service has no iOS twin. (OrcaHandy on iOS.)
package dev.skye.orcahandy.app

import dev.skye.orcahandy.core.AlertLevel
import dev.skye.orcahandy.core.BedCoolWatch
import dev.skye.orcahandy.core.ConnectionState
import dev.skye.orcahandy.core.HeadsUpMemory
import dev.skye.orcahandy.core.PrintHeadsUp
import dev.skye.orcahandy.core.PrintMilestone
import dev.skye.orcahandy.core.PrinterAlert
import dev.skye.orcahandy.core.PrinterAlertMode
import dev.skye.orcahandy.core.PrinterId
import dev.skye.orcahandy.core.PrinterRepository
import dev.skye.orcahandy.core.PrinterRepositoryState
import dev.skye.orcahandy.core.PrinterState
import dev.skye.orcahandy.core.PrinterStatus
import dev.skye.orcahandy.core.QuietHours
import dev.skye.orcahandy.core.alertsToNotify
import dev.skye.orcahandy.core.printHeadsUps
import dev.skye.orcahandy.core.printMilestone
import platform.UserNotifications.UNAuthorizationOptionAlert
import platform.UserNotifications.UNAuthorizationOptionBadge
import platform.UserNotifications.UNAuthorizationOptionSound
import platform.UserNotifications.UNMutableNotificationContent
import platform.UserNotifications.UNNotification
import platform.UserNotifications.UNNotificationPresentationOptionBanner
import platform.UserNotifications.UNNotificationPresentationOptionList
import platform.UserNotifications.UNNotificationPresentationOptionSound
import platform.UserNotifications.UNNotificationPresentationOptions
import platform.UserNotifications.UNNotificationRequest
import platform.UserNotifications.UNNotificationSound
import platform.UserNotifications.UNUserNotificationCenter
import platform.UserNotifications.UNUserNotificationCenterDelegateProtocol
import platform.darwin.NSObject
import kotlinx.coroutines.launch

class IosPrintNotifier(
    private val repository: PrinterRepository,
    private val queue: PrintQueueStore?,
    private val headsUps: () -> SettingsStore.HeadsUps,
    private val serialOf: (String) -> String?,
) {
    private val center = UNUserNotificationCenter.currentNotificationCenter()
    private val bedCool = BedCoolWatch()
    private val told = HeadsUpMemory()
    private val lastStatus = HashMap<PrinterId, PrinterStatus>()
    private val notifiedAlerts = HashMap<PrinterId, Set<String>>()
    private var subscription: AutoCloseable? = null

    /** Banners while OrcaHandy is on screen too (iOS hides them by default for the app in front). */
    private val inFront = object : NSObject(), UNUserNotificationCenterDelegateProtocol {
        override fun userNotificationCenter(
            center: UNUserNotificationCenter,
            willPresentNotification: UNNotification,
            withCompletionHandler: (UNNotificationPresentationOptions) -> Unit,
        ) {
            withCompletionHandler(UNNotificationPresentationOptionBanner or UNNotificationPresentationOptionList or UNNotificationPresentationOptionSound)
        }
    }

    fun start() {
        if (subscription != null) return
        center.delegate = inFront
        IosNotificationPermission.ask()
        subscription = repository.observe { state -> kotlinx.coroutines.GlobalScope.launch(kotlinx.coroutines.Dispatchers.Main) { onState(state) } }
    }

    private fun onState(state: PrinterRepositoryState) {
        for (status in state.statuses.values) {
            val known = lastStatus[status.printerId]
            if (known === status) continue
            if (known != null && status.observedAtEpochMs < known.observedAtEpochMs) continue
            val previous = lastStatus.put(status.printerId, status)
            val name = state.printers[status.printerId]?.name?.trim()?.ifEmpty { null } ?: "your printer"
            val mode = headsUps().modeFor(status.printerId.value)
            val problemTold = alerts(name, previous, status, post = mode != PrinterAlertMode.NONE)
            startedFromQueue(previous, status)
            if (previous != null && !isRunning(previous.state) && previous.state != PrinterState.PAUSED && isRunning(status.state)) {
                told.newPrint(status.printerId)
            }
            val milestone = printMilestone(previous, status)
            val wanted = headsUps()
            val small = printHeadsUps(previous, status, wanted.almostDoneMinutes).toMutableSet()
            if (bedCool.update(milestone, status)) small += PrintHeadsUp.BED_COOLED
            val heated = Preheats.watch.update(status)
            if (problemTold || status.alerts.any { it.level == AlertLevel.FATAL || it.level == AlertLevel.SERIOUS }) small -= PrintHeadsUp.PAUSED
            small.retainAll(told.firstTimes(status, small))
            if (LocalPauses.recent(status.printerId.value)) small -= PrintHeadsUp.PAUSED
            if (mode != PrinterAlertMode.ALL) small.clear()
            val quiet = wanted.quiet?.contains(java.time.Instant.now().atZone(java.time.ZoneId.systemDefault()).hour) == true
            small.filter { it in wanted.on }.forEach { headsUp(name, status, it, wanted.almostDoneMinutes, silent = quiet && !QuietHours.rings(it)) }
            if (heated && mode == PrinterAlertMode.ALL && PrintHeadsUp.HEATING_DONE in wanted.on) {
                headsUp(name, status, PrintHeadsUp.HEATING_DONE, wanted.almostDoneMinutes, silent = quiet)
            }
            if (milestone != null && mode != PrinterAlertMode.NONE) post(name, status, milestone, silent = quiet && milestone == PrintMilestone.FINISHED)
        }
    }

    private fun isRunning(state: PrinterState) = state == PrinterState.PREPARING || state == PrinterState.PRINTING

    private fun post(printerName: String, status: PrinterStatus, milestone: PrintMilestone, silent: Boolean) {
        val job = status.jobName ?: "The print"
        val next = queue?.queue?.value?.next(status.printerId.value)
        val (title, text) = when (milestone) {
            PrintMilestone.FINISHED -> "Print finished" to "$job is done on $printerName." +
                (next?.let { " Next: ${queueName(it.fileName)}. Clear the plate first." } ?: "")
            PrintMilestone.FAILED -> "Print failed" to "$job stopped with an error on $printerName."
        }
        show("print-${status.printerId.value}", title, text, silent)
    }

    private fun headsUp(printerName: String, status: PrinterStatus, kind: PrintHeadsUp, almostDoneMinutes: Int, silent: Boolean) {
        val job = status.jobName ?: "The print"
        val (title, text) = when (kind) {
            PrintHeadsUp.PAUSED -> "Print paused" to "$job paused on $printerName." +
                (status.alerts.firstOrNull()?.let { alert -> " Problem: ${listOfNotNull(alert.part, alert.code).joinToString(" · ")}." }
                    ?: " Check the printer.")
            PrintHeadsUp.FIRST_LAYER -> "First layer done" to "$job on $printerName: check it stuck."
            PrintHeadsUp.ALMOST_DONE -> "Almost done" to "$job on $printerName finishes in about ${
                ((status.remainingSeconds ?: (almostDoneMinutes * 60L)) + 59) / 60} min."
            PrintHeadsUp.BED_COOLED -> "Bed cooled" to "$printerName: ready to take the print off."
            PrintHeadsUp.HEATING_DONE -> "$printerName is hot" to listOfNotNull(
                status.nozzleTargetCelsius?.takeIf { it > 0 }?.let { "nozzle $it°" },
                status.bedTargetCelsius?.takeIf { it > 0 }?.let { "bed $it°" },
            ).joinToString(", ").replaceFirstChar { it.uppercase() }.ifEmpty { "Heated" } + ": ready."
            PrintHeadsUp.WEEKLY, PrintHeadsUp.LOW_SPOOL -> return
        }
        show("heads-up-${status.printerId.value}", title, text, silent && kind != PrintHeadsUp.PAUSED)
    }

    private fun alerts(printerName: String, previous: PrinterStatus?, status: PrinterStatus, post: Boolean): Boolean {
        if (status.connection != ConnectionState.CONNECTED) return false
        val known = notifiedAlerts[status.printerId]
        val current = status.alerts.map { it.code }.toSet()
        if (previous == null || known == null) {
            notifiedAlerts[status.printerId] = current
            return false
        }
        val fresh = alertsToNotify(known, status.alerts)
        notifiedAlerts[status.printerId] = known.intersect(current) + fresh.map { it.code }
        if (post) fresh.forEach { postAlert(printerName, status.printerId, it) }
        return post && fresh.isNotEmpty()
    }

    private fun postAlert(printerName: String, printerId: PrinterId, alert: PrinterAlert) {
        val level = if (alert.level == AlertLevel.FATAL) "needs you now" else "reports a serious problem"
        val words = HmsTexts.explain(serialOf(printerId.value), alert)
        val text = words?.let { "$it (${alert.code})" } ?: listOfNotNull(alert.part, alert.code).joinToString(" · ")
        show("alert-${printerId.value}-${alert.code}", "$printerName $level", text, silent = false)
    }

    private fun startedFromQueue(previous: PrinterStatus?, status: PrinterStatus) {
        val store = queue ?: return
        if (!isRunning(status.state)) return
        val job = status.jobName?.let(::queueName) ?: return
        if (previous == null || previous.state !in setOf(PrinterState.IDLE, PrinterState.FINISHED, PrinterState.FAILED)) return
        val next = store.queue.value.next(status.printerId.value) ?: return
        if (queueName(next.fileName).equals(job, ignoreCase = true)) store.update { it.remove(next.id) }
    }

    /** One notification per [id]: a newer one for the same printer and kind replaces it, as on Android. */
    private fun show(id: String, title: String, text: String, silent: Boolean) {
        if (!IosNotificationPermission.granted.value) return
        val content = UNMutableNotificationContent()
        content.setTitle(title)
        content.setBody(text)
        if (!silent) content.setSound(UNNotificationSound.defaultSound)
        center.addNotificationRequest(UNNotificationRequest.requestWithIdentifier(id, content, null)) { _ -> }
    }
}
