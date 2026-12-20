@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package dev.skye.orcahandy.app.ui

import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.material3.Surface
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroup
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.geometry.Offset
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import dev.skye.orcahandy.app.speedName
import dev.skye.orcahandy.core.FanControl
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.fadeOut
import androidx.compose.animation.fadeIn
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.Animatable
import kotlinx.coroutines.delay
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowCompat
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import java.io.File
import android.graphics.Bitmap
import androidx.compose.ui.graphics.Color
import dev.skye.orcahandy.app.ui.theme.LocalStatusPalette
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.background
import androidx.compose.material3.toShape
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilledIconButton
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.clickable
import androidx.compose.foundation.border
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.skye.orcahandy.app.ui.theme.numeric
import dev.skye.orcahandy.core.Axis
import dev.skye.orcahandy.core.CloudPrintMode
import dev.skye.orcahandy.core.FilamentCommand
import dev.skye.orcahandy.core.FilamentSlot
import dev.skye.orcahandy.core.JobFile
import dev.skye.orcahandy.core.lan.BambuModels
import dev.skye.orcahandy.core.lan.LanPrinterConfig

data class DetailScreenState(
    val printer: PrinterUi,
    val files: List<JobFile>?,
    /** The page lists them itself: on iOS only, which has no Files tab. */
    val listFiles: Boolean = false,
    /** Why the files could not be listed, shown in place of the list. */
    val fileProblem: String?,
    val isBusy: Boolean,
    /** Set up on this phone (a LAN printer), so it can be edited or removed. */
    val isOnThisPhone: Boolean,
    /** Where the live picture comes from (local network or Bambu Cloud); null when there is none. */
    val cameraSource: CameraSource? = null,
    /** Why there is no live picture, when [cameraSource] is null. */
    val cameraUnavailable: String? = null,
    /** False when the camera should wait for a tap (the auto-start setting). */
    val cameraAutoStart: Boolean = true,
    /** The page is being pulled to refresh. */
    val refreshing: Boolean = false,
    /** Goes up on each pull to refresh, so a stalled or failed camera tries again at once. */
    val cameraRetryKey: Int = 0,
    /** The camera's connection, held above the layout so rotating or going fullscreen doesn't reconnect it. */
    val cameraKeeper: CameraKeeper? = null,
    /** With several cameras: the one on screen and those kept ready either side of it (issue #44). */
    val cameraKeepers: Map<CameraSource, CameraKeeper> = emptyMap(),
    /** The printer's cameras to swipe through, when it has more than its own (custom cameras, shared groups). */
    val cameraDeck: CameraDeckState? = null,
    /** The AMS and the external spool, when the printer reports them (FilamentCard). */
    val filament: FilamentUi? = null,
)

/** Typed user intents from the detail screen. The screen never builds commands itself. */
interface DetailActions {
    fun back()

    /** Pull to refresh: reconnect if needed, fresh reports, reload the files. */
    fun refresh()
    fun pause()
    fun resume()
    fun stop()
    fun setTemperature(heater: Heater, celsius: Int)
    fun startPrint(file: JobFile, mode: CloudPrintMode, consent: Boolean, useAms: Boolean = true)

    /** A file already on the printer, with the plate, spools and options the Start print screen chose. */
    fun startStoragePrint(file: JobFile, choice: StartChoice)
    fun reloadFiles()
    /** Opens the printer's own settings screen (name, connection, remove or hide). */
    fun openPrinterSettings()

    /** Starts adding this account printer by IP address (used by the camera's note). */
    fun connectLocally()
    fun setLight(on: Boolean)
    /** [fanId]: the fan's [FanUi.id]. */
    fun setFan(fanId: Int, percent: Int)
    fun setSpeed(level: Int)
    /** The air duct's mode by hand (0 cooling, 1 heating), while the printer isn't printing. */
    fun setAirduct(mode: Int) {}

    /**
     * Moves the head (X, Y) or the bed (Z) by [millimetres]: ±1, ±10, or ±50 (five 10 mm moves).
     * False when the tap was turned away (too many waiting, or not connected).
     */
    fun move(axis: Axis, millimetres: Int): Boolean

    /** Homes every axis. False when the tap was turned away. */
    fun home(): Boolean

    /** Starts the printer's own calibrations (issue #11). False when the tap was turned away. */
    fun calibrate(bedLeveling: Boolean, vibration: Boolean, motorNoise: Boolean): Boolean

    /** Pushes (positive) or pulls (negative) 10 mm of filament. False when the tap was turned away. */
    fun extrude(millimetres: Int): Boolean
    fun saveSnapshot(picture: Bitmap, done: (String) -> Unit)
    fun newClipFile(): File
    fun saveClip(file: File, done: (String) -> Unit)

    /** Load, unload, set a spool, dry, AMS settings: typed filament actions. */
    fun sendFilament(command: FilamentCommand)

    /** A third-party spool's net weight, for OrcaHandy's grams estimate. */
    fun setSpoolWeight(slot: FilamentSlot, grams: Int)
}

/** Callbacks that open this screen's own dialogs. */
private data class DialogOpeners(
    /** Opens the speed dialog for the fan with this [FanUi.id]. */
    val editFan: (Int) -> Unit,
    val editSpeed: () -> Unit,
    val openFullscreen: () -> Unit,
    /** The page's watch for the phone turned sideways over a live camera, which then goes on the whole screen. */
    val sideways: SidewaysOpener? = null,
    /** The camera is on the whole screen, so the page's own view steps aside (one viewer at a time). */
    val cameraFullscreen: Boolean,
    val confirmStop: () -> Unit,
    val editHeater: (Heater) -> Unit,
    val startPrint: (JobFile) -> Unit,
    /** Every light switch on the page: asks first when the light would go off mid-print. */
    val toggleLight: () -> Unit,
    /** Opens the Move page (head, bed, extruder). */
    val openMove: () -> Unit,
    /** Opens the calibration dialog. */
    val openCalibrate: () -> Unit,
    /** The AMS card's actions, and its "More" (the Filament page). */
    val filament: FilamentActions,
    val openFilamentPage: () -> Unit,
)

/** Per printer, the print the owner said "don't ask again" about for the light (see [lightWarningKey]). */
private val LIGHT_OFF_FINE_FOR = androidx.compose.runtime.mutableStateMapOf<String, String>()

/** A request from outside the page (the running print's notification) to open a printer's camera fullscreen. */
internal object CameraRequests {
    val open = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)

    /** Which camera to open with [open] (a motion alert's Cam), or null for the one on show. */
    val camera = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
}

