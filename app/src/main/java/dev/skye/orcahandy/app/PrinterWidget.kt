package dev.skye.orcahandy.app

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.RemoteViews
import dev.skye.orcahandy.app.ui.formatDuration
import dev.skye.orcahandy.core.ConnectionState
import dev.skye.orcahandy.core.PrinterRepositoryState
import dev.skye.orcahandy.core.PrinterState
import dev.skye.orcahandy.core.PrinterStatus
import dev.skye.orcahandy.core.log.OrcaLog
import dev.skye.orcahandy.core.log.logFailure

/** What the printer widget shows (issue #27); [percent] null hides the progress part. */
internal data class WidgetContent(
    val title: String,
    val status: String,
    val percent: Int?,
    val time: String?,
    val printerId: String?,
)

/**
 * The widget's words for a printer: its name (or the print's name while one runs), what it is doing,
 * and while printing the percentage and the time left with the finish time.
 */
internal fun widgetContent(name: String?, printerId: String?, status: PrinterStatus?, finishText: (Long) -> String?): WidgetContent {
    if (name == null) return WidgetContent("OrcaHandy", "No printer yet", null, null, null)
    val connected = status?.connection == ConnectionState.CONNECTED
    val running = status?.state in setOf(PrinterState.PREPARING, PrinterState.PRINTING, PrinterState.PAUSED)
    if (status == null || !connected && !running) {
        return WidgetContent(name, if (status == null) "Waiting for news" else "Offline", null, null, printerId)
    }
    if (!running) {
        val what = when (status.state) {
            PrinterState.FINISHED -> status.jobName?.let { "Finished: $it" } ?: "Finished"
            PrinterState.FAILED -> "Print failed"
            else -> "Ready"
        }
        return WidgetContent(name, what, null, null, printerId)
    }
    val left = status.remainingSeconds?.takeIf { it > 0 }
    val time = when (status.state) {
        PrinterState.PAUSED -> "Paused"
        PrinterState.PREPARING -> status.message ?: "Preparing"
        else -> left?.let { listOfNotNull("${formatDuration(it)} left", finishText(it)).joinToString("\n") }
    }
    return WidgetContent(
        title = status.jobName ?: name,
        status = if (connected) name else "$name · reconnecting",
        percent = status.progressPercent ?: 0,
        time = time,
        printerId = printerId,
    )
}

/** The home screen widget: the first printer of the app's own with a print running, else the first. */
class PrinterWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        placed = null
        OrcaLog.i(TAG, "widget: ${ids.size} widget(s) to draw")
        // A widget just placed (or redrawn by the launcher) is drawn whatever was shown before.
        refresh(context, (context.applicationContext as OrcaHandyApplication).container.repository.snapshot(), force = true)
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        OrcaLog.i(TAG, "widget: ${appWidgetIds.size} widget(s) removed")
        placed = null
    }

    companion object {
        @Volatile private var lastShown: WidgetContent? = null
        @Volatile private var lastDrawnAt = 0L

        /** Whether any widget is placed: asked of Android once, then again after the system's own updates. */
        @Volatile private var placed: Boolean? = null

        private const val MIN_REDRAW_MS = 5_000L
        private const val TAG = "OrcaWidget"

        /**
         * Redraws every placed widget when what it shows changed, at most every 5 s (reports come every
         * second during a print); nothing at all while no widget is placed. [force]: draw anyway.
         */
        fun refresh(context: Context, state: PrinterRepositoryState, force: Boolean = false) {
            if (placed == false && !force) return
            val app = context.applicationContext
            val container = (app as OrcaHandyApplication).container
            val own = container.ownPrinterIds(state)
            val printers = state.printers.values.filter { it.id.value in own }
            val running = setOf(PrinterState.PREPARING, PrinterState.PRINTING, PrinterState.PAUSED)
            val printer = printers.firstOrNull { state.statuses[it.id]?.state in running } ?: printers.firstOrNull()
            val zone = java.time.ZoneId.systemDefault()
            val clock = if (android.text.format.DateFormat.is24HourFormat(app)) "HH:mm" else "h:mm a"
            val content = widgetContent(printer?.name, printer?.id?.value, printer?.let { state.statuses[it.id] }) { left ->
                "Done " + java.time.format.DateTimeFormatter.ofPattern(clock)
                    .format(java.time.Instant.ofEpochMilli(System.currentTimeMillis() + left * 1000).atZone(zone))
            }
            val before = lastShown
            if (!force && content == before) return
            // Only the numbers moving (percent, time left): at most every 5 s. A new state shows at once.
            val now = android.os.SystemClock.elapsedRealtime()
            val numbersOnly = before != null && before.title == content.title && before.status == content.status &&
                (before.percent == null) == (content.percent == null)
            if (!force && numbersOnly && now - lastDrawnAt < MIN_REDRAW_MS) return
            val manager = AppWidgetManager.getInstance(app) ?: return
            val ids = runCatching { manager.getAppWidgetIds(ComponentName(app, PrinterWidget::class.java)) }
                .logFailure(TAG, "asking Android which widgets are placed").getOrNull() ?: return
            if (placed != ids.isNotEmpty()) OrcaLog.i(TAG, "widget: ${if (ids.isNotEmpty()) "${ids.size} placed" else "none placed"}")
            placed = ids.isNotEmpty()
            if (ids.isEmpty()) return
            lastShown = content
            lastDrawnAt = now
            manager.updateAppWidget(ids, views(app, content))
        }

        internal fun views(context: Context, content: WidgetContent): RemoteViews =
            RemoteViews(context.packageName, R.layout.widget_printer).apply {
                setTextViewText(R.id.widget_title, content.title)
                setTextViewText(R.id.widget_status, content.status)
                val printing = content.percent != null
                setViewVisibility(R.id.widget_progress, if (printing) View.VISIBLE else View.GONE)
                setViewVisibility(R.id.widget_numbers, if (printing) View.VISIBLE else View.GONE)
                content.percent?.let { setProgressBar(R.id.widget_progress, 100, it, false) }
                setTextViewText(R.id.widget_percent, content.percent?.let { "$it%" } ?: "")
                setTextViewText(R.id.widget_time, content.time ?: "")
                val open = Intent(context, MainActivity::class.java)
                    .apply { content.printerId?.let { putExtra(EXTRA_PRINTER_ID, it) } }
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                setOnClickPendingIntent(
                    R.id.widget_root,
                    PendingIntent.getActivity(context, 7101, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT),
                )
            }
    }
}
