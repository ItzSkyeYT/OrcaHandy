package dev.skye.orcahandy.app.cloud

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import dev.skye.orcahandy.app.guest.AndroidDns
import dev.skye.orcahandy.app.guest.GuestRuntime
import dev.skye.orcahandy.app.guest.LoopbackServer
import dev.skye.orcahandy.app.guest.PluginHostClient
import dev.skye.orcahandy.core.FilamentPlanner
import dev.skye.orcahandy.core.cloud.CloudCommand
import dev.skye.orcahandy.core.cloud.StoragePrint
import dev.skye.orcahandy.core.cloud.CloudCommandResult
import dev.skye.orcahandy.core.cloud.CloudPlugin
import dev.skye.orcahandy.core.cloud.LocalTarget
import dev.skye.orcahandy.core.cloud.SendOnceTiming
import dev.skye.orcahandy.core.cloud.CloudPrinter
import dev.skye.orcahandy.core.guest.PluginPackageException
import dev.skye.orcahandy.core.guest.SignIn
import dev.skye.orcahandy.core.log.LogWords
import dev.skye.orcahandy.core.log.OrcaLog
import dev.skye.orcahandy.core.log.Redact
import dev.skye.orcahandy.core.log.logFailure
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject

/**
 * The signed-in Bambu account, through Bambu's official network plugin
 * running under the x86-64 emulator.
 *
 * One worker thread owns plugin-host: starting it (downloading the plugin on
 * first use), restoring or making a session, listing the account's printers,
 * subscribing to their reports, and sending typed commands the plugin signs.
 * Core sees it as a [CloudPlugin]; screens see [account].
 *
 * Tokens, tickets and access codes stay inside plugin-host. Serials never
 * reach logcat.
 */
