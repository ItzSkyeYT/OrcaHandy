package dev.skye.orcahandy.app

import dev.skye.orcahandy.core.log.OrcaLog
import dev.skye.orcahandy.core.log.logFailure
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Base64
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import dev.skye.orcahandy.camcore.CamPairing
import dev.skye.orcahandy.camcore.remote.NostrSignal
import dev.skye.orcahandy.camcore.remote.RemoteRoom
import dev.skye.orcahandy.camcore.remote.SignalMessage
import dev.skye.orcahandy.core.ConnectionState
import dev.skye.orcahandy.core.PrinterId
import dev.skye.orcahandy.core.StatusFreshness
import dev.skye.orcahandy.core.freshnessAt
import dev.skye.orcahandy.core.PrinterRepositoryState
import dev.skye.orcahandy.core.PrinterState
import dev.skye.orcahandy.core.camera.CustomCamera
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Motion alerts from OrcaHandy Cams (#45): for each Cam with Motion alerts on, this phone
 * waits in the Cam's room on the Nostr relays (the same room as watching it away from home) and tells
 * it every few minutes that alerts are wanted, and whether its printer is printing, so the Cam only
 * looks while the printer is idle. When the Cam says something moved, a notification with its picture
 * comes, even with the app closed; silent during the print alerts' quiet hours. Outside a Cam's own times
 * ([CustomCamera.motionSchedule]) it is told to stop looking, and nothing comes. Android asks a quiet
 * ongoing notification for staying in the background: it has a channel of its own, so it can be hidden.
 *
 * Started by [sync] when the app opens, when a Cam's switch changes, after the phone starts and after
 * an update; it stops by itself when no Cam has alerts on.
 */
class CamAlertService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val listeners = HashMap<String, Listener>()
    private var printers: AutoCloseable? = null
    private var started = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        createChannels(this)
        current = this
        val container = (application as OrcaHandyApplication).container
        // Each start asks for the foreground again (Android expects it after every startForegroundService).
        try {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                watching(watched(container.cameraStore.config.value.cameras)),
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0,
            )
        } catch (refused: Exception) {
            Log.w(TAG, "motion alerts not started: ${refused.javaClass.simpleName}")
            if (!started) stopSelf()
            return START_NOT_STICKY
        }
        // "Send a test" on the listening notification: each Cam sends the picture of now as a test alert.
        if (intent?.action == ACTION_TEST) {
            listeners.values.forEach { it.test() }
            Log.i(TAG, "motion alerts: a test asked of ${listeners.size} Cam(s)")
        }
        // A Cam's times begin or end now (the alarm of [planNextChange]).
        if (started && intent?.action == ACTION_TIMES) {
            remind(container.repository.snapshot(), onlyChanged = true)
            planNextChange()
        }
        if (started) return START_STICKY
        started = true
        OrcaLog.i(TAG, "motion alerts: service started, ${watched(container.cameraStore.config.value.cameras).size} Cam(s) watched")
        startedAt = System.currentTimeMillis()
        // A printer that still hasn't reported after the first minute counts as idle: tell the Cams then.
        main.postDelayed({ remind(container.repository.snapshot(), onlyChanged = true) }, START_GRACE_MS + 1_000)
        scope.launch {
            container.cameraStore.config.collect { config -> follow(watched(config.cameras), container) }
        }
        // The printer starting or ending a print: the Cams hear it at once, not at the next reminder.
        printers = container.repository.observe { state ->
            main.post {
                noteLights(state)
                remind(state, onlyChanged = true)
                watchPrintStartedElsewhere(state, container)
            }
        }
        main.postDelayed(reminder, REMIND_MS)
        return START_STICKY
    }

    private val reminder: Runnable = object : Runnable {
        override fun run() {
            val container = (application as OrcaHandyApplication).container
            remind(container.repository.snapshot(), onlyChanged = false)
            main.postDelayed(this, REMIND_MS)
        }
    }

    /** Main thread: one listener per Cam with alerts on; none left, the service ends. */
    private fun follow(cams: List<CustomCamera>, container: AppContainer) {
        val wanted = cams.associateBy { it.id }
        (listeners.keys - wanted.keys).forEach { id ->
            listeners.remove(id)?.also { OrcaLog.i(TAG, "motion alerts: stopped listening for ${it.camera.name}") }?.stop()
        }
        for (camera in cams) {
            val existing = listeners[camera.id]
            if (existing != null && existing.camera.password == camera.password && existing.camera.pairing == camera.pairing) {
                val newLevel = existing.camera.motionSensitivity != camera.motionSensitivity
                existing.camera = camera
                // A new sensitivity goes to the Cam now, not at the next reminder.
                if (newLevel) existing.told?.let(existing::tell)
                continue
            }
            existing?.close()
            listeners[camera.id] = Listener(camera).also { it.start() }
            OrcaLog.i(TAG, "motion alerts: listening for ${camera.name} (Cam link through ${(CamPairing.parse(camera.pairing)?.relays.orEmpty() + NostrSignal.DEFAULT_RELAYS).distinct().take(LISTEN_RELAYS).size} relays)")
        }
        if (listeners.isEmpty()) {
            stopSelf()
            return
        }
        remind(container.repository.snapshot(), onlyChanged = true)
        planNextChange()
        postWatching(cams)
    }

    private val timesChange = Runnable {
        remind((application as OrcaHandyApplication).container.repository.snapshot(), onlyChanged = true)
        planNextChange()
    }

    /**
     * Main thread: plans the moment the next Cam's times begin or end. A timer of our own is on time while the phone is
     * awake (and it mostly is: the links to the Cams keep it so); an alarm is there for a phone asleep in a pocket, though
     * Android may hold it back by up to an hour. The reminder every ten minutes notices it too. An alert outside the times
     * is dropped whatever the Cam was told ([onMotion]).
     */
    private fun planNextChange() {
        main.removeCallbacks(timesChange)
        val alarms = getSystemService(android.app.AlarmManager::class.java) ?: return
        val wake = PendingIntent.getForegroundService(
            this, NOTIFICATION_ID + 2, Intent(this, CamAlertService::class.java).setAction(ACTION_TIMES),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val now = java.time.LocalDateTime.now()
        val minutes = listeners.values.mapNotNull { it.camera.motionSchedule?.minutesToChange(now.dayOfWeek.value, now.hour * 60 + now.minute) }.minOrNull()
        if (minutes == null) {
            alarms.cancel(wake)
            return
        }
        val at = now.withSecond(0).withNano(0).plusMinutes(minutes.toLong()).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        main.postDelayed(timesChange, (at - System.currentTimeMillis()).coerceAtLeast(0) + 1_000)
        runCatching { alarms.setAndAllowWhileIdle(android.app.AlarmManager.RTC_WAKEUP, at + 1_000, wake) }
            .onFailure { Log.w(TAG, "motion alerts: no alarm for their times: ${it.javaClass.simpleName}") }
    }

    @SuppressLint("MissingPermission") // checked by notificationsAllowed()
    private fun postWatching(cams: List<CustomCamera>) {
        if (notificationsAllowed(this)) NotificationManagerCompat.from(this).notify(NOTIFICATION_ID, watching(cams))
    }

    /** Each printer's light at its last report, and when it last switched (main thread; phone's clock). */
    private val lightSeen = HashMap<String, Boolean>()
    private val lightChangedAt = HashMap<String, Long>()

    /** Main thread: notes the printers' lights switching, for [motionExplainedByLight]. */
    private fun noteLights(state: PrinterRepositoryState) {
        val now = System.currentTimeMillis()
        for ((id, status) in state.statuses) {
            val on = status.lightOn ?: continue
            val before = lightSeen.put(id.value, on)
            if (before != null && before != on) {
                lightChangedAt[id.value] = now
                Log.i(TAG, "motion alerts: a printer's light went ${if (on) "on" else "off"}")
            }
        }
    }

    /** Whether one of the owner's printers printed at the last report (main thread). */
    private var printSeen = false

    /**
     * Main thread: with this service keeping OrcaHandy alive, a print started elsewhere (Bambu Studio, the
     * printer's screen) is seen even with OrcaHandy closed; the print watch (live progress, finished and
     * failed alerts) is asked to start then. Asked once per print: Android may refuse it from here.
     */
    private fun watchPrintStartedElsewhere(state: PrinterRepositoryState, container: AppContainer) {
        val printing = PrintWatchService.hasActivePrint(state, container.ownPrinterIds(state))
        if (printing && !printSeen) {
            PrintWatchService.ensureRunning(this)
            Log.i(TAG, "a print started: the print watch asked to start")
        }
        printSeen = printing
    }

    /** Main thread: tells each Cam that alerts are wanted, and whether its printer prints now. */
    private fun remind(state: PrinterRepositoryState, onlyChanged: Boolean) {
        var turned = false
        for (listener in listeners.values) {
            if (!inTimes(listener.camera)) {
                if (listener.rest()) turned = true
                continue
            }
            if (listener.wake()) turned = true
            // Not known yet (just started, no report): nothing said, the first report tells.
            val printing = busy(state, listener.camera.printerId) ?: continue
            if (onlyChanged && listener.told == printing) continue
            listener.tell(printing)
        }
        if (turned) postWatching(listeners.values.map { it.camera })
    }

    /**
     * The printer is busy now, as far as anyone knows: connected, and its last report says so and is recent
     * (a printing printer reports every second or two). One switched off mid-print keeps PRINTING as its last
     * state: that must not silence the alerts.
     */
    private fun busy(state: PrinterRepositoryState, printerId: String?): Boolean? =
        printerBusy(printerId?.let { state.statuses[PrinterId(it)] }, hasPrinter = printerId != null, System.currentTimeMillis(), startedAt)

    /** When this service started listening (ms), for [printerBusy]'s first minute. */
    private var startedAt = 0L

    /** Main thread: a Cam saw movement, or answers a test ([test]: shown whatever the printer does). */
    @SuppressLint("MissingPermission") // checked by notificationsAllowed()
    private fun onMotion(camera: CustomCamera, picture: String?, test: Boolean = false, sentAt: Long = 0L) {
        // The relays hand a new listener the last 30 s of the room: after OrcaHandy restarts (an update, a crash)
        // an alert already shown would come again. The last one shown is remembered.
        val prefs = getSharedPreferences(SHOWN_PREFS, MODE_PRIVATE)
        val shown = ShownAlerts({ prefs.getLong(it, 0L) }, { id, at -> prefs.edit().putLong(id, at).apply() })
        if (!shown.firstTime(camera.id, sentAt)) {
            Log.i(TAG, "motion from ${camera.name}: already shown")
            return
        }
        val container = (application as OrcaHandyApplication).container
        val state = container.repository.snapshot()
        if (!test && !inTimes(camera, sentAt.takeIf { it > 0 } ?: System.currentTimeMillis())) {
            Log.i(TAG, "motion from ${camera.name} outside its times: not shown")
            return
        }
        // The printer's light switching on is no movement, though the Cam sees part of its picture change.
        if (!test && motionExplainedByLight(camera.printerId?.let { lightChangedAt[it] }, sentAt.takeIf { it > 0 } ?: System.currentTimeMillis())) {
            Log.i(TAG, "motion from ${camera.name} as its printer's light switched: not shown")
            return
        }
        if (!test && busy(state, camera.printerId) != false) {
            Log.i(TAG, "motion from ${camera.name} while its printer prints (or before its first report): not shown")
            return
        }
        if (!notificationsAllowed(this)) return
        // Just after a restart the printer list isn't back yet: the saved printer's or the account's name then.
        val printerName = camera.printerId?.let { id ->
            (state.printers[PrinterId(id)]?.name ?: container.lanPrinter(id)?.name ?: container.cloudPrinterIdentity(id)?.first)
                ?.trim()?.ifEmpty { null }
        }
        val bitmap = picture?.let { runCatching { Base64.decode(it, Base64.DEFAULT) }.logFailure(TAG, "motion alerts: reading an alert's picture").getOrNull() }
            ?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
        val quiet = container.settings.headsUps.value.quiet?.contains(java.time.LocalTime.now().hour) == true
        val open = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .apply {
                // Its printer's page with this Cam fullscreen; a Cam of no printer: the camera wall.
                camera.printerId?.let { putExtra(EXTRA_PRINTER_ID, it).putExtra(EXTRA_OPEN_CAMERA, true).putExtra(EXTRA_CAMERA_ID, camera.id) }
                    ?: putExtra(EXTRA_OPEN, dev.skye.orcahandy.app.ui.OpenRequests.WALL)
            }
        val title = if (test) "Test from ${camera.name}" else "Movement at ${printerName ?: camera.name}"
        val text = when {
            test -> "Test: what ${camera.name} sees now."
            printerName != null -> "${camera.name} saw movement by the idle printer."
            else -> "${camera.name} saw something move."
        }
        val builder = NotificationCompat.Builder(this, if (quiet) CHANNEL_QUIET else CHANNEL_ALERTS)
            .setSmallIcon(R.drawable.ic_stat_print)
            .setContentTitle(title)
            .setContentText(text)
            .setCategory(NotificationCompat.CATEGORY_EVENT)
            .setWhen(System.currentTimeMillis())
            .setShowWhen(true)
            .setSilent(quiet)
            .setAutoCancel(true)
            .setContentIntent(PendingIntent.getActivity(this, camera.id.hashCode(), open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        if (bitmap != null) {
            builder.setLargeIcon(bitmap).setStyle(NotificationCompat.BigPictureStyle().bigPicture(bitmap).bigLargeIcon(null as android.graphics.Bitmap?))
        } else {
            builder.setStyle(NotificationCompat.BigTextStyle().bigText(text))
        }
        NotificationManagerCompat.from(this).notify(ALERT_ID_BASE + (camera.id.hashCode() and 0xFF), builder.build())
        Log.i(TAG, "motion from ${camera.name}${if (quiet) " (quiet hours)" else ""}")
    }

    /** Main thread: a Cam's power went wrong: unplugged, low, or a charger that can't keep up. */
    @SuppressLint("MissingPermission") // checked by notificationsAllowed()
    private fun onPower(camera: CustomCamera, problem: String, battery: Int?, sentAt: Long) {
        val prefs = getSharedPreferences(SHOWN_PREFS, MODE_PRIVATE)
        val shown = ShownAlerts({ prefs.getLong(it, 0L) }, { id, at -> prefs.edit().putLong(id, at).apply() })
        if (!shown.firstTime(camera.id + ":power", sentAt)) return
        if (!notificationsAllowed(this)) return
        val container = (application as OrcaHandyApplication).container
        val quiet = container.settings.headsUps.value.quiet?.contains(java.time.LocalTime.now().hour) == true
        val (title, text) = camPowerWords(camera.name, problem, battery)
        val open = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .apply {
                // Its printer's page with this Cam fullscreen; a Cam of no printer: the camera wall.
                camera.printerId?.let { putExtra(EXTRA_PRINTER_ID, it).putExtra(EXTRA_OPEN_CAMERA, true).putExtra(EXTRA_CAMERA_ID, camera.id) }
                    ?: putExtra(EXTRA_OPEN, dev.skye.orcahandy.app.ui.OpenRequests.WALL)
            }
        val notification = NotificationCompat.Builder(this, CHANNEL_POWER)
            .setSmallIcon(R.drawable.ic_stat_print)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setSilent(quiet)
            .setAutoCancel(true)
            .setContentIntent(PendingIntent.getActivity(this, camera.id.hashCode() + 1, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .build()
        NotificationManagerCompat.from(this).notify(POWER_ID_BASE + (camera.id.hashCode() and 0xFF), notification)
        Log.i(TAG, "power from ${camera.name}: $problem")
    }

    /** One Cam's room. */
    private inner class Listener(@Volatile var camera: CustomCamera) {
        private val session = "alerts-" + UUID.randomUUID().toString().take(12)
        // Three relays are plenty to hear the Cam (it sends through all of them): fewer sockets kept open all day.
        private val relays = (CamPairing.parse(camera.pairing)?.relays.orEmpty() + NostrSignal.DEFAULT_RELAYS).distinct().take(LISTEN_RELAYS)
        private val signal = NostrSignal(RemoteRoom(camera.password), "viewer", ::onMessage, relays = relays)

        /** What the Cam was last told about its printer, or null before the first time. */
        var told: Boolean? = null
            private set

        fun start() = signal.start()

        /** Relays this Cam's room is open on now. */
        val connected: Int get() = signal.connected

        /** Asks the Cam for a test alert (the picture of now). */
        fun test() {
            signal.send(SignalMessage("alerts_test", "viewer", session, System.currentTimeMillis()))
        }

        /** Outside its times: it was told to stop looking. */
        private var resting = false

        /** Outside its times now: the Cam stops looking. True the first time. */
        fun rest(): Boolean {
            if (resting) return false
            resting = true
            told = null
            signalOff()
            Log.i(TAG, "motion alerts: ${camera.name} rests, its times are over")
            return true
        }

        /** Its times have begun; true when it was resting ([remind] then tells it to look). */
        fun wake(): Boolean = resting.also { resting = false }

        fun tell(printing: Boolean) {
            told = printing
            val sent = signal.send(SignalMessage("alerts", "viewer", session, System.currentTimeMillis(), printing = printing, sensitivity = camera.motionSensitivity))
            // For OrcaHandy's own log: when alerts never come, whether any relay was reached says where to look.
            Log.i(TAG, "motion alerts: ${camera.name} told the printer is ${if (printing) "busy" else "idle"}, " +
                "${signal.connected} relay(s) connected${if (sent) "" else " (sent when one opens)"}")
        }

        private fun onMessage(message: SignalMessage) {
            if (message.type == "motion" || message.type == "motion_test" || message.type == "power") {
                OrcaLog.i(TAG, "motion alerts: ${message.type} message from ${camera.name}${if (message.picture != null) " with a picture" else ""}")
            }
            if (message.type == "power") {
                val problem = message.problem ?: return
                main.post { if (listeners[camera.id] === this) onPower(camera, problem, message.battery, message.sentAt) }
                return
            }
            if (message.type == "motion" || message.type == "motion_test") {
                val test = message.type == "motion_test"
                // A real alert waits a few seconds: the printer's report that its light switched may come just after.
                main.postDelayed(
                    { if (listeners[camera.id] === this) onMotion(camera, message.picture, test = test, sentAt = message.sentAt) },
                    if (test) 0L else LIGHT_REPORT_WAIT_MS,
                )
            }
        }

        /** Alerts turned off for this Cam: it stops looking now rather than when the wish runs out. */
        fun stop() {
            signal.send(SignalMessage("alerts_off", "viewer", session, System.currentTimeMillis()))
            // A moment for the relays to take it before the links close (not on the main handler: the
            // service may end right after and clear it).
            Thread({
                Thread.sleep(3_000)
                close()
            }, "cam-alerts-off").apply { isDaemon = true }.start()
        }

        fun close() = runCatching { signal.close() }

        /** As [stop], without waiting (the service is ending). */
        fun signalOff() = signal.send(SignalMessage("alerts_off", "viewer", session, System.currentTimeMillis()))
    }

    private fun watching(cams: List<CustomCamera>): android.app.Notification {
        val awake = cams.filter { inTimes(it) }
        val resting = cams.isNotEmpty() && awake.isEmpty()
        val names = awake.ifEmpty { cams }.joinToString { it.name }.ifEmpty { "your Cams" }
        // Its tap: the camera wall's motion alerts sheet.
        val open = openPageIntent(this, dev.skye.orcahandy.app.ui.OpenRequests.MOTION_ALERTS)
        return NotificationCompat.Builder(this, CHANNEL_WATCH)
            .setSmallIcon(R.drawable.ic_stat_print)
            .setContentTitle(if (resting) "Motion alerts off for now" else "Motion alerts on")
            .setContentText(
                when {
                    resting -> "$names: ${scheduleStatus(cams.singleOrNull()) ?: "outside their times"}."
                    else -> "Watching through $names. Turn off in the Cam's settings."
                },
            )
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setOngoing(true)
            .setSilent(true)
            .addAction(
                0,
                "Send a test",
                PendingIntent.getForegroundService(this, NOTIFICATION_ID + 1, Intent(this, CamAlertService::class.java).setAction(ACTION_TEST), PendingIntent.FLAG_IMMUTABLE),
            )
            .setContentIntent(PendingIntent.getActivity(this, NOTIFICATION_ID, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .build()
    }

    override fun onDestroy() {
        OrcaLog.i(TAG, "motion alerts: service stopped, ${listeners.size} Cam(s) let go")
        main.removeCallbacksAndMessages(null)
        printers?.close()
        printers = null
        scope.cancel()
        // The service ends because no Cam wants alerts any more: tell them, then let go.
        listeners.values.forEach { listener ->
            runCatching { listener.signalOff() }.logFailure(TAG, "motion alerts: telling a Cam alerts are off")
            listener.close()
        }
        listeners.clear()
        started = false
        if (current === this) current = null
        super.onDestroy()
    }

    companion object {
        private const val TAG = "OrcaCamAlerts"
        private const val ACTION_TEST = "dev.skye.orcahandy.action.CAM_ALERT_TEST"
        private const val ACTION_TIMES = "dev.skye.orcahandy.action.CAM_ALERT_TIMES"

        /** Whether [camera]'s alerts are on at [atMs] by its own times; always, without any. */
        fun inTimes(camera: CustomCamera, atMs: Long = System.currentTimeMillis()): Boolean {
            val schedule = camera.motionSchedule ?: return true
            val at = java.time.Instant.ofEpochMilli(atMs).atZone(java.time.ZoneId.systemDefault())
            return schedule.isOn(at.dayOfWeek.value, at.hour * 60 + at.minute)
        }

        /** "Off now, on again at 09:00", for the notification. */
        private fun scheduleStatus(camera: CustomCamera?): String? {
            val now = java.time.LocalDateTime.now()
            return camera?.motionSchedule?.status(now.dayOfWeek.value, now.hour * 60 + now.minute)?.replaceFirstChar { it.lowercase() }
        }
        private const val SHOWN_PREFS = "cam_alerts_shown"

        /** The running service, for Diagnostics (main thread). */
        @Volatile private var current: CamAlertService? = null

        /** For Diagnostics: "listening for 1 Cam, 3 relay links open", or "off". Main thread. */
        fun summary(): String = current?.listeners?.values?.toList()?.let { all ->
            "listening for ${all.size} Cam${if (all.size == 1) "" else "s"}, ${all.sumOf { it.connected }} relay link(s) open"
        } ?: "off"
        private const val NOTIFICATION_ID = 7_401
        private const val ALERT_ID_BASE = 7_500
        private const val CHANNEL_WATCH = "cam_watch"
        private const val CHANNEL_ALERTS = "cam_motion"
        private const val CHANNEL_QUIET = "cam_motion_quiet"
        private const val CHANNEL_POWER = "cam_power"
        private const val POWER_ID_BASE = 7_800

        /** How often each Cam hears that alerts are still wanted (its wish lasts 30 minutes). */
        private const val REMIND_MS = 10 * 60 * 1000L

        /** Relays listened to per Cam. */
        private const val LISTEN_RELAYS = 3

        /** How long a motion alert waits for a report that the printer's light switched. */
        const val LIGHT_REPORT_WAIT_MS = 5_000L

        /** A busy printer's last report must be this recent to count (it reports every second or two). */
        const val BUSY_REPORT_MS = 2 * 60 * 1000L
        const val START_GRACE_MS = 60_000L

        /** The printer is busy: heating, levelling, printing or paused. Movement then is the printer's own. */
        val BUSY = setOf(PrinterState.PREPARING, PrinterState.PRINTING, PrinterState.PAUSED)

        fun watched(cameras: List<CustomCamera>): List<CustomCamera> =
            cameras.filter { it.motionAlerts && it.pairing.isNotEmpty() && it.password.length >= 12 }

        /** "Send a test" from the camera wall's bell: each watching Cam sends the picture of now. */
        fun sendTest(context: Context) {
            runCatching {
                ContextCompat.startForegroundService(context, Intent(context, CamAlertService::class.java).setAction(ACTION_TEST))
            }.onFailure { Log.w(TAG, "motion alerts test not sent: ${it.javaClass.simpleName}") }
        }

        /** Starts the service when a Cam has motion alerts on, stops it when none has. Safe to call any time. */
        fun sync(context: Context) {
            val container = (context.applicationContext as OrcaHandyApplication).container
            val intent = Intent(context, CamAlertService::class.java)
            if (watched(container.cameraStore.config.value.cameras).isEmpty()) {
                context.stopService(intent)
                return
            }
            // Android refuses a start from the background (except after the phone starts or an update):
            // the next time the app opens does it then.
            runCatching { ContextCompat.startForegroundService(context, intent) }
                .onFailure { Log.i(TAG, "motion alerts start later: ${it.javaClass.simpleName}") }
        }

        private fun createChannels(context: Context) {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_WATCH, "Motion alerts: listening", NotificationManager.IMPORTANCE_MIN).apply {
                    description = "Needed while listening for motion alerts. You can hide it."
                },
            )
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ALERTS, "Motion alerts", NotificationManager.IMPORTANCE_HIGH).apply {
                    description = "Movement near an idle printer"
                },
            )
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_QUIET, "Motion alerts in quiet hours", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "Silent, during quiet hours"
                },
            )
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_POWER, "Cam power", NotificationManager.IMPORTANCE_DEFAULT).apply {
                    description = "A Cam's charger and battery"
                },
            )
        }
    }
}

