package dev.skye.orcahandy.app

import dev.skye.orcahandy.core.log.OrcaLog
import dev.skye.orcahandy.core.log.logFailure
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.util.Log

/**
 * Keeps the app from being frozen while a camera link away from home is open: the printer's camera
 * through Bambu Cloud, or an OrcaHandy Cam through the internet, watched or kept ready for a moment.
 *
 * Android freezes an app about 10 s after it leaves the screen ("ActivityManager: freezing ...
 * dev.skye.orcahandy"). A frozen app's camera links stop, so coming back found the cloud camera
 * dead and the printer busy for a minute and a half. A running service keeps the app out of the
 * frozen set. No notification is wanted, so it is a plain service, which Android itself stops
 * about a minute after the app leaves the screen. Coming back within that minute finds the links alive.
 *
 * Each link holds it under its own name; it stops when the last one lets go. Android only lets it
 * start while the app is on screen, which is when a camera opens.
 */
object CameraKeepAlive {
    private const val TAG = "CameraKeepAlive"
    private val holders = LinkedHashSet<String>()
    @Volatile internal var running = false

    @Synchronized
    fun hold(context: Context, who: String) {
        holders.add(who)
        if (running) return
        try {
            context.startService(Intent(context, CameraKeepAliveService::class.java))
            Log.i(TAG, "kept awake for $who")
        } catch (refused: Exception) {
            // Not on screen right now: Android refuses. The link works anyway while the app is visible.
            Log.w(TAG, "could not keep the app awake for $who: ${refused.javaClass.simpleName}")
        }
    }

    @Synchronized
    fun release(context: Context, who: String) {
        if (!holders.remove(who) || holders.isNotEmpty()) return
        Log.i(TAG, "no camera link left ($who was the last): letting the app sleep")
        runCatching { context.stopService(Intent(context, CameraKeepAliveService::class.java)) }.logFailure("OrcaCamera", "stopping the keep-alive service")
    }

    @Synchronized
    internal fun anyHolder(): Boolean = holders.isNotEmpty()
}

/** Does nothing but run: while it does, Android doesn't freeze the app (no notification). */
class CameraKeepAliveService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        CameraKeepAlive.running = true
        OrcaLog.i("OrcaCamera", "keep-alive service started")
        // Every link let go while it was starting: nothing to keep.
        if (!CameraKeepAlive.anyHolder()) stopSelf()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        CameraKeepAlive.running = false
        Log.i("CameraKeepAlive", "service stopped")
        OrcaLog.i("OrcaCamera", "keep-alive service stopped")
        super.onDestroy()
    }
}
