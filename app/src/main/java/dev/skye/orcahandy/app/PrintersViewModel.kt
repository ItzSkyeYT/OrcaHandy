package dev.skye.orcahandy.app

import android.webkit.CookieManager
import android.webkit.WebStorage
import android.graphics.Bitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.skye.orcahandy.app.cloud.BambuCloud
import dev.skye.orcahandy.core.cloud.CloudTransport
import dev.skye.orcahandy.core.lan.BambuModels
import dev.skye.orcahandy.app.ui.CameraSource
import dev.skye.orcahandy.app.ui.isOrcaHandyCam
import dev.skye.orcahandy.core.camera.CustomCamera
import dev.skye.orcahandy.app.media.MediaSaver
import java.io.File
import dev.skye.orcahandy.core.cloud.CloudPrinter
import dev.skye.orcahandy.core.Axis
import dev.skye.orcahandy.core.CommandQueue
import dev.skye.orcahandy.core.MotionQueue
import dev.skye.orcahandy.core.wantedValue
import dev.skye.orcahandy.core.isMotion
import dev.skye.orcahandy.core.reported
import dev.skye.orcahandy.core.CommandResult
import dev.skye.orcahandy.core.ConnectionState
import dev.skye.orcahandy.core.GatewayException
import dev.skye.orcahandy.core.PrintRequest
import dev.skye.orcahandy.core.log.LogWords
import dev.skye.orcahandy.core.log.OrcaLog
import dev.skye.orcahandy.core.log.Redact
import dev.skye.orcahandy.core.log.logFailure
import dev.skye.orcahandy.core.PrinterCommand
import dev.skye.orcahandy.core.FilamentCommand
import dev.skye.orcahandy.core.FilamentSlot
import dev.skye.orcahandy.app.ui.filamentSuccessText
import dev.skye.orcahandy.core.PrinterId
import dev.skye.orcahandy.core.SlotRef
import dev.skye.orcahandy.core.PrinterState
import dev.skye.orcahandy.core.PrinterRepositoryState
import dev.skye.orcahandy.core.lan.LanPrinterConfig
import dev.skye.orcahandy.core.lan.LanPrinterForm
import dev.skye.orcahandy.core.lan.LanPrinterProbe
import dev.skye.orcahandy.core.lan.PrinterTls
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The add/edit-printer screen's state. */
data class SetupState(
    /** Null when adding a new printer. */
    val editingId: String?,
    val form: LanPrinterForm,
    val problems: LanPrinterForm.Problems = LanPrinterForm.Problems(),
    val phase: SetupPhase = SetupPhase.Editing,
    /** The saved pin; cleared when the user chooses to trust a changed certificate. */
    val pinnedSha256: String? = null,
)

sealed interface SetupPhase {
    data object Editing : SetupPhase
    data object Connecting : SetupPhase
    data class Found(val result: LanPrinterProbe.Result) : SetupPhase
    data class Failed(val message: String, val identityChanged: Boolean) : SetupPhase
}

/**
 * Screen-facing state holder. It talks to [PrinterRepository] for printers and
 * to [AppContainer] for setup; it never knows how a printer is reached.
 */
class PrintersViewModel(private val container: AppContainer) : ViewModel() {
    private val repository = container.repository

