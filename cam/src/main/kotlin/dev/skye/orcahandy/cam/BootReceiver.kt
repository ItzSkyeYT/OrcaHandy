package dev.skye.orcahandy.cam

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat

/**
 * After the phone restarts or Cam is updated, when the owner left that on: a notification to tap,
 * which opens Cam and starts the camera. Android does not let an app start a camera service by itself at start-up
 * (from Android 15 it refuses outright), so this is as far as Cam may go on its own.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val updated = intent.action == Intent.ACTION_MY_PACKAGE_REPLACED
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && !updated) return
        if (!CamSettingsStore(context).load().startOnBoot) return
        CamService.createChannel(context)
        val open = PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_START, true),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(context, "cam")
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentTitle("OrcaHandy Cam")
            .setContentText(if (updated) "Cam was updated. Tap to start the camera again." else "The phone restarted. Tap to start the camera again.")
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        runCatching { context.getSystemService(NotificationManager::class.java).notify(RESTART_NOTIFICATION_ID, notification) }
    }
}

/** "Tap to start the camera again" (after an update or a restart): gone once the camera has started. */
internal const val RESTART_NOTIFICATION_ID = 2