/**
 * Which Cam alerts were shown already, by the Cam's own send time: the relays hand a new listener the room's
 * last 30 s, so after a restart the same alert comes again. [read] and [write] keep the last time per Cam.
 */
internal class ShownAlerts(private val read: (camId: String) -> Long, private val write: (camId: String, sentAt: Long) -> Unit) {
    /** True (and remembered) for an alert newer than the last one shown from that Cam; an unknown time always shows. */
    fun firstTime(camId: String, sentAt: Long): Boolean {
        if (sentAt <= 0) return true
        if (sentAt <= read(camId)) return false
        write(camId, sentAt)
        return true
    }
}

/** The Cam power notification's words: title and text. */
internal fun camPowerWords(name: String, problem: String, battery: Int?): Pair<String, String> {
    val level = battery?.let { "Battery $it %. " }.orEmpty()
    return when (problem) {
        "unplugged" -> "$name is off its charger" to "${level}Still filming."
        "low" -> "$name's battery is low" to "${level}Plug it in."
        else -> "$name's charger can't keep up" to
            "${battery?.let { "Battery $it % and" } ?: "The battery is"} falling while plugged in. Use a wall charger."
    }
}

/**
 * Whether a Cam's printer is busy, for motion alerts: true while it prints (connected, a fresh report saying
 * so); null while not known yet (no fresh report in the first minute after OrcaHandy started listening: else a
 * movement alert could show during a print right after a restart); false otherwise (a
 * printer switched off mid-print keeps PRINTING as its last state: that must not silence the alerts).
 */
