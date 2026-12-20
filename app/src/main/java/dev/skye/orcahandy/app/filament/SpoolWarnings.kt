package dev.skye.orcahandy.app.filament

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import dev.skye.orcahandy.app.EXTRA_PRINTER_ID
import dev.skye.orcahandy.app.MainActivity
import dev.skye.orcahandy.app.R
import dev.skye.orcahandy.app.notificationsAllowed

/** Issue #16: "Spool running low", once per spool as OrcaHandy's estimate goes under the owner's line. */
object SpoolWarnings {
    private const val CHANNEL_ID = "spools_low"
    private const val ID_BASE = 7_600
    private const val TAG_PREFIX = "spools_low:"

    /** One notification per printer, naming each spool; silent in quiet hours. Tapping opens the printer. */
    @SuppressLint("MissingPermission") // checked by notificationsAllowed()
    fun post(context: Context, printerId: String, printerName: String, low: List<SpoolStore.LowSpool>, quiet: Boolean) {
        if (low.isEmpty() || !notificationsAllowed(context)) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Spool running low", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "A loaded spool running low"
            },
        )
        val (title, text) = words(printerName, low)
        // Its tap: Your spools (each notification to its own page).
        val open = dev.skye.orcahandy.app.openPageIntent(context, dev.skye.orcahandy.app.ui.OpenRequests.SPOOLS)
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_print)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setSilent(quiet)
            .setAutoCancel(true)
            .setContentIntent(PendingIntent.getActivity(context, ID_BASE + (printerId.hashCode() and 0xFF), open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .build()
        // Tagged by printer: one warning each, and taking one back never touches another printer's.
        NotificationManagerCompat.from(context).notify(TAG_PREFIX + printerId, ID_BASE, notification)
    }

    /** Takes back [printerId]'s warning (the printer was removed from this phone). */
    fun cancel(context: Context, printerId: String) =
        NotificationManagerCompat.from(context).cancel(TAG_PREFIX + printerId, ID_BASE)

    /** "Spool running low" / "A2 on Workshop P2S: about 90 g of PLA Basic left." (or the list for several). */
    internal fun words(printerName: String, low: List<SpoolStore.LowSpool>): Pair<String, String> =
        if (low.size == 1) {
            val spool = low.single()
            "Spool running low" to "${spool.slotName} on $printerName: about ${spool.grams} g of ${spool.material} left."
        } else {
            "${low.size} spools running low" to "On $printerName: " + low.joinToString(", ") { "${it.slotName} (${it.material}) about ${it.grams} g" } + "."
        }
}
