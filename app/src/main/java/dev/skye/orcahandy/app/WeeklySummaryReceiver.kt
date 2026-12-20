package dev.skye.orcahandy.app

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import dev.skye.orcahandy.core.PrintHeadsUp
import dev.skye.orcahandy.core.log.OrcaLog
import dev.skye.orcahandy.core.log.logFailure
import dev.skye.orcahandy.core.stats.weeklySummary
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

/**
 * Issue #21: the weekly summary, Monday between 9:00 and 11:00. A one-off alarm with that window (no
 * exact-alarm permission; a repeating inexact alarm may slip by days), set again when it fires and each
 * time the app starts, so it survives updates; after a reboot it's back the next time OrcaHandy runs.
 * Nothing is posted for a week without prints.
 */
class WeeklySummaryReceiver : BroadcastReceiver() {
    @SuppressLint("MissingPermission") // checked by notificationsAllowed()
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as OrcaHandyApplication
        val container = app.container
        val now = java.time.ZonedDateTime.now()
        // This week is done (shown, empty or switched off), so the next alarm aims at next Monday.
        prefs(app).edit().putString(KEY_DONE_WEEK, dev.skye.orcahandy.core.stats.weekKey(now.toLocalDate())).apply()
        schedule(app)
        if (PrintHeadsUp.WEEKLY !in container.settings.headsUps.value.on) {
            OrcaLog.i(TAG, "weekly summary: skipped, turned off in the settings")
            return
        }
        val (from, to) = dev.skye.orcahandy.core.stats.previousWeek(now)
        val pending = goAsync()
        container.prints.afterLoad {
            try {
                val text = weeklySummary(container.prints.local.value, container.prints.fromCloud.value, from, to)
                if (text == null) OrcaLog.i(TAG, "weekly summary: skipped, no prints last week")
                else if (!notificationsAllowed(app)) OrcaLog.w(TAG, "weekly summary: skipped, notifications are off or not permitted")
                if (text != null && notificationsAllowed(app)) {
                    val open = openPageIntent(app, dev.skye.orcahandy.app.ui.OpenRequests.PRINTS) // Your prints
                    val notification = NotificationCompat.Builder(app, PrintNotifier.CHANNEL_ID)
                        .setSmallIcon(R.drawable.ic_stat_print)
                        .setContentTitle("Your week of printing")
                        .setContentText(text)
                        .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                        .setCategory(NotificationCompat.CATEGORY_STATUS)
                        .setSilent(true)
                        .setAutoCancel(true)
                        .setContentIntent(PendingIntent.getActivity(app, NOTIFICATION_ID, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
                        .build()
                    try {
                        NotificationManagerCompat.from(app).notify(NOTIFICATION_ID, notification)
                        OrcaLog.i(TAG, "weekly summary: posted")
                    } catch (denied: SecurityException) {
                        // Permission revoked between the check and the post.
                        OrcaLog.w(TAG, "weekly summary: not posted (permission revoked)", denied)
                    }
                }
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        private const val TAG = "OrcaNotify"
        private const val NOTIFICATION_ID = 7310
        private const val WINDOW_MS = 2 * AlarmManager.INTERVAL_HOUR

        private const val KEY_DONE_WEEK = "weekly_summary_done_week"

        private fun prefs(context: Context) = context.getSharedPreferences("orcahandy_weekly", Context.MODE_PRIVATE)

        /**
         * Sets (or sets again, replacing) the alarm: this Monday 9:00 if this week's summary hasn't come yet
         * (already past: Android delivers it at once, so opening the app on Monday afternoon or after a reboot
         * doesn't lose the week), otherwise next Monday 9:00. A first install counts its week as done.
         */
        fun schedule(context: Context) {
            val alarms = context.getSystemService(AlarmManager::class.java) ?: return
            val zone = ZoneId.systemDefault()
            val today = LocalDate.now(zone)
            val thisWeek = dev.skye.orcahandy.core.stats.weekKey(today)
            val prefs = prefs(context)
            if (prefs.getString(KEY_DONE_WEEK, null) == null) prefs.edit().putString(KEY_DONE_WEEK, thisWeek).apply()
            val thisMonday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
            val monday = if (prefs.getString(KEY_DONE_WEEK, null) == thisWeek) thisMonday.plusWeeks(1) else thisMonday
            val first = monday.atTime(9, 0).atZone(zone).toInstant().toEpochMilli()
            runCatching {
                alarms.setWindow(AlarmManager.RTC, first, WINDOW_MS, pendingIntent(context))
            }.logFailure(TAG, "setting the weekly summary alarm")
        }

        private fun pendingIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(
            context,
            NOTIFICATION_ID,
            Intent(context, WeeklySummaryReceiver::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }
}