internal fun printerBusy(status: dev.skye.orcahandy.core.PrinterStatus?, hasPrinter: Boolean, nowMs: Long, startedAtMs: Long): Boolean? {
    if (!hasPrinter) return false
    // A first report without the print's state yet (UNKNOWN; seen right after a restart, 1.8 s before the
    // printing one) says nothing either.
    val fresh = status != null && status.connection == ConnectionState.CONNECTED &&
        status.state != dev.skye.orcahandy.core.PrinterState.UNKNOWN &&
        status.freshnessAt(nowMs, CamAlertService.BUSY_REPORT_MS) == StatusFreshness.FRESH
    return when {
        fresh -> status!!.state in CamAlertService.BUSY
        nowMs - startedAtMs < CamAlertService.START_GRACE_MS -> null
        else -> false
    }
}

/**
 * The printer's light switching on can set off the Cam's motion alert. The printer's own camera sees the
 * whole picture brighten and can tell it's the light; a Cam outside sees only the printer's part change, and from a
 * brightness grid alone the light coming on in a dark printer looks like something dark moving away. The phone knows
 * the light from the printer's reports: an alert sent from [LIGHT_BEFORE_MS] before the switch was seen here (the
 * report comes a moment after the Cam's alert) to [LIGHT_AFTER_MS] after it (the Cam's exposure settling) is the light.
 */
internal fun motionExplainedByLight(lightChangedAtMs: Long?, alertSentAtMs: Long): Boolean =
    lightChangedAtMs != null && alertSentAtMs - lightChangedAtMs in -LIGHT_BEFORE_MS..LIGHT_AFTER_MS

internal const val LIGHT_BEFORE_MS = 8_000L
internal const val LIGHT_AFTER_MS = 15_000L