    val state: StateFlow<PrinterRepositoryState> = callbackFlow {
        val subscription = repository.observe { trySend(it) }
        awaitClose { subscription.close() }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), repository.snapshot())

    /** Wall clock for "updated 3 s ago" and staleness, ticking once a second while visible. */
    val now: StateFlow<Long> = flow {
        while (true) {
            emit(System.currentTimeMillis())
            delay(1_000)
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), System.currentTimeMillis())


    val cameraSettings: StateFlow<CameraSettings> = container.settings.cameraSettings

    fun updateCameraSettings(change: (CameraSettings) -> CameraSettings) = container.settings.updateCamera(change)

    val appearanceSettings: StateFlow<AppearanceSettings> = container.settings.appearanceSettings

    fun updateAppearance(change: (AppearanceSettings) -> AppearanceSettings) = container.settings.updateAppearance(change)

    /** Saves the picture on screen; says where it went. */
    fun saveSnapshot(printerName: String, picture: Bitmap, done: (String) -> Unit = {}) {
        viewModelScope.launch {
            val saved = withContext(Dispatchers.IO) {
                runCatching {
                    container.media.save(container.media.fileName(printerName, MediaSaver.Kind.PICTURE), MediaSaver.Kind.PICTURE) { out ->
                        picture.compress(Bitmap.CompressFormat.JPEG, 92, out)
                    }
                }.logFailure("OrcaCamera", "saving a snapshot").isSuccess
            }
            val words = if (saved) "Snapshot saved" else "Couldn't save the snapshot"
            done(words)
            messageChannel.send(words)
        }
    }

    /** A fresh file for a clip, in the app's own cache until it is saved. */
    fun newClipFile(): File = File(container.clipsDir, "clip-${System.currentTimeMillis()}.mp4")

    /** Moves a finished clip to the gallery or the picked folder. */
    fun saveClip(printerName: String, file: File, done: (String) -> Unit = {}) {
        viewModelScope.launch {
            val saved = withContext(Dispatchers.IO) {
                runCatching {
                    container.media.saveFile(container.media.fileName(printerName, MediaSaver.Kind.VIDEO, "clip"), MediaSaver.Kind.VIDEO, file)
                }.logFailure("OrcaCamera", "saving a clip").isSuccess.also { file.delete() }
            }
            val words = if (saved) "Clip saved" else "Couldn't save the clip"
            done(words)
            messageChannel.send(words)
        }
    }

    /** The Bambu account: signed in or not, and what it is doing. */
    val cloud: StateFlow<BambuCloud.Account> = container.cloud.account

    /** Ids of printers added on this phone by IP address. */
    val lanPrinterIds: StateFlow<Set<String>> = container.lanPrinters
        .map { list -> list.map { it.id }.toSet() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, container.lanPrinters.value.map { it.id }.toSet())

    private val wanted = MutableStateFlow<Map<PrinterId, Map<String, Int>>>(emptyMap())

    /**
     * Settings just changed (printer -> setting key -> value), shown at once
     * until the printer reports them, refuses, or [SETTING_PATIENCE_MS] passes.
     * See core's PendingSettings.
     */
    val wantedSettings: StateFlow<Map<PrinterId, Map<String, Int>>> = wanted.asStateFlow()

    /** Setting commands go out one at a time per printer; a newer change replaces one still waiting. */
    private val commandQueue = CommandQueue(
        viewModelScope,
        send = { repository.send(it) },
        // A change made while the printer is away waits up to 10 s for it to connect.
        isReady = { id -> repository.snapshot().statuses[id]?.connection == ConnectionState.CONNECTED },
        holdMs = SETTING_HOLD_MS,
    )

    /**
     * Moves, homing and the extruder: one at a time per printer, never resent, three
     * waiting at most, and never waiting for a printer that isn't connected.
     */
    private val motionQueue = MotionQueue(
        viewModelScope,
        send = { repository.send(it) },
        isReady = { id -> repository.snapshot().statuses[id]?.connection == ConnectionState.CONNECTED },
    )

    /** The printer page's own pull-to-refresh. */
    private val printerRefreshingFlow = MutableStateFlow(false)
    val printerRefreshing: StateFlow<Boolean> = printerRefreshingFlow.asStateFlow()

    private val busyPrinters = MutableStateFlow<Set<PrinterId>>(emptySet())

    /** Printers with a command in flight; their controls are disabled meanwhile. */
    val busy: StateFlow<Set<PrinterId>> = busyPrinters.asStateFlow()

    private val refreshingFlow = MutableStateFlow(false)
    val refreshing: StateFlow<Boolean> = refreshingFlow.asStateFlow()

    private val messageChannel = Channel<String>(Channel.BUFFERED)

    /** One-off user-facing results ("Paused", "Printer is busy.") for a snackbar. */
    val messages: Flow<String> = messageChannel.receiveAsFlow()

    /** A message that opens [printerId]'s page when tapped ("Print started" leads to the printer). */
    data class PrinterMessage(val text: String, val printerId: PrinterId)

    private val printerMessageChannel = Channel<PrinterMessage>(Channel.BUFFERED)
    val printerMessages: Flow<PrinterMessage> = printerMessageChannel.receiveAsFlow()

    /** A message with an Undo button, for a change just made (hide, remove or delete). */
    data class UndoMessage(val text: String, val undo: () -> Unit)

    private val undoChannel = Channel<UndoMessage>(Channel.BUFFERED)
    val undoMessages: Flow<UndoMessage> = undoChannel.receiveAsFlow()

    private val setupFlow = MutableStateFlow<SetupState?>(null)
    val setup: StateFlow<SetupState?> = setupFlow.asStateFlow()
    private var probeJob: Job? = null

    init {
        // The first load is quiet; only a refresh the user asked for shows the spinner.
        viewModelScope.launch { repository.refresh() }
        // Once the printer says what was asked for, its own report takes over again.
        viewModelScope.launch {
            state.collect { now ->
                wanted.update { all ->
                    all.mapValues { (id, settings) ->
                        val status = now.statuses[id] ?: return@mapValues settings
                        settings.filterNot { (key, value) -> status.reported(key) == value }
                    }.filterValues { it.isNotEmpty() }
                }
            }
        }
    }

    /** Switches the chamber light; the button flips at once and flips back only if the printer refuses. */
    fun setLight(printerId: PrinterId, on: Boolean) = change(PrinterCommand.SetLight(printerId, on))

    /** The printer's own video of each print (it can fill the printer's drive); the switch flips at once. */
    fun setVideoRecording(printerId: PrinterId, on: Boolean) = change(PrinterCommand.SetVideoRecording(printerId, on))

    /** Sets a fan; the tile shows the new speed at once. */
    fun setFan(printerId: PrinterId, fanId: Int, percent: Int) = change(PrinterCommand.SetFan(printerId, fanId, percent))

    /** The air duct's mode (0 cooling, 1 heating), by hand while the printer isn't printing. */
    fun setAirduct(printerId: PrinterId, mode: Int) = change(PrinterCommand.SetAirduct(printerId, mode))

    /**
     * A setting change (fan, light, heater, speed): shown at once, queued, and
     * never locking the page. Nothing is said when it works (the tile already
     * shows it); a refusal puts the old value back and says why.
     */
    private fun change(command: PrinterCommand) {
        val key = CommandQueue.keyOf(command) ?: return send(command)
        val value = command.wantedValue() ?: return send(command)
        val printerId = command.printerId
        wanted.update { it + (printerId to (it[printerId].orEmpty() + (key to value))) }
        commandQueue.submit(command) { outcome ->
            if (outcome == CommandQueue.Outcome.Expired) {
                OrcaLog.w(LogWords.PRINTER, "${command::class.simpleName}: the printer didn't connect in time, not sent")
                forget(printerId, key, value)
                val name = repository.snapshot().printers[printerId]?.name ?: "The printer"
                messageChannel.trySend("$name didn't connect. Not sent.")
                return@submit
            }
            val result = (outcome as? CommandQueue.Outcome.Done)?.result ?: return@submit // replaced by a newer change
            if (!result.accepted) {
                OrcaLog.w(LogWords.PRINTER, "${command::class.simpleName} refused: ${result.message ?: "no reason given"}")
                forget(printerId, key, value)
                messageChannel.trySend(result.message ?: "The printer didn't take that.")
            } else {
                viewModelScope.launch {
                    delay(SETTING_PATIENCE_MS)
                    forget(printerId, key, value)
                }
            }
        }
    }

    private fun forget(printerId: PrinterId, key: String, value: Int) = wanted.update { all ->
        val mine = all[printerId] ?: return@update all
        if (mine[key] != value) return@update all
        val rest = mine - key
        if (rest.isEmpty()) all - printerId else all + (printerId to rest)
    }

    /** The printer list's pull-to-refresh: reconnect what can be, ask for fresh reports, reload the list. */
    fun refresh() {
        viewModelScope.launch {
            refreshingFlow.value = true
            val started = System.currentTimeMillis()
            try {
                container.refreshConnections()
                repository.refresh()
            } finally {
                // Long enough for the spinner to read as "done", not as a flicker.
                delay((MIN_REFRESH_MS - (System.currentTimeMillis() - started)).coerceAtLeast(0))
                refreshingFlow.value = false
            }
        }
    }

    /** The printer page's pull-to-refresh: the same, plus its files. */
    fun refreshPrinter(printerId: PrinterId) {
        viewModelScope.launch {
            printerRefreshingFlow.value = true
            val started = System.currentTimeMillis()
            try {
                container.refreshConnections()
                repository.refresh()
                repository.refreshFiles(printerId)
            } finally {
                delay((MIN_REFRESH_MS - (System.currentTimeMillis() - started)).coerceAtLeast(0))
                printerRefreshingFlow.value = false
            }
        }
    }

    private val filesLoadedAt = HashMap<PrinterId, Long>()

    /**
     * The printer's files. Opening the page (or turning the phone) reuses a list under 30 s old: each load
     * is a new session on the printer's file service. [force] (Reload) always asks.
     */
    private val _filesReading = MutableStateFlow<Set<PrinterId>>(emptySet())

    /** The printers whose storage is being read now. */
    val filesReading: StateFlow<Set<PrinterId>> = _filesReading.asStateFlow()

    /** [say]: the user asked, so a failure is said too (the list from before stays on the page either way). */
    fun loadFiles(printerId: PrinterId, force: Boolean = false, say: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - (filesLoadedAt[printerId] ?: 0L) < FILES_FRESH_MS) return
        // One list at a time: a printer busy sending a file answers the next when it can.
        if (printerId in _filesReading.value) return
        _filesReading.update { it + printerId }
        filesLoadedAt[printerId] = now
        viewModelScope.launch {
            try {
                repository.refreshFiles(printerId)
                if (say) repository.snapshot().fileProblems[printerId]?.takeIf { it.isNotBlank() }?.let(::showMessage)
            } finally {
                _filesReading.update { it - printerId }
            }
        }
    }

    /** Print actions (pause, resume, stop) mark the printer busy until it answers; settings go through [change]. */
    fun send(command: PrinterCommand) {
        OrcaLog.i(
            LogWords.PRINTER,
            "command asked on ${repository.snapshot().printers[command.printerId]?.name?.trim() ?: "printer"}: " +
                command.toString().replace(Regex("""printerId=PrinterId\(value=[^)]*\),? ?"""), ""),
        )
        if (CommandQueue.keyOf(command) != null) return change(command)
        if (command.isMotion) {
            motion(listOf(command))
            return
        }
        val printControl = command is PrinterCommand.Pause || command is PrinterCommand.Resume || command is PrinterCommand.Stop
        runCommand(command.printerId, successText(command), printControl) {
            repository.send(command).also { result ->
                // A refused pause: the printer pausing by itself next is news again (issue #21).
                if (command is PrinterCommand.Pause && !result.accepted) LocalPauses.clear(command.printerId.value)
            }
        }
    }

    /**
     * Moves the head or the bed by [millimetres] (±1, ±10, or ±50 as five 10 mm moves). False when the
     * tap was turned away (too many waiting, or the printer isn't connected), for a buzz.
     */
    fun move(printerId: PrinterId, axis: Axis, millimetres: Int): Boolean =
        motion(MotionQueue.moveSteps(printerId, axis, millimetres))

    /** Homes every axis. False when the tap was turned away. */
    fun home(printerId: PrinterId): Boolean = motion(listOf(PrinterCommand.Home(printerId)))

    /** Pushes (positive) or pulls (negative) 10 mm of filament. False when the tap was turned away. */
    fun extrude(printerId: PrinterId, millimetres: Int): Boolean = motion(listOf(PrinterCommand.Extrude(printerId, millimetres)))

    /**
     * The printer's calibrations (issue #11). Unlike a move, it says so when it started: the printer then
     * works on its own for a while. False when the tap was turned away.
     */
    fun calibrate(printerId: PrinterId, bedLeveling: Boolean, vibration: Boolean, motorNoise: Boolean): Boolean =
        motion(listOf(PrinterCommand.Calibrate(printerId, bedLeveling, vibration, motorNoise)), done = "Calibration started")

    /** Nothing is said when a move works (the camera shows it) unless [done] says it; a note when it didn't, or wasn't confirmed. */
    private fun motion(steps: List<PrinterCommand>, done: String? = null): Boolean {
        val printerId = steps.first().printerId
        return motionQueue.submit(steps) { outcome ->
            if (outcome == MotionQueue.Outcome.Done && done != null) {
                messageChannel.trySend(done)
                return@submit
            }
            if (outcome != MotionQueue.Outcome.Done && outcome != MotionQueue.Outcome.Ignored) {
                OrcaLog.w(LogWords.PRINTER, "motion ${steps.joinToString { it::class.simpleName.orEmpty() }}: $outcome")
            }
            when (outcome) {
                is MotionQueue.Outcome.Stopped -> messageChannel.trySend(outcome.message)
                MotionQueue.Outcome.NotConnected -> {
                    val name = repository.snapshot().printers[printerId]?.name ?: "The printer"
                    messageChannel.trySend("$name isn't connected.")
                }
                // Done: the camera shows it. Ignored: the button buzzes. Dropped: the tap before said why.
                MotionQueue.Outcome.Done, MotionQueue.Outcome.Ignored, MotionQueue.Outcome.Dropped -> Unit
            }
        }
    }

    /**
     * A print waiting for the user's yes to starting prints from the phone at all (still experimental): asked right there,
     * with one tap to turn it on and print, instead of a message pointing to Settings.
     */
    private val _printStartAsk = MutableStateFlow<Pair<PrintRequest, Map<SlotRef, Double>>?>(null)
    val printStartAsk: StateFlow<Pair<PrintRequest, Map<SlotRef, Double>>?> = _printStartAsk

    fun answerPrintStart(yes: Boolean) {
        val (request, grams) = _printStartAsk.value ?: return
        _printStartAsk.value = null
        OrcaLog.i(LogWords.PRINT, "start prints from this phone: ${if (yes) "turned on by the user, printing" else "not now, nothing sent"}")
        if (!yes) return
        container.settings.setExperimentalPrintStart(true)
        startPrint(request, grams)
    }

    /** [gramsPerSpool]: what the print takes from each spool, from its file (#13), handed to the grams-left estimate once it starts. */
    fun startPrint(request: PrintRequest, gramsPerSpool: Map<SlotRef, Double> = emptyMap()) {
        // Every start, whichever way it goes, in OrcaHandy's log as it leaves the screen (a start the printer refused
        // with "Failed to get AMS mapping table" had left no trace of what was sent).
        val snapshot = repository.snapshot()
        val printer = snapshot.printers[request.printerId]
        val status = snapshot.statuses[request.printerId]
        val who = "${printer?.name?.trim() ?: "printer"} ${Redact.serial(container.serialOf(request.printerId.value))} " +
            "(${printer?.model ?: "model ?"}, firmware ${printer?.firmware ?: "?"}, ${status?.connection?.name ?: "?"}" +
            (if (status?.viaCloud == true) " via Bambu Cloud" else "") + ", " +
            (if (container.lanPrinter(request.printerId.value) != null) "added on this network" else "on the Bambu account") + ")"
        OrcaLog.i(LogWords.PRINT, "start asked on $who, printer ${status?.state?.name ?: "?"}: ${LogWords.request(request)}")
        if (gramsPerSpool.isNotEmpty()) OrcaLog.i(LogWords.PRINT, "grams per spool: " + gramsPerSpool.entries.joinToString { (slot, g) -> "${dev.skye.orcahandy.core.FilamentIds.slotName(slot)} ${"%.1f".format(java.util.Locale.ROOT, g)} g" })
        status?.filament?.let { OrcaLog.i(LogWords.PRINT, "AMS at the start: ${LogWords.filament(it)}") }
        // Experimental until tried on a real printer: only with the switch in Settings > Printers, asked for here.
        val fromPhone = request.file.source == dev.skye.orcahandy.core.JobSource.PHONE
        if ((request.file.source == dev.skye.orcahandy.core.JobSource.PRINTER_STORAGE || fromPhone) && !container.settings.experimentalPrintStart.value) {
            OrcaLog.i(LogWords.PRINT, "start held: \"Start prints from this phone\" is off, asking first")
            _printStartAsk.value = request to gramsPerSpool
            return
        }
        // The AMS with no map: the printer stops on "Failed to get AMS mapping table" (07FF_7000_0002_0008). Not sent.
        val hasAms = status?.filament?.units?.isNotEmpty() == true
        if (request.useAms && hasAms && request.mapping?.picks.isNullOrEmpty()) {
            OrcaLog.w(LogWords.PRINT, "start not sent: the AMS with no map")
            return showMessage("Couldn't read its colours. Not sent.")
        }
        printStartProblem(request)?.let {
            OrcaLog.w(LogWords.PRINT, "start not sent: $it")
            return showMessage(it)
        }
        runCatching { dev.skye.orcahandy.core.PrintStarts.listener?.invoke(request) }.logFailure(LogWords.PRINT, "telling For you about the print")
        startPending[request.printerId] = System.currentTimeMillis()
        viewModelScope.launch {
            busyPrinters.update { it + request.printerId }
            val began = System.currentTimeMillis()
            val result = try {
                repository.submitPrint(request)
            } catch (e: Exception) {
                OrcaLog.failed(LogWords.PRINT, "start on $who", e, OrcaLog.Level.ERROR)
                throw e
            } finally {
                busyPrinters.update { it - request.printerId }
            }
            val words = "accepted=${result.accepted}, confirmed=${result.confirmed}, message \"${result.message ?: ""}\", " +
                "operation ${result.operationId ?: "-"}, ${System.currentTimeMillis() - began} ms"
            if (result.accepted) OrcaLog.i(LogWords.PRINT, "start result on $who: $words") else OrcaLog.w(LogWords.PRINT, "start refused on $who: $words")
            // Refused: nothing went out, so another try is fine at once. Unless the refusal is that the link
            // dropped after the start went out: that one may have started.
            if (!result.accepted && result.message != dev.skye.orcahandy.core.START_MAYBE_SENT) startPending.remove(request.printerId)
            if (result.accepted && gramsPerSpool.isNotEmpty()) {
                // A file sent from the phone: its use by layer comes from this copy, not from the printer's.
                val local = if (fromPhone) java.io.File(request.file.id).takeIf { it.isFile } else null
                val slots = request.mapping?.flatSlots()
                container.spools.expect(
                    request.printerId.value, gramsPerSpool,
                    if (local != null && slots != null) dev.skye.orcahandy.app.filament.SpoolStore.LocalGcode(local, request.plate, slots) else null,
                )
            }
            val said = when {
                result.accepted && result.message?.startsWith(NOT_CONFIRMED_PREFIX) == true -> result.message.orEmpty()
                result.accepted && result.message == SENT_UNCONFIRMED -> "Print start sent, no reply yet"
                result.accepted -> "Print started"
                else -> result.message ?: "The printer said no to that."
            }
            // A start that went out: a tap on it opens the printer's page.
            if (result.accepted) printerMessageChannel.send(PrinterMessage(said, request.printerId)) else messageChannel.send(said)
        }
    }

    /** Starts sent and not yet seen printing: app-wide, so a new screen (the notification's Start next) sees them too. */
    private val startPending get() = PrintStarts.pending

    /**
     * Why [request] mustn't go out now, or null. The printer must be idle, finished or failed by its last
     * report (a notification's old Start next can come mid-print), no start may be on its way (the printer
     * reports "finished" for a while after one), and the file's name must be unique on the printer (the
     * start names the file, not the storage it's on).
     */
    private fun printStartProblem(request: PrintRequest): String? {
        val state = repository.snapshot()
        val status = state.statuses[request.printerId]
        val name = state.printers[request.printerId]?.name ?: "The printer"
        val running = status?.state == PrinterState.PREPARING || status?.state == PrinterState.PRINTING || status?.state == PrinterState.PAUSED
        if (running) startPending.remove(request.printerId)
        if (status == null || status.state !in setOf(PrinterState.IDLE, PrinterState.FINISHED, PrinterState.FAILED)) {
            return "$name is busy. Try when it's idle."
        }
        val sentAt = startPending[request.printerId]
        if (sentAt != null && System.currentTimeMillis() - sentAt < START_PENDING_MS) {
            return "Already starting on $name. Wait a minute."
        }
        if (request.file.source == dev.skye.orcahandy.core.JobSource.PRINTER_STORAGE) {
            val sameName = state.files[request.printerId].orEmpty().count { it.source == request.file.source && it.name == request.file.name }
            if (sameName > 1) return "$sameName files called ${request.file.name} on $name. Start it on the printer."
        }
        return null
    }

    fun dismissError() = repository.clearError()

    /** A third-party spool's net weight, for OrcaHandy's grams estimate (kept on the phone). */
    fun setSpoolWeight(printerId: PrinterId, slot: FilamentSlot, grams: Int) = container.spools.setNetGrams(printerId.value, slot, grams)

    fun showMessage(message: String) {
        messageChannel.trySend(message)
    }


    // ---------------------------------------------------------------- Bambu account

    fun isCloudPrinter(id: String): Boolean = container.isCloudPrinter(id)

    /** True when signing in will not need the plugin download first. */
    fun cloudPluginDownloaded(): Boolean = container.cloud.pluginDownloaded()

    fun signIn() = container.cloud.signIn()

    fun cancelSignIn() = container.cloud.cancelSignIn()

    fun retryCloud() = container.cloud.retry()

    fun signOut() {
        container.cloud.signOut()
        // Bambu's page keeps its own login in the WebView; signing out here signs out there too.
        CookieManager.getInstance().removeAllCookies(null)
        WebStorage.getInstance().deleteAllData()
        messageChannel.trySend("Signed out of Bambu Cloud")
    }

    fun attachSignInPage(page: BambuCloud.Page?) = container.cloud.attachPage(page)

    // ---------------------------------------------------------------- your printers

    /** Renames a printer: on this phone for one added by IP, on the Bambu account for an account printer. */
    fun renamePrinter(printerId: String, name: String) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        container.lanPrinter(printerId)?.let { config ->
            container.savePrinter(config.copy(name = trimmed))
            viewModelScope.launch { repository.refresh() }
            messageChannel.trySend("Renamed to $trimmed")
            return
        }
        container.renameCloudPrinter(printerId, trimmed) { ok, message ->
            messageChannel.trySend(message)
            if (ok) viewModelScope.launch { repository.refresh() }
        }
    }

    /** Hides an account printer on this phone (it stays on the account and in Bambu Handy). */
    fun hidePrinter(printerId: String) {
        val name = state.value.printers[PrinterId(printerId)]?.name?.trim()?.ifEmpty { null } ?: "Printer"
        val serial = dev.skye.orcahandy.core.cloud.CloudTransport.serialOf(printerId)
        container.hideCloudPrinter(printerId)
        if (serial == null) return
        undoChannel.trySend(
            UndoMessage("$name hidden") {
                container.showCloudPrinter(serial)
                viewModelScope.launch { repository.refresh() }
            },
        )
    }

    fun showHiddenPrinter(serial: String) = container.showCloudPrinter(serial)

    fun hiddenPrinters(): List<CloudPrinter> = container.cloud.hiddenPrinters()

    /** The address and serial a printer's settings screen shows (never the access code). */
    fun connectionInfo(printerId: String): Pair<String?, String?> =
        container.lanPrinter(printerId)?.let { it.host to it.serial }
            ?: container.cloudPrinterIdentity(printerId)?.let { null to it.second }
            ?: (null to null)

    /** Starts adding an account printer by IP address, with its name and serial filled in. */
    fun connectLocally(printerId: String) {
        val (name, serial) = container.cloudPrinterIdentity(printerId) ?: return
        probeJob?.cancel()
        setupFlow.value = SetupState(editingId = null, form = LanPrinterForm(name = name, host = "", serial = serial, accessCode = ""))
    }

    /**
     * Where the printer's live picture comes from: straight over the local
     * network for a printer added by IP address, otherwise through Bambu Cloud.
     * Returns the source, or null and why not.
     */
    fun cameraSource(printerId: String, firmware: String?, viaCloud: Boolean = false): Pair<CameraSource?, String?> {
        val config = container.lanPrinter(printerId)
        // Away from home the printer is reached through Bambu Cloud. Its camera there needs the opt-in
        // (Bambu only hands it to its own apps); without it, say how to get it.
        if (config != null && viaCloud) {
            val serial = config.serial.uppercase()
            val cloudWhy = if (!container.cloud.cameraAsBambuStudio) {
                "Away from home? Turn on Camera away from home in Settings."
            } else {
                container.cloud.cameraUnavailableReason(serial)
            }
            val cloud = if (cloudWhy == null) CameraSource.Cloud(serial, firmware, container.cloud) else null
            // First through an OrcaHandy Cam at home, which reads the printer's camera there; Bambu Cloud only
            // when the Cam can't (PrinterRelayView switches by itself).
            relayCam(printerId)?.let { cam -> return CameraSource.Relay(config, cam, cloud) to null }
            return if (cloud != null) cloud to null else null to cloudWhy
        }
        // A printer added by IP address always uses its own camera on the local network. The camera has
        // its own connection and reconnects by itself (keeping the last picture meanwhile), so a blip in
        // the printer's status link must not swap the source and restart it: that made it look unreliable.
        if (config != null) {
            return if (BambuModels.usesJpegCamera(config.serial)) {
                null to "This model's camera isn't supported yet."
            } else {
                CameraSource.Local(config) to null
            }
        }
        val serial = CloudTransport.serialOf(printerId) ?: return null to null
        val why = container.cloud.cameraUnavailableReason(serial)
        return if (why == null) CameraSource.Cloud(serial, firmware, container.cloud) to null else null to why
    }

    /**
     * The OrcaHandy Cam that relays [printerId]'s camera away from home, or null: the one watching this
     * printer first, then one whose full pairing code was kept (its own relays and TURN), then the first.
     */
    /** The OrcaHandy Cam watching [printerId], if any: when it answers at home, the phone is at home. */
    fun homeCam(printerId: String): CustomCamera? = relayCam(printerId)

    private fun relayCam(printerId: String): CustomCamera? {
        val cams = container.cameraStore.config.value.cameras.filter { it.isOrcaHandyCam && it.password.isNotEmpty() }
        return cams.firstOrNull { it.printerId == printerId } ?: cams.firstOrNull { it.pairing.isNotEmpty() } ?: cams.firstOrNull()
    }

    fun onSignInPageMessage(message: String) = container.cloud.onPageMessage(message)

    // ---------------------------------------------------------------- printer setup

    /** Opens the setup screen, empty for a new printer or filled in for [printerId]. */
    fun beginSetup(printerId: String?) {
        probeJob?.cancel()
        val existing = printerId?.let(container::lanPrinter)
        setupFlow.value = if (existing == null) {
            SetupState(editingId = null, form = LanPrinterForm(name = "", host = "", serial = "", accessCode = ""))
        } else {
            SetupState(
                editingId = existing.id,
                form = LanPrinterForm(existing.name, existing.host, existing.serial, existing.accessCode),
                pinnedSha256 = existing.certificateSha256,
            )
        }
    }

    fun updateForm(form: LanPrinterForm) {
        setupFlow.update { current ->
            current?.copy(
                form = form,
                // Fix a field and its complaint goes away; a found printer must be found again after edits.
                problems = if (current.problems.isEmpty) current.problems else form.problems(),
                phase = if (current.phase is SetupPhase.Connecting) current.phase else SetupPhase.Editing,
            )
        }
    }

    /** Checks the form, then makes one real connection to the printer. */
    fun connect() {
        val current = setupFlow.value ?: return
        val problems = current.form.problems()
        if (!problems.isEmpty) {
            setupFlow.value = current.copy(problems = problems, phase = SetupPhase.Editing)
            return
        }
        // Address or serial changed: this may be another printer, so start trust afresh.
        val existing = current.editingId?.let(container::lanPrinter)
        val form = current.form.normalized()
        val samePrinter = existing != null && existing.host == form.host && existing.serial == form.serial
        val pin = if (samePrinter) current.pinnedSha256 else null
        setupFlow.value = current.copy(problems = problems, phase = SetupPhase.Connecting)
        probeJob?.cancel()
        probeJob = viewModelScope.launch {
            val phase = withContext(Dispatchers.IO) {
                try {
                    SetupPhase.Found(LanPrinterProbe.probe(form, pinnedSha256 = pin))
                } catch (failure: GatewayException) {
                    OrcaLog.w(LogWords.PRINTER, "setup: the printer at ${form.host} refused: ${failure.message}")
                    SetupPhase.Failed(failure.message.orEmpty(), failure.message.orEmpty().startsWith(PrinterTls.IDENTITY_CHANGED))
                } catch (failure: Exception) {
                    OrcaLog.failed(LogWords.PRINTER, "setup: connecting to the printer at ${form.host}", failure)
                    SetupPhase.Failed("Could not connect to the printer.", identityChanged = false)
                }
            }
            setupFlow.update { it?.copy(phase = phase) }
        }
    }

    /** After an identity change the user may decide the printer is legitimately different (new board, reset). */
    fun trustNewCertificate() {
        setupFlow.update { it?.copy(pinnedSha256 = null, phase = SetupPhase.Editing) }
        connect()
    }

    /** Saves the printer that [connect] found, with its certificate pinned. */
    fun saveFoundPrinter(): Boolean {
        val current = setupFlow.value ?: return false
        val found = (current.phase as? SetupPhase.Found)?.result ?: return false
        val form = current.form.normalized()
        val config = LanPrinterConfig(
            id = current.editingId ?: "lan-" + UUID.randomUUID(),
            name = form.name.ifBlank { found.model?.removePrefix("Bambu Lab ")?.let { "My $it" } ?: "My printer" },
            host = form.host,
            serial = form.serial,
            accessCode = form.accessCode,
            certificateSha256 = found.certificateSha256,
        )
        container.savePrinter(config)
        setupFlow.value = null
        viewModelScope.launch { repository.refresh() }
        messageChannel.trySend(if (current.editingId == null) "${config.name} added" else "${config.name} updated")
        return true
    }

    fun cancelSetup() {
        probeJob?.cancel()
        setupFlow.value = null
    }

    /** Forgets a printer on this phone. The printer itself is not changed. */
    fun removePrinter(printerId: String) {
        val config = container.lanPrinter(printerId)
        val name = config?.name?.trim()?.ifEmpty { null } ?: "Printer"
        // Undo puts back the printer (its access code included) and its cameras; its queued prints and its
        // alert setting stay gone.
        val cameras = container.cameraStore.config.value
        container.removePrinter(printerId)
        container.cameraStore.update { it.withoutPrinter(printerId) }
        viewModelScope.launch { repository.refresh() }
        if (config == null) {
            messageChannel.trySend("$name removed from this phone")
            return
        }
        undoChannel.trySend(
            UndoMessage("$name removed from this phone") {
                container.savePrinter(config)
                container.cameraStore.update { it.withPrinterRestored(printerId, before = cameras) }
                viewModelScope.launch { repository.refresh() }
            },
        )
    }

    private fun runCommand(printerId: PrinterId, success: String, printControl: Boolean = false, action: suspend () -> CommandResult) {
        viewModelScope.launch {
            busyPrinters.update { it + printerId }
            val result = try {
                action()
            } finally {
                busyPrinters.update { it - printerId }
            }
            val words = "\"$success\": accepted=${result.accepted}, confirmed=${result.confirmed}, message \"${result.message ?: ""}\""
            if (result.accepted) OrcaLog.i(LogWords.PRINTER, "command result $words") else OrcaLog.w(LogWords.PRINTER, "command refused $words")
            messageChannel.send(
                when {
                    // Sent but not confirmed: say so rather than claim it worked. A pause, resume or stop the
                    // printer did not confirm gets its own plain words, never "Paused".
                    result.accepted && result.message?.startsWith(NOT_CONFIRMED_PREFIX) == true -> result.message.orEmpty()
                    result.accepted && result.message == SENT_UNCONFIRMED && printControl -> PRINT_CONTROL_UNCONFIRMED
                    result.accepted && result.message == SENT_UNCONFIRMED -> "$success (sent, no reply yet)"
                    result.accepted -> success
                    else -> result.message ?: "The printer said no to that."
                },
            )
        }
    }

    /** What a command did, in words, for the brief note after it worked. */
    private fun successText(command: PrinterCommand): String = when (command) {
        is PrinterCommand.Pause -> "Paused"
        is PrinterCommand.Resume -> "Resumed"
        is PrinterCommand.Stop -> "Stopped"
        is PrinterCommand.SetNozzleTemperature ->
            if (command.celsius == 0) "Nozzle heater off" else "Nozzle set to ${command.celsius}°"
        is PrinterCommand.SetBedTemperature ->
            if (command.celsius == 0) "Bed heater off" else "Bed set to ${command.celsius}°"
        is PrinterCommand.SetLight -> if (command.on) "Light on" else "Light off"
        is PrinterCommand.SetVideoRecording -> if (command.on) "Recording on" else "Recording off"
        is PrinterCommand.SetFan -> repository.snapshot().let { state ->
            fanName(state.printers[command.printerId]?.model, state.statuses[command.printerId], command.fanId)
        }.let { if (command.percent == 0) "$it off" else "$it at ${command.percent} %" }
        is PrinterCommand.SetSpeed -> "Speed: ${speedName(command.level).lowercase()}"
        is PrinterCommand.SetAirduct -> "${dev.skye.orcahandy.app.airductModeName(command.mode) ?: "Mode"} mode"
        // Motion goes through move(), home() and extrude(), which say nothing when it works.
        is PrinterCommand.Motion -> "Sent"
        is FilamentCommand -> filamentSuccessText(command)
    }

    companion object {
        private const val FILES_FRESH_MS = 30_000L
        private const val START_PENDING_MS = 60_000L
        private const val SENT_UNCONFIRMED = "Sent to the printer."
        private const val NOT_CONFIRMED_PREFIX = "Sent, but the printer didn't confirm"

        /** Whatever path a pause, resume or stop took, an unconfirmed one never reads as done. */
        private const val PRINT_CONTROL_UNCONFIRMED = "Sent, but the printer didn't confirm it. Check its status."
        private const val SETTING_PATIENCE_MS = 15_000L
        private const val SETTING_HOLD_MS = 10_000L
        private const val MIN_REFRESH_MS = 900L
        // Android's ViewModelProvider factory is in PrintersViewModelFactory.kt (Android only): this file is
        // shared with iOS, which makes the view model itself.
    }
}

/** Bambu's print-speed presets, 1 to 4. */
fun speedName(level: Int): String = when (level) {
    1 -> "Silent"
    2 -> "Standard"
    3 -> "Sport"
    4 -> "Ludicrous"
    else -> "Unknown"
}