class BambuCloud(
    context: Context,
    private val appVersion: String,
    /** The cloud camera opt-in as saved, known before the plugin first starts (see [cameraAsBambuStudio]). */
    cameraAsBambuStudioAtStart: Boolean = false,
) : CloudPlugin, Closeable {
    /** The opt-in now ([cameraAsBambuStudio]); set before anything starts the plugin. */
    @Volatile private var studioIdentity = cameraAsBambuStudioAtStart

    /** The name the running plugin was started under (worker). */
    @Volatile private var runningAsStudio = cameraAsBambuStudioAtStart

    enum class Phase {
        /** This build carries no emulator (built without -Porcamobile.emulatorDir). */
        UNAVAILABLE,
        SIGNED_OUT,

        /** Downloading or starting the plugin, signing in, or connecting; [Account.step] says which. */
        WORKING,

        /** Bambu's sign-in page is up. */
        SIGNING_IN,
        SIGNED_IN,

        /** Stopped on a problem; [Account.problem] says what, and retrying may help. */
        FAILED,
    }

    data class Account(
        val phase: Phase,
        val step: String? = null,
        /** 0..1 while downloading, null when the length of a step is unknown. */
        val progress: Float? = null,
        val nickname: String? = null,
        val printerCount: Int = 0,
        /** For the sign-in page's user agent, as OrcaSlicer sends it. */
        val pluginVersion: String? = null,
        val problem: String? = null,
        /** The account's profile picture, downloaded to app storage; null until it arrives. */
        val avatarFile: String? = null,
        /** Changes whenever [avatarFile] is rewritten, so screens reload it. */
        val avatarStamp: Long = 0,
        /** What Bambu's plugin last said about its certificate or version, in words (cleared on restart). */
        val pluginNotice: String? = null,
    )

    /** The sign-in page, while it is on screen. Called from any thread. */
    interface Page {
        fun post(messageJson: String)
    }

    private val context = context.applicationContext
    private val runtime = GuestRuntime(this.context)
    private val store = PluginStore(this.context, appVersion)
    private val prefs = this.context.getSharedPreferences("orca_mobile_cloud", Context.MODE_PRIVATE)
    private val cloudDir = File(this.context.filesDir, "bambu-cloud")
    private val configDir = File(cloudDir, "config")
    private val avatarFile = File(cloudDir, "avatar.img")
    private val cameraDir = File(this.context.cacheDir, "bambu-camera")

    // What each printer has said about its camera and firmware (by serial).
    private val liveviewRemote = ConcurrentHashMap<String, String>()
    private val funBits = ConcurrentHashMap<String, String>()
    private val firmware = ConcurrentHashMap<String, String>()

    /** The session whose events (started, stopped) come in now: set only once its camera_start goes out. */
    @Volatile private var cameraSink: CameraSink? = null

    /**
     * The session the app wants. Kept apart from [cameraSink] so a "stopped" from the session before
     * (still stopping on the worker) can't reach a new one that was only asked for.
     */
    @Volatile private var wantedCameraSink: CameraSink? = null

    /** A cloud camera view (or picture) is open: there's one session, and a new one would end it. */
    val cameraInUse: Boolean get() = wantedCameraSink != null

    /**
     * The camera running in the plugin now and for which printer, its last picture's time, and the stop
     * waiting while nobody watches. When the last viewer lets go the session runs on unseen for
     * [CAMERA_LINGER_MS]: the printer turns any new remote viewer away for about that long after one
     * leaves, this app included (back in the app after 26 s: refused). Whoever opens the same
     * printer meanwhile (back to the app, back to the page, a turn of the screen) joins it.
     */
    /** When each printer last sent a full report (msg 0) through this plugin; cleared with the account's state. */
    private val fullReportAt = ConcurrentHashMap<String, Long>()
    @Volatile private var runningCameraSerial: String? = null
    @Volatile private var lastCameraSampleAt = 0L
    @Volatile private var cameraStartedAt = 0L
    @Volatile private var sawPictureSinceStart = false
    @Volatile private var lastAliveSavedAt = 0L
    private var lingerStop: java.util.concurrent.ScheduledFuture<*>? = null // worker
    @Volatile private var installedPlugin: PluginStore.Installed? = null
    @Volatile private var cameraLoaded = false // the worker, or the file tunnel's thread (loading twice is harmless); per plugin process
    /** How the camera went in this plugin process (worker); a fresh plugin starts FRESH. */
    private enum class PluginCamera { FRESH, GIVEN, SPOILT }
    @Volatile private var pluginCamera = PluginCamera.FRESH // the worker, and the file tunnel's thread on a refusal
    @Volatile private var lastCameraRestartAt = 0L
    /**
     * Refused asks in a row, across fresh plugins (worker); reset when the camera is given. Measured on a
     * phone: Bambu kept refusing for 10 minutes and more once it started, a fresh plugin or not,
     * after a burst of asks. Asking again every minute can keep that going, so the waits grow.
     */
    @Volatile private var cameraRefusalsInRow = 0
    /** When the last of them came (worker): a run of refusals is forgotten after [REFUSAL_RUN_FORGOTTEN_MS]. */
    @Volatile private var lastCameraRefusalAt = 0L
    /**
     * No camera ask before this (worker), whichever plugin: set while waiting between refusals, so a plugin
     * started fresh for another reason (a network change, a crash, the opt-in) doesn't ask in the middle.
     */
    @Volatile private var cameraAskNotBefore = 0L
    /** When the plugin last (re)connected to Bambu Cloud (reader thread): it does so by itself after a freeze. */
    @Volatile private var serverConnectedAt = 0L
    /** update_cert done for the running plugin (worker): install_device_cert, which signed commands need, waits for it. */
    @Volatile private var certReady = false
    private val certLock = Any()

    /** The steps of the running plugin's start and when each ended (worker), logged once it is connected. */
    private val startSteps = ArrayList<Pair<String, Long>>()
    private fun startStep(name: String) { if (startSteps.isNotEmpty() || name == "begin") startSteps += name to System.currentTimeMillis() }

    /** Where a plugin start spent its time (a cold start reached the printer in 6 s, a restart in 20). */
    private fun logStartSteps() {
        if (startSteps.size < 2) return
        val begin = startSteps.first().second
        var last = begin
        Log.i(TAG, "plugin start: " + startSteps.drop(1).joinToString(", ") { (name, at) -> "$name +${at - last} ms".also { last = at } } + " (${last - begin} ms)")
        startSteps.clear()
    }

    /** When the running plugin's start began, until its first full report is logged (reader thread reads it). */
    @Volatile private var firstReportClock = 0L
    private val logDir = File(this.context.cacheDir, "bambu-cloud-log")

    private val worker = Executors.newSingleThreadScheduledExecutor { task ->
        Thread(task, "orca-bambu-cloud").apply { isDaemon = true }
    }
    /**
     * Printer commands run here, not on [worker]: the camera holds [worker] for seconds at a time (the printer's
     * report, Bambu's address lookup, a quiet session's wait), and a command behind it went out late or was
     * refused as stale (a light tap late, a move refused for 3 s after the page opened).
     * What both touch is thread-safe: [client] and the local-session fields are volatile, the maps concurrent,
     * [updateCert] locked, and plugin-host answers requests from any thread.
     */
    private val commandWorker = Executors.newSingleThreadScheduledExecutor { task ->
        Thread(task, "orca-bambu-commands").apply { isDaemon = true }
    }
    private val listeners = CopyOnWriteArrayList<CloudPlugin.Listener>()
    private val pendingCommands = ConcurrentHashMap<String, (CloudCommandResult) -> Unit>()
    private val lastReportAt = ConcurrentHashMap<String, Long>()

    private val state = MutableStateFlow(Account(if (runtime.isBundled()) Phase.SIGNED_OUT else Phase.UNAVAILABLE))
    val account: StateFlow<Account> = state.asStateFlow()

    // Worker thread only (client: written on the worker, read by commands on [commandWorker] too).
    @Volatile private var client: PluginHostClient? = null
    @Volatile private var generation = 0
    private var pluginVersion: String? = null
    private val subscribed = HashSet<String>()
    private var maintenance: ScheduledFuture<*>? = null
    private var ticks = 0
    private var printersLoaded = false
    private var restarts = 0

    @Volatile private var signedInNow = false
    /**
     * A fresh plugin for the same account is starting ([restartKeepingAccount]): the account's printers stay
     * listed meanwhile, so a printer known only through the cloud doesn't vanish (its page closed and the
     * list said "No printers, sign in" for 6 s on every camera retry).
     */
    @Volatile private var restartingQuietly = false
    @Volatile private var accountPrinters: List<CloudPrinter> = emptyList()
    @Volatile private var foreground = false
    @Volatile private var closed = false
    @Volatile private var page: Page? = null
    @Volatile private var serverConnected = CountDownLatch(1)
    @Volatile private var printerConnected = CountDownLatch(1)

    private val loopbackLock = Any()
    private var loopback: LoopbackServer? = null // guarded by loopbackLock
    private var pendingTicket: String? = null // guarded by loopbackLock

    init {
        if (state.value.phase != Phase.UNAVAILABLE && prefs.getBoolean(KEY_SIGNED_IN, false)) {
            state.value = Account(Phase.WORKING, step = "Connecting to Bambu Cloud…")
            onWorker { restore() }
        }
        watchNetwork()
        // The account's phase changes, one line each (the phase and step names only, nothing about who is signed in).
        Thread({
            var last: Phase? = null
            kotlinx.coroutines.runBlocking {
                state.collect { account ->
                    if (account.phase != last) {
                        OrcaLog.i(TAG, "account: ${last?.name ?: "start"} -> ${account.phase.name}" + (account.step?.let { " ($it)" } ?: ""))
                        last = account.phase
                    }
                }
            }
        }, "orca-cloud-phase-log").apply { isDaemon = true }.start()
    }

    // ---------------------------------------------------------------- the phone's network

    /**
     * The network the plugin's connections were made on (worker). On a phone it changes (Wi-Fi to mobile
     * data and back), and the plugin keeps talking on the old one: after a switch, the printer's
     * report never came, and a camera started then crashed the plugin. So a change starts it again at once,
     * in the background, ready on the new network before the camera is opened.
     */
    private var pluginNetwork: android.net.Network? = null
    private var networkRestart: java.util.concurrent.ScheduledFuture<*>? = null

    private fun watchNetwork() {
        val connectivity = context.getSystemService(android.net.ConnectivityManager::class.java) ?: return
        runCatching {
            connectivity.registerDefaultNetworkCallback(object : android.net.ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: android.net.Network) {
                    OrcaLog.i(TAG, "network: a default network is available (plugin was on ${if (pluginNetwork == null) "none" else if (pluginNetwork == network) "this one" else "another"})")
                    onWorker {
                        networkRestart?.cancel(false)
                        // A short wait: switching often passes through a moment with both, or none.
                        networkRestart = worker.schedule({ onNetworkSettled(network) }, NETWORK_SETTLE_MS, TimeUnit.MILLISECONDS)
                    }
                }
            })
        }.logFailure(TAG, "watching the phone's network")
    }

    private fun currentNetwork(): android.net.Network? =
        context.getSystemService(android.net.ConnectivityManager::class.java)?.activeNetwork

    /** Worker: the plugin's connections were made on another network than the phone's now. */
    private fun pluginOnOldNetwork(): Boolean {
        val now = currentNetwork() ?: return false
        return client != null && pluginNetwork != null && pluginNetwork != now
    }

    /** Worker: the default network is now [network]. */
    private fun onNetworkSettled(network: android.net.Network) {
        val before = pluginNetwork
        if (client == null || before == null || before == network) return
        if (state.value.phase != Phase.SIGNED_IN) return // starting already, on the new network
        Log.i(TAG, "the phone changed network: starting Bambu's plugin again so it talks on the new one")
        state.value = Account(Phase.WORKING, step = "Reconnecting to Bambu Cloud…")
        restartKeepingAccount("a new network")
    }

    // ---------------------------------------------------------------- for screens

    /** True once the plugin has been downloaded (signing in then needs no 21 MB download). */
    fun pluginDownloaded(): Boolean = store.isPresent()

    fun signIn() {
        val phase = state.value.phase
        if (phase != Phase.SIGNED_OUT && phase != Phase.FAILED) {
            OrcaLog.d(TAG, "sign-in: asked in phase ${phase.name}, nothing to do")
            return
        }
        OrcaLog.i(TAG, "sign-in: started from ${phase.name}")
        state.value = Account(Phase.WORKING, step = "Getting ready…")
        onWorker {
            guarded {
                ensureRunning()
                if (request("user_status").optBoolean("logged_in")) {
                    connectAccount()
                } else {
                    state.value = Account(Phase.SIGNING_IN, pluginVersion = pluginVersion)
                }
            }
        }
    }

    fun cancelSignIn() {
        if (state.value.phase != Phase.SIGNING_IN) return
        OrcaLog.i(TAG, "sign-in: cancelled")
        state.value = Account(Phase.SIGNED_OUT)
        closeLoopback()
        onWorker { stopGuest() }
    }

    fun retry() {
        if (state.value.phase != Phase.FAILED) return
        OrcaLog.i(TAG, "retry after a failure (${if (prefs.getBoolean(KEY_SIGNED_IN, false)) "restoring the session" else "signing in again"})")
        if (prefs.getBoolean(KEY_SIGNED_IN, false)) {
            state.value = Account(Phase.WORKING, step = "Connecting to Bambu Cloud…")
            onWorker { restore() }
        } else {
            state.value = Account(Phase.SIGNED_OUT)
            signIn()
        }
    }

    /** Signs out at Bambu, stops the plugin and forgets its stored session. */
    fun signOut() {
        OrcaLog.i(TAG, "sign-out: started")
        state.value = Account(Phase.WORKING, step = "Signing out…")
        closeLoopback()
        onWorker {
            leaveAccount()
            runCatching { client?.request("logout", timeoutMs = 30_000) }.logFailure(TAG, "asking Bambu to log out")
            stopGuest()
            forgetSession()
            state.value = Account(Phase.SIGNED_OUT)
        }
    }

    /** Account printers hidden on this phone (by serial). They stay on the account. */
    fun hiddenSerials(): Set<String> = prefs.getStringSet(KEY_HIDDEN, emptySet()).orEmpty().toSet()

    /** The account's printers that are hidden on this phone, for Settings. */
    fun hiddenPrinters(): List<CloudPrinter> = hiddenSerials().let { hidden -> accountPrinters.filter { it.serial in hidden } }

    fun setHidden(serial: String, hidden: Boolean) {
        val next = hiddenSerials().let { if (hidden) it + serial else it - serial }
        prefs.edit().putStringSet(KEY_HIDDEN, next).apply()
        notifyAccount()
    }

    /** Renames a printer on the Bambu account; Bambu Handy and the slicers see the new name too. */
    fun renamePrinter(serial: String, name: String, done: (Boolean, String) -> Unit) {
        val accepted = onWorker {
            val reply = request("rename_printer", device(serial).put("name", name), 30_000)
            if (reply.optBoolean("ok") && reply.optInt("rc", -1) == 0) {
                accountPrinters = accountPrinters.map { if (it.serial == serial) it.copy(name = name) else it }
                notifyAccount()
                done(true, "Renamed to $name")
            } else {
                Log.w(TAG, "rename_printer: ${reply.optString("error")} rc=${reply.optInt("rc", -1)}")
                done(false, if (reply.optString("error") == "bad_request") "That name is too long." else "Bambu didn't take the new name.")
            }
        }
        if (!accepted) done(false, "Bambu Cloud is not running.")
    }

    /**
     * The account's print history (the list Bambu Handy shows), [limit] prints from [offset], as the
     * plugin host's reply ({"total":n,"hits":[...]}, only what the stats use), or null when it could
     * not be had. Calls [done] on the worker.
     */
    fun userTasks(offset: Int, limit: Int, done: (String?) -> Unit) {
        val accepted = onWorker {
            val reply = request("user_tasks", JSONObject().put("offset", offset).put("limit", limit), 30_000)
            if (reply.optBoolean("ok")) {
                done(reply.toString())
            } else {
                Log.w(TAG, "user_tasks: ${reply.optString("error")}")
                done(null)
            }
        }
        if (!accepted) done(null)
    }

    /**
     * The address that opens MakerWorld signed in with this account, the way OrcaSlicer opens it (a one-time ticket inside):
     * only for the app's own MakerWorld page to load, never kept or logged. Null when not signed in
     * or the plugin can't.
     */
    fun makerWorldSignIn(language: String, done: (String?) -> Unit) {
        if (state.value.phase != Phase.SIGNED_IN) return done(null)
        val accepted = onWorker {
            val reply = request("makerworld_sign_in", JSONObject().put("lang", language), 20_000)
            val url = reply.optString("url").takeIf { reply.optBoolean("ok") && it.startsWith("https://makerworld.com/api/sign-in/ticket?") }
            if (url == null) Log.i(TAG, "makerworld_sign_in: ${reply.optString("error", "no address")}")
            done(url)
        }
        if (!accepted) done(null)
    }

    fun attachPage(page: Page?) {
        this.page = page
    }

    /** Tells the cloud whether the app is on screen: Android blocks network for apps in the background. */
    fun setForeground(value: Boolean) {
        foreground = value
        if (!value) return
        // Back on screen: if the phone changed network while the app was frozen, the plugin hears it only
        // now; start it again on the new network before anything waits on its old one (an 8 s wait otherwise).
        onWorker { if (pluginOnOldNetwork()) onNetworkSettled(currentNetwork() ?: return@onWorker) }
        val ticket = synchronized(loopbackLock) { pendingTicket.also { pendingTicket = null } } ?: return
        onWorker { finishSignIn { exchangeTicket(ticket) } }
    }

    /** A `window.wx.postMessage` from Bambu's sign-in page (OrcaSlicer's page protocol). */
    fun onPageMessage(message: String) {
        val json = runCatching { JSONObject(message) }
            .onFailure { OrcaLog.w(TAG, "sign-in page: a message that isn't JSON (${it::class.simpleName}, ${message.length} chars)") }
            .getOrNull() ?: return
        OrcaLog.d(TAG, "sign-in page: ${json.optString("command").ifEmpty { "?" }}")
        val data = json.optJSONObject("data")
        when (json.optString("command")) {
            "user_ticket_login" -> data?.optString("ticket")?.takeIf { it.isNotBlank() }?.let { ticket ->
                onWorker { finishSignIn { exchangeTicket(ticket) } }
            }
            "user_login" -> data?.let { session ->
                onWorker { finishSignIn { request("login_user_info", JSONObject().put("data", session), 60_000) } }
            }
            "get_localhost_url" -> page?.post(
                JSONObject()
                    .put("command", "get_localhost_url")
                    .put("response", JSONObject().put("base_url", "http://localhost:${loopbackPort()}").put("result", "success"))
                    .put("sequence_id", json.opt("sequence_id") ?: JSONObject.NULL)
                    .toString(),
            )
            // Google and Apple sign-in happen in the real browser and come back through the loopback address.
            "thirdparty_login" -> data?.optString("url")?.takeIf { it.startsWith("https://") }?.let {
                openExternally(SignIn.rewriteLoopbackPort(it, loopbackPort()))
            }
            "new_webpage" -> data?.optString("url")?.takeIf { it.startsWith("https://") }?.let(::openExternally)
        }
    }

    // ---------------------------------------------------------------- remote camera

    /** Receives one remote camera session. Called on plugin-host's reader thread or the worker. */
    interface CameraSink {
        fun onStarted() {}

        /** An H.264 Annex-B access unit, as Bambu's camera library delivered it. */
        fun onSample(data: ByteArray, presentationTimeUs: Long, keyFrame: Boolean)

        /**
         * The session ended or could not start; [message] is for the user. [retryable]: a dropped or ended
         * stream worth another try, as opposed to a refusal or something missing. [retryInMs] above 0: this
         * class is pacing its asks to Bambu and asks again after that long; the view waits, it hasn't failed.
         */
        fun onStopped(message: String, retryable: Boolean = false, retryInMs: Long = 0L)
    }

    /**
     * Why the camera can't come through Bambu Cloud for this printer, or null
     * when it can (or might: before the printer has said, it is worth a try).
     */
    fun cameraUnavailableReason(serial: String): String? {
        val asStudio = cameraAsBambuStudio
        if (!signedInNow) {
            val connecting = prefs.getBoolean(KEY_SIGNED_IN, false) && state.value.phase != Phase.FAILED
            return if (connecting) "Connecting to Bambu Cloud…" else "Sign in to Bambu Lab for this camera."
        }
        if (!printersLoaded) return "Loading your Bambu printers…"
        if (accountPrinters.none { it.serial == serial }) return "This printer isn't on your Bambu account."
        if (installedPlugin?.cameraLibrary == null) return "Bambu's camera library is missing."
        // Bambu's cloud refused the camera (403): say so for a day rather than ask again each time.
        // An honest refusal only counts while the opt-in is off; an opt-in refusal is remembered apart.
        val refusedKey = if (asStudio) KEY_CAMERA_STUDIO_REFUSED_AT else KEY_CAMERA_REFUSED_AT
        if (System.currentTimeMillis() - prefs.getLong(refusedKey, 0L) < CAMERA_REFUSAL_MEMORY_MS) {
            return if (asStudio) MSG_REFUSED_AS_STUDIO else MSG_REFUSED_HONEST
        }
        return when (remoteProtocol(serial)) {
            null -> "This printer doesn't offer its camera over Bambu Cloud."
            "agora" -> "This printer uses Agora, not supported yet."
            else -> null
        }
    }

    /** The user asked to try again: a remembered refusal must not stop the camera from asking Bambu. */
    fun forgetCameraRefusal() {
        prefs.edit().remove(KEY_CAMERA_REFUSED_AT).remove(KEY_CAMERA_STUDIO_REFUSED_AT).apply()
        // A tap on Try again asks now (one fresh plugin), whatever the wait; the waits after it still grow.
        lastCameraRestartAt = 0L
        cameraAskNotBefore = 0L
    }

    /**
     * The user's opt-in (Settings, "Cloud camera away from home", off by default): the plugin runs
     * under Bambu Studio's name, which Bambu requires to hand out the camera. Bambu's plugin reads
     * its headers once, when it starts, so a change starts it again.
     */
    var cameraAsBambuStudio: Boolean
        get() = studioIdentity
        set(value) {
            if (studioIdentity == value) return
            studioIdentity = value
            onWorker { restartForIdentity() }
        }

    /** Worker: the running plugin's name no longer matches the opt-in: start it again under the right one. */
    private fun restartForIdentity() {
        if (client == null || runningAsStudio == studioIdentity) return
        if (state.value.phase != Phase.SIGNED_IN) {
            // Not in use: it starts under the right name next time.
            stopGuest()
            return
        }
        Log.i(TAG, "restarting Bambu's plugin under ${if (studioIdentity) "Bambu Studio's" else "OrcaHandy's own"} name")
        state.value = Account(Phase.WORKING, step = "Restarting Bambu's network plugin…")
        leaveAccount()
        stopGuest()
        restore()
    }

    /**
     * Starts the printer's camera through Bambu Cloud (Bambu's own camera
     * library, under the emulator). One session at a time: a new one ends the
     * last. Close the result to stop.
     */
    fun openCamera(serial: String, sink: CameraSink, firmwareHint: String? = null, protocol: String = "tutk"): Closeable {
        wantedCameraSink = sink
        // The local network may already know the firmware (printers added by IP address).
        firmwareHint?.takeIf { it.isNotBlank() && !firmware.containsKey(serial) }?.let { firmware[serial] = it }
        val queued = onWorker {
            if (wantedCameraSink !== sink) return@onWorker // replaced before it started
            lingerStop?.cancel(false)
            lingerStop = null
            var flowing = System.currentTimeMillis() - lastCameraSampleAt < REUSE_IF_PICTURE_WITHIN_MS
            if (runningCameraSerial == serial && !flowing && client != null && !pluginOnOldNetwork()) {
                // Still running but quiet: often the app was frozen in the background and the stream is only
                // waking up. Asking again now, while the printer still holds this session as its one remote
                // viewer, earns a refusal and a fresh plugin; give the pictures a moment to come back first.
                val until = System.currentTimeMillis() + RESUME_WAIT_MS
                while (!flowing && System.currentTimeMillis() < until && wantedCameraSink === sink && runningCameraSerial == serial) {
                    Thread.sleep(100)
                    flowing = System.currentTimeMillis() - lastCameraSampleAt < 1_000
                }
                Log.i(TAG, if (flowing) "camera: the running session's pictures came back" else "camera: the running session stays quiet; ending it")
                if (wantedCameraSink !== sink) return@onWorker
                if (!flowing && runningCameraSerial == serial) stopCameraNow("its pictures stopped")
            }
            if (runningCameraSerial == serial && flowing && client != null) {
                // Every way back to this printer's camera lands here: no new ask, the session goes on.
                Log.i(TAG, "camera: joining the session already running (no new ask)")
                dev.skye.orcahandy.app.CameraKeepAlive.hold(context, KEEP_ALIVE_NAME)
                cameraSink = sink
                sink.onStarted()
            } else {
                startCamera(serial, sink, protocol)
            }
        }
        if (!queued) sink.onStopped("Bambu Cloud is not running.")
        return Closeable {
            if (wantedCameraSink === sink) wantedCameraSink = null
            if (cameraSink === sink) cameraSink = null
            onWorker {
                if (wantedCameraSink != null) return@onWorker
                if (runningCameraSerial != null && client != null) {
                    lingerStop?.cancel(false)
                    lingerStop = worker.schedule({ if (wantedCameraSink == null) stopCameraNow("nobody came back") }, CAMERA_LINGER_MS, TimeUnit.MILLISECONDS)
                    Log.i(TAG, "camera: kept running unseen for ${CAMERA_LINGER_MS / 1000} s, for whoever comes back")
                } else {
                    stopCameraNow("let go")
                }
            }
        }
    }

    // ---------------------------------------------------------------- experiments (debug builds' receiver)

    /** Ends the camera session now, without keeping it for a return. */
    fun debugStopCameraNow() = onWorker { stopCameraNow("debug: stopped now") }

    /** Starts Bambu's plugin again, as a refusal would. */
    fun debugRestartPlugin() = onWorker {
        if (client == null || state.value.phase != Phase.SIGNED_IN) return@onWorker
        Log.i(TAG, "debug: starting Bambu's plugin again")
        restartKeepingAccount("debug")
    }

    /** Asks Bambu for the camera's address only (no camera, the printer sees no viewer); [done] gets the answer. */
    fun debugCheckCamera(serial: String, done: (String) -> Unit) = onWorker {
        val version = firmwareOf(serial) ?: return@onWorker done("no firmware")
        val askedAt = System.currentTimeMillis()
        val reply = request(
            "camera_check",
            device(serial).put("dev_ver", version).put("studio_identity", cameraAsBambuStudio),
            30_000,
        )
        val took = System.currentTimeMillis() - askedAt
        val tutk = runCatching { JSONObject(lastIpcam[serial] ?: "{}").optString("tutk_server") }.getOrNull()
        done(
            (if (reply.optBoolean("ok")) "ok ${reply.optString("protocol")}" else "${reply.optString("error")} ${reply.optInt("code", 0)}") +
                " in $took ms (printer's tutk_server: ${tutk?.ifEmpty { null } ?: "not reported"})",
        )
    }

    /**
     * How long until the printer's next report comes through this plugin, asking for one every 5 s, for at
     * most 40 s ([done] gets the answer). After the app was frozen: does the plugin's link come back by itself?
     */
    fun debugReportWait(serial: String, done: (String) -> Unit) = onWorker {
        val before = lastReportAt[serial] ?: 0L
        val askedAt = System.currentTimeMillis()
        var asks = 0
        while (System.currentTimeMillis() - askedAt < 40_000) {
            if ((System.currentTimeMillis() - askedAt) / 5_000 >= asks) {
                request("request_status", device(serial))
                asks++
            }
            if ((lastReportAt[serial] ?: 0L) > maxOf(before, askedAt)) {
                return@onWorker done("a report came after ${System.currentTimeMillis() - askedAt} ms ($asks asks; the one before was ${(askedAt - before) / 1000} s old)")
            }
            Thread.sleep(100)
        }
        done("no report in 40 s ($asks asks; the last one was ${(System.currentTimeMillis() - before) / 1000} s old)")
    }

    /** Runs the camera's own wait for the printer's report (no camera asked); [done] gets the answer. */
    fun debugPrinterReady(serial: String, done: (String) -> Unit) = onWorker {
        val startedAt = System.currentTimeMillis()
        val ready = printerReadyForCamera(serial)
        done("${if (ready) "ready" else "not ready"} after ${System.currentTimeMillis() - startedAt} ms")
    }

    /** The first account printer's serial, for experiments. */
    fun debugFirstSerial(): String? = accountPrinters.firstOrNull()?.serial

    // ---------------------------------------------------------------- the printer's files through Bambu's tunnel

    private val filesAnswers = java.util.concurrent.LinkedBlockingQueue<ByteArray>()
    private val filesEvents = java.util.concurrent.LinkedBlockingQueue<String>()
    @Volatile private var filesStopped = false
    /** The file tunnel holds the printer's one remote viewer: a live view opened meanwhile ends it ([yieldFiles]). */
    @Volatile private var filesOpen = false
    /** The tunnel is being asked for (Bambu hands its address out in up to 20 s): a live view waits for that first. */
    @Volatile private var filesStarting = false

    /** Worker: the live view was opened while the tunnel held the printer; the tunnel ends, the printer's busy window counts from now. */
    private fun yieldFiles(why: String) {
        // An ask under way ends first, or the camera's own would land right behind it and be refused.
        val until = System.currentTimeMillis() + FILES_START_WAIT_MS
        while (filesStarting && System.currentTimeMillis() < until) Thread.sleep(100)
        if (!filesOpen) return
        filesStopped = true
        filesOpen = false
        request("files_stop", timeoutMs = 15_000)
        noteFilesLeft()
        OrcaLog.i(TAG, "files: the tunnel gave way ($why)")
    }

    /** The printer saw a viewer: a live view soon after waits out its busy window, as after the camera. */
    private fun noteFilesLeft() = prefs.edit().putLong(KEY_CAMERA_LEFT_AT, System.currentTimeMillis()).apply()

    /** When Bambu may be asked for the printer again after refusing it: the camera's schedule, for the files too. */
    private fun filesAskAt(): Long =
        maxOf(cameraAskNotBefore, if (pluginCamera == PluginCamera.SPOILT) lastCameraRestartAt + cameraRestartGapMs(cameraRefusalsInRow) else 0L)

    /** Why the file tunnel can't be asked for now (the camera's rules); null: it can. */
    private fun filesUnavailable(serial: String): String? = when {
        cameraInUse || runningCameraSerial != null -> "the camera's session is open"
        pluginCamera == PluginCamera.SPOILT -> "this plugin was refused the camera"
        System.currentTimeMillis() < cameraAskNotBefore -> "still waiting between Bambu's refusals"
        else -> cameraUnavailableReason(serial)
    }

    override fun printerFilesWhy(serial: String): String? {
        val now = System.currentTimeMillis()
        val refusedFor = filesAskAt() - now
        val busyFor = printerFreeAt() - now
        return when {
            cameraInUse || runningCameraSerial != null -> "Close the camera first: away from home it's one or the other."
            refusedFor > 0 -> "Bambu is refusing right now. Try again in ${waitWords(refusedFor)}."
            busyFor > 0 -> "The printer is still busy from before. Try again in ${waitWords(busyFor)}."
            else -> null
        }
    }

    /**
     * After a refusal the plugin answers every later ask from memory, and only the camera's next try started a fresh
     * one: with its page left, the files stayed out of reach until the app was started again. Once the wait between
     * refusals is over, the files start one themselves. Blocking; never on the worker.
     */
    private fun freshPluginForFiles() {
        fun needed() = pluginCamera == PluginCamera.SPOILT && !cameraInUse && runningCameraSerial == null &&
            client != null && state.value.phase == Phase.SIGNED_IN && System.currentTimeMillis() >= filesAskAt()
        if (!needed()) return
        val done = java.util.concurrent.CountDownLatch(1)
        worker.execute {
            try {
                if (needed()) { // the camera may have started one meanwhile
                    lastCameraRestartAt = System.currentTimeMillis()
                    state.value = Account(Phase.WORKING, step = "Restarting Bambu's network plugin…")
                    restartKeepingAccount("for the printer's files")
                }
            } finally {
                done.countDown()
            }
        }
        done.await(FILES_START_WAIT_MS, TimeUnit.MILLISECONDS)
    }

    private class FilesTunnel(val serial: String, val generation: Int, val askedAt: Long, val channel: dev.skye.orcahandy.core.lan.TunnelFileChannel)

    private val filesTimer = Executors.newSingleThreadScheduledExecutor { task -> Thread(task, "orcahandy-files").apply { isDaemon = true } }
    private val filesTunnel = KeptTunnel<FilesTunnel>({ ms, task -> filesTimer.schedule(task, ms, TimeUnit.MILLISECONDS) }, ::endFiles)

    /**
     * [block] with the printer's file service through Bambu's tunnel, as Bambu Studio browses a printer away from home
     * (its own timelapse reaches the phone this way too, for a printer no Cam watches). Null when it couldn't be opened:
     * signed out, the camera open (the printer serves one remote viewer), Bambu's library without the file service, a
     * refusal ([printerFilesWhy] has it in words). Blocking: off the main thread. One at a time. On screen (not
     * [waitIfBusy]) the tunnel stays open for [FILES_LINGER_MS] after, for what comes next: a second visit right after
     * the first is refused (tried 6 s after: 403, then "liveview json miss").
     */
    override fun <T> withPrinterFiles(serial: String, waitIfBusy: Boolean, block: (dev.skye.orcahandy.core.lan.TunnelFileChannel) -> T): T? {
        if (client == null || state.value.phase != Phase.SIGNED_IN) return null
        return filesTunnel.use(
            lingerMs = if (waitIfBusy) 0L else FILES_LINGER_MS,
            good = { it.serial == serial && it.generation == generation && filesOpen && !filesStopped && !cameraInUse },
            open = { openFiles(serial, waitIfBusy) },
            // The printer's own no to one file: the tunnel is fine.
            survives = { (it as? dev.skye.orcahandy.core.lan.FileServiceException)?.result != null },
            block = { block(it.channel) },
        )
    }

    private fun openFiles(serial: String, waitIfBusy: Boolean): FilesTunnel? {
        freshPluginForFiles()
        // The printer serves one remote viewer, and the camera's rules hold for this too: no tunnel
        // while a live view is open or lingering, none while Bambu refuses the camera, and its busy window waited out.
        filesUnavailable(serial)?.let { why -> return null.also { OrcaLog.i(TAG, "files: not asked through Bambu Cloud ($why)") } }
        val busyFor = printerFreeAt() - System.currentTimeMillis()
        if (busyFor > 0 && !waitIfBusy) {
            return null.also { OrcaLog.i(TAG, "files: the printer is busy with a viewer that left for ${busyFor / 1000} s more; not waited") }
        }
        if (busyFor > 0) {
            OrcaLog.i(TAG, "files: the printer is busy with a viewer that left; waiting ${busyFor / 1000} s")
            Thread.sleep(minOf(busyFor, PRINTER_BUSY_AFTER_VIEWER_MS))
            // A live view may have been opened meanwhile: the checks again.
            filesUnavailable(serial)?.let { why -> return null.also { OrcaLog.i(TAG, "files: not asked through Bambu Cloud after the wait ($why)") } }
        }
        val library = installedPlugin?.cameraLibrary ?: return null.also { OrcaLog.w(TAG, "files: Bambu's camera library is missing") }
        if (!cameraLoaded) {
            cameraDir.mkdirs()
            val loaded = request("camera_load", JSONObject().put("library_path", library.absolutePath).put("work_dir", cameraDir.absolutePath))
            if (!loaded.optBoolean("ok")) return null.also { OrcaLog.w(TAG, "files: Bambu's camera library didn't load (${loaded.optString("error")})") }
            cameraLoaded = true
        }
        // As for the camera: asked before the printer's first full report through this plugin, Bambu's library hangs for 20 s.
        if (!printerReadyForCamera(serial)) return null.also { OrcaLog.i(TAG, "files: printer ${serial.takeLast(4)} hasn't reported through Bambu Cloud") }
        val version = firmwareOf(serial) ?: return null.also { OrcaLog.i(TAG, "files: printer ${serial.takeLast(4)} didn't answer through Bambu Cloud") }
        filesAnswers.clear()
        filesEvents.clear()
        filesStopped = false
        val askedAt = System.currentTimeMillis()
        val asStudio = cameraAsBambuStudio
        val asking = generation
        filesStarting = true
        val reply = try {
            request(
                "files_start",
                device(serial)
                    .put("dev_ver", version)
                    .put("studio_identity", asStudio)
                    .put("client_id", clientId())
                    .put("client_ver", appVersion.filter { it.isDigit() || it == '.' }.ifEmpty { "1" }),
                40_000,
            ).also { if (it.optBoolean("ok")) filesOpen = true }
        } finally {
            filesStarting = false
        }
        if (!reply.optBoolean("ok")) {
            OrcaLog.w(TAG, "files: not opened through Bambu Cloud: ${reply.optString("error")} code=${reply.optInt("code", 0)}")
            request("files_stop", timeoutMs = 15_000)
            clearFiles()
            // As for the camera: a failed ask spoils this plugin for the next one (it answers from memory after a refusal).
            if (asStudio && reply.optString("error") in setOf("camera_refused", "camera_timeout")) noteRefused()
            return null
        }
        val channel = dev.skye.orcahandy.core.lan.TunnelFileChannel(
            send = { text ->
                val sent = request("files_send", JSONObject().put("message", text), 15_000)
                if (!sent.optBoolean("ok")) throw java.io.IOException("files_send: ${sent.optString("error")}")
            },
            receive = { timeoutMs -> if (filesStopped && filesAnswers.isEmpty()) null else filesAnswers.poll(timeoutMs, TimeUnit.MILLISECONDS) },
            isOpen = { !filesStopped },
        )
        val tunnel = FilesTunnel(serial, asking, askedAt, channel)
        // From here the printer may count a viewer, even if the stream's word comes late.
        val first = filesEvents.poll(FILES_OPEN_WAIT_S, TimeUnit.SECONDS)
        if (first != "started") {
            endFiles(tunnel, "it didn't open: ${first ?: "no word in $FILES_OPEN_WAIT_S s"}")
            return null
        }
        cameraRefusalsInRow = 0
        cameraAskNotBefore = 0L
        OrcaLog.i(TAG, "files: printer ${serial.takeLast(4)}'s file service open through Bambu Cloud in ${System.currentTimeMillis() - askedAt} ms")
        return tunnel
    }

    /** Ends the tunnel, unless the live view took over ([yieldFiles]) or its plugin is gone: those ended it already. */
    private fun endFiles(tunnel: FilesTunnel, why: String) {
        if (filesOpen && tunnel.generation == generation) {
            filesOpen = false
            request("files_stop", timeoutMs = 15_000)
            if (!filesStopped) noteFilesLeft() // one that ended by itself was noted then
        }
        clearFiles()
        OrcaLog.i(TAG, "files: tunnel closed after ${(System.currentTimeMillis() - tunnel.askedAt) / 1000} s ($why)")
    }

    private fun clearFiles() {
        filesAnswers.clear()
        if (!cameraInUse) cameraDir.deleteRecursively() // the library's logs can hold the session's keys
    }

    /** Worker: ends the plugin's camera session now. */
    private fun stopCameraNow(why: String) {
        lingerStop?.cancel(false)
        lingerStop = null
        val was = runningCameraSerial
        runningCameraSerial = null
        if (was != null) noteCameraLeft()
        dev.skye.orcahandy.app.CameraKeepAlive.release(context, KEEP_ALIVE_NAME)
        if (client == null) return
        request("camera_stop", timeoutMs = 15_000)
        cameraDir.deleteRecursively() // the library's logs can hold stream credentials
        if (was != null) Log.i(TAG, "camera: stopped ($why)")
    }

    /** "tutk" when the printer streams remotely through TUTK, "agora" for Agora only, null for neither. */
    private fun remoteProtocol(serial: String): String? {
        val agora = funBits[serial]?.let { hex -> runCatching { java.math.BigInteger(hex, 16).testBit(1) }.getOrNull() } == true
        return when (liveviewRemote[serial]) {
            // Not reported yet: TUTK is what most printers use; worth a try.
            null -> "tutk"
            "tutk", "tutk_agaro", "tutk_agora" -> "tutk"
            "agora" -> "agora"
            else -> if (agora) "agora" else null
        }
    }

    private fun startCamera(serial: String, sink: CameraSink, protocol: String) {
        if (wantedCameraSink !== sink) return // replaced before it started
        // A timelapse fetch through the tunnel holds the printer's one remote viewer: it gives way to the live view, whose
        // ask then waits out the printer's busy window as after any viewer.
        yieldFiles("the live view was opened")
        cameraUnavailableReason(serial)?.let { return sink.onStopped(it) }
        val library = installedPlugin?.cameraLibrary ?: return sink.onStopped("Bambu's camera library is missing.")
        if (!cameraLoaded) {
            val loadStart = System.currentTimeMillis()
            cameraDir.mkdirs()
            val loaded = request("camera_load", JSONObject().put("library_path", library.absolutePath).put("work_dir", cameraDir.absolutePath))
            if (!loaded.optBoolean("ok")) {
                Log.w(TAG, "camera_load: ${loaded.optString("error")}")
                return sink.onStopped("Bambu's camera library would not start on this phone.")
            }
            cameraLoaded = true
            Log.i(TAG, "camera: Bambu's camera library loaded in ${System.currentTimeMillis() - loadStart} ms")
        }
        val firmwareStart = System.currentTimeMillis()
        val knewFirmware = firmware.containsKey(serial)
        val firmware = firmwareOf(serial)
        if (!knewFirmware && firmware != null) Log.i(TAG, "camera: the printer's firmware came after ${System.currentTimeMillis() - firmwareStart} ms")
        firmware ?: run {
            // No answer to a version request: almost always a printer that is off or off its Wi-Fi,
            // so say that rather than blame the firmware.
            val listed = accountPrinters.firstOrNull { it.serial == serial }
            Log.w(TAG, "camera: no answer from printer ${serial.takeLast(4)} (account says online=${listed?.online})")
            return sink.onStopped(
                if (listed != null && !listed.online) "The printer is offline. Is it on, with Wi-Fi?"
                else "Printer not answering. Is it on? Retrying…",
                retryable = true,
            )
        }
        val asStudio = cameraAsBambuStudio // fixed for this attempt, so a refusal is filed under the right name
        // Bambu Studio's way (MediaPlayCtrl): ask once the printer is known, once, and after a
        // failure start over with a fresh plugin rather than ask the same one again.
        // The phone changed network since the plugin started (the app frozen meanwhile): its connections lead
        // nowhere; start it on the new one now rather than wait 8 s for a report that can't come.
        if (pluginOnOldNetwork()) {
            sink.onStopped("Connecting through Bambu Cloud…", retryable = true)
            onNetworkSettled(currentNetwork() ?: return)
            return
        }
        if (asStudio && pluginCamera == PluginCamera.SPOILT) return restartPluginForCamera(sink, "it already failed once in this plugin")
        val askIn = cameraAskNotBefore - System.currentTimeMillis()
        if (asStudio && askIn > 0) {
            Log.i(TAG, "camera: a fresh plugin, but still waiting between refusals for ${askIn / 1000} s")
            return sink.onStopped(refusalWaitMessage(askIn), retryable = true, retryInMs = askIn)
        }
        // Asking while the printer is still busy after this app's own last viewer only earns a refusal,
        // which spoils this plugin too: wait for the window to end instead.
        val freeIn = printerFreeAt() - System.currentTimeMillis()
        if (asStudio && runningCameraSerial == null && freeIn > 0) {
            Log.i(TAG, "camera: the printer is still busy after our last viewer for ${freeIn / 1000} s; asking then")
            return sink.onStopped(waitMessage(freeIn), retryable = true, retryInMs = freeIn)
        }
        if (!printerReadyForCamera(serial)) {
            if (wantedCameraSink !== sink) return
            // The printer is on (the account says so) but nothing it says comes through this plugin: its
            // connection leads nowhere (a network change, a long freeze). A fresh one, rather than waiting.
            val online = accountPrinters.firstOrNull { it.serial == serial }?.online != false
            val sinceRestart = System.currentTimeMillis() - lastCameraRestartAt
            if (online && sinceRestart >= REPORT_RESTART_SPACING_MS) {
                return restartPluginForCamera(sink, "the printer's report didn't come through this plugin")
            }
            // Offline, or a fresh plugin already tried a moment ago: wait for a report rather than restart in a
            // loop (each restart throws the camera view away and asks again as soon as it is back).
            val waitMs = if (online) REPORT_RESTART_SPACING_MS - sinceRestart else 0L
            return sink.onStopped("Waiting for the printer to report through Bambu Cloud…", retryable = true, retryInMs = waitMs)
        }
        if (wantedCameraSink !== sink) return // replaced while waiting
        Log.i(TAG, "camera: asking for $protocol (printer says remote=${liveviewRemote[serial] ?: "?"}, fun=${funBits[serial] ?: "?"})")
        // One camera session per plugin: another printer's (still running or lingering) ends first, properly,
        // rather than through camera_start, whose camera_stopped would land on this new session.
        runningCameraSerial?.takeIf { it != serial }?.let { stopCameraNow("another printer's camera was asked for") }
        // Events go to this session from here on; anything from the one before has been handled by now.
        cameraSink = sink
        val reply = request(
            "camera_start",
            device(serial)
                .put("dev_ver", firmware)
                .put("protocol", protocol)
                .put("studio_identity", asStudio)
                .put("client_id", clientId())
                .put("client_ver", appVersion.filter { it.isDigit() || it == '.' }.ifEmpty { "1" }),
            40_000,
        )
        if (reply.optBoolean("ok")) {
            pluginCamera = PluginCamera.GIVEN
            cameraRefusalsInRow = 0
            cameraAskNotBefore = 0L
            runningCameraSerial = serial
            dev.skye.orcahandy.app.CameraKeepAlive.hold(context, KEEP_ALIVE_NAME)
            cameraStartedAt = System.currentTimeMillis()
            sawPictureSinceStart = false
            lastCameraSampleAt = System.currentTimeMillis()
            Log.i(TAG, "camera: starting (${reply.optString("protocol")})")
            return
        }
        Log.w(TAG, "camera_start: ${reply.optString("error")} code=${reply.optInt("code", 0)} reason=\"${reply.optString("reason")}\" (as Bambu Studio: $asStudio)")
        val error = reply.optString("error")
        val forbidden = error == "camera_refused" && reply.optInt("code") == HTTP_FORBIDDEN
        if (asStudio && error != "not_logged_in" && error != "camera_unsupported") {
            // Any failed ask spoils this plugin for the camera: after a refusal it answers every later ask
            // with the same refusal from memory (within 50 ms), and a camera started after a timed-out lookup
            // or after "liveview json miss" crashed it (three times). A refusal can also be a real one:
            // the printer takes one remote viewer and stays busy about a minute and a half after one leaves;
            // restarts are spaced for it.
            noteRefused()
            val why = when {
                forbidden -> "Bambu refused it"
                error == "camera_timeout" -> "Bambu's address lookup timed out"
                else -> "Bambu answered $error ${reply.optInt("code", 0)}"
            }
            return restartPluginForCamera(sink, why)
        }
        if (forbidden) prefs.edit().putLong(KEY_CAMERA_REFUSED_AT, System.currentTimeMillis()).apply()
        sink.onStopped(
            when (reply.optString("error")) {
                "camera_refused" -> when (reply.optInt("code")) {
                    1 -> "Too many viewers (Bambu Studio, Handy…)."
                    HTTP_FORBIDDEN -> if (asStudio) MSG_REFUSED_AS_STUDIO else MSG_REFUSED_HONEST
                    else -> "Bambu Cloud didn't hand out the camera this time."
                }
                "camera_timeout" -> "Bambu Cloud took too long to answer."
                "camera_unsupported" -> "This printer's camera uses a stream OrcaHandy can't play yet."
                "not_logged_in" -> "Sign in to Bambu Lab again."
                else -> "The camera through Bambu Cloud didn't start."
            },
        )
    }

    /**
     * Studio's readiness rule (`is_info_ready && m_push_count > 0`): the printer's version is known and it
     * has reported through this plugin lately. Every ask made before its first report hung for
     * the whole 20 s. Asks for a full report and waits a few seconds at most. Worker thread.
     */
    private fun printerReadyForCamera(serial: String): Boolean {
        // Studio's is_info_ready: a full report (m_full_msg_count) through this plugin, and a recent one.
        // After a plain update only, a fresh plugin's ask was refused with "liveview json miss".
        fun known() = fullReportAt.containsKey(serial)
        fun recent() = System.currentTimeMillis() - (lastReportAt[serial] ?: 0L) < READY_REPORT_AGE_MS
        if (known() && recent()) return true
        val askedAt = System.currentTimeMillis()
        request("request_status", device(serial))
        // After Android froze the app, the plugin's link to Bambu Cloud is dead: the first ask goes nowhere,
        // and the plugin reconnects by itself about 6.5 s after the app thaws. Ask again after 4 s, and right
        // after a reconnect, with a few seconds more for its answer. Waiting with one ask ran out just as the
        // link came back and restarted the plugin (about 20 s) for nothing.
        var lastAsk = askedAt
        var deadline = askedAt + FIRST_REPORT_WAIT_MS
        while (!(known() && recent()) && System.currentTimeMillis() < deadline) {
            Thread.sleep(150)
            val now = System.currentTimeMillis()
            val reconnected = serverConnectedAt > lastAsk
            if (reconnected || now - lastAsk >= REPORT_ASK_AGAIN_MS) {
                if (reconnected) {
                    Log.i(TAG, "camera: the plugin reconnected to Bambu Cloud ${now - askedAt} ms into the wait; asking the printer again")
                    deadline = minOf(maxOf(deadline, now + REPORT_AFTER_RECONNECT_MS), askedAt + REPORT_WAIT_MAX_MS)
                }
                lastAsk = System.currentTimeMillis()
                request("request_status", device(serial))
            }
        }
        val waited = System.currentTimeMillis() - askedAt
        return when {
            known() && recent() -> true.also { Log.i(TAG, "camera: printer's full report came after $waited ms") }
            // An older plugin-host passes no "msg": a recent update has to do.
            recent() -> true.also { Log.i(TAG, "camera: no full report in $waited ms, going on with the last update") }
            else -> false.also { Log.i(TAG, "camera: no report from the printer in $waited ms") }
        }
    }

    /**
     * Worker: this plugin won't give the camera any more: a fresh one asks on the camera's next try
     * (the page asks again once Bambu Cloud is back). Spaced by [cameraRestartGapMs], which
     * also covers a printer that is really busy with another viewer.
     */
    private fun restartPluginForCamera(sink: CameraSink, why: String) {
        val now = System.currentTimeMillis()
        val gapUntil = lastCameraRestartAt + cameraRestartGapMs(cameraRefusalsInRow)
        val busyUntil = printerFreeAt()
        val readyAt = maxOf(gapUntil, busyUntil)
        if (client == null || state.value.phase != Phase.SIGNED_IN || now < readyAt) {
            Log.i(TAG, "camera: not asking this plugin again ($why); a fresh one in ${(readyAt - now).coerceAtLeast(0) / 1000} s")
            // Say what is really waited for: the printer's busy window, or Bambu's last refusal.
            if (client != null && now < gapUntil) cameraAskNotBefore = maxOf(cameraAskNotBefore, gapUntil)
            val message = if (busyUntil >= gapUntil) waitMessage(readyAt - now) else refusalWaitMessage(readyAt - now)
            return sink.onStopped(message, retryable = true, retryInMs = (readyAt - now).coerceAtLeast(1_000L))
        }
        lastCameraRestartAt = now
        Log.i(TAG, "camera: $why; starting Bambu's plugin again before the next try")
        sink.onStopped("Connecting through Bambu Cloud…", retryable = true)
        state.value = Account(Phase.WORKING, step = "Restarting Bambu's network plugin…")
        restartKeepingAccount("for the camera")
    }

    /**
     * When the printer takes a new remote viewer again after this app's own last one, as far as the app
     * knows: about a minute and a half after it ended, or after its last picture when the app was closed
     * while it ran. Kept across restarts of the app.
     */
    private fun printerFreeAt(): Long =
        maxOf(prefs.getLong(KEY_CAMERA_LEFT_AT, 0L), prefs.getLong(KEY_CAMERA_ALIVE_AT, 0L)) + PRINTER_BUSY_AFTER_VIEWER_MS

    /** Bambu wouldn't hand the printer out, for the camera or its files (the same ask): this plugin is spoilt for both, and the waits grow. */
    private fun noteRefused() {
        pluginCamera = PluginCamera.SPOILT
        val now = System.currentTimeMillis()
        if (now - lastCameraRefusalAt > REFUSAL_RUN_FORGOTTEN_MS) cameraRefusalsInRow = 0
        lastCameraRefusalAt = now
        cameraRefusalsInRow++
    }

    /** Waiting between refusals: why, and when the next ask goes. */
    private fun refusalWaitMessage(waitMs: Long): String =
        if (cameraRefusalsInRow >= 3) {
            "Bambu Cloud is refusing the camera. Retrying in ${waitWords(waitMs)}. Pull down to try now…"
        } else {
            "Camera not available yet. Open in Handy or Studio? Retrying in ${waitWords(waitMs)}…"
        }

    private fun waitMessage(waitMs: Long): String {
        val seconds = (waitMs + 999) / 1000
        return if (seconds <= 0) MSG_REMOTE_BUSY
        else "Camera busy with another viewer. Back in about $seconds s…"
    }

    /**
     * This app's camera session just ended: the printer's busy window starts now, if the printer ever
     * had it as a viewer (pictures came, or it lived a few seconds). Once, a session that crashed
     * 20 ms after starting made the app wait out a window that never was.
     */
    private fun noteCameraLeft() {
        val now = System.currentTimeMillis()
        if (!sawPictureSinceStart && now - cameraStartedAt < VIEWER_AFTER_MS) {
            Log.i(TAG, "camera: the session ended before the printer saw it; no busy window")
            return
        }
        // The printer lost this viewer when the pictures stopped, not when the app noticed: after the app
        // was frozen in the background (the session's linger timer only fires once it thaws, minutes later),
        // stamping "now" made a return wait out a busy window the printer had finished long before.
        val leftAt = if (sawPictureSinceStart) minOf(now, lastCameraSampleAt + VIEWER_SILENT_GRACE_MS) else now
        if (leftAt < now) Log.i(TAG, "camera: its pictures stopped ${(now - lastCameraSampleAt) / 1000} s ago; the printer's busy window counts from then")
        prefs.edit().putLong(KEY_CAMERA_LEFT_AT, leftAt).apply()
    }

    /** The printer's firmware version, asking it when not known yet (waits up to 6 s). */
    private fun firmwareOf(serial: String): String? {
        firmware[serial]?.let { return it }
        request("request_version", device(serial))
        val deadline = System.currentTimeMillis() + 6_000
        while (System.currentTimeMillis() < deadline) {
            firmware[serial]?.let { return it }
            Thread.sleep(150)
        }
        return null
    }

    private fun clientId(): String =
        prefs.getString(KEY_CLIENT_ID, null) ?: java.util.UUID.randomUUID().toString().replace("-", "").also {
            prefs.edit().putString(KEY_CLIENT_ID, it).apply()
        }

    private fun cameraStoppedMessage(reason: String): String = when (reason) {
        "ended" -> "The camera stream ended."
        "create_failed", "open_failed", "start_failed" -> "The printer's camera didn't connect through Bambu Cloud."
        "stopped" -> "Camera stopped."
        else -> "The camera through Bambu Cloud stopped."
    }

    // ---------------------------------------------------------------- CloudPlugin

    override val signedIn: Boolean
        get() = signedInNow || restartingQuietly

    override fun printers(): List<CloudPrinter> = if (signedInNow || restartingQuietly) accountPrinters else emptyList()

    override fun addListener(listener: CloudPlugin.Listener): Closeable {
        listeners += listener
        return Closeable { listeners -= listener }
    }

    override fun requestReport(serial: String) {
        onWorker { request("request_status", device(serial)) }
    }

    override fun sendCommand(serial: String, command: CloudCommand, local: LocalTarget?, done: (CloudCommandResult) -> Unit) {
        val answered = java.util.concurrent.atomic.AtomicBoolean(false)
        val finish: (CloudCommandResult) -> Unit = { result -> if (answered.compareAndSet(false, true)) done(result) }
        // Past this, nothing is sent again: whoever asked has stopped waiting, and a late resend could undo
        // what came after it (a pause sent again after the owner already pressed resume).
        val giveUpAt = System.currentTimeMillis() + COMMAND_DEADLINE_MS
        val queuedAt = System.currentTimeMillis()
        val queued = onCommandWorker {
            // Signed commands need the plugin's certificates, which come just after signing in (connectAccount),
            // but not past the time the screen stops waiting: a command sent after that would arrive late.
            updateCert(until = giveUpAt - COMMAND_SEND_MARGIN_MS)
            if (command.sendOnce) {
                // A move goes now or not at all, so it can't wait for the printer's certificate: while it's
                // still being set up, say so (nothing moved); past that, it goes anyway.
                if (!deviceCertSettled(serial)) {
                    Log.w(TAG, "command ${command.type}: the printer's certificate isn't confirmed yet; not sent")
                    return@onCommandWorker finish(
                        CloudCommandResult(accepted = false, message = "Printer certificate not ready: ${nothingDone(command)}. Retry in 30 s."),
                    )
                }
            } else {
                awaitDeviceCert(serial, until = giveUpAt - COMMAND_SEND_MARGIN_MS - RESEND_AFTER_MS)
            }
            if (System.currentTimeMillis() > giveUpAt - COMMAND_SEND_MARGIN_MS) {
                Log.w(TAG, "command ${command.type}: Bambu's plugin wasn't ready in time; not sent")
                return@onCommandWorker finish(CloudCommandResult(accepted = false, message = "Bambu Cloud wasn't ready. Try again."))
            }
            // A move, homing, extrusion, load or unload goes now or not at all: its own way.
            if (command.sendOnce) return@onCommandWorker sendOnce(serial, command, local, queuedAt, finish)
            // At home: the plugin's own local session, signed the same way (quicker, and it stays at home).
            // Until it is open, the command goes through the cloud as before: opening it never makes one wait.
            val viaLocal = local != null && localReady(serial, local)
            // A printer that has been quiet may be asleep: ask for a report first, which wakes the link.
            if (!viaLocal && System.currentTimeMillis() - (lastReportAt[serial] ?: 0L) > QUIET_BEFORE_COMMAND_MS) {
                Log.i(TAG, "command ${command.type}: printer quiet, asking for a report first")
                request("request_status", device(serial))
            }
            attemptCommand(serial, command, finish, attempt = 1, viaLocal = viaLocal, giveUpAt = giveUpAt)
        }
        if (!queued) finish(CloudCommandResult(accepted = false, message = "Bambu Cloud is not running."))
    }

    // ---------------------------------------------------------------- printing a file on the printer

    /** Storage prints waiting for plugin-host's sdcard_print_done, by serial. */
    private val storagePrintWaiters = ConcurrentHashMap<String, java.util.concurrent.CompletableFuture<Int>>()

    /**
     * The printer's own answer to the plugin's project_file (the print start it sends), by serial, for a start waiting on it.
     * The plugin's answer 0 only says it sent the start; the printer can still refuse it, as Bambu Studio reads
     * (DeviceManager: result "FAIL", "Failed to start print job"). Dropped unread, that answer let a refused start say
     * "Print started".
     */
    private val printAnswers = ConcurrentHashMap<String, java.util.concurrent.CompletableFuture<JSONObject>>()

    /** Waits up to [waitMs] for the printer's answer to a start; a refusal becomes the result, else null. */
    private fun printRefusal(serial: String, answer: java.util.concurrent.CompletableFuture<JSONObject>, what: String, waitMs: Long = PRINT_ANSWER_WAIT_MS): CloudCommandResult? {
        val said = if (waitMs <= 0) answer.getNow(null) else runCatching { answer.get(waitMs, TimeUnit.MILLISECONDS) }.getOrNull()
        if (said == null) {
            OrcaLog.w(LogWords.PRINT, "$what: ${Redact.serial(serial)}: no answer from the printer to the start in $waitMs ms; reported as the plugin said")
            return null
        }
        val result = said.optString("result").trim()
        val code = said.optLong("err_code", 0L)
        if (result.lowercase() !in FAILED_RESULTS && code == 0L) return null
        val reason = said.optString("reason").takeIf { it.isNotBlank() && !it.equals(result, ignoreCase = true) }
        OrcaLog.w(LogWords.PRINT, "$what: ${Redact.serial(serial)}: the printer refused the start: result=${result.ifEmpty { "-" }} err_code=$code reason=${reason ?: "-"}")
        return CloudCommandResult(accepted = false, message = reason?.let { "The printer refused the print: $it" } ?: "The printer refused the print (error $code).")
    }

    /**
     * Bambu Studio's way to print a file already on the printer: the plugin's start_sdcard_print (through
     * Bambu Cloud), run by plugin-host on its own thread. Waited for here on a thread of its own, so
     * pauses and moves aren't held up meanwhile.
     */
    override fun startStoragePrint(serial: String, print: StoragePrint, done: (CloudCommandResult) -> Unit) {
        Thread({
            val result = runCatching { storagePrint(serial, print) }
                .logFailure(LogWords.PRINT, "storage print: ${Redact.serial(serial)}", OrcaLog.Level.ERROR)
                .getOrElse { CloudCommandResult(accepted = false, message = "The print didn't start: ${it.message ?: "Bambu Cloud didn't answer"}.") }
            done(result)
        }, "orca-storage-print").apply { isDaemon = true }.start()
    }

    private fun storagePrint(serial: String, print: StoragePrint): CloudCommandResult {
        val startedAt = System.currentTimeMillis()
        if (!signedInNow) {
            OrcaLog.w(LogWords.PRINT, "storage print: ${Redact.serial(serial)}: signed out of Bambu Cloud, not sent")
            return CloudCommandResult(accepted = false, message = "You are signed out of Bambu Cloud.")
        }
        if (!deviceCertSettled(serial)) {
            OrcaLog.w(LogWords.PRINT, "storage print: ${Redact.serial(serial)}: the printer's certificate isn't confirmed yet; not sent")
            return CloudCommandResult(accepted = false, message = "Print didn't start: certificate not ready. Retry in 30 s.")
        }
        val waiter = java.util.concurrent.CompletableFuture<Int>()
        // One start at a time per printer, of either kind: a second one took the first's
        // waiter, was refused as busy, and removed it, so the first read "not confirmed" though the printer had started.
        if (phonePrintWaiters.containsKey(serial.uppercase()) || storagePrintWaiters.putIfAbsent(serial.uppercase(), waiter) != null) {
            OrcaLog.w(LogWords.PRINT, "storage print: ${Redact.serial(serial)}: another start is already under way, not sent")
            return CloudCommandResult(accepted = false, message = "A print start is already under way.")
        }
        // One start's answer per printer: a second start (refused as busy) never takes the first one's place.
        val answer = java.util.concurrent.CompletableFuture<JSONObject>().also { printAnswers.putIfAbsent(serial.uppercase(), it) }
        try {
            val params = device(serial)
                .put("path", print.path)
                .put("task_name", print.taskName)
                .put("plate", print.plate)
                .put("use_ams", print.useAms)
                .put("bed_leveling", print.bedLeveling)
                .put("flow_cali", print.flowCalibration)
                .put("timelapse", print.timelapse)
            print.mapping?.let { params.put("ams_mapping", it.amsMapping()).put("ams_mapping2", it.amsMapping2()) }
            // Every param plugin-host gets, exactly (the serial it adds with device() is left out).
            OrcaLog.i(
                LogWords.PRINT,
                "storage print: ${Redact.serial(serial)}: sending start_sdcard_print, path \"${print.path}\", task_name \"${print.taskName}\", plate ${print.plate}, " +
                    "use_ams=${print.useAms}, bed_leveling=${print.bedLeveling}, flow_cali=${print.flowCalibration}, timelapse=${print.timelapse}, " +
                    "${LogWords.mapping(print.mapping)}; params ${JSONObject(params.toString()).apply { remove("dev_id") }}",
            )
            val reply = request("start_sdcard_print", params, 15_000)
            if (!reply.optBoolean("ok")) {
                val error = reply.optString("error")
                OrcaLog.w(LogWords.PRINT, "storage print: ${Redact.serial(serial)}: refused by plugin-host after ${System.currentTimeMillis() - startedAt} ms: \"$error\" (${commandFailure(error)})")
                return CloudCommandResult(accepted = false, message = commandFailure(error).let { if (error == "busy") "A print start is already under way." else it })
            }
            // Within the budget, whatever the request took.
            val pluginWaitMs = storagePluginWaitMs(System.currentTimeMillis() - startedAt)
            val rc = runCatching { waiter.get(pluginWaitMs, TimeUnit.MILLISECONDS) }.getOrNull()
            val tookMs = System.currentTimeMillis() - startedAt
            when (rc) {
                null -> OrcaLog.w(LogWords.PRINT, "storage print: ${Redact.serial(serial)}: nothing from the plugin in $tookMs ms (waited up to $pluginWaitMs ms), reported as sent, unconfirmed")
                0 -> OrcaLog.i(LogWords.PRINT, "storage print: ${Redact.serial(serial)}: plugin answered 0, print started ($tookMs ms)")
                else -> OrcaLog.w(LogWords.PRINT, "storage print: ${Redact.serial(serial)}: plugin answered $rc: ${storagePrintFailure(rc)} ($tookMs ms)")
            }
            // Within the 60 s the start is given in all (SignedControlRouter.STORAGE_PRINT_TIMEOUT_MS): what's left of it.
            val left = (STORAGE_PRINT_BUDGET_MS - (System.currentTimeMillis() - startedAt)).coerceIn(0L, PRINT_ANSWER_WAIT_MS)
            if (rc == 0) printRefusal(serial, answer, "storage print", left)?.let { return it }
            return when (rc) {
                null -> CloudCommandResult(accepted = true, message = "Sent; the printer hasn't confirmed yet.")
                0 -> CloudCommandResult(accepted = true, message = "Print started", confirmed = true)
                else -> CloudCommandResult(accepted = false, message = storagePrintFailure(rc))
            }
        } finally {
            storagePrintWaiters.remove(serial.uppercase(), waiter)
            printAnswers.remove(serial.uppercase(), answer)
        }
    }

    /** Phone prints waiting for plugin-host's cloud_print_done, by serial. */
    private val phonePrintWaiters = ConcurrentHashMap<String, java.util.concurrent.CompletableFuture<Int>>()

    /**
     * Bambu Studio's cloud print of a file on the computer (here: the phone), for a printer out of the phone's reach:
     * the plugin's start_print uploads it to Bambu Cloud and the printer fetches it. A MakerWorld profile keeps its ids,
     * so the print counts on MakerWorld as Studio's do.
     */
    override fun startPhonePrint(serial: String, print: StoragePrint, done: (CloudCommandResult) -> Unit) {
        Thread({
            val result = runCatching { phonePrint(serial, print) }
                .logFailure(LogWords.PRINT, "phone print: ${Redact.serial(serial)}", OrcaLog.Level.ERROR)
                .getOrElse { CloudCommandResult(accepted = false, message = "The print didn't start: ${it.message ?: "Bambu Cloud didn't answer"}.") }
            done(result)
        }, "orca-phone-print").apply { isDaemon = true }.start()
    }

    private fun phonePrint(serial: String, print: StoragePrint): CloudCommandResult {
        val startedAt = System.currentTimeMillis()
        if (!signedInNow) {
            OrcaLog.w(LogWords.PRINT, "phone print: ${Redact.serial(serial)}: signed out of Bambu Cloud, not sent")
            return CloudCommandResult(accepted = false, message = "You are signed out of Bambu Cloud.")
        }
        val file = java.io.File(print.path)
        if (!file.isFile) {
            OrcaLog.w(LogWords.PRINT, "phone print: ${Redact.serial(serial)}: the sliced file \"${file.name}\" is gone, not sent")
            return CloudCommandResult(accepted = false, message = "The sliced file is gone. Slice it again.")
        }
        if (!deviceCertSettled(serial)) {
            OrcaLog.w(LogWords.PRINT, "phone print: ${Redact.serial(serial)}: the printer's certificate isn't confirmed yet; not sent")
            return CloudCommandResult(accepted = false, message = "Print didn't start: certificate not ready. Retry in 30 s.")
        }
        val waiter = java.util.concurrent.CompletableFuture<Int>()
        // One at a time per printer, of either kind: a second start mustn't take the first one's answer.
        if (storagePrintWaiters.containsKey(serial.uppercase()) || phonePrintWaiters.putIfAbsent(serial.uppercase(), waiter) != null) {
            OrcaLog.w(LogWords.PRINT, "phone print: ${Redact.serial(serial)}: another start is already under way, not sent")
            return CloudCommandResult(accepted = false, message = "A print start is already under way.")
        }
        // One start's answer per printer: a second start (refused as busy) never takes the first one's place.
        val answer = java.util.concurrent.CompletableFuture<JSONObject>().also { printAnswers.putIfAbsent(serial.uppercase(), it) }
        try {
            val params = device(serial)
                .put("file", file.absolutePath)
                .put("task_name", print.taskName)
                .put("plate", print.plate)
                .put("use_ams", print.useAms)
                .put("bed_leveling", print.bedLeveling)
                .put("flow_cali", print.flowCalibration)
                .put("timelapse", print.timelapse)
            print.mapping?.let { params.put("ams_mapping", it.amsMapping(fromPhone = true)).put("ams_mapping2", it.amsMapping2()) }
            makerWorldIds(file)?.let { (profile, model) ->
                profile?.let { params.put("origin_profile_id", it) }
                model?.let { params.put("origin_model_id", it) }
            }
            // Every param plugin-host gets, exactly (the serial it adds with device() is left out).
            OrcaLog.i(
                LogWords.PRINT,
                "phone print: ${Redact.serial(serial)}: sending start_cloud_print, file \"${file.name}\" (${LogWords.size(file.length())}), task_name \"${print.taskName}\", plate ${print.plate}, " +
                    "use_ams=${print.useAms}, bed_leveling=${print.bedLeveling}, flow_cali=${print.flowCalibration}, timelapse=${print.timelapse}, " +
                    "${LogWords.mapping(print.mapping)}, origin_profile_id=${params.opt("origin_profile_id") ?: "none"}, origin_model_id=${params.opt("origin_model_id") ?: "none"}; " +
                    "params ${JSONObject(params.toString()).apply { remove("dev_id") }}",
            )
            val reply = request("start_cloud_print", params, 15_000)
            if (!reply.optBoolean("ok")) {
                val error = reply.optString("error")
                OrcaLog.w(LogWords.PRINT, "phone print: ${Redact.serial(serial)}: refused by plugin-host after ${System.currentTimeMillis() - startedAt} ms: \"$error\" (${commandFailure(error)})")
                return CloudCommandResult(
                    accepted = false,
                    message = when (error) {
                        "busy" -> "A print start is already under way."
                        "missing_exports" -> "This plugin version can't print from the phone."
                        else -> commandFailure(error)
                    },
                )
            }
            val rc = runCatching { waiter.get(PHONE_PRINT_WAIT_MS, TimeUnit.MILLISECONDS) }.getOrNull()
            val tookMs = System.currentTimeMillis() - startedAt
            when (rc) {
                null -> OrcaLog.w(LogWords.PRINT, "phone print: ${Redact.serial(serial)}: nothing from the plugin in $tookMs ms (waited up to $PHONE_PRINT_WAIT_MS ms), reported as sent, unconfirmed")
                0 -> OrcaLog.i(LogWords.PRINT, "phone print: ${Redact.serial(serial)}: plugin answered 0, print started ($tookMs ms)")
                else -> OrcaLog.w(LogWords.PRINT, "phone print: ${Redact.serial(serial)}: plugin answered $rc: ${phonePrintFailure(rc)} ($tookMs ms)")
            }
            if (rc == 0) printRefusal(serial, answer, "phone print")?.let { return it }
            return when (rc) {
                null -> CloudCommandResult(accepted = true, message = dev.skye.orcahandy.core.cloud.SignedControlRouter.PHONE_PRINT_UNCONFIRMED)
                0 -> CloudCommandResult(accepted = true, message = "Print started", confirmed = true)
                else -> CloudCommandResult(accepted = false, message = phonePrintFailure(rc))
            }
        } finally {
            phonePrintWaiters.remove(serial.uppercase(), waiter)
            printAnswers.remove(serial.uppercase(), answer)
        }
    }

    /** A MakerWorld profile's ids as its 3MF names them (ProfileId, DesignModelId), or null. */
    private fun makerWorldIds(file: java.io.File): Pair<Long?, String?>? = runCatching {
        java.util.zip.ZipFile(file).use { zip ->
            val entry = zip.getEntry("3D/3dmodel.model") ?: return@use null
            val head = zip.getInputStream(entry).use { input ->
                val buffer = ByteArray(200_000)
                var n = 0
                while (n < buffer.size) { val r = input.read(buffer, n, buffer.size - n); if (r <= 0) break; n += r }
                String(buffer, 0, n)
            }
            fun meta(name: String) = Regex("<metadata name=\"$name\">([^<]{1,64})</metadata>").find(head)?.groupValues?.get(1)?.trim()
            val profile = meta("ProfileId")?.toLongOrNull()
            val model = meta("DesignModelId")?.takeIf { it.matches(Regex("[A-Za-z0-9]{1,64}")) }
            if (profile == null && model == null) null else profile to model
        }
    }.logFailure(TAG, "reading the MakerWorld ids of \"${file.name}\"").getOrNull()

    /** The plugin's start_print codes (bambu_networking.hpp, BAMBU_NETWORK_ERR_PRINT_WR_*), in words. */
    private fun phonePrintFailure(rc: Int): String = when (rc) {
        -2010 -> "Bambu Cloud refused the print (code -2010)."
        -2020, -2030, -2110 -> "Upload to Bambu Cloud failed (code $rc). Check your connection."
        -2040 -> "File over Bambu Cloud's 1 GB limit."
        -2100 -> "Sliced file not found (code -2100). Slice it again."
        -2120 -> "Bambu Cloud refused the print (code -2120)."
        -2050, -2060, -2070 -> "Printer didn't confirm (code $rc). Check it before retrying."
        else -> "The print didn't start (code $rc)."
    }

    /** The plugin's start_sdcard_print codes (bambu_networking.hpp, BAMBU_NETWORK_ERR_PRINT_SP_*), in words. */
    private fun storagePrintFailure(rc: Int): String = when (rc) {
        -3010 -> "Bambu Cloud refused the print (code -3010)."
        -3020, -3030 -> "Bambu Cloud refused the print (code $rc)."
        -3040, -3050, -3060 -> "Printer didn't confirm (code $rc). Check it before retrying."
        else -> "The print didn't start (code $rc)."
    }

    // ---------------------------------------------------------------- worker: the printer's certificate

    /** Printers whose device certificate the plugin confirmed ("device_cert_installed"), by serial. */
    private val deviceCertReady = ConcurrentHashMap<String, Boolean>()
    private val deviceCertAskedAt = ConcurrentHashMap<String, Long>()
    private val deviceCertFirstAsked = ConcurrentHashMap<String, Long>()
    private val deviceCertLock = Object()

    /** Clock for these intervals: not the wall clock, which the owner may well be fixing (cert_expired). */
    private fun certClock() = android.os.SystemClock.elapsedRealtime()

    private fun forgetDeviceCerts() {
        deviceCertReady.clear()
        deviceCertAskedAt.clear()
        deviceCertFirstAsked.clear()
    }

    /** Asks the plugin to install the printer's certificate now (start, local session, wait_info). Blocks for its answer. */
    private fun installDeviceCert(serial: String) {
        val now = certClock()
        val key = serial.uppercase()
        deviceCertFirstAsked.putIfAbsent(key, now)
        deviceCertAskedAt[key] = now
        runCatching { request("install_device_cert", device(serial), DEVICE_CERT_REQUEST_MS) }
            .onFailure { Log.w(TAG, "install_device_cert: ${it.message}") }
    }

    /**
     * The same, unless it was asked in the last [DEVICE_CERT_ASK_GAP_MS]; before a command, so on the other
     * worker: a move must not wait for the plugin's answer.
     */
    private fun askDeviceCert(serial: String) {
        val key = serial.uppercase()
        val now = certClock()
        deviceCertFirstAsked.putIfAbsent(key, now)
        if (now - (deviceCertAskedAt[key] ?: Long.MIN_VALUE / 2) > DEVICE_CERT_ASK_GAP_MS) {
            deviceCertAskedAt[key] = now
            onWorker { installDeviceCert(serial) }
        }
    }

    /**
     * For a move (sent once, never late): true when the printer's certificate is confirmed, or when it has
     * been asked for long enough that waiting longer is pointless (the plugin may never say; then as before).
     */
    private fun deviceCertSettled(serial: String): Boolean {
        val key = serial.uppercase()
        if (deviceCertReady[key] == true) return true
        askDeviceCert(serial)
        return certClock() - (deviceCertFirstAsked[key] ?: certClock()) > DEVICE_CERT_SETTLE_MS
    }

    /** For Diagnostics: whether the plugin confirmed this printer's certificate (null: not heard either way). */
    fun deviceCertConfirmed(serial: String): Boolean? = deviceCertReady[serial.uppercase()]

    /**
     * For Diagnostics, in words: "certificate confirmed", "certificate removed", "certificate asked 12 s
     * ago" while waiting, "certificate not confirmed (asked 3 min ago)" past the wait; null when this
     * plugin never asked (signed out, or a printer whose controls don't go through Bambu's plugin).
     */
    fun deviceCertWords(serial: String): String? {
        val key = serial.uppercase()
        when (deviceCertReady[key]) {
            true -> return "certificate confirmed"
            false -> return "certificate removed"
            null -> Unit
        }
        val asked = deviceCertFirstAsked[key] ?: return null
        val seconds = ((certClock() - asked) / 1000).coerceAtLeast(0)
        val ago = if (seconds < 120) "$seconds s" else "${seconds / 60} min"
        return if (seconds * 1000 <= DEVICE_CERT_SETTLE_MS) "certificate asked $ago ago" else "certificate not confirmed (asked $ago ago)"
    }

    /**
     * Bambu Studio treats a printer's controls as ready only once the plugin says its device certificate
     * is installed (is_security_control_ready, set by "device_cert_installed"); a signed command before
     * that may be ignored by the printer. So: when this printer's isn't confirmed, ask for it and wait up
     * to [DEVICE_CERT_WAIT_MS] for the word, then send anyway (logged), so nothing can get stuck on it.
     */
    private fun awaitDeviceCert(serial: String, until: Long) {
        val key = serial.uppercase()
        if (deviceCertReady[key] == true) return
        askDeviceCert(serial)
        // Long settled without a word: don't hold every command up again.
        if (certClock() - (deviceCertFirstAsked[key] ?: certClock()) > DEVICE_CERT_SETTLE_MS) return
        val started = System.currentTimeMillis()
        // Short, so the first send and its resend still fit before the deadline.
        val waitUntil = minOf(until, started + DEVICE_CERT_WAIT_MS)
        synchronized(deviceCertLock) {
            while (deviceCertReady[key] != true) {
                val left = waitUntil - System.currentTimeMillis()
                if (left <= 0) break
                deviceCertLock.wait(left)
            }
        }
        val waited = System.currentTimeMillis() - started
        if (deviceCertReady[key] == true) Log.i(TAG, "printer certificate confirmed after $waited ms")
        else Log.w(TAG, "printer certificate not confirmed after $waited ms; sending anyway")
    }

    // ---------------------------------------------------------------- worker: the local session

    /** The printer the plugin's local session is for (the plugin keeps one), and how far it got. */
    @Volatile private var localSerial: String? = null
    @Volatile private var localUp = false
    @Volatile private var localOpeningSince = 0L

    /** Printers whose local session failed or went unanswered: through the cloud until then, and for good after a few. */
    private val localBrokenUntil = ConcurrentHashMap<String, Long>()
    private val localFailures = ConcurrentHashMap<String, Int>()

    /**
     * Worker thread. True when the local session to [serial] is open. Otherwise starts opening it
     * (the answer comes as a local_connect event) and says false, so this command uses the cloud.
     */
    private fun localReady(serial: String, target: LocalTarget): Boolean {
        val now = System.currentTimeMillis()
        if ((localFailures[serial] ?: 0) >= LOCAL_GIVE_UP_FAILURES || now < (localBrokenUntil[serial] ?: 0L)) return false
        if (localSerial == serial && localUp) return true
        if (localSerial == serial && localOpeningSince > 0) {
            if (now - localOpeningSince < LOCAL_CONNECT_WAIT_MS) return false
            Log.w(TAG, "local session: no connection in ${LOCAL_CONNECT_WAIT_MS} ms, using Bambu Cloud")
            localBroken(serial)
            return false
        }
        localSerial = serial
        localUp = false
        localOpeningSince = now
        val params = device(serial).put("ip", target.host).put("access_code", target.accessCode)
        val reply = request("local_connect", params, 10_000)
        if (!reply.optBoolean("ok") || reply.optInt("rc", -1) != 0) {
            Log.w(TAG, "local session: not opened (${reply.optString("error").ifEmpty { "rc ${reply.optInt("rc", -1)}" }}), using Bambu Cloud")
            localBroken(serial)
        } else {
            Log.i(TAG, "local session: opening")
        }
        return false
    }

    /** Worker thread. Closes the local session and leaves [serial] to the cloud for a while. */
    private fun localBroken(serial: String) {
        val failures = (localFailures[serial] ?: 0) + 1
        localFailures[serial] = failures
        localBrokenUntil[serial] = System.currentTimeMillis() + LOCAL_RETRY_AFTER_MS
        if (failures >= LOCAL_GIVE_UP_FAILURES) Log.w(TAG, "local session: failed $failures times, Bambu Cloud only until the app restarts")
        if (localSerial == serial) {
            localSerial = null
            localUp = false
            localOpeningSince = 0
            request("local_disconnect")
        }
    }

    /**
     * Command thread ([commandWorker]). Sends once; with no answer in [RESEND_AFTER_MS] sends once more, then says it was sent.
     * [viaLocal]: over the local session, which gets [LOCAL_ANSWER_MS]; without an answer the command goes
     * again through the cloud.
     *
     * Moves, homing, the extruder, loads and unloads ([CloudCommand.sendOnce], from [sendOnce]) go exactly
     * once, either way: a resent relative move moves twice and a resent load starts a second
     * filament change. Not at all after [sendBy]; they wait for the printer's answer until [giveUpAt] (at
     * least [SendOnceTiming.MIN_ANSWER_MS]), then say they were sent but not confirmed. Only when nothing
     * went out at all (the local session wasn't there) do they try the cloud instead.
     */
    private fun attemptCommand(
        serial: String,
        command: CloudCommand,
        finish: (CloudCommandResult) -> Unit,
        attempt: Int,
        viaLocal: Boolean = false,
        giveUpAt: Long = Long.MAX_VALUE,
        sendBy: Long = Long.MAX_VALUE,
    ) {
        val params = JSONObject().put("dev_id", serial).put("command", command.type).put("via", if (viaLocal) "local" else "cloud")
        command.celsius?.let { params.put("celsius", it) }
        command.on?.let { params.put("on", it) }
        command.fanId?.let { params.put("fan_id", it) }
        command.percent?.let { params.put("percent", it) }
        command.airduct?.let { params.put("airduct", it) }
        command.level?.let { params.put("level", it) }
        command.mode?.let { params.put("mode", it) }
        command.axis?.let { params.put("axis", it) }
        command.millimetres?.let { params.put("millimetres", it) }
        command.calibration?.let { params.put("option", it) }
        command.filament?.let { params.putFilament(it) }
        val sentAt = System.currentTimeMillis()
        if (command.sendOnce) {
            if (sentAt > sendBy) {
                Log.w(TAG, "command ${command.type}: its turn came ${sentAt - sendBy} ms too late, not sent")
                return finish(sendOnceBusy(command))
            }
            // plugin-host won't send it after this, wherever it was held up.
            params.put("send_before_ms", sentAt + SendOnceTiming.REQUEST_MS)
        }
        val reply = request("printer_command", params, if (command.sendOnce) SendOnceTiming.REQUEST_MS else 20_000)
        // Bambu's plugin's own answer to the send: 0 when it went (Bambu Studio logs anything else as an error).
        // Logged only, for now (moves on the P2S get no answer): whether a working command (the light)
        // ever gets another value isn't known yet, so it changes nothing until a real run shows the values.
        val pluginRc = reply.optInt("rc", 0)
        if (reply.optBoolean("ok") && pluginRc != 0) {
            Log.w(TAG, "command ${command.type}: Bambu's plugin answered rc $pluginRc ${if (viaLocal) "over the local network" else "through Bambu Cloud"}")
        }
        if (!reply.optBoolean("ok")) {
            val error = reply.optString("error")
            if (command.sendOnce && error == "expired") {
                Log.w(TAG, "command ${command.type}: plugin-host got it too late, not sent")
                return finish(sendOnceBusy(command))
            }
            if (command.sendOnce && error == "timeout") {
                // plugin-host may still send it: "not confirmed", never "nothing moved".
                Log.w(TAG, "command ${command.type}: plugin-host didn't answer in ${SendOnceTiming.REQUEST_MS} ms")
                return finish(unconfirmed(command))
            }
            // Nothing went out. A move or a load tries the cloud only when the local session itself was missing:
            // plugin-host's own refusals (printer busy, no report yet) would only say the same again.
            val tryCloud = viaLocal && (!command.sendOnce || error == "local_unavailable")
            Log.w(TAG, "command ${command.type}: not sent ($error)${if (tryCloud) ", trying Bambu Cloud" else ""}")
            if (tryCloud) {
                localBroken(serial)
                attemptCommand(serial, command, finish, attempt, viaLocal = false, giveUpAt = giveUpAt, sendBy = sendBy)
                return
            }
            val message = when {
                command.isMotion && error == "printer_busy" -> "Pause the print to move things."
                command.isMotion && error == "status_unknown" -> "The printer hasn't reported yet."
                else -> commandFailure(error)
            }
            finish(CloudCommandResult(accepted = false, message = message))
            return
        }
        val sequence = reply.optString("sequence_id")
        Log.i(TAG, "command ${command.type}: sent ${if (viaLocal) "over the local network" else "through Bambu Cloud"}, try $attempt (rc $pluginRc)")
        pendingCommands[sequence] = { result ->
            Log.i(TAG, "command ${command.type}: printer ${if (result.accepted) "accepted" else "refused"} after ${System.currentTimeMillis() - sentAt} ms")
            // The screen shows the new setting until the printer's report says it too; through the cloud that
            // report could take 15 s or more, and the light button went back to off while the light was on,
            // so the next tap switched it on again. Ask for the report now.
            if (result.accepted) {
                commandWorker.schedule({ request("request_status", device(serial)) }, REPORT_AFTER_COMMAND_MS, TimeUnit.MILLISECONDS)
            }
            // Only the printer's own echo comes this way (or "Bambu Cloud stopped", a refusal): an accepted one is confirmed.
            finish(if (result.accepted) result.copy(confirmed = true) else result)
        }
        if (command.sendOnce) {
            val waitMs = (giveUpAt - System.currentTimeMillis()).coerceAtLeast(SendOnceTiming.MIN_ANSWER_MS)
            commandWorker.schedule({
                if (pendingCommands.remove(sequence) == null) return@schedule
                Log.w(TAG, "command ${command.type}: no answer in $waitMs ms, not sent again")
                finish(unconfirmed(command))
            }, waitMs, TimeUnit.MILLISECONDS)
            return
        }
        commandWorker.schedule({
            if (pendingCommands.remove(sequence) == null) return@schedule
            if (System.currentTimeMillis() >= giveUpAt) {
                Log.w(TAG, "command ${command.type}: no answer, and too late to send it again")
                finish(unconfirmed(command))
                return@schedule
            }
            if (viaLocal) {
                // The printer did not answer on the local network: the cloud way, which works.
                Log.w(TAG, "command ${command.type}: no answer on the local network in ${LOCAL_ANSWER_MS} ms, sending through Bambu Cloud")
                localBroken(serial)
                attemptCommand(serial, command, finish, attempt, viaLocal = false, giveUpAt = giveUpAt)
                return@schedule
            }
            if (attempt < MAX_COMMAND_TRIES) {
                Log.i(TAG, "command ${command.type}: no answer in ${RESEND_AFTER_MS} ms, sending again")
                attemptCommand(serial, command, finish, attempt + 1, giveUpAt = giveUpAt)
            } else {
                Log.w(TAG, "command ${command.type}: no answer after $attempt tries")
                finish(unconfirmed(command))
            }
        }, if (viaLocal) LOCAL_ANSWER_MS else RESEND_AFTER_MS, TimeUnit.MILLISECONDS)
    }

    /**
     * Worker thread. A move, homing, extrusion, load or unload ([CloudCommand.sendOnce]) goes now or not at
     * all ([SendOnceTiming]): not if it waited for this worker too long (the camera can hold it for seconds,
     * and by then the screen may have said "not confirmed"); after asking a quiet printer for a report and
     * waiting for it, so "not while printing" is checked on fresh news.
     */
    private fun sendOnce(serial: String, command: CloudCommand, local: LocalTarget?, queuedAt: Long, finish: (CloudCommandResult) -> Unit) {
        if (SendOnceTiming.tooLate(queuedAt, System.currentTimeMillis())) {
            Log.w(TAG, "command ${command.type}: waited ${System.currentTimeMillis() - queuedAt} ms for the worker, not sent")
            return finish(sendOnceBusy(command))
        }
        var readyAt = queuedAt
        if (SendOnceTiming.needsFreshReport(lastReportAt[serial] ?: 0L, System.currentTimeMillis())) {
            val askedAt = System.currentTimeMillis()
            Log.i(TAG, "command ${command.type}: no fresh report, asking for one first")
            request("request_status", device(serial), SendOnceTiming.REPORT_WAIT_MS)
            while ((lastReportAt[serial] ?: 0L) < askedAt) {
                if (System.currentTimeMillis() - askedAt > SendOnceTiming.REPORT_WAIT_MS) {
                    Log.w(TAG, "command ${command.type}: no report in ${SendOnceTiming.REPORT_WAIT_MS} ms, not sent")
                    return finish(CloudCommandResult(accepted = false, message = "No report in time: ${nothingDone(command)}. Try again."))
                }
                Thread.sleep(50)
            }
            readyAt = System.currentTimeMillis()
        }
        val viaLocal = local != null && localReady(serial, local)
        attemptCommand(
            serial, command, finish, attempt = 1, viaLocal = viaLocal,
            giveUpAt = queuedAt + SendOnceTiming.ANSWER_MS, sendBy = readyAt + SendOnceTiming.LATE_MS,
        )
    }

    private fun sendOnceBusy(command: CloudCommand) =
        CloudCommandResult(accepted = false, message = "Bambu Cloud was busy: ${nothingDone(command)}.")

    /** What didn't happen when a [CloudCommand.sendOnce] command wasn't sent: in the owner's words. */
    private fun nothingDone(command: CloudCommand): String = when (command.type) {
        FilamentPlanner.LOAD -> "the filament wasn't loaded"
        FilamentPlanner.UNLOAD -> "the filament wasn't unloaded"
        else -> "nothing moved"
    }

    /**
     * The signed command went out without an echo: say exactly that. For pausing, resuming or stopping a
     * print, say it plainly: the owner must not believe it happened.
     */
    private fun unconfirmed(command: CloudCommand): CloudCommandResult {
        val printControl = command.type == "pause" || command.type == "resume" || command.type == "stop"
        return CloudCommandResult(
            accepted = true,
            message = when {
                printControl -> "Sent, but the printer didn't confirm it. Check its status."
                command.sendOnce -> "Sent, but the printer didn't confirm it."
                else -> "Sent to the printer."
            },
        )
    }

    override fun close() {
        closed = true
        closeLoopback()
        onWorker { stopGuest() }
        worker.shutdown()
        commandWorker.shutdown()
    }

    // ---------------------------------------------------------------- worker: plugin lifecycle

    private fun restore() = guarded {
        ensureRunning()
        if (request("user_status").optBoolean("logged_in")) {
            connectAccount()
        } else {
            stopGuest()
            forgetSession()
            state.value = Account(Phase.SIGNED_OUT, problem = "Your Bambu session ended. Sign in again.")
        }
    }

    private fun ensureRunning(): PluginHostClient {
        client?.let { return it }
        if (!runtime.isBundled()) throw CloudFailure("This build of OrcaHandy cannot run Bambu's plugin.")
        val plugin = store.installed() ?: run {
            val label = "Downloading Bambu's network plugin…"
            state.value = Account(Phase.WORKING, step = label, progress = 0f)
            val downloadStart = System.currentTimeMillis()
            OrcaLog.i(TAG, "plugin: downloading Bambu's network plugin")
            store.download { done, total ->
                state.value = Account(Phase.WORKING, step = label, progress = if (total > 0) done.toFloat() / total else null)
            }.also { OrcaLog.i(TAG, "plugin: downloaded in ${System.currentTimeMillis() - downloadStart} ms") }
        }
        installedPlugin = plugin
        cameraLoaded = false
        pluginCamera = PluginCamera.FRESH
        state.value = Account(Phase.WORKING, step = "Starting Bambu's network plugin…")
        val thisGeneration = ++generation
        // A new plugin hasn't confirmed any printer's certificate yet.
        forgetDeviceCerts()
        serverConnected = CountDownLatch(1)
        startSteps.clear()
        startStep("begin")
        firstReportClock = System.currentTimeMillis()
        val process = try {
            runtime.install()
            configDir.mkdirs()
            logDir.mkdirs()
            runtime.start()
        } catch (failure: IOException) {
            Log.w(TAG, "guest start: ${failure.javaClass.simpleName}")
            OrcaLog.failed(TAG, "plugin: starting the guest runtime", failure, OrcaLog.Level.ERROR)
            throw CloudFailure("Bambu's plugin can't start on this phone.")
        }
        OrcaLog.i(TAG, "plugin: guest process started (run $thisGeneration)")
        val started = PluginHostClient(
            process,
            AndroidDns::resolve,
            onEvent = ::onEvent,
            onExit = { onHostExit(thisGeneration) },
            onMedia = { frame ->
                if (frame.kind == 1) {
                    val now = System.currentTimeMillis()
                    // While pictures come: so a closed app still knows when the printer's busy window began.
                    if (now - lastAliveSavedAt > ALIVE_SAVE_EVERY_MS) {
                        lastAliveSavedAt = now
                        prefs.edit().putLong(KEY_CAMERA_ALIVE_AT, now).apply()
                    }
                    lastCameraSampleAt = now
                    sawPictureSinceStart = true
                    cameraSink?.onSample(frame.data, frame.presentationTimeUs, frame.isKeyFrame)
                } else if (frame.kind == FILES_MEDIA_KIND) {
                    // The printer's file service through the tunnel ([withPrinterFiles]): its answers as they come.
                    filesAnswers.offer(frame.data)
                }
            },
        )
        client = started
        pluginNetwork = context.getSystemService(android.net.ConnectivityManager::class.java)?.activeNetwork
        need("hello")
        pluginVersion = need("load", JSONObject().put("plugin_path", plugin.library.absolutePath)).optString("version")
        runningAsStudio = studioIdentity
        if (runningAsStudio) Log.i(TAG, "starting Bambu's plugin under Bambu Studio's name (the cloud camera opt-in is on)")
        startStep("process")
        need(
            "init",
            JSONObject()
                .put("config_dir", configDir.absolutePath)
                .put("log_dir", logDir.absolutePath)
                .put("cert_dir", runtime.certDir.absolutePath)
                .put("cert_file", "slicer_base64.cer")
                // The global region (China accounts use another server; not supported yet).
                .put("country_code", "US")
                // The cloud camera opt-in: Bambu's plugin reads its headers once, so it starts under
                // Bambu Studio's name while the opt-in is on.
                .put("studio_identity", runningAsStudio)
                // Who is asking, honestly: OrcaHandy on Android (never "BambuStudio": plugin-host refuses that).
                .put(
                    "headers",
                    JSONObject()
                        .put("X-BBL-Client-Name", "OrcaHandy")
                        .put("X-BBL-Client-Type", "app")
                        .put("X-BBL-Client-Version", appVersion)
                        .put("X-BBL-OS-Type", "android")
                        .put("X-BBL-Device-ID", clientId())
                        .put("X-BBL-Language", "en"),
                ),
        )
        startStep("init")
        need("start")
        startStep("start")
        // update_cert (OrcaSlicer's check_cert) here, before signing in and connecting, as OrcaSlicer orders
        // it. Moved after sign-in, together with subscribing to remembered printers before the account's
        // list (to save about a second), Bambu refused every camera ask (six in a row) until both went back:
        // the code from before was handed the camera at once. The early subscription alone was refused twice
        // more, so it is the likely one; keep this order and subscribe only after the list (REMOTE.md).
        certReady = false
        updateCert(installDeviceCerts = false)
        return started
    }

    private fun connectAccount() {
        closeLoopback()
        state.value = Account(Phase.WORKING, step = "Connecting to your Bambu account…")
        val status = need("user_status")
        val nickname = status.optString("nickname").ifBlank { null }
        val avatarUrl = status.optString("avatar").ifBlank { null }
        prefs.edit().putBoolean(KEY_SIGNED_IN, true).apply()
        // The latch belongs to this plugin process: a restored session may have connected already.
        startStep("account")
        need("connect_server")
        if (!serverConnected.await(20, TimeUnit.SECONDS)) OrcaLog.w(TAG, "connect_server: Bambu Cloud didn't confirm the connection in 20 s, going on")
        startStep("connected")
        signedInNow = true
        restarts = 0
        val problem = try {
            refreshPrinters()
            null
        } catch (failure: CloudFailure) {
            OrcaLog.w(TAG, "account: the printer list failed (${failure.message}); the session is kept and the list asked again soon")
            // Keep the session. Until the list comes, a printer away from home has no camera through the
            // cloud (30 s lost to the first bind_list failing): ask again soon, then on the tick.
            for (delay in FIRST_LIST_RETRY_SECONDS) {
                worker.schedule({
                    if (signedInNow && !printersLoaded && client != null) {
                        runCatching { refreshPrinters() }.logFailure(TAG, "asking for the printer list again").onSuccess { state.update { if (it.phase == Phase.SIGNED_IN) it.copy(problem = null) else it } }
                    }
                }, delay, TimeUnit.SECONDS)
            }
            failure.message
        }
        logStartSteps()
        state.value = Account(
            Phase.SIGNED_IN,
            nickname = nickname,
            printerCount = accountPrinters.size,
            pluginVersion = pluginVersion,
            problem = problem,
            avatarFile = avatarFile.takeIf { it.isFile && prefs.getString(KEY_AVATAR_URL, null) == avatarUrl }?.path,
        )
        notifyAccount()
        if (avatarUrl != null) onWorker { refreshAvatar(avatarUrl) }
        maintenance?.cancel(false)
        ticks = 0
        maintenance = worker.scheduleWithFixedDelay({ tick() }, TICK_SECONDS, TICK_SECONDS, TimeUnit.SECONDS)
    }

    /**
     * Worker: the plugin's update_cert (OrcaSlicer's check_cert), retried for up to 30 s, then the printers'
     * device certificates, which signed commands need. After the printers are asked for their reports, so
     * those travel meanwhile; before any command, which the worker runs after this.
     */
    private fun updateCert(until: Long = System.currentTimeMillis() + 30_000, installDeviceCerts: Boolean = true): Boolean =
        synchronized(certLock) { updateCertLocked(until, installDeviceCerts) }

    private fun updateCertLocked(until: Long, installDeviceCerts: Boolean): Boolean {
        if (certReady) return true
        val running = client ?: return false
        val began = System.currentTimeMillis()
        var tries = 0
        while (true) {
            tries++
            val reply = request("update_cert", timeoutMs = minOf(CERT_TRY_TIMEOUT_MS, (until - System.currentTimeMillis()).coerceAtLeast(1_000L)))
            if (reply.optInt("rc", -1) == 0) break
            // A dead plugin answers at once ("host_exited"): stop, its restart is on its way (onHostExit).
            // Retrying held the only worker 30 s and the restart with it.
            val error = reply.optString("error")
            if (client !== running || error == "host_exited" || error == "not_running") return false
            if (System.currentTimeMillis() + 1_000 >= until) {
                // As before the move: carry on without it; signed commands may then be refused.
                Log.w(TAG, "certificates: update_cert still failing after $tries tries; going on")
                break
            }
            Thread.sleep(1_000)
        }
        certReady = true
        startStep("cert($tries)")
        if (installDeviceCerts && signedInNow) accountPrinters.filter { it.online }.forEach { installDeviceCert(it.serial) }
        Log.i(TAG, "certificates: ready after ${System.currentTimeMillis() - began} ms ($tries tries)")
        return true
    }

    /** Lists the account's printers, subscribes to new ones and asks the online ones for a fresh report. */
    private fun refreshPrinters() {
        val devices = need("bind_list").optJSONArray("devices") ?: JSONArray()
        startStep("list")
        val printers = (0 until devices.length()).mapNotNull { devices.optJSONObject(it) }.mapNotNull { device ->
            val serial = device.optString("dev_id").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            CloudPrinter(
                serial = serial,
                // Trimmed: a name set in Handy or Studio can end in a space ("Workshop P2S "), which doubled the space in
                // every line built around it ("Workshop P2S  isn't answering"). The app's own rename trims too.
                name = device.optString("name").trim().ifBlank { "Bambu printer" },
                model = device.optString("product").ifBlank { null },
                online = device.optBoolean("online"),
                firmware = firmware[serial],
            )
        }
        printersLoaded = true
        val changed = printers != accountPrinters
        if (changed) {
            OrcaLog.i(
                TAG,
                "account: ${printers.size} printer(s): " + printers.joinToString(", ") { "${it.name} ${Redact.serial(it.serial)} ${if (it.online) "online" else "offline"}" },
            )
        }
        accountPrinters = printers
        val fresh = printers.filter { it.serial !in subscribed }
        if (fresh.isNotEmpty()) {
            printerConnected = CountDownLatch(1)
            fresh.forEach { printer ->
                if (request("subscribe", device(printer.serial)).optBoolean("ok")) subscribed += printer.serial
            }
            printerConnected.await(10, TimeUnit.SECONDS)
            startStep("subscribed")
        }
        printers.filter { it.online }.forEach { printer ->
            // As OrcaSlicer's refresher does: the plugin installs its app certificate when the printer needs it
            // (after update_cert, as OrcaSlicer orders them; updateCert installs it for the first time).
            if (certReady) installDeviceCert(printer.serial)
            if (!firmware.containsKey(printer.serial)) request("request_version", device(printer.serial))
            if (printer in fresh || isStale(printer.serial)) request("request_status", device(printer.serial))
        }
        startStep("asked")
        if (changed && signedInNow) {
            state.update { it.copy(printerCount = printers.size, problem = null) }
            notifyAccount()
        }
    }

    private fun tick() {
        if (!signedInNow || client == null) return
        ticks++
        try {
            // A printer the list calls online but that has gone quiet is probably switched off: ask for the list
            // every minute rather than every five, so the app says so soon.
            val now = System.currentTimeMillis()
            val quiet = accountPrinters.any { it.online && now - (lastReportAt[it.serial] ?: 0L) > QUIET_LIST_MS }
            if (!printersLoaded || ticks % PRINTER_LIST_EVERY_TICKS == 0 || (quiet && ticks % 2 == 0)) {
                refreshPrinters()
                state.update { if (it.phase == Phase.SIGNED_IN) it.copy(problem = null) else it }
            } else {
                accountPrinters.filter { it.online || lastReportAt.containsKey(it.serial) }.forEach { printer ->
                    installDeviceCert(printer.serial)
                    if (isStale(printer.serial)) request("request_status", device(printer.serial))
                }
            }
        } catch (failure: CloudFailure) {
            Log.w(TAG, "maintenance: ${failure.message}")
        }
    }

    private fun checkSession() {
        if (!signedInNow || request("user_status").optBoolean("logged_in")) return
        OrcaLog.w(TAG, "account: Bambu says the session has ended, signing out")
        leaveAccount()
        stopGuest()
        forgetSession()
        state.value = Account(Phase.SIGNED_OUT, problem = "Your Bambu session ended. Sign in again.")
    }

    private fun onHostExit(exited: Int) = onWorker {
        if (exited != generation || client == null || closed) return@onWorker
        Log.w(TAG, "plugin-host exited")
        OrcaLog.e(TAG, "plugin-host exited by itself (run $exited), ${if (prefs.getBoolean(KEY_SIGNED_IN, false) && restarts < MAX_RESTARTS) "restart ${restarts + 1} of $MAX_RESTARTS follows" else "no restart (signed out, or $MAX_RESTARTS restarts used)"}")
        // Its camera session went with it: no linger, no keep-awake, and the printer's busy window counts.
        lingerStop?.cancel(false)
        lingerStop = null
        if (runningCameraSerial != null) noteCameraLeft()
        runningCameraSerial = null
        dev.skye.orcahandy.app.CameraKeepAlive.release(context, KEEP_ALIVE_NAME)
        client = null
        subscribed.clear()
        if (prefs.getBoolean(KEY_SIGNED_IN, false) && restarts < MAX_RESTARTS) {
            restarts++
            state.value = Account(Phase.WORKING, step = "Reconnecting to Bambu Cloud…")
            // A lone crash (Bambu's camera library has crashed right after a camera start) comes back after 1 s;
            // crashes in a row wait longer (6 s, 11 s) before the plugin is given up on. The account's printers
            // stay listed meanwhile, as for any restart of the same account.
            restartingQuietly = true
            maintenance?.cancel(false)
            maintenance = null
            signedInNow = false
            lastReportAt.clear()
            fullReportAt.clear()
            worker.schedule({ restartKeepingAccount("after a crash") }, 5L * restarts - 4, TimeUnit.SECONDS)
        } else {
            leaveAccount()
            state.value = Account(Phase.FAILED, problem = "Bambu's plugin stopped unexpectedly.")
        }
    }

    /** Drops the account's printers from the app (the session itself is untouched). */
    private fun leaveAccount() {
        maintenance?.cancel(false)
        maintenance = null
        val wasSignedIn = signedInNow
        signedInNow = false
        accountPrinters = emptyList()
        printersLoaded = false
        lastReportAt.clear()
        fullReportAt.clear()
        if (wasSignedIn) notifyAccount()
    }

    /**
     * Worker: Bambu's plugin again for the same account (a camera refusal, a new network, a crash), keeping
     * the account's printers listed while it starts. If it doesn't come back signed in, they go as before.
     */
    private fun restartKeepingAccount(why: String) {
        Log.i(TAG, "starting Bambu's plugin again ($why), keeping the account's printers listed")
        restartingQuietly = true
        try {
            maintenance?.cancel(false)
            maintenance = null
            signedInNow = false
            lastReportAt.clear()
            fullReportAt.clear()
            stopGuest()
            restore()
        } finally {
            restartingQuietly = false
            if (!signedInNow) {
                accountPrinters = emptyList()
                printersLoaded = false
                notifyAccount()
            }
        }
    }

    private fun stopGuest() {
        maintenance?.cancel(false)
        maintenance = null
        lingerStop?.cancel(false)
        lingerStop = null
        if (runningCameraSerial != null) noteCameraLeft()
        runningCameraSerial = null
        if (filesOpen) noteFilesLeft()
        filesOpen = false
        filesStopped = true // whoever reads through the tunnel now stops waiting
        dev.skye.orcahandy.app.CameraKeepAlive.release(context, KEEP_ALIVE_NAME)
        val running = client ?: return
        client = null
        generation++ // its exit is expected now
        subscribed.clear()
        localSerial = null
        localUp = false
        localOpeningSince = 0
        pendingCommands.keys.toList().forEach { key ->
            pendingCommands.remove(key)?.invoke(CloudCommandResult(accepted = false, message = "Bambu Cloud stopped."))
        }
        running.shutdown(10_000)
    }

    private fun forgetSession() {
        prefs.edit().putBoolean(KEY_SIGNED_IN, false).remove(KEY_AVATAR_URL).remove(KEY_LAST_SERIALS).apply()
        // The plugin's stored session, its logs and the picture belong to the account that just left.
        configDir.deleteRecursively()
        avatarFile.delete()
        logDir.deleteRecursively()
    }

    /** Downloads the account's profile picture (a public image) unless the same one is already here. */
    private fun refreshAvatar(url: String) {
        if (prefs.getString(KEY_AVATAR_URL, null) == url && avatarFile.isFile) return
        val bytes = runCatching { fetchImage(url) }.logFailure(TAG, "downloading the account's picture from ${Redact.path(url)}").getOrNull() ?: return
        cloudDir.mkdirs()
        val staging = File(cloudDir, "avatar.new")
        staging.writeBytes(bytes)
        if (!staging.renameTo(avatarFile)) return
        prefs.edit().putString(KEY_AVATAR_URL, url).apply()
        state.update { if (it.phase == Phase.SIGNED_IN) it.copy(avatarFile = avatarFile.path, avatarStamp = System.currentTimeMillis()) else it }
    }

    private fun fetchImage(start: String): ByteArray? {
        var url = start
        repeat(4) {
            if (!url.startsWith("https://")) return null
            val connection = java.net.URL(url).openConnection() as java.net.HttpURLConnection
            try {
                connection.instanceFollowRedirects = false // only HTTPS hops, checked here
                connection.connectTimeout = 10_000
                connection.readTimeout = 15_000
                connection.setRequestProperty("User-Agent", "OrcaHandy/$appVersion")
                when (connection.responseCode) {
                    200 -> {
                        val bytes = connection.inputStream.use { input ->
                            val out = java.io.ByteArrayOutputStream()
                            val buffer = ByteArray(16 * 1024)
                            while (true) {
                                val n = input.read(buffer)
                                if (n < 0) break
                                out.write(buffer, 0, n)
                                if (out.size() > MAX_AVATAR_BYTES) return null
                            }
                            out.toByteArray()
                        }
                        // Only keep something Android can actually show as a picture.
                        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                        return bytes.takeIf { bounds.outWidth > 0 && bounds.outHeight > 0 }
                    }
                    301, 302, 303, 307, 308 -> url = connection.getHeaderField("Location") ?: return null
                    else -> {
                        OrcaLog.w(TAG, "account picture: GET ${Redact.path(url)} answered ${connection.responseCode}")
                        return null
                    }
                }
            } finally {
                connection.disconnect()
            }
        }
        return null
    }

    // ---------------------------------------------------------------- worker: sign-in

    private fun exchangeTicket(ticket: String): JSONObject =
        request("login_ticket", JSONObject().put("ticket", ticket), 60_000)

    /** Runs one login call; on success connects the account (queued), else back to the page. */
    private fun finishSignIn(login: () -> JSONObject): String? {
        // The page can send both a ticket and a session; the first one that works is enough.
        if (signedInNow || request("user_status").optBoolean("logged_in")) return null
        state.value = Account(Phase.WORKING, step = "Signing in…")
        val reply = login()
        if (reply.optBoolean("ok") && reply.optBoolean("logged_in")) {
            onWorker { guarded { connectAccount() } }
            return null
        }
        Log.w(TAG, "sign-in refused: ${reply.optString("error")}")
        state.value = Account(
            Phase.SIGNING_IN,
            pluginVersion = pluginVersion,
            problem = "Bambu didn't accept that sign-in. Try again.",
        )
        return reply.optString("error", "login_failed")
    }

    private fun loopbackPort(): Int = synchronized(loopbackLock) {
        val server = loopback ?: LoopbackServer(
            onTicket = ::onBrowserTicket,
            log = { line -> Log.i(TAG, line) },
            // Brings this app (and no other) back once the browser part is done.
            returnUrl = "intent://signed-in#Intent;scheme=orcahandy;package=${context.packageName};end",
        ).also { loopback = it }
        server.port
    }

    /** A ticket from the loopback redirect after Google or Apple sign-in in the browser. */
    private fun onBrowserTicket(ticket: String): String? {
        if (!foreground) {
            // The exchange needs the network, which Android gives back when the app is in front again.
            synchronized(loopbackLock) { pendingTicket = ticket }
            return LoopbackServer.PENDING
        }
        val result = runCatching { worker.submit<String?> { finishSignIn { exchangeTicket(ticket) } }.get(90, TimeUnit.SECONDS) }
            .logFailure(TAG, "sign-in: exchanging the browser's ticket")
        return result.getOrElse { "timeout" }
    }

    private fun closeLoopback() = synchronized(loopbackLock) {
        loopback?.close()
        loopback = null
        pendingTicket = null
    }

    private fun openExternally(url: String) {
        runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.logFailure(TAG, "opening the sign-in page in the browser (${Uri.parse(url).host})")
    }

    // ---------------------------------------------------------------- plugin-host events (reader thread)

    /** The camera part of each printer's last report, to log it when it changes (reader thread). */
    private val lastIpcam = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val lastCfg = HashMap<String, String>()

    private fun onEvent(event: JSONObject) {
        when (event.optString("event")) {
            "status" -> {
                val serial = event.optString("dev_id")
                val report = event.optJSONObject("report") ?: return
                report.optJSONObject("ipcam")?.let { ipcam ->
                    // The camera part of the report (modes and the local address, nothing secret), when it changes:
                    // it says whether the printer offers its camera remotely, and how.
                    val text = ipcam.toString()
                    if (lastIpcam[serial] != text) {
                        lastIpcam[serial] = text
                        Log.i(TAG, "printer ${serial.takeLast(4)} camera report: $text")
                    }
                }
                report.optJSONObject("ipcam")?.optJSONObject("liveview")?.optString("remote")?.takeIf { it.isNotBlank() }
                    ?.let { liveviewRemote[serial] = it }
                report.optString("fun").takeIf { it.isNotBlank() }?.let { funBits[serial] = it }
                report.optString("cfg").takeIf { it.isNotBlank() }?.let { cfg ->
                    // Bambu Studio: cfg bit 6 set means the printer's TUTK (remote camera) server is off.
                    val tutkOff = runCatching { java.math.BigInteger(cfg, 16).testBit(6) }.getOrNull()
                    if (lastCfg[serial] != cfg) {
                        lastCfg[serial] = cfg
                        Log.i(TAG, "printer ${serial.takeLast(4)} cfg=$cfg (TUTK ${if (tutkOff == true) "off" else "on"}), fun=${report.optString("fun")}")
                    }
                }
                lastReportAt[serial] = System.currentTimeMillis()
                // A full report (the answer to pushall), as Bambu Studio counts them before asking for the camera.
                if (report.optInt("msg", -1) == 0) {
                    if (fullReportAt.put(serial, System.currentTimeMillis()) == null) {
                        val clock = firstReportClock
                        Log.i(TAG, "printer ${serial.takeLast(4)}: first full report through this plugin" +
                            if (clock > 0) ", ${System.currentTimeMillis() - clock} ms after the plugin's start began" else "")
                    }
                }
                if (signedInNow) listeners.forEach { it.onReport(serial, report.toString()) }
            }
            "command_result" -> {
                val done = pendingCommands.remove(event.optString("sequence_id"))
                if (done == null) {
                    // Not one of the app's commands: the plugin's own. Its print start's answer is logged and heard.
                    if (event.optString("command") == "project_file") {
                        val serial = event.optString("dev_id")
                        OrcaLog.i(
                            LogWords.PRINT,
                            "printer ${Redact.serial(serial)}: answer to the print start (project_file): result=${event.optString("result").ifEmpty { "-" }} " +
                                "err_code=${event.optLong("err_code", 0L)} reason=${event.optString("reason").ifEmpty { "-" }}",
                        )
                        printAnswers[serial.uppercase()]?.complete(event)
                    }
                    return
                }
                filamentRefusal(event)?.let { return done(CloudCommandResult(accepted = false, message = it)) }
                // Bambu printers often answer with no result at all (the P2S does for set_fan) and the
                // next report shows the change; only an explicit failure or error code is a refusal.
                val result = event.optString("result").trim()
                val errorCode = event.optLong("err_code", 0L)
                val failed = result.lowercase() in FAILED_RESULTS || errorCode != 0L
                val ok = !failed
                Log.i(TAG, "command ${event.optString("command")}: answer result=${result.ifEmpty { "-" }} err_code=$errorCode")
                val reason = event.optString("reason").takeIf { it.isNotBlank() && !ok && !it.equals(result, ignoreCase = true) }
                    ?: errorCode.takeIf { it != 0L && !ok }?.let { "error $it" }
                done(
                    CloudCommandResult(
                        accepted = ok,
                        message = if (ok) "Done" else reason?.let { "The printer refused: $it" } ?: "The printer refused the command.",
                    ),
                )
            }
            "server_connected" -> {
                serverConnected.countDown()
                Log.i(TAG, "Bambu Cloud connection: return_code=${event.optInt("return_code", -1)} reason_code=${event.optInt("reason_code", -1)}")
                if (event.optInt("return_code", -1) == 0) serverConnectedAt = System.currentTimeMillis()
                // After a reconnect, ask for fresh reports rather than wait for the next change.
                if (event.optInt("return_code", -1) == 0 && signedInNow) {
                    onWorker {
                        accountPrinters.filter { it.online && isStale(it.serial) }
                            .forEach { request("request_status", device(it.serial)) }
                    }
                }
            }
            "printer_connected", "subscribe_failure" -> printerConnected.countDown()
            "local_connect" -> {
                val serial = event.optString("dev_id")
                if (serial == localSerial) {
                    // 0 connected, 1 failed, 2 lost (the next command opens it again).
                    val status = event.optInt("status", -1)
                    localOpeningSince = 0
                    localUp = status == 0
                    when (status) {
                        0 -> {
                            localFailures.remove(serial)
                            Log.i(TAG, "local session: open, commands go over the local network")
                            // As Bambu Studio does when its local connection opens (GUI_App's local connect): the
                            // printer's device certificate. Not in LAN mode: that's for printers off the account.
                            onWorker { installDeviceCert(serial) }
                        }
                        2 -> {
                            Log.i(TAG, "local session: lost")
                            localSerial = null
                        }
                        else -> onWorker {
                            Log.w(TAG, "local session: failed, using Bambu Cloud")
                            localBroken(serial)
                        }
                    }
                }
            }
            "version" -> event.optString("ota").takeIf { it.isNotBlank() }?.let { ota ->
                val serial = event.optString("dev_id")
                val before = firmware.put(serial, ota)
                // The account's printers carry it, so their pages and Diagnostics show it.
                if (before != ota && accountPrinters.any { it.serial == serial }) {
                    accountPrinters = accountPrinters.map { if (it.serial == serial) it.copy(firmware = ota) else it }
                    notifyAccount()
                }
            }
            // Other printer messages: only their top-level names, to see what arrives.
            // The plugin's own notices (Bambu Studio's process_network_msg): logged; plugin-host answers wait_info.
            "sdcard_print_status" -> Log.i(TAG, "storage print: stage ${event.optInt("status")} code ${event.optInt("code")}" +
                (event.optString("message").takeIf { it.isNotBlank() }?.let { " ($it)" } ?: ""))
            "sdcard_print_done" -> storagePrintWaiters[event.optString("dev_id").uppercase()]?.complete(event.optInt("rc", -1))
            "cloud_print_status" -> Log.i(TAG, "phone print: stage ${event.optInt("status")} code ${event.optInt("code")}" +
                event.optString("message").takeIf { it.isNotEmpty() }?.let { ": ${it.take(80)}" }.orEmpty())
            "cloud_print_done" -> phonePrintWaiters[event.optString("dev_id").uppercase()]?.complete(event.optInt("rc", -1))
            // A warning only when something is wrong: "device_cert_installed" and "wait_info" are the normal way in
            // (89 warnings in a day's log, hiding the real ones in Report a problem).
            "plugin_notice" -> Log.println(
                if (event.optString("notice") in setOf("device_cert_installed", "wait_info")) Log.INFO else Log.WARN,
                TAG,
                "Bambu's plugin says: ${event.optString("notice")}" + when (event.optString("notice")) {
                "cert_expired" -> " (Studio: the certificate expired; check the phone's time or update)"
                "cert_revoked" -> " (Studio: the certificate is no longer valid; printing unavailable)"
                "update_studio", "update_fixed_studio" -> " (Studio: update Bambu Studio)"
                "wait_info" -> " (installing the printer's device certificate)"
                "device_cert_installed" -> " (the printer's certificate is in: its controls are ready, as Studio sees it)"
                "device_cert_uninstalled" -> " (the printer's certificate is gone)"
                "unsigned_studio" -> " (Studio: this app isn't signed, some printing functions are restricted)"
                "update_firmware_studio" -> " (Studio: internal error, update the firmware)"
                else -> ""
            }).also {
                val printer = event.optString("dev_id")
                when (event.optString("notice")) {
                    "device_cert_installed" -> if (printer.isNotEmpty()) {
                        deviceCertReady[printer.uppercase()] = true
                        synchronized(deviceCertLock) { deviceCertLock.notifyAll() }
                    }
                    "device_cert_uninstalled" -> if (printer.isNotEmpty()) deviceCertReady[printer.uppercase()] = false
                }
                // Studio answers wait_info by installing the selected printer's certificate (on its main thread).
                val selected = event.optString("dev_id")
                if (event.optString("notice") == "wait_info" && selected.isNotEmpty()) {
                    onWorker { installDeviceCert(selected) }
                }
                val words = when (event.optString("notice")) {
                    "cert_expired" -> "Plugin certificate expired. Check the phone's date and time."
                    "cert_revoked" -> "Plugin certificate revoked. Commands may be ignored."
                    "update_studio", "update_fixed_studio" -> "Plugin needs updating. Some commands may fail."
                    "unsigned_studio" -> "Plugin says the app isn't signed. Some printing is restricted."
                    "update_firmware_studio" -> "Plugin error. Try a firmware update."
                    else -> null
                }
                if (words != null) state.update { it.copy(pluginNotice = words) }
            }
            "message" -> if (event.has("error")) {
                // One plugin-host couldn't read: why, and its start with serials masked (a move's answer, for one).
                Log.i(TAG, "printer message not read (${event.optInt("bytes")} bytes): ${event.optString("error")}: ${event.optString("head").take(240)}")
            } else {
                // Nearly all come with no keys ("[]": 28,732 of the 49,110 lines in one phone's log), which says
                // nothing and halved how far back a bug report could look: only those with keys are written.
                val keys = event.optJSONArray("keys")
                if (keys != null && keys.length() > 0) Log.d(TAG, "printer message: $keys")
            }
            "files_started" -> filesEvents.offer("started")
            "files_stopped" -> {
                if (filesOpen && !filesStopped) noteFilesLeft()
                filesStopped = true
                filesEvents.offer("stopped: " + event.optString("reason") + " " + event.optInt("code", 0))
            }
            "camera_started" -> cameraSink?.onStarted()
            "camera_stopped" -> event.optString("reason").let { reason ->
                if (runningCameraSerial != null) noteCameraLeft()
                runningCameraSerial = null
                dev.skye.orcahandy.app.CameraKeepAlive.release(context, KEEP_ALIVE_NAME)
                // Only a stream that was running and ended is retried; one that never connected is not.
                cameraSink?.onStopped(cameraStoppedMessage(reason), retryable = reason !in setOf("create_failed", "open_failed", "start_failed"))
            }
            "http_error" -> if (event.optInt("code") == 401 && signedInNow) onWorker { checkSession() }
        }
    }

    // ---------------------------------------------------------------- plumbing

    private class CloudFailure(message: String) : Exception(message)

    private fun guarded(block: () -> Unit) {
        try {
            block()
        } catch (failure: CloudFailure) {
            OrcaLog.w(TAG, "cloud: stopped on a problem: ${failure.message}")
            fail(failure.message.orEmpty())
        } catch (failure: PluginPackageException) {
            OrcaLog.w(TAG, "cloud: the plugin package was refused: ${failure.message}")
            fail(failure.message.orEmpty())
        } catch (failure: IOException) {
            Log.w(TAG, "cloud: ${failure.javaClass.simpleName}")
            OrcaLog.failed(TAG, "cloud: reaching Bambu", failure)
            fail("Can't reach Bambu. Check your connection.")
        } catch (failure: Exception) {
            Log.w(TAG, "cloud: ${failure.javaClass.simpleName}")
            OrcaLog.failed(TAG, "cloud: working with Bambu", failure, OrcaLog.Level.ERROR)
            fail("Bambu Cloud stopped responding. Try again.")
        }
    }

    private fun fail(message: String) {
        leaveAccount()
        stopGuest()
        state.value = Account(Phase.FAILED, problem = message)
    }

    private fun need(op: String, params: JSONObject = JSONObject(), timeoutMs: Long = 60_000): JSONObject {
        val reply = request(op, params, timeoutMs)
        if (reply.optBoolean("ok")) return reply
        val error = reply.optString("error")
        Log.w(TAG, "$op failed: $error")
        throw CloudFailure(
            when {
                error == "host_exited" || error == "not_running" -> "Bambu's plugin stopped unexpectedly. Try again."
                error == "timeout" -> "Bambu Cloud took too long to answer. Try again."
                op == "load" -> "Bambu's network plugin could not be loaded on this phone."
                op == "bind_list" -> "Could not fetch the printers on your Bambu account."
                else -> "Bambu Cloud did not answer as expected. Try again."
            },
        )
    }

    private fun request(op: String, params: JSONObject = JSONObject(), timeoutMs: Long = 60_000): JSONObject {
        val running = client ?: return JSONObject().put("ok", false).put("error", "not_running")
        return try {
            running.request(op, params, timeoutMs)
        } catch (_: TimeoutException) {
            OrcaLog.w(TAG, "plugin-host: \"$op\" got no answer in $timeoutMs ms")
            JSONObject().put("ok", false).put("error", "timeout")
        }
    }

    private fun commandFailure(error: String): String = when (error) {
        "not_logged_in" -> "You are signed out of Bambu Cloud."
        "bad_request" -> "That value is out of range for this printer."
        "host_exited", "not_running" -> "Bambu Cloud is not running. Try again."
        "timeout" -> "Bambu Cloud took too long to answer."
        "printer_busy" -> "The printer is busy. Not sent."
        "status_unknown" -> "The printer hasn't reported yet. Try again soon."
        else -> "Bambu Cloud did not take the command."
    }

    private fun isStale(serial: String): Boolean =
        System.currentTimeMillis() - (lastReportAt[serial] ?: 0L) > STALE_REPORT_MS

    private fun device(serial: String) = JSONObject().put("dev_id", serial)

    private fun notifyAccount() = listeners.forEach { it.onAccountChanged() }

    /** Like [onWorker], on [commandWorker]: printer commands, so the camera's waits don't hold them up. */
    private fun onCommandWorker(task: () -> Unit): Boolean = try {
        commandWorker.execute {
            try {
                task()
            } catch (failure: Exception) {
                Log.w(TAG, "command task: ${failure.javaClass.simpleName}")
                OrcaLog.failed(TAG, "a printer command's task", failure, OrcaLog.Level.ERROR)
            }
        }
        true
    } catch (_: RejectedExecutionException) {
        false
    }

    /** Runs [task] on the worker; false when the cloud is closed. */
    private fun onWorker(task: () -> Unit): Boolean = try {
        worker.execute {
            try {
                task()
            } catch (failure: Exception) {
                Log.w(TAG, "cloud task: ${failure.javaClass.simpleName}")
                OrcaLog.failed(TAG, "a cloud task", failure, OrcaLog.Level.ERROR)
            }
        }
        true
    } catch (_: RejectedExecutionException) {
        false
    }

    private companion object {
        /** The plugin host's media frames carrying the printer's file service answers (frames.hpp kMediaFiles). */
        const val FILES_MEDIA_KIND = 2
        /** From asking for the file tunnel to its control stream open: the address, then the printer's answer. */
        const val FILES_OPEN_WAIT_S = 30L
        /** The file tunnel stays open this long after its last use: long enough to look through the list and pick a file. */
        const val FILES_LINGER_MS = 4 * 60_000L
        /** How long a live view waits for a file tunnel's ask under way (Bambu's address lookup takes up to 20 s). */
        const val FILES_START_WAIT_MS = 45_000L
        /** How long a signed command waits for the printer's certificate to be confirmed before going anyway. */
        /** How long a start waits for the printer's own answer once the plugin has sent it (it comes in about a second). */
        private const val PRINT_ANSWER_WAIT_MS = 10_000L
        // A whole 3MF up to Bambu Cloud through the emulated plugin, on mobile data: minutes, under the router's 15.
        private const val PHONE_PRINT_WAIT_MS = 14 * 60_000L
        private const val DEVICE_CERT_WAIT_MS = 2_000L

        /** The plugin's answer to an install, at most (it answers at once; the word comes later). */
        private const val DEVICE_CERT_REQUEST_MS = 10_000L
        private const val DEVICE_CERT_ASK_GAP_MS = 30_000L

        /** After this long asking, a printer's certificate counts as settled even without the plugin's word. */
        private const val DEVICE_CERT_SETTLE_MS = 45_000L
        /** Answers that mean the printer did not do it. */
        private val FAILED_RESULTS = setOf("fail", "failed", "failure", "error")

        const val TAG = "OrcaCloud"
        const val KEY_SIGNED_IN = "signed_in"
        /** Stored by earlier builds (printers subscribed early), removed again: cleared on sign-out. */
        const val KEY_LAST_SERIALS = "last_printer_serials"
        const val KEY_CAMERA_LEFT_AT = "camera_left_at"
        const val KEY_CAMERA_ALIVE_AT = "camera_alive_at"
        /** Measured on a P2S: about a minute and a half, with a little margin. */
        const val PRINTER_BUSY_AFTER_VIEWER_MS = 95_000L
        const val ALIVE_SAVE_EVERY_MS = 5_000L
        const val TICK_SECONDS = 30L
        val FIRST_LIST_RETRY_SECONDS = longArrayOf(3, 8, 15)
        const val FIRST_REPORT_WAIT_MS = 8_000L
        const val CAMERA_LINGER_MS = 90_000L
        /** How long a running but quiet session gets to show pictures again before a return asks anew. */
        const val RESUME_WAIT_MS = 5_000L
        /** Refusals more than this far apart are not one run (the schedule in [cameraRestartGapMs] starts over). */
        const val REFUSAL_RUN_FORGOTTEN_MS = 30 * 60_000L
        /** A printer listed online whose reports don't come through: at most one fresh plugin this often. */
        const val REPORT_RESTART_SPACING_MS = 2 * 60_000L
        /** One update_cert try at most this long (the plugin's default wait is minutes). */
        const val CERT_TRY_TIMEOUT_MS = 10_000L
        /**
         * A command still queued this close to [COMMAND_DEADLINE_MS] (11 s) isn't sent: CloudTransport stops
         * waiting after 9 s and the screen moves on, so a send after 8 s would arrive unannounced.
         */
        const val COMMAND_SEND_MARGIN_MS = 3_000L

        /**
         * While waiting for the printer's report: ask again this often (an ask into a dead link is lost). Not
         * more: each ask is a full report from the printer, which Bambu's P1-class printers dislike in bursts.
         */
        const val REPORT_ASK_AGAIN_MS = 4_000L
        /** After the printer accepts a command, when to ask for its report (so the screen catches up). */
        const val REPORT_AFTER_COMMAND_MS = 800L
        /** After the plugin reconnects during that wait: this long more for the printer's answer... */
        const val REPORT_AFTER_RECONNECT_MS = 4_000L
        /** ...but never more than this in all. */
        const val REPORT_WAIT_MAX_MS = 14_000L
        /** A viewer whose pictures stopped: the printer is taken to have lost it this long after the last one. */
        const val VIEWER_SILENT_GRACE_MS = 15_000L
        const val NETWORK_SETTLE_MS = 1_500L
        /** A session this old counts as a viewer to the printer even before its first picture. */
        const val VIEWER_AFTER_MS = 3_000L
        const val KEEP_ALIVE_NAME = "cloud camera"
        /** A running session is joined only while its pictures still come (a stalled one is started over). */
        const val REUSE_IF_PICTURE_WITHIN_MS = 4_000L
        const val READY_REPORT_AGE_MS = 60_000L
        const val PRINTER_LIST_EVERY_TICKS = 10 // every five minutes
        /** A printer listed online but silent this long gets the list asked for every minute. */
        const val QUIET_LIST_MS = 90_000L
        const val STALE_REPORT_MS = 120_000L // well inside CloudTransport.LIVE_REPORT_MS
        const val RESEND_AFTER_MS = 3_500L

        /**
         * The local session: how long it may take to open, how long a command waits for its answer there
         * before going through the cloud, how long a printer then stays on the cloud, and after how many
         * failures the app stops trying for this run.
         */
        const val LOCAL_CONNECT_WAIT_MS = 10_000L
        const val LOCAL_ANSWER_MS = 1_500L
        const val LOCAL_RETRY_AFTER_MS = 5 * 60_000L
        const val LOCAL_GIVE_UP_FAILURES = 2
        const val MAX_COMMAND_TRIES = 2

        /**
         * After this, a command is not sent again. Well inside SignedControlRouter's wait (15 s), so the
         * chain (local, then the cloud twice) always finishes while the app still listens, and no resend
         * goes out after the app has moved on.
         */
        const val COMMAND_DEADLINE_MS = 11_000L
        const val QUIET_BEFORE_COMMAND_MS = 30_000L
        const val MAX_RESTARTS = 3
        const val KEY_HIDDEN = "hidden_serials"
        const val KEY_CLIENT_ID = "camera_client_id"
        const val KEY_CAMERA_REFUSED_AT = "camera_refused_at"
        // "_2": refusals of the first Bambu Studio header set (an old version, 01.10.01.50) no longer count.
        const val KEY_CAMERA_STUDIO_REFUSED_AT = "camera_studio_refused_at_2"
        const val MSG_REFUSED_HONEST =
            "Bambu doesn't share this camera. Try Camera away from home in Settings."
        const val MSG_REMOTE_BUSY =
            "Camera busy with another viewer. Retrying…"
        const val MSG_REFUSED_AS_STUDIO =
            "Bambu refused the camera. It may no longer allow this."
        /** A refusal is believed this long: a burst of viewers asks once; a tap on Try again always asks. */
        const val CAMERA_REFUSAL_MEMORY_MS = 10 * 60 * 1000L
        const val HTTP_FORBIDDEN = 403
        const val KEY_AVATAR_URL = "avatar_url"
        const val MAX_AVATAR_BYTES = 2 * 1024 * 1024
    }
}

/**
 * The wait before a fresh plugin asks for the camera again, after refusals in a row. None after the first
 * (a fresh plugin is often accepted at once, e.g. after a network change); 90 s after the second (another
 * viewer that just left frees the printer by then); 10 minutes from the third. Measured: once
 * Bambu holds back, asks 1 to 2 minutes apart and one after 6.5 quiet minutes were all refused, one after
 * 8.7 quiet minutes was accepted, so asking sooner only spends asks (and may keep the hold going).
 */
internal fun cameraRestartGapMs(refusalsInRow: Int): Long = when {
    refusalsInRow <= 1 -> 0L
    refusalsInRow == 2 -> 90_000L
    else -> 10 * 60_000L
}

/** A wait in words: "40 s" under a minute and a half, "7 min" above. */
internal fun waitWords(ms: Long): String {
    val seconds = (ms.coerceAtLeast(0L) + 999) / 1000
    return if (seconds < 90) "$seconds s" else "${(seconds + 30) / 60} min"
}