@Composable
fun PrinterDetailScreen(screenState: DetailScreenState, snackbarHostState: SnackbarHostState, actions: DetailActions) {
    // The camera connections live above the layout: rotating rebuilds it, and the picture moves along.
    // With several cameras, the one the swipe settled on plays and its neighbours wait, paused.
    val activeSource = screenState.activeCameraSource
    val cameraKeepers = rememberCameraKeepers(screenState.keptCameraSources(), activeSource, screenState.cameraAutoStart)
    val state = screenState.copy(cameraKeeper = activeSource?.let { cameraKeepers[it] }, cameraKeepers = cameraKeepers)
    val printer = state.printer
    var confirmStop by rememberSaveable { mutableStateOf(false) }
    // The light during a print: asking before it goes off, and the print the owner said not to ask about again.
    var askLightOff by rememberSaveable { mutableStateOf(false) }
    // Held for the app's run, not the screen's: leaving the printer and coming back must not ask again.
    val lightOffFineFor = LIGHT_OFF_FINE_FOR[printer.id.value]
    var editing by rememberSaveable { mutableStateOf<Heater?>(null) }
    var printing by rememberSaveable { mutableStateOf<String?>(null) }
    var menuOpen by remember { mutableStateOf(false) }
    val window = rememberWindowShape()
    var fullscreen by rememberSaveable { mutableStateOf(false) }
    // Opened by turning the phone sideways: turning it back upright closes it again.
    var fullscreenByTurning by rememberSaveable { mutableStateOf(false) }
    // The running print's notification's Camera button (issue #21): straight to the fullscreen picture.
    val cameraAsked by CameraRequests.open.collectAsState()
    LaunchedEffect(cameraAsked, activeSource, state.cameraDeck?.pages?.map { it.id }) {
        if (cameraAsked != printer.id.value) return@LaunchedEffect
        val wanted = CameraRequests.camera.value
        // Opened from a notification with OrcaHandy closed, the cameras can come a moment after the page: wait
        // for them (each change restarts this), a few seconds at most, before taking the request.
        val ready = activeSource != null && (wanted == null || state.cameraDeck?.pages?.any { it.id == wanted } == true)
        if (!ready) kotlinx.coroutines.delay(3_000)
        CameraRequests.open.value = null
        CameraRequests.camera.value = null
        // A motion alert names the Cam that saw it: swipe to that one first.
        wanted?.let { id -> state.cameraDeck?.takeIf { deck -> deck.pages.any { it.id == id } }?.choose(id) }
        if (activeSource != null) {
            fullscreenByTurning = false
            fullscreen = true
        }
    }
    var fanEditing by rememberSaveable { mutableStateOf<Int?>(null) }
    var speedEditing by rememberSaveable { mutableStateOf(false) }
    // The Move page takes the screen; the camera connection above stays, so its picture carries on.
    var moving by rememberSaveable { mutableStateOf(false) }
    var calibrating by rememberSaveable { mutableStateOf(false) }
    var filamentPage by rememberSaveable { mutableStateOf(false) }
    val filamentActions = remember(actions) {
        object : FilamentActions {
            override fun send(command: FilamentCommand) = actions.sendFilament(command)
            override fun setNetGrams(slot: FilamentSlot, grams: Int) = actions.setSpoolWeight(slot, grams)
        }
    }
    // Turning the phone sideways over the live camera puts it on the whole screen, unless something else is open.
    val sideways = rememberSidewaysOpener(
        enabled = !fullscreen && !moving && !calibrating && !filamentPage && !menuOpen && !confirmStop && !askLightOff &&
            !speedEditing && editing == null && printing == null && fanEditing == null,
        onTurned = {
            fullscreenByTurning = true
            fullscreen = true
        },
    )
    // The one-column list's place, kept above the layouts: the full screen turning the page sideways and back lost it.
    val oneColumn = androidx.compose.foundation.lazy.rememberLazyListState()
    val openers = DialogOpeners(
        editFan = { fanEditing = it },
        editSpeed = { speedEditing = true },
        openFullscreen = {
            fullscreenByTurning = false
            fullscreen = true
        },
        sideways = sideways,
        cameraFullscreen = fullscreen,
        confirmStop = { confirmStop = true },
        editHeater = { editing = it },
        startPrint = { printing = it.id },
        toggleLight = {
            if (shouldWarnBeforeLightOff(printer, lightOffFineFor)) {
                askLightOff = true
            } else {
                actions.setLight(printer.lightOn != true)
            }
        },
        openMove = { moving = true },
        openCalibrate = { calibrating = true },
        filament = filamentActions,
        openFilamentPage = { filamentPage = true },
    )

    if (calibrating) {
        CalibrateDialog(
            printer,
            onStart = { bed, vibration, motor ->
                calibrating = false
                actions.calibrate(bed, vibration, motor)
            },
            onDismiss = { calibrating = false },
        )
    }

    GrowingPage(open = moving, page = {
        MoveScreen(
            printer = printer,
            snackbarHostState = snackbarHostState,
            actions = actions,
            camera = { modifier -> MoveCamera(state, openers.toggleLight, modifier) },
            onSetNozzle = { if (printer.canSetTemperature) editing = Heater.NOZZLE },
            onBack = { moving = false },
        )
    }, under = { covered ->
    val openers = if (covered) openers.copy(cameraFullscreen = true) else openers
    Scaffold(
        contentWindowInsets = SafeContentInsets,
        topBar = {
            TopAppBar(
                navigationIcon = {
                    Named("Back") { IconButton(onClick = actions::back) { Icon(OrcaIcons.ArrowBack, contentDescription = "Back") } }
                },
                title = {
                    Column {
                        Text(printer.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleLargeEmphasized)
                        // Just the model up here; the list card also shows the firmware.
                        printer.model?.let {
                            Text(
                                it,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                },
                actions = {
                    StatusPill(printer.statusLabel, printer.tone, Modifier.padding(end = 4.dp))
                    Box {
                        Named("More options") { IconButton(onClick = { menuOpen = true }) { Icon(OrcaIcons.MoreVert, contentDescription = "More options") } }
                        AppMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            @Composable
                            fun entry(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector, onClick: () -> Unit) =
                                DropdownMenuItem(
                                    text = { Text(label) },
                                    leadingIcon = { Icon(icon, contentDescription = null) },
                                    onClick = {
                                        menuOpen = false
                                        onClick()
                                    },
                                )
                            entry("Printer settings", OrcaIcons.Settings) { actions.openPrinterSettings() }
                        }
                    }
                },
                windowInsets = SafeBarInsets, expandedHeight = barHeight(),
            )
        },
        snackbarHost = { QuietSnackbarHost(snackbarHostState) },
    ) { padding ->
        // The classic pull-to-refresh: the arrow follows the finger, then spins until it's done.
        var cameraRetryKey by rememberSaveable { mutableIntStateOf(0) }
        val pull = rememberPullToRefreshState()
        val shown = state.copy(cameraRetryKey = cameraRetryKey)
        PullToRefreshBox(
            isRefreshing = state.refreshing,
            onRefresh = {
                cameraRetryKey++
                actions.refresh()
            },
            modifier = Modifier.padding(padding.withoutBottom()).fillMaxSize(),
            state = pull,
            indicator = {
                PullToRefreshDefaults.Indicator(
                    state = pull,
                    isRefreshing = state.refreshing,
                    modifier = Modifier.align(Alignment.TopCenter),
                )
            },
        ) {
            if (window.isWide) {
                TwoPaneDetail(shown, window, padding, actions, openers)
            } else {
                OnePaneDetail(shown, window, padding, actions, openers, oneColumn)
            }
        }
    }
    })

    if (fullscreen) {
        CameraFullscreen(
            state, actions, toggleLight = openers.toggleLight, byTurning = fullscreenByTurning,
            onClose = {
                fullscreen = false
                fullscreenByTurning = false
            },
        )
    }
    if (filamentPage) {
        state.filament?.let { FilamentPage(it, filamentActions, onClose = { filamentPage = false }) }
    }
    // After the fullscreen camera, so it opens over it when the light is switched from there.
    if (askLightOff) {
        LightOffDialog(
            onConfirm = { dontAskAgain ->
                askLightOff = false
                if (dontAskAgain) LIGHT_OFF_FINE_FOR[printer.id.value] = printer.lightWarningKey
                actions.setLight(false)
            },
            onDismiss = { askLightOff = false },
        )
    }
    fanEditing?.let { id -> printer.fans.firstOrNull { it.id == id } }?.let { fan ->
        FanDialog(
            title = fan.name,
            currentPercent = fan.percent,
            onConfirm = { percent ->
                fanEditing = null
                actions.setFan(fan.id, percent)
            },
            onDismiss = { fanEditing = null },
        )
    }
    if (speedEditing) {
        SpeedDialog(
            currentLevel = printer.speedLevel,
            onConfirm = { level ->
                speedEditing = false
                actions.setSpeed(level)
            },
            onDismiss = { speedEditing = false },
        )
    }

    if (confirmStop) {
        StopPrintDialog(
            jobName = printer.job?.name,
            onConfirm = {
                confirmStop = false
                actions.stop()
            },
            onDismiss = { confirmStop = false },
        )
    }
    editing?.let { heater ->
        TemperatureDialog(
            heater = heater,
            currentTarget = when (heater) {
                Heater.NOZZLE -> printer.nozzle?.targetCelsius
                Heater.BED -> printer.bed?.targetCelsius
            },
            onConfirm = { celsius ->
                editing = null
                actions.setTemperature(heater, celsius)
            },
            onDismiss = { editing = null },
        )
    }
    printing?.let { fileId ->
        val file = state.files?.firstOrNull { it.id == fileId }
        if (file == null) {
            printing = null
        } else {
            if (file.source == dev.skye.orcahandy.core.JobSource.PRINTER_STORAGE) {
                // Plates, spools picked on the printer's own AMS drawing, Studio's options.
                StartPrintScreen(
                    printerId = printer.id.value,
                    printerName = printer.name,
                    file = file,
                    filament = state.filament?.filament,
                    onDismiss = { printing = null },
                    onStart = { choice ->
                        printing = null
                        actions.startStoragePrint(file, choice)
                    },
                )
            } else {
                StartPrintDialog(
                    file = file,
                    printerName = printer.name,
                    hasAms = state.filament?.filament?.units?.isNotEmpty() != false,
                    onConfirm = { mode, consent, useAms ->
                        printing = null
                        actions.startPrint(file, mode, consent, useAms)
                    },
                    onDismiss = { printing = null },
                )
            }
        }
    }
}

/** Portrait phones: one column, the big ring first. */
@Composable
private fun OnePaneDetail(
    state: DetailScreenState,
    window: WindowShape,
    padding: PaddingValues,
    actions: DetailActions,
    openers: DialogOpeners,
    listState: androidx.compose.foundation.lazy.LazyListState,
) {
    val side = centeredSidePadding(window.width)
    val choice = dev.skye.orcahandy.app.media.TimelapseProgress.choices.collectAsState().value[state.printer.id.value]
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        state = listState,
        contentPadding = padding.insideEdges(side, top = 4.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Camera first, then the print, the controls right under it, then the filament.
        item(key = "camera") { CameraSection(state, actions, openers) }
        item(key = "status") { StatusCard(state, actions, openers) }
        choice?.let { item(key = "timelapse-choice") { TimelapseChoiceCard(it) } }
        if (state.printer.alerts.isNotEmpty()) item(key = "alerts") { PrinterAlertsCard(state.printer.alerts, printerId = state.printer.id.value) }
        state.printer.firmwareOffer?.let { version -> item(key = "firmware") { FirmwareOfferCard(state.printer.name, state.printer.model, version) } }
        secondarySections(state, actions, openers)
    }
}

/**
 * Landscape phones, foldables, and tablets: the print on the left, everything
 * you adjust on the right. Each pane scrolls on its own so neither hides the other.
 */
@Composable
private fun TwoPaneDetail(
    state: DetailScreenState,
    window: WindowShape,
    padding: PaddingValues,
    actions: DetailActions,
    openers: DialogOpeners,
) {
    val side = centeredSidePadding(window.width, maxContentWidth = 1200.dp)
    Row(
        Modifier
            .fillMaxSize()
            .padding(horizontal = side),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column(
            Modifier
                .weight(0.46f)
                .fillMaxHeight()
                .verticalScroll(rememberScrollState())
                .padding(padding.insideEdges(side = 0.dp, top = 4.dp, bottom = 24.dp)),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            CameraSection(state, actions, openers)
            StatusCard(state, actions, openers)
            dev.skye.orcahandy.app.media.TimelapseProgress.choices.collectAsState().value[state.printer.id.value]?.let { TimelapseChoiceCard(it) }
            PrinterAlertsCard(state.printer.alerts, printerId = state.printer.id.value)
            FirmwareOfferCard(state.printer.name, state.printer.model, state.printer.firmwareOffer)
        }
        LazyColumn(
            modifier = Modifier
                .weight(0.54f)
                .fillMaxHeight(),
            contentPadding = padding.insideEdges(side = 0.dp, top = 4.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            secondarySections(state, actions, openers)
        }
    }
}

/**
 * The printer's own calibrations (issue #11), as Bambu Studio's calibration dialog offers them: bed
 * levelling and vibration compensation, and motor noise cancellation on printers that have it. The
 * printer then works on its own for a while, so it says so and asks for a clear bed.
 */
@Composable
private fun CalibrateDialog(printer: PrinterUi, onStart: (Boolean, Boolean, Boolean) -> Unit, onDismiss: () -> Unit) {
    var bed by rememberSaveable { mutableStateOf(true) }
    var vibration by rememberSaveable { mutableStateOf(true) }
    var motor by rememberSaveable { mutableStateOf(printer.motorNoiseCalibration) }
    @Composable
    fun option(label: String, detail: String, checked: Boolean, onChange: (Boolean) -> Unit) {
        Row(
            Modifier
                .fillMaxWidth()
                .clip(MaterialTheme.shapes.medium)
                .clickable(role = androidx.compose.ui.semantics.Role.Checkbox) { onChange(!checked) }
                .padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            androidx.compose.material3.Checkbox(checked = checked, onCheckedChange = null)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(label, style = MaterialTheme.typography.bodyLarge)
                Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    AppDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(OrcaIcons.Tune, contentDescription = null) },
        title = { Text("Calibrate ${printer.name}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                option("Bed levelling", "For an even first layer", bed) { bed = it }
                option("Vibration compensation", "For cleaner walls", vibration) { vibration = it }
                if (printer.motorNoiseCalibration) {
                    option("Motor noise cancellation", "Makes the motors quieter.", motor) { motor = it }
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    "Clear the bed first. It takes a while.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onStart(bed, vibration, motor && printer.motorNoiseCalibration) }, enabled = bed || vibration || (motor && printer.motorNoiseCalibration)) {
                Text("Start")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Why the controls are off although the printer is online, and how to turn them on. */
@Composable
private fun ControlsNote(note: String) {
    Banner(kind = BannerKind.INFO, icon = OrcaIcons.Lock, title = "Controls are off for this printer", body = note)
}

/** Temperatures, files, camera: the same blocks in either layout. */
private fun LazyListScope.secondarySections(
    state: DetailScreenState,
    actions: DetailActions,
    openers: DialogOpeners,
) {
    val printer = state.printer
    // While it reconnects, its settings stay usable: a change waits up to 10 s and goes out when it's back.
    val settingsWait = !printer.isOnline && (printer.canSetTemperature || printer.canToggleLight || printer.canSetFans)
    printer.controlsNote?.let { note -> item(key = "controls-note") { ControlsNote(note) } }
    if (!printer.isOnline) {
        item(key = "offline") {
            // Your own printer gets a way to fix it: a new IP address, access code, or certificate.
            Banner(
                kind = BannerKind.INFO,
                icon = OrcaIcons.CloudOff,
                title = printer.statusLabel,
                body = when {
                    settingsWait -> "Last known state. Changes go when it's back (within 10 s)."
                    else -> printer.offlineReason
                        ?: "Can’t reach this printer."
                },
                actionLabel = "Printer settings".takeIf { state.isOnThisPhone && !settingsWait },
                onAction = actions::openPrinterSettings.takeIf { state.isOnThisPhone && !settingsWait },
            )
        }
        if (settingsWait) item(key = "controls") { ControlTiles(state, actions, openers) }
    } else {
        item(key = "controls") { ControlTiles(state, actions, openers) }
    }
    // The filament under the controls, online or not: it shows what it last knew.
    state.filament?.let { filament -> item(key = "filament") { FilamentCard(filament, openers.filament, onMore = openers.openFilamentPage) } }
    if (printer.isOnline) {
        val files = state.files.orEmpty()
        item(key = "queue") {
            PrintQueueCard(
                state.printer.id.value,
                state.printer.name,
                canStart = state.printer.canStartPrint && !state.isBusy,
                filament = state.filament?.filament,
            ) { file, choice ->
                actions.startStoragePrint(file, choice)
            }
        }
        if (state.listFiles && files.isNotEmpty()) {
            item(key = "files-title") {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SectionTitle("On this printer", Modifier.weight(1f))
                    TextButton(onClick = actions::reloadFiles) { Text("Reload") }
                }
            }
            item(key = "files") {
                Card(
                    shape = MaterialTheme.shapes.extraLarge,
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                ) {
                    Column(Modifier.padding(vertical = 6.dp)) {
                        files.forEachIndexed { index, file ->
                            if (index > 0) HorizontalDivider(Modifier.padding(start = 56.dp, end = 16.dp))
                            val context = androidx.compose.ui.platform.LocalContext.current
                            FileRow(
                                file,
                                canPrint = printer.canStartPrint && !state.isBusy,
                                onPrint = { openers.startPrint(file) },
                                onQueue = { queueFile(context, printer.id.value, file) },
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * A print's timelapses from each camera wait here to be picked from, until one is kept (or all are).
 * A tap opens the page with them all.
 */
@Composable
private fun TimelapseChoiceCard(choice: dev.skye.orcahandy.app.media.TimelapseProgress.Choice) {
    Card(
        onClick = { dev.skye.orcahandy.app.media.TimelapseProgress.openChoice.value = choice.groupId },
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
    ) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(dev.skye.orcahandy.app.media.TimelapseProgress.choiceWords(choice), style = MaterialTheme.typography.titleSmall)
                Text(
                    "Keep the best; all stay until you pick.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.8f),
                )
            }
            Text("Pick", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        }
    }
}

/**
 * The print at a glance, compact like Bambu Handy's: a badge, what is
 * happening, and while printing a progress bar with the time left. Pause,
 * resume and stop sit in the card as round buttons; stop always asks first.
 */
@Composable
private fun StatusCard(state: DetailScreenState, actions: DetailActions, openers: DialogOpeners) {
    val printer = state.printer
    val job = printer.job
    val tone = LocalStatusPalette.current.of(printer.tone)
    val title = job?.name ?: if (printer.isOnline) "Ready to print" else "Not connected"
    // The timelapse being made of this print, as it goes (#6, #45).
    val timelapse = dev.skye.orcahandy.app.media.TimelapseProgress.pictures.collectAsState().value[printer.id.value]
        ?.takeIf { job != null }?.let(dev.skye.orcahandy.app.media.TimelapseProgress::words)
    val details = listOfNotNull(job?.layerText, printer.stage, timelapse).joinToString(" · ").ifEmpty { null }
    // After three looks at the same print, the card folds to one line; a tap opens it.
    // "Nothing printing" only from a real report: before the first one the page says "Ready to print" with no
    // readings, which must not start the count again.
    val reported = printer.isOnline && !printer.isStale && printer.nozzle != null
    val looks = rememberPrintLooks(printer.id.value, job?.name, nothingPrinting = reported && job == null)
    var opened by rememberSaveable(printer.id.value, job?.name) { mutableStateOf(false) }
    // Old news or no connection: the full card, which says so ("No live data"), never a confident one-liner.
    val foldable = job != null && looks > FOLD_AFTER_LOOKS && printer.isOnline && !printer.isStale
    if (foldable && !opened) {
        CompactStatusCard(state, actions, openers, title) { opened = true }
        return
    }
    Card(
        onClick = { opened = false },
        enabled = foldable,
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            disabledContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            disabledContentColor = MaterialTheme.colorScheme.onSurface,
        ),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .size(52.dp)
                        .clip(MaterialShapes.Cookie9Sided.toShape())
                        .background(tone.container),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        if (job != null) OrcaIcons.Layers else OrcaIcons.Printer,
                        contentDescription = null,
                        tint = tone.content,
                        modifier = Modifier.size(26.dp),
                    )
                }
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleMediumEmphasized, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    HeaderSubtitle(details, printer)
                }
                Spacer(Modifier.width(8.dp))
                if (state.isBusy) {
                    LoadingIndicator(Modifier.size(40.dp))
                } else {
                    PrintButtons(printer, actions, openers)
                }
            }
            // Before it prints: each step, as Bambu Handy lists them.
            if (printer.steps.isNotEmpty()) PrintSteps(printer.steps)
            if (job != null && (job.progress != null || job.remainingText != null)) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    PrintProgressBar(job.progress, printer.tone)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        job.percentText?.let {
                            Text(it, style = MaterialTheme.typography.titleLargeEmphasized.numeric(), color = tone.accent)
                        }
                        Spacer(Modifier.weight(1f))
                        Text(
                            listOfNotNull(job.remainingText, job.etaText).joinToString(" · "),
                            style = MaterialTheme.typography.bodyMedium.numeric(),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        // Issue #28: the print as a picture for any app, with the camera's latest picture.
                        val context = androidx.compose.ui.platform.LocalContext.current
                        val accent = tone.accent.toArgb()
                        val shareScope = rememberCoroutineScope()
                        Named("Share the print as a picture") { IconButton(
                            onClick = {
                                val picture = state.cameraKeeper?.controller?.lastFrame?.asAndroidBitmap()
                                    ?: state.activeCameraSource?.let(::latestCameraPicture)
                                // Drawn and saved off the main thread; the share sheet opens back on it.
                                shareScope.launch {
                                    val file = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                                        ProgressShare.save(context, ProgressShare.render(printer.name, printer.statusLabel, job, picture, accent))
                                    } ?: return@launch
                                    ProgressShare.open(context, file, ProgressShare.text(printer.name, job))
                                }
                            },
                        ) {
                            Icon(OrcaIcons.Share, contentDescription = "Share the print as a picture")
                        } }
                    }
                }
            }
        }
    }
}

/** Looks at the same print after which its card folds to one line. */
private const val FOLD_AFTER_LOOKS = 3

/**
 * Which look at the running print this visit to the printer's page is (1 for the first, 0 until
 * known): counted once per visit, per printer and file. Opening the page while it prints nothing starts
 * the count again, so the next print opens in full.
 */
@Composable
private fun rememberPrintLooks(printerId: String, jobName: String?, nothingPrinting: Boolean): Int {
    val context = androidx.compose.ui.platform.LocalContext.current
    var looks by rememberSaveable(printerId) { mutableIntStateOf(0) }
    // The print this visit already counted: a new one starting while the page is open is a first look.
    var counted by rememberSaveable(printerId) { mutableStateOf<String?>(null) }
    LaunchedEffect(printerId, jobName, nothingPrinting) {
        val prefs = context.getSharedPreferences("print_looks", android.content.Context.MODE_PRIVATE)
        when {
            nothingPrinting -> prefs.edit().remove("job_$printerId").remove("looks_$printerId").apply()
            jobName == null || jobName == counted -> Unit
            else -> {
                val same = prefs.getString("job_$printerId", null) == jobName
                val count = (if (same) prefs.getInt("looks_$printerId", 0) else 0) + 1
                prefs.edit().putString("job_$printerId", jobName).putInt("looks_$printerId", count).apply()
                looks = count
                counted = jobName
            }
        }
    }
    return looks
}

/** The print folded to one line: its name, how far and how long, pause and stop, and the bar. A tap opens it. */
@Composable
private fun CompactStatusCard(state: DetailScreenState, actions: DetailActions, openers: DialogOpeners, title: String, onOpen: () -> Unit) {
    val printer = state.printer
    val job = printer.job ?: return
    val tone = LocalStatusPalette.current.of(printer.tone)
    Card(
        onClick = onOpen,
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .size(36.dp)
                        .clip(MaterialShapes.Cookie9Sided.toShape())
                        .background(tone.container),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(OrcaIcons.Layers, contentDescription = null, tint = tone.content, modifier = Modifier.size(20.dp))
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        listOfNotNull(job.percentText, job.remainingText).joinToString(" · ").ifEmpty { printer.statusLabel },
                        style = MaterialTheme.typography.bodySmall.numeric(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
                Spacer(Modifier.width(8.dp))
                if (state.isBusy) LoadingIndicator(Modifier.size(32.dp)) else PrintButtons(printer, actions, openers)
            }
            if (job.progress != null) PrintProgressBar(job.progress, printer.tone)
        }
    }
}

@Composable
private fun PrintButtons(printer: PrinterUi, actions: DetailActions, openers: DialogOpeners) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        when {
            printer.canResume -> Named("Resume") { FilledIconButton(onClick = actions::resume, modifier = Modifier.size(48.dp)) {
                Icon(OrcaIcons.Play, contentDescription = "Resume")
            } }
            printer.canPause -> Named("Pause") { FilledTonalIconButton(onClick = actions::pause, modifier = Modifier.size(48.dp)) {
                Icon(OrcaIcons.Pause, contentDescription = "Pause")
            } }
        }
        if (printer.canStop) {
            Named("Stop") { FilledTonalIconButton(
                onClick = openers.confirmStop,
                colors = IconButtonDefaults.filledTonalIconButtonColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                ),
                modifier = Modifier.size(48.dp),
            ) {
                Icon(OrcaIcons.Stop, contentDescription = "Stop")
            } }
        }
    }
}

