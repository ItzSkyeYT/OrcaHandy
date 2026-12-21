package dev.skye.orcahandy.cam

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import dev.skye.orcahandy.camcore.CamAccess
import dev.skye.orcahandy.camcore.CamHttpServer
import dev.skye.orcahandy.camcore.CamRtspServer
import java.net.Inet4Address
import java.net.NetworkInterface

/**
 * Owns the camera and the servers while the phone is the printer's camera: a foreground service
 * of type camera, publishing its state through [CamLink].
 *
 * Android lets a camera service run only if it starts while Cam is on screen (and, from Android
 * 15, never straight from the phone starting up): [start] is called from the screen, and after a
 * restart [BootReceiver] only offers a notification to tap.
 */
class CamService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private var rtsp: CamRtspServer? = null
    private var http: CamHttpServer? = null
    private var pipeline: CamPipeline? = null
    private var remote: CamRemote? = null
    /** The camera's controls with the phone's health in its status, for the remote link too. */
    private var healthControls: dev.skye.orcahandy.camcore.CamControls? = null
    @Volatile private var remoteViewers = 0
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    @Volatile private var problem: String? = null
    private var thermalListener: PowerManager.OnThermalStatusChangedListener? = null
    private var batteryReceiver: android.content.BroadcastReceiver? = null
    private val batteryTrend = BatteryTrend()
    /** Main thread: the Cam was on a charger since it started, and what is wrong with its power now. */
    private var wasPlugged = false
    private var power: String? = null
    private var networkCallback: android.net.ConnectivityManager.NetworkCallback? = null
    /** What adaptive quality goes by (main thread), and the share last given to the encoder. */
    /** Set on the main thread, read by the servers' threads ([CamStatus]'s battery, heat and quality). */
    @Volatile private var quality = QualityInputs()
    private var appliedShare = 1f

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (pipeline == null) startCamera()
        return START_NOT_STICKY
    }

    private fun startCamera() {
        createChannel(this)
        try {
            // Android 14 and later refuse a camera service without the camera permission, or started from the background.
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notification("Starting the camera"),
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA else 0,
            )
        } catch (refused: Exception) {
            Log.w(TAG, "camera service refused", refused)
            CamLink.mutableState.value = CamState(problem = "Android blocked the camera. Open Cam and retry.")
            stopSelf()
            return
        }
        val settings = CamSettingsStore(this).load()
        val access = CamAccess(settings.password, open = settings.openOnHomeNetwork)
        val rtsp = CamRtspServer(access, port = settings.rtspPort)
        val sink = object : CamSink {
            override fun format(sps: ByteArray, pps: ByteArray) = rtsp.setFormat(sps, pps)
            override fun picture(annexB: ByteArray, presentationTimeUs: Long, keyFrame: Boolean) = rtsp.publish(annexB, presentationTimeUs, keyFrame)
            override val wantsJpeg: Boolean get() = http?.let { it.viewers > 0 || it.wantsFrame } == true
            override fun jpeg(jpeg: ByteArray, presentationTimeUs: Long) { http?.publishJpeg(jpeg, presentationTimeUs) }
            override val viewers: Int get() = rtsp.viewers + (http?.viewers ?: 0)
        }
        // Which way up the phone sits, for OrcaHandy to turn the picture upright (it may be upside down in its mount).
        CamTilt.start(this)
        val pipeline = CamPipeline(
            this,
            settings,
            sink,
            onLensChosen = { id -> CamSettingsStore(this).let { store -> store.save(store.load().copy(lens = id)) } },
            onProblem = { problem = it },
        )
        // What the camera says about itself, plus the phone's own state (battery, heat, quality) for OrcaHandy.
        val withHealth = object : dev.skye.orcahandy.camcore.CamControls by pipeline {
            override fun status() = quality.let { q ->
                pipeline.status().copy(
                    rotation = CamTilt.rotation,
                    battery = q.batteryPercent,
                    charging = q.charging,
                    falling = q.falling.takeIf { it },
                    thermal = q.thermalStatus,
                    quality = (bitrateShare(q) * 100).toInt(),
                    qualityReason = qualityReason(q),
                )
            }
        }
        // The camera's controls, plus the one setting OrcaHandy hands over at home: the TURN relay.
        val controls = object : dev.skye.orcahandy.camcore.CamControls by withHealth {
            override fun setTurnRelay(url: String, user: String, password: String): Boolean {
                main.post { applyTurnRelay(url, user, password) }
                return true
            }
        }
        // Cam's own timelapses (#45): OrcaHandy asks for each picture and fetches the video Cam makes.
        // The printer's own timelapse of each print joins them: copied here at home once the printer has made it, so
        // the main phone gets it even away.
        // The printer is the one the watch below keeps.
        val printerLens = dev.skye.orcahandy.camcore.CamTimelapseStore.PRINTER_LENS
        var printerConfig: () -> dev.skye.orcahandy.core.lan.LanPrinterConfig? = { null }
        val timelapse = dev.skye.orcahandy.camcore.CamTimelapseStore(
            java.io.File(filesDir, "timelapse"),
            takePicture = { pipeline.takeStill() },
            // Fewer frames a second for a short print, so its video lasts (CamTimelapseFrames).
            makeVideo = { frames, output -> CamVideoMaker.make(frames, output, dev.skye.orcahandy.camcore.CamTimelapseFrames.frameRate(frames.size)) },
            lensOfLastPicture = { pipeline.lastStillLens },
            // A timelapse from each lens (the normal one and the widest), and OrcaHandy offers the choice.
            takePictureWith = { lens -> pipeline.takeStillWith(lens) },
            timelapseLenses = { pipeline.timelapseLenses() },
            lensLabel = { lens -> if (lens == printerLens) "printer" else pipeline.lensKind(lens) },
            printerVideo = { from, to, output -> CamPrinterVideo.fetch(printerConfig(), from, to, output) },
            watchedLens = { if (watched()) pipeline.chosenLens() else null },
        ).also { it.resumeUnfinished() }
        // The printer it films, watched here: the timelapse from the first layer, the main phone or not.
        pipeline.traceLog = java.io.File(filesDir, "timelapse-moments.log")
        val printerWatch = CamPrinterWatch(this, timelapse) { layer -> pipeline.traceMotion("layer ${layer ?: "?"}") }
        printerConfig = printerWatch::printerConfig
        val http = CamHttpServer(
            access, controls, port = settings.httpPort, log = { Log.i(TAG, it) }, timelapse = timelapse,
            watchPrinter = { host, serial, code, sha, name -> printerWatch.keep(host, serial, code, sha, name) },
        )
        try {
            rtsp.start()
            http.start()
        } catch (error: Exception) {
            Log.w(TAG, "servers not started", error)
            runCatching { rtsp.close() }
            runCatching { http.close() }
            pipeline.close()
            CamLink.mutableState.value = CamState(
                problem = "Ports ${settings.httpPort} and ${settings.rtspPort} are in use (IP Camera app?). Stop it, then start the camera.",
            )
            stopSelf()
            return
        }
        this.rtsp = rtsp
        this.http = http
        this.printerWatch = printerWatch
        printerWatch.start()
        this.healthControls = withHealth
        CamLink.timelapse = timelapse
        this.pipeline = pipeline
        CamLink.controls = withHealth
        CamLink.onPreviewChanged = { pipeline.setPreview(it) }
        CamLink.previewSurface?.let { pipeline.setPreview(it) }
        pipeline.start()
        // Reachable away from home: through public Nostr relays and WebRTC, when left on.
        if (settings.remote) {
            remote = runCatching {
                CamRemote(this, settings, withHealth, setFrameTap = { pipeline.frameTap = it }, onViewers = { remoteViewers = it }, timelapse = timelapse)
                    .also { it.start() }
            }.onFailure { Log.w(TAG, "remote link not started", it) }.getOrNull()
        }
        // "Tap to start the camera again" has been done.
        getSystemService(NotificationManager::class.java).cancel(RESTART_NOTIFICATION_ID)
        watchMotion(pipeline)
        watchAwake(pipeline)
        watchHeat()
        watchBattery()
        watchNetwork()
        holdLocks()
        main.post(::publish)
    }

    /**
     * The app sleeps while not in use, and still waits for OrcaHandy's ping.
     * Four times a second: does anything need the camera (a viewer here or away, a picture asked
     * for, motion alerts wanted while the printer is idle, a test alert, Cam's own screen)? A minute after the last
     * of them the camera closes ([CamPipeline.setAwake]); the servers and the relay link stay, so the next one
     * opens it again. Timelapse pictures wake the camera by themselves.
     */
    private fun watchAwake(pipeline: CamPipeline) {
        var lastNeeded = android.os.SystemClock.elapsedRealtime()
        var awake = true
        var lookingOnly = false
        val check = object : Runnable {
            override fun run() {
                if (this@CamService.pipeline !== pipeline) return
                val now = android.os.SystemClock.elapsedRealtime()
                if (cameraNeeded()) lastNeeded = now
                val wanted = now - lastNeeded < AWAKE_GRACE_MS
                if (wanted != awake) {
                    awake = wanted
                    pipeline.setAwake(wanted)
                }
                // Awake for the alerts alone: no need for 30 pictures a second.
                val onlyLooking = wanted && !watched()
                if (onlyLooking != lookingOnly) {
                    lookingOnly = onlyLooking
                    pipeline.setLookingOnly(onlyLooking)
                }
                main.postDelayed(this, AWAKE_CHECK_MS)
            }
        }
        main.postDelayed(check, AWAKE_CHECK_MS)
    }

    private fun cameraNeeded(): Boolean {
        val remote = remote
        return watched() || remote?.alertsWanted == true || remote?.testAlertWanted == true ||
            System.currentTimeMillis() < CamLink.debugMotionUntil
    }

    /** Someone looks at the picture (here, away, a snapshot, or Cam's own screen): full frame rate. */
    private fun watched(): Boolean =
        (rtsp?.viewers ?: 0) > 0 || (http?.viewers ?: 0) > 0 || http?.wantsFrame == true || remoteViewers > 0 ||
            CamLink.previewSurface != null

    /**
     * Motion alerts (#45): only while a paired phone wants them and says the printer is
     * idle; each time something starts moving after 30 s of calm, a small picture goes to the phones
     * through the relays. Looking is skipped while nobody wants them.
     */
    private fun watchMotion(pipeline: CamPipeline) {
        var motion = dev.skye.orcahandy.camcore.CamMotion()
        var sensitivity = "normal"
        var looking = false
        var debugMax = 0
        var debugLargest = 0
        var debugChecks = 0
        pipeline.motionTap = { grid, thumbnail ->
            val remote = remote
            // A phone tries its alerts ("Send a test" on its notification): this picture, whatever the printer does.
            if (remote != null && remote.testAlertWanted) {
                remote.testAlertWanted = false
                thumbnail()?.let { remote.sendMotion(it, test = true) }
            }
            val debugging = System.currentTimeMillis() < CamLink.debugMotionUntil
            if ((remote == null || !remote.alertsWanted) && !debugging) {
                looking = false
            } else {
                val wanted = remote?.alertSensitivity ?: "normal"
                if (wanted != sensitivity) {
                    // The phone changed it: a new detector, looking again from a fresh start.
                    sensitivity = wanted
                    motion = dev.skye.orcahandy.camcore.CamMotion.forSensitivity(wanted)
                    looking = false
                    Log.i(TAG, "motion alerts: sensitivity $wanted")
                }
                if (!looking) {
                    // A fresh start each time (and after each print): the printer's own last moves are no alert.
                    motion.reset()
                    looking = true
                }
                val alert = motion.offer(grid, System.currentTimeMillis())
                if (alert && remote != null && remote.alertsWanted) thumbnail()?.let(remote::sendMotion)
                if (debugging) {
                    debugMax = maxOf(debugMax, motion.lastChanged)
                    debugLargest = maxOf(debugLargest, motion.lastLargest)
                    if (alert) Log.i(TAG, "motion debug: movement (${motion.lastChanged} cells)")
                    if (++debugChecks % 10 == 0) {
                        Log.i(TAG, "motion debug: at most $debugMax of ${grid.size} cells changed in the last 5 s (largest change $debugLargest); brightness ${grid.average().toInt()}")
                        debugMax = 0
                        debugLargest = 0
                    }
                }
            }
        }
    }

    /** Main thread: a TURN relay from OrcaHandy is saved, and the link away from home starts again with it. */
    private fun applyTurnRelay(url: String, user: String, password: String) {
        val store = CamSettingsStore(this)
        val updated = store.load().copy(turnUrl = url, turnUser = user, turnPassword = password)
        store.save(updated)
        Log.i(TAG, if (url.isEmpty()) "TURN relay cleared" else "TURN relay set by OrcaHandy")
        val pipeline = pipeline ?: return
        if (!updated.remote) return
        runCatching { remote?.close() }
        remote = runCatching {
            CamRemote(this, updated, healthControls ?: pipeline, setFrameTap = { pipeline.frameTap = it }, onViewers = { remoteViewers = it }, timelapse = CamLink.timelapse)
                .also { it.start() }
        }.onFailure { Log.w(TAG, "remote link not started again", it) }.getOrNull()
        // The new link starts knowing what is wrong with the power, if anything.
        remote?.reportPower(power, quality.batteryPercent)
    }

    /** Every second: the state for the screens, and the notification when it changes. */
    private fun publish() {
        val pipeline = pipeline ?: return
        val status = pipeline.status()
        val state = CamState(
            running = status.streaming || status.sleeping,
            problem = problem,
            status = status,
            addresses = addresses(),
            rtspViewers = rtsp?.viewers ?: 0,
            mjpegViewers = http?.viewers ?: 0,
            remoteViewers = remoteViewers,
        )
        setQuality(quality.copy(viewers = state.rtspViewers + state.mjpegViewers + state.remoteViewers))
        if (state.copy(status = null) != CamLink.state.value.copy(status = null)) {
            getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(describe(state)))
        }
        CamLink.mutableState.value = state
        main.postDelayed(::publish, 1_000)
    }

    private fun describe(state: CamState): String = when {
        state.problem != null -> state.problem
        state.status?.sleeping == true -> "Asleep, wakes when OrcaHandy needs it"
        !state.running -> "Starting the camera"
        state.rtspViewers + state.mjpegViewers + state.remoteViewers == 0 -> "Ready, nobody watching"
        else -> "${state.rtspViewers + state.mjpegViewers + state.remoteViewers} watching"
    }

    /**
     * Main thread: adaptive quality (issue #45). Heat, battery, mobile data and viewers each have a limit
     * ([bitrateShare]); the encoder gets the lowest, and only when it changes.
     */
    private fun setQuality(updated: QualityInputs) {
        quality = updated
        val share = bitrateShare(updated)
        if (share == appliedShare) return
        appliedShare = share
        val cap = frameRateCap(updated)
        Log.i(TAG, "quality ${(share * 100).toInt()} %" + (cap?.let { ", $it fps" } ?: "") + (qualityReason(updated)?.let { " ($it)" } ?: ""))
        pipeline?.setBitrateShare(share)
        pipeline?.setFrameRateCap(cap)
    }

    /** A hot phone gets a lower bitrate (and so less work for the encoder), back up as it cools. */
    private fun watchHeat() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        val power = getSystemService(PowerManager::class.java)
        val listener = PowerManager.OnThermalStatusChangedListener { status ->
            Log.i(TAG, "thermal status $status")
            setQuality(quality.copy(thermalStatus = status))
        }
        power.addThermalStatusListener(ContextCompat.getMainExecutor(this), listener)
        thermalListener = listener
    }

    /** Off the charger and running low, the picture gets softer so the camera lasts longer. */
    private fun watchBattery() {
        val receiver = object : android.content.BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) = readBattery(intent)
        }
        // The battery's state is a sticky broadcast: registering hands back the current one at once.
        ContextCompat.registerReceiver(this, receiver, android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)
            ?.let(::readBattery)
        batteryReceiver = receiver
    }

    private fun readBattery(intent: Intent) {
        val level = intent.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, -1)
        val plugged = intent.getIntExtra(android.os.BatteryManager.EXTRA_PLUGGED, 0) != 0
        val percent = if (level >= 0 && scale > 0) level * 100 / scale else null
        main.post {
            val falling = batteryTrend.offer(android.os.SystemClock.elapsedRealtime(), percent, plugged)
            setQuality(quality.copy(batteryPercent = percent, charging = plugged && !falling, falling = falling))
            if (plugged) wasPlugged = true
            power = powerProblem(percent, plugged, falling, wasPlugged)
            remote?.reportPower(power, percent)
        }
    }

    /** On mobile data without Wi-Fi, every viewer costs the phone's data: a lighter picture. */
    private fun watchNetwork() {
        val connectivity = getSystemService(android.net.ConnectivityManager::class.java) ?: return
        val callback = object : android.net.ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: android.net.Network, caps: android.net.NetworkCapabilities) {
                val mobile = caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR) &&
                    !caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) &&
                    !caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET)
                main.post { setQuality(quality.copy(onMobileData = mobile)) }
            }

            override fun onLost(network: android.net.Network) {
                main.post { setQuality(quality.copy(onMobileData = false)) }
            }
        }
        runCatching { connectivity.registerDefaultNetworkCallback(callback) }
            .onSuccess { networkCallback = callback }
            .onFailure { Log.w(TAG, "network not watched", it) }
    }

    @Suppress("DEPRECATION") // WIFI_MODE_FULL_HIGH_PERF: the low-latency mode needs the screen on
    private fun holdLocks() {
        wakeLock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "OrcaHandyCam:camera").apply {
            setReferenceCounted(false)
            acquire()
        }
        wifiLock = applicationContext.getSystemService(WifiManager::class.java)?.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "OrcaHandyCam:wifi")?.apply {
            setReferenceCounted(false)
            acquire()
        }
    }

    private fun notification(text: String) = NotificationCompat.Builder(this, CHANNEL)
        .setSmallIcon(android.R.drawable.ic_menu_camera)
        .setContentTitle("OrcaHandy Cam")
        .setContentText(text)
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
        .addAction(0, "Stop", PendingIntent.getService(this, 1, Intent(this, CamService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE))
        .build()

    private var printerWatch: CamPrinterWatch? = null

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        CamTilt.stop()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            thermalListener?.let { getSystemService(PowerManager::class.java).removeThermalStatusListener(it) }
        }
        thermalListener = null
        batteryReceiver?.let { runCatching { unregisterReceiver(it) } }
        batteryReceiver = null
        networkCallback?.let { runCatching { getSystemService(android.net.ConnectivityManager::class.java)?.unregisterNetworkCallback(it) } }
        networkCallback = null
        quality = QualityInputs()
        appliedShare = 1f
        CamLink.onPreviewChanged = null
        CamLink.timelapse = null
        CamLink.controls = null
        runCatching { printerWatch?.close() }
        printerWatch = null
        runCatching { remote?.close() }
        remote = null
        pipeline?.close()
        pipeline = null
        runCatching { rtsp?.close() }
        runCatching { http?.close() }
        rtsp = null
        http = null
        runCatching { wakeLock?.release() }
        runCatching { wifiLock?.release() }
        CamLink.mutableState.value = CamState(problem = CamLink.state.value.problem?.takeIf { !CamLink.state.value.running })
        super.onDestroy()
    }

    companion object {
        private const val TAG = "CamService"
        private const val CHANNEL = "cam"
        private const val NOTIFICATION_ID = 1
        private const val ACTION_STOP = "dev.skye.orcahandy.cam.STOP"

        /** How often the Cam checks whether anything needs its camera, and how long it stays open after. */
        private const val AWAKE_CHECK_MS = 250L
        private const val AWAKE_GRACE_MS = 60_000L

        /** Starts (or keeps) the camera running. Call it while Cam is on screen, with the camera permission. */
        fun start(context: Context) {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                CamLink.mutableState.value = CamState(problem = "Camera permission needed")
                return
            }
            ContextCompat.startForegroundService(context, Intent(context, CamService::class.java))
        }

        /** Stops the camera and the servers. */
        fun stop(context: Context) {
            context.stopService(Intent(context, CamService::class.java))
        }

        internal fun createChannel(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            context.getSystemService(NotificationManager::class.java)
                .createNotificationChannel(NotificationChannel(CHANNEL, "Camera", NotificationManager.IMPORTANCE_LOW))
        }

        /** Where viewers reach this phone: local network addresses first, then Tailscale ones. */
        fun addresses(): List<String> = runCatching {
            NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback }
                .flatMap { it.inetAddresses.toList() }
                .filterIsInstance<Inet4Address>()
                .map { it.hostAddress.orEmpty() }
                .filter { it.isNotEmpty() }
                .sortedBy { if (it.startsWith("100.")) 1 else 0 }
        }.getOrDefault(emptyList())

        /**
         * IPv6 addresses worth trying from elsewhere, for the pairing code: Tailscale's own
         * (fd7a:115c:a1e0::/48) first, then public ones (2000::/3). Link-local ones are useless there.
         */
        fun ipv6Addresses(): List<String> = runCatching {
            NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback }
                .flatMap { it.inetAddresses.toList() }
                .filterIsInstance<java.net.Inet6Address>()
                .filter { !it.isLinkLocalAddress && !it.isLoopbackAddress }
                .mapNotNull { it.hostAddress?.substringBefore('%')?.lowercase() }
                .filter { it.startsWith("fd7a:115c:a1e0:") || it.first() in "23" }
                .distinct()
                .sortedBy { if (it.startsWith("fd7a:")) 0 else 1 }
                .take(3)
        }.getOrDefault(emptyList())
    }
}