/**
 * The printer's controls as compact tiles, two to a row like Bambu Handy's,
 * in categories: temperatures, the fans the printer has, and printing (the
 * speed preset, plus the light when there is no camera to carry it).
 */
@Composable
private fun ControlTiles(state: DetailScreenState, actions: DetailActions, openers: DialogOpeners) {
    val printer = state.printer
    val canAdjust = !state.isBusy
    val temperature = buildList<@Composable (Modifier) -> Unit> {
        add { modifier ->
            HeaterTile(
                title = "Nozzle",
                icon = OrcaIcons.Nozzle,
                temperature = printer.nozzle,
                onSet = { openers.editHeater(Heater.NOZZLE) }.takeIf { printer.canSetTemperature && canAdjust },
                modifier = modifier,
            )
        }
        add { modifier ->
            HeaterTile(
                title = "Bed",
                icon = OrcaIcons.HeatedBed,
                temperature = printer.bed,
                onSet = { openers.editHeater(Heater.BED) }.takeIf { printer.canSetTemperature && canAdjust },
                modifier = modifier,
            )
        }
    }
    // Only the fans this printer has, named as Bambu names them; in some air-duct
    // modes the printer runs a fan itself or holds it off, as in Bambu Studio.
    val mode = printer.airductMode?.lowercase()
    val fans = printer.fans.map<FanUi, @Composable (Modifier) -> Unit> { fan ->
        { modifier ->
            ValueTile(
                title = fan.name,
                icon = OrcaIcons.Fan,
                value = when {
                    fan.control == FanControl.AUTO -> "Auto"
                    fan.control == FanControl.OFF -> "Off"
                    fan.percent == null -> "–"
                    fan.percent == 0 -> "Off"
                    else -> "${fan.percent} %"
                },
                detail = when {
                    fan.control == FanControl.AUTO -> if (mode != null) "Run by $mode mode" else "Run by the printer"
                    fan.control == FanControl.OFF -> if (mode != null) "Off in $mode mode" else "Held off"
                    printer.canSetFans -> "Tap to set"
                    else -> "Not available"
                },
                active = fan.control != FanControl.OFF && (fan.percent ?: 0) > 0,
                onClick = { openers.editFan(fan.id) }
                    .takeIf { printer.canSetFans && canAdjust && fan.control == FanControl.MANUAL },
                modifier = modifier,
            )
        }
    }
    val printing = buildList<@Composable (Modifier) -> Unit> {
        add { modifier ->
            ValueTile(
                title = "Speed",
                icon = speedIcon(printer.speedLevel),
                value = printer.speedLevel?.let(::speedName) ?: "–",
                detail = if (printer.canSetSpeed) "Tap to change" else "While printing",
                active = (printer.speedLevel ?: 2) != 2,
                onClick = openers.editSpeed.takeIf { printer.canSetSpeed && canAdjust },
                modifier = modifier,
            )
        }
        // Beside Speed: it always opens; while a print runs the page says why nothing moves.
        add { modifier ->
            ValueTile(
                title = "Motion",
                icon = OrcaIcons.Move,
                value = "XYZ",
                detail = when {
                    printer.canMove -> "Head, bed, extruder"
                    printer.printInProgress -> "Pause to move"
                    else -> "Not right now"
                },
                active = false,
                onClick = openers.openMove,
                modifier = modifier,
            )
        }
        // The printer's own calibrations (issue #11), beside Motion: it opens when one may start.
        add { modifier ->
            ValueTile(
                title = "Calibrate",
                icon = OrcaIcons.Tune,
                value = "Auto",
                detail = when {
                    printer.canCalibrate -> "Bed, vibration"
                    printer.printInProgress -> "After the print"
                    else -> "Not right now"
                },
                active = false,
                onClick = openers.openCalibrate.takeIf { printer.canCalibrate && canAdjust },
                modifier = modifier,
            )
        }
        // With a live picture the light sits on it; otherwise it gets a tile here.
        if (!state.hasLiveCamera) {
            add { modifier ->
                LightTile(
                    on = printer.lightOn,
                    onToggle = openers.toggleLight.takeIf { printer.canToggleLight },
                    modifier = modifier,
                )
            }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(20.dp)) {
        ControlCategory("Temperature", tiles = temperature)
        ControlCategory(
            "Fans", detail = printer.airductMode?.let { "$it mode" }, tiles = fans,
            // Switched by hand while it isn't printing.
            choices = printer.airductChoices, chosen = printer.airductMode, onChoose = actions::setAirduct,
        )
        ControlCategory(if (state.hasLiveCamera) "Print" else "Print and light", tiles = printing)
    }
}

/** One group of controls under a small heading, tiles two to a row. Nothing at all when it has no tiles. */
@Composable
private fun ControlCategory(
    title: String,
    tiles: List<@Composable (Modifier) -> Unit>,
    detail: String? = null,
    /** What [detail] can be switched to (a number and its words): the detail becomes a menu. */
    choices: List<Pair<Int, String>> = emptyList(),
    chosen: String? = null,
    onChoose: (Int) -> Unit = {},
) {
    if (tiles.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp)
                .semantics(mergeDescendants = true) { heading() },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.weight(1f))
            if (choices.isNotEmpty() && detail != null) {
                var open by remember { mutableStateOf(false) }
                Box {
                    Row(
                        Modifier.clip(RoundedCornerShape(50)).clickable(onClickLabel = "Change") { open = true }.padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(detail, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        Icon(OrcaIcons.ExpandMore, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                    }
                    AppMenu(expanded = open, onDismissRequest = { open = false }) {
                        for ((mode, name) in choices) {
                            DropdownMenuItem(
                                text = { Text("$name mode") },
                                trailingIcon = { if (name == chosen) Icon(OrcaIcons.CheckCircle, contentDescription = "Now", modifier = Modifier.size(18.dp)) },
                                onClick = { open = false; if (name != chosen) onChoose(mode) },
                            )
                        }
                    }
                }
            } else detail?.let {
                Text(it, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        tiles.chunked(2).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                row.forEach { tile -> tile(Modifier.weight(1f)) }
                if (row.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

/** A compact control tile: a badge, its name, the value large, a hint. The whole tile is the button. */
@Composable
private fun ValueTile(
    title: String,
    icon: ImageVector,
    value: String,
    detail: String,
    active: Boolean,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val surface = MaterialTheme.colorScheme.surfaceContainerLow
    Card(
        onClick = { onClick?.invoke() },
        enabled = onClick != null,
        modifier = modifier.popsFrom().semantics { contentDescription = "$title, $value" + if (onClick != null) ". $detail." else "" },
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(
            containerColor = surface,
            disabledContainerColor = surface,
            disabledContentColor = MaterialTheme.colorScheme.onSurface,
        ),
    ) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(if (active) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHighest),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    icon,
                    contentDescription = null,
                    tint = if (active) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(value, style = MaterialTheme.typography.titleLargeEmphasized.numeric(), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    detail,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}


/** True when the printer's live picture can be shown (local network or Bambu Cloud). */
private val DetailScreenState.hasLiveCamera: Boolean
    get() = activeCameraSource != null

/** The camera on screen: the swiped-to page when there is a deck, otherwise the printer's own. */
private val DetailScreenState.activeCameraSource: CameraSource?
    get() = if (cameraDeck != null) cameraDeck.selectedPage?.source else cameraSource

/** The cameras to keep connected: the printer's own, or the deck's choice ([keptCameraSources]). */
private fun DetailScreenState.keptCameraSources(): List<CameraSource> {
    val deck = cameraDeck ?: return listOfNotNull(cameraSource)
    return keptCameraSources(deck.pages, deck.selectedIndex)
}

/** A round, see-through button for the camera picture. */
@Composable
private fun CameraOverlayButton(
    icon: ImageVector,
    description: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Named(description, modifier) { FilledIconButton(
        onClick = onClick,
        enabled = enabled,
        colors = IconButtonDefaults.filledIconButtonColors(
            containerColor = Color.Black.copy(alpha = 0.45f),
            contentColor = Color.White,
            disabledContainerColor = Color.Black.copy(alpha = 0.25f),
            disabledContentColor = Color.White.copy(alpha = 0.4f),
        ),
        modifier = Modifier.size(48.dp),
    ) {
        Icon(icon, contentDescription = description)
    } }
}

/**
 * The camera on the whole screen: pinch, drag or double-tap to zoom; the
 * light, a snapshot and a clip at hand. Leaving while recording saves the clip.
 */
@Composable
private fun CameraFullscreen(state: DetailScreenState, actions: DetailActions, toggleLight: () -> Unit, byTurning: Boolean, onClose: () -> Unit) {
    val source = state.activeCameraSource ?: return
    // It turns with the phone, rotation lock or not; opened by turning the phone, turning it back upright closes it.
    FollowThePhone()
    if (byTurning) {
        val upright = androidx.compose.ui.platform.LocalConfiguration.current.let { it.screenHeightDp > it.screenWidthDp }
        var wasSideways by remember { mutableStateOf(false) }
        LaunchedEffect(upright) {
            if (!upright) wasSideways = true else if (wasSideways) onClose()
        }
    }
    PageDialog(onClose, dark = true) {
        val view = LocalView.current
        DisposableEffect(view) {
            (view.parent as? DialogWindowProvider)?.window?.let { window ->
                WindowCompat.getInsetsController(window, view).apply {
                    hide(WindowInsetsCompat.Type.systemBars())
                    systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                }
            }
            onDispose { }
        }
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black),
            contentAlignment = Alignment.Center,
        ) {
            val haptics = LocalHapticFeedback.current
            var notice by remember { mutableStateOf<String?>(null) }
            var noticeAt by remember { mutableLongStateOf(0L) }
            val flash = remember { Animatable(0f) }
            val scope = rememberCoroutineScope()
            fun say(words: String) {
                notice = words
                noticeAt = System.currentTimeMillis()
            }
            LaunchedEffect(noticeAt) {
                delay(2_200)
                notice = null
            }
            // Lens, zoom, exposure and focus for cameras that take them (a camera app on a phone, for now).
            val ipCamera = rememberIpCameraController(source)
            // Whether they show on the picture: remembered across fullscreens and restarts.
            val appContext = androidx.compose.ui.platform.LocalContext.current.applicationContext
            val ipPrefs = remember { appContext.getSharedPreferences(IpCameraController.PREFS_NAME, android.content.Context.MODE_PRIVATE) }
            var osdShown by remember { mutableStateOf(ipPrefs.getBoolean("osd_shown", true)) }
            LaunchedEffect(osdShown) { ipPrefs.edit().putBoolean("osd_shown", osdShown).apply() }
            // One zoom for the picture, which the IP camera's lens buttons glide too.
            val zoom = rememberCameraZoom()
            val maxScale = ipCamera.maxScale ?: CameraZoom.DEFAULT_MAX_ZOOM
            SideEffect { zoom.maxScale = maxScale }
            // Portrait (the buttons would fight over the top of the screen): the picture is a band
            // across the middle, so the buttons go in the black below it and the camera's own controls in
            // the black above, nothing on the picture. Landscape keeps one row at the top right.
            val configuration = androidx.compose.ui.platform.LocalConfiguration.current
            val portrait = configuration.screenHeightDp > configuration.screenWidthDp
            // A yellow focus ring, where the picture was tapped.
            var ringAt by remember { mutableStateOf<Offset?>(null) }
            var ringKey by remember { mutableIntStateOf(0) }
            // The close button has the top-left corner, so the Live badge sits just right of it.
            PrinterCameraView(
                source,
                Modifier.fillMaxSize(),
                autoStart = true,
                zoomable = true,
                badgePadding = PaddingValues(start = 72.dp, top = 20.dp),
                keeper = state.cameraKeeper,
                zoom = zoom,
                // Tap to focus on cameras that take it (a camera app on a phone, for now).
                onTapPicture = { fx, fy, at ->
                    when (ipCamera.focusAt(fx, fy)) {
                        IpCameraController.Focus.SENT -> {
                            ringAt = at
                            ringKey++
                            say("Focusing there")
                        }
                        IpCameraController.Focus.FIXED_FOCUS -> say("0.5x has fixed focus. Use 1x to focus.")
                        IpCameraController.Focus.NOT_NOW -> Unit
                    }
                },
            ) { handle ->
                SideEffect { ipCamera.attach(zoom, handle) }
                Box(Modifier.matchParentSize()) { FocusRing(ringAt, ringKey) }
                var clip by remember { mutableStateOf<File?>(null) }
                var seconds by remember { mutableLongStateOf(0L) }
                fun stopAndSave() {
                    val file = clip ?: return
                    clip = null
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    if (handle.stopRecording()) {
                        say("Saving the clip…")
                        actions.saveClip(file) { say(it) }
                    } else {
                        file.delete()
                        say("Nothing was recorded")
                    }
                }
                LaunchedEffect(handle.isRecording) {
                    while (handle.isRecording) {
                        seconds = handle.recordedSeconds
                        delay(500)
                    }
                }
                DisposableEffect(handle) { onDispose { stopAndSave() } }

                CameraOverlayButton(OrcaIcons.Close, "Close fullscreen", onClose, Modifier.align(Alignment.TopStart).padding(12.dp))
                // Printer camera on an old phone: lens, zoom, exposure (draws nothing for other cameras).
                // They can be hidden for a clear picture, and come back with the controls button.
                if (osdShown) IpCameraControls(
                    source,
                    Modifier.align(Alignment.TopEnd).padding(top = if (portrait) 20.dp else 72.dp, end = 12.dp),
                    ipCamera,
                    onRefocus = { at ->
                        ringAt = at
                        ringKey++
                        say("Focusing again")
                    },
                )
                if (handle.isRecording) {
                    RecordingBadge(
                        seconds,
                        if (portrait) Modifier.align(Alignment.BottomCenter).padding(bottom = 96.dp)
                        else Modifier.align(Alignment.TopCenter).padding(top = 18.dp),
                    )
                }
                // The buttons stay out of the middle of the picture, in one row at the top right, and each
                // keeps its place whichever camera is on show: a button that can't be used here is dimmed
                // (and says why when tapped), never taken away, so nothing beside it moves.
                Row(
                    if (portrait) Modifier.align(Alignment.BottomCenter).padding(bottom = 32.dp)
                    else Modifier.align(Alignment.TopEnd).padding(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(if (portrait) 14.dp else 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // Leftmost, so showing it for some cameras only moves nothing else in this right-aligned row.
                    if (ipCamera.available) {
                        CameraOverlayButton(
                            OrcaIcons.Tune,
                            if (osdShown) "Hide the camera's controls" else "Show the camera's controls",
                            onClick = { osdShown = !osdShown },
                        )
                    }
                    // With several cameras, one tap goes to the next (the deck remembers it for the page too).
                    val deck = state.cameraDeck
                    val switchable = deck?.pages?.filter { it.source != null }.orEmpty()
                    if (deck != null && switchable.size > 1) {
                        CameraOverlayButton(
                            OrcaIcons.CameraSwitch,
                            "Next camera",
                            onClick = {
                                val here = switchable.indexOfFirst { it.id == deck.selectedPage?.id }
                                val next = switchable[(here + 1).mod(switchable.size)]
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                deck.choose(next.id)
                                say(listOfNotNull(next.title, next.group).joinToString(" · "))
                            },
                        )
                    }
                    CameraOverlayButton(
                        OrcaIcons.PhotoCamera,
                        "Take a snapshot",
                        onClick = {
                            val picture = handle.snapshot()
                            if (picture == null) {
                                say("No picture yet")
                            } else {
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                scope.launch {
                                    flash.snapTo(0.8f)
                                    flash.animateTo(0f, tween(350))
                                }
                                actions.saveSnapshot(picture) { say(it) }
                            }
                        },
                        enabled = handle.isLive,
                    )
                    RecordButton(
                        recording = handle.isRecording,
                        enabled = handle.canRecord && (handle.isLive || handle.isRecording),
                        available = handle.canRecord,
                        onClick = {
                            if (!handle.canRecord) {
                                say("Clips need an RTSP camera.")
                            } else if (handle.isRecording) {
                                stopAndSave()
                            } else {
                                val file = actions.newClipFile()
                                clip = file
                                seconds = 0
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                handle.startRecording(file)
                                say("Recording the whole picture")
                            }
                        },
                    )
                    // A printer with a light keeps the button; while it can't take commands it is dimmed.
                    if (state.printer.canToggleLight || state.printer.lightOn != null) {
                        LightOverlayButton(
                            on = state.printer.lightOn,
                            onToggle = toggleLight,
                            enabled = state.printer.canToggleLight,
                        )
                    }
                }
            }
            // The shutter flash, and a short note about what just happened.
            Box(
                Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = flash.value }
                    .background(Color.White),
            )
            AnimatedVisibility(
                visible = notice != null,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = if (portrait) 150.dp else 32.dp),
            ) {
                Text(
                    notice.orEmpty(),
                    style = MaterialTheme.typography.labelLarge,
                    color = Color.White,
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.6f))
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
        }
    }
}

/** A blinking red dot and the time, while a clip records. */
@Composable
private fun RecordingBadge(seconds: Long, modifier: Modifier = Modifier) {
    val blink by rememberInfiniteTransition(label = "rec").animateFloat(
        initialValue = 1f,
        targetValue = 0.2f,
        animationSpec = infiniteRepeatable(tween(600), RepeatMode.Reverse),
        label = "rec-dot",
    )
    Row(
        modifier
            .clip(CircleShape)
            .background(Color.Black.copy(alpha = 0.6f))
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(10.dp)
                .graphicsLayer { alpha = blink }
                .clip(CircleShape)
                .background(Color(0xFFE53935)),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            "REC  %d:%02d".format(seconds / 60, seconds % 60),
            style = MaterialTheme.typography.labelLarge.numeric(),
            color = Color.White,
        )
    }
}

/** Red dot to record; a red square and the time while recording. */
@Composable
private fun RecordButton(recording: Boolean, enabled: Boolean, onClick: () -> Unit, available: Boolean = true) {
    // Idle it is a full red button ringed in white; recording, it melts into a red square on the
    // same grey see-through disc as the other buttons. One value drives the whole change.
    val progress by animateFloatAsState(
        targetValue = if (recording) 1f else 0f,
        animationSpec = MaterialTheme.motionScheme.defaultSpatialSpec(),
        label = "record",
    )
    val red = Color(0xFFE53935)
    Box(
        modifier = Modifier
            .size(48.dp)
            .graphicsLayer { alpha = if (enabled) 1f else 0.4f }
            .clip(CircleShape)
            .background(Color.Black.copy(alpha = 0.45f * progress))
            .border(width = 3.dp * (1f - progress), color = Color.White.copy(alpha = 1f - progress), shape = CircleShape)
            // Not available with this camera: dimmed, but a tap still says why.
            .clickable(enabled = enabled || !available, role = Role.Button, onClick = onClick)
            .semantics {
                contentDescription = when {
                    !available -> "Can't record with this camera"
                    recording -> "Stop recording"
                    else -> "Record a clip"
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        val size = 36.dp + (18.dp - 36.dp) * progress
        // 50 % is a circle; the square keeps softly rounded corners.
        val corner = (50f + (22f - 50f) * progress).toInt()
        Box(
            Modifier
                .size(size)
                .clip(RoundedCornerShape(percent = corner))
                .background(red),
        )
    }
}

/**
 * The chamber light as a round button on the camera picture, like Handy's:
 * a filled warm bulb when on, an outline when off. It flips the moment it
 * is tapped.
 */
@Composable
private fun LightOverlayButton(on: Boolean?, onToggle: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val warm = LocalStatusPalette.current.paused
    val lit = on == true
    Named(if (lit) "Turn the chamber light off" else "Turn the chamber light on", modifier) { FilledIconButton(
        onClick = onToggle,
        enabled = enabled,
        colors = IconButtonDefaults.filledIconButtonColors(
            containerColor = if (lit) warm.container else Color.Black.copy(alpha = 0.45f),
            contentColor = if (lit) warm.content else Color.White,
            disabledContainerColor = Color.Black.copy(alpha = 0.25f),
            disabledContentColor = Color.White.copy(alpha = 0.4f),
        ),
        modifier = Modifier.size(48.dp),
    ) {
        Icon(
            if (lit) OrcaIcons.Lightbulb else OrcaIcons.LightbulbOutline,
            contentDescription = if (lit) "Turn the chamber light off" else "Turn the chamber light on",
        )
    } }
}

/** The chamber light: tap to switch it. Warm while it is on. */
@Composable
private fun LightTile(on: Boolean?, onToggle: (() -> Unit)?, modifier: Modifier = Modifier) {
    val warm = LocalStatusPalette.current.paused
    val surface = MaterialTheme.colorScheme.surfaceContainerLow
    val words = when (on) {
        true -> "On"
        false -> "Off"
        null -> "Unknown"
    }
    Card(
        onClick = { onToggle?.invoke() },
        enabled = onToggle != null,
        modifier = modifier.popsFrom().semantics {
            contentDescription = "Chamber light, $words" + if (onToggle != null) ". Tap to switch." else ""
        },
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(
            containerColor = surface,
            disabledContainerColor = surface,
            disabledContentColor = MaterialTheme.colorScheme.onSurface,
        ),
    ) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(if (on == true) warm.container else MaterialTheme.colorScheme.surfaceContainerHighest),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    OrcaIcons.Lightbulb,
                    contentDescription = null,
                    tint = if (on == true) warm.content else MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("Light", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(words, style = MaterialTheme.typography.titleLargeEmphasized)
                Text(
                    when {
                        onToggle == null -> "Not available"
                        on == true -> "Tap to switch off"
                        else -> "Tap to switch on"
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = if (on == true) warm.accent else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * One heater as a compact tile: tap to set it. The status line and the
 * badge turn orange while it heats up and blue while it cools down.
 */
@Composable
private fun HeaterTile(
    title: String,
    icon: ImageVector,
    temperature: TemperatureUi?,
    onSet: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val palette = LocalStatusPalette.current
    val trend = when (temperature?.trend) {
        HeatTrend.HEATING -> palette.heating
        HeatTrend.COOLING -> palette.cooling
        else -> null
    }
    val surface = MaterialTheme.colorScheme.surfaceContainerLow
    Card(
        onClick = { onSet?.invoke() },
        enabled = onSet != null,
        modifier = modifier.popsFrom().semantics {
            contentDescription = "$title ${temperature?.current ?: "unknown"}, ${temperature?.target ?: "no reading"}"
        },
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(
            containerColor = surface,
            disabledContainerColor = surface,
            disabledContentColor = MaterialTheme.colorScheme.onSurface,
        ),
    ) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(trend?.container ?: MaterialTheme.colorScheme.surfaceContainerHighest),
                contentAlignment = Alignment.Center,
            ) {
                Icon(icon, contentDescription = null, tint = trend?.content ?: MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(temperature?.current ?: "–", style = MaterialTheme.typography.titleLargeEmphasized.numeric())
                Text(
                    temperature?.target ?: "No reading",
                    style = MaterialTheme.typography.labelMedium.numeric(),
                    color = trend?.accent ?: MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun FileRow(file: JobFile, canPrint: Boolean, onPrint: () -> Unit, onQueue: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(OrcaIcons.File, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(file.name.removeSuffix(".3mf").removeSuffix(".gcode"), style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            file.sizeBytes?.let {
                Text(formatSize(it), style = MaterialTheme.typography.bodySmall.numeric(), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        // Issue #26: waits in the printer's queue (it starts only after you say the plate is clear).
        Named("Add ${file.name.removeSuffix(".3mf").removeSuffix(".gcode")} to the queue") { IconButton(onClick = onQueue) { Icon(OrcaIcons.Add, contentDescription = "Add ${file.name.removeSuffix(".3mf").removeSuffix(".gcode")} to the queue") } }
        TextButton(onClick = onPrint, enabled = canPrint) { Text("Print") }
    }
}

/** The live camera when the printer can be reached on the local network; otherwise why not, and what to do. */
@Composable
private fun CameraSection(state: DetailScreenState, actions: DetailActions, openers: DialogOpeners) {
    val deck = state.cameraDeck
    if (deck != null) {
        run {
            CameraPager(deck, aspectRatio = state.cameraKeeper?.controller?.aspectRatio ?: (16f / 9f)) { page ->
                val pageSource = page.source
                val keeper = pageSource?.let { state.cameraKeepers[it] }
                when {
                    // Its picture is on the whole screen or on the Move page: its place stays, so the page under it doesn't
                    // jump and is where it was left.
                    openers.cameraFullscreen -> CameraPagePlaceholder(page)
                    pageSource == null -> CameraNote(page.unavailable ?: "The camera isn't available right now.")
                    // The printer relayed by the Cam (Option 2): only the page being watched streams (one picture
                    // at a time); it has its own link, no keeper.
                    pageSource is CameraSource.Relay && page.id != deck.selectedPage?.id -> CameraPagePlaceholder(page)
                    // Further than a page away: not connected, so no view of its own either.
                    keeper == null && pageSource !is CameraSource.Relay -> CameraPagePlaceholder(page)
                    else -> PrinterCameraView(
                        pageSource,
                        Modifier.popsFrom().fillMaxWidth(),
                        autoStart = state.cameraAutoStart,
                        retryKey = state.cameraRetryKey,
                        // Each page's stream is kept above the layout: through a swipe, a rotation or fullscreen.
                        keeper = keeper,
                    ) { handle ->
                        if (handle.isLive) openers.sideways?.let { SidewaysCard(it, Modifier.matchParentSize()) }
                        if (state.printer.canToggleLight) {
                            LightOverlayButton(
                                on = state.printer.lightOn,
                                onToggle = openers.toggleLight,
                                modifier = Modifier.align(Alignment.TopEnd).padding(10.dp),
                            )
                        }
                        if (handle.isLive) {
                            CameraOverlayButton(
                                OrcaIcons.Fullscreen,
                                "Show the camera on the whole screen",
                                onClick = openers.openFullscreen,
                                modifier = Modifier.align(Alignment.BottomEnd).padding(10.dp),
                            )
                        }
                    }
                }
            }
        }
        return
    }
    val source = state.cameraSource
    when {
        source != null && openers.cameraFullscreen -> Surface(
            Modifier.fillMaxWidth().aspectRatio(state.cameraKeeper?.controller?.aspectRatio ?: (16f / 9f)),
            shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {}
        source != null ->
            PrinterCameraView(
                source,
                Modifier.popsFrom().fillMaxWidth(),
                autoStart = state.cameraAutoStart,
                retryKey = state.cameraRetryKey,
                keeper = state.cameraKeeper,
            ) { handle ->
                if (handle.isLive) openers.sideways?.let { SidewaysCard(it, Modifier.matchParentSize()) }
                if (state.printer.canToggleLight) {
                    LightOverlayButton(
                        on = state.printer.lightOn,
                        onToggle = openers.toggleLight,
                        modifier = Modifier.align(Alignment.TopEnd).padding(10.dp),
                    )
                }
                if (handle.isLive) {
                    CameraOverlayButton(
                        OrcaIcons.Fullscreen,
                        "Show the camera on the whole screen",
                        onClick = openers.openFullscreen,
                        modifier = Modifier.align(Alignment.BottomEnd).padding(10.dp),
                    )
                }
            }
        // On its way (Bambu Cloud connecting, the printer list loading): a spinner and the words, no advice.
        state.cameraUnavailable?.endsWith("…") == true -> CameraNote(state.cameraUnavailable)
        // Off: the Offline card below says why, so not again here (no "isn't answering. Switched off?" twice on the
        // page), and no advice to connect it while it's off.
        state.printer.isOff -> CameraNote("No live view while the printer is off.")
        state.printer.source == PrinterSource.CLOUD -> CameraNote(
            (state.cameraUnavailable ?: "The camera isn't available right now.") +
                " At home, connect it locally for live view.",
            actionLabel = "Connect over local network",
            onAction = actions::connectLocally,
        )
        else -> CameraNote(state.cameraUnavailable ?: "The camera isn't available right now.")
    }
}

/**
 * The Move page's camera: the one on screen, on the same connection as the printer page's (the
 * picture carries on), with the light button and pinch zoom, and no fullscreen button.
 */
@Composable
private fun MoveCamera(state: DetailScreenState, toggleLight: () -> Unit, modifier: Modifier = Modifier) {
    val source = state.activeCameraSource
    if (source == null) {
        Box(modifier) { CameraNote(state.cameraUnavailable ?: "The camera isn't available right now.") }
        return
    }
    PrinterCameraView(
        source,
        modifier,
        autoStart = state.cameraAutoStart,
        zoomable = true,
        retryKey = state.cameraRetryKey,
        keeper = state.cameraKeeper,
    ) {
        if (state.printer.canToggleLight) {
            LightOverlayButton(
                on = state.printer.lightOn,
                onToggle = toggleLight,
                modifier = Modifier.align(Alignment.TopEnd).padding(10.dp),
            )
        }
    }
}

@Composable
private fun CameraNote(text: String, actionLabel: String? = null, onAction: (() -> Unit)? = null) {
    // The page's full width, as the cards under it: else a short note makes a narrow card.
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Row(Modifier.padding(20.dp), verticalAlignment = Alignment.Top) {
            // Words ending in "…" say something is on its way (connecting, loading): a spinner, not a dead camera.
            if (text.endsWith("…")) {
                LoadingIndicator(Modifier.size(24.dp))
            } else {
                Icon(OrcaIcons.Videocam, contentDescription = null, tint = MaterialTheme.colorScheme.outline)
            }
            Spacer(Modifier.width(16.dp))
            Column {
                Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (actionLabel != null && onAction != null) {
                    TextButton(onClick = onAction, contentPadding = PaddingValues(0.dp)) { Text(actionLabel) }
                }
            }
        }
    }
}

/**
 * The header's second line: [details], or "Updated 3 s ago". Its own composable, so only it follows the clock
 * each second, for smoothness.
 */
@Composable
private fun HeaderSubtitle(details: String?, printer: PrinterUi) {
    val updated = updatedAgo(printer.updatedAtMs)?.let { if (printer.isStale) "No live data · ${it.lowercase()}" else it }
    (details ?: updated)?.let {
        Text(
            it,
            style = MaterialTheme.typography.bodySmall.numeric(),
            color = if (details == null && printer.isStale) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** A print's steps before it prints: done ones ticked, the one under way turning, the rest still to come. */
@Composable
private fun PrintSteps(steps: List<dev.skye.orcahandy.core.PrintStep>) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        for (step in steps) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) {
                    when (step.state) {
                        dev.skye.orcahandy.core.PrintStep.State.DONE ->
                            Icon(OrcaIcons.CheckCircle, contentDescription = "Done", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                        dev.skye.orcahandy.core.PrintStep.State.NOW ->
                            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                        dev.skye.orcahandy.core.PrintStep.State.NEXT ->
                            Box(Modifier.size(6.dp).clip(CircleShape).background(MaterialTheme.colorScheme.outlineVariant))
                    }
                }
                Spacer(Modifier.width(10.dp))
                Text(
                    step.name,
                    style = if (step.state == dev.skye.orcahandy.core.PrintStep.State.NOW) MaterialTheme.typography.bodyMedium.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
                    else MaterialTheme.typography.bodyMedium,
                    color = if (step.state == dev.skye.orcahandy.core.PrintStep.State.NEXT) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    }
}
