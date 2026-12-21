@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package dev.skye.orcahandy.app.ui

import dev.skye.orcahandy.core.log.logFailure
import dev.skye.orcahandy.app.makerworld.asSource
import androidx.compose.runtime.SideEffect
import dev.skye.orcahandy.app.ui.slicer3d.SlicerTab
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import dev.skye.orcahandy.core.FilamentIds
import dev.skye.orcahandy.app.slicer.SlicerOpening
import dev.skye.orcahandy.app.slicer.SliceRecord
import dev.skye.orcahandy.app.slicer.AmsChoice
import androidx.core.content.FileProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.material3.Text
import androidx.compose.material3.Icon
import androidx.compose.material3.TextButton
import android.Manifest
import android.content.Context
import android.provider.DocumentsContract
import android.net.Uri
import dev.skye.orcahandy.app.CameraAutoStart
import java.io.File
import android.net.NetworkCapabilities
import android.net.ConnectivityManager
import android.graphics.Bitmap
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.res.imageResource
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.withTimeoutOrNull
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.skye.orcahandy.app.AppPreferences
import dev.skye.orcahandy.app.OrcaHandyApplication
import dev.skye.orcahandy.app.PrintWatchService
import dev.skye.orcahandy.app.PrintersViewModel
import dev.skye.orcahandy.app.StartScreen
import dev.skye.orcahandy.app.cloud.BambuCloud
import dev.skye.orcahandy.app.notificationsAllowed
import dev.skye.orcahandy.app.files.FileCatalog
import dev.skye.orcahandy.app.files.FileItem
import dev.skye.orcahandy.app.files.FilesController
import dev.skye.orcahandy.app.files.PrintSetup
import dev.skye.orcahandy.app.files.PrintSetups
import dev.skye.orcahandy.app.media.TimelapseChoices
import dev.skye.orcahandy.app.media.TimelapseProgress
import dev.skye.orcahandy.core.CloudPrintMode
import dev.skye.orcahandy.core.JobFile
import dev.skye.orcahandy.core.PrintRequest
import dev.skye.orcahandy.core.Axis
import dev.skye.orcahandy.core.FilamentCommand
import dev.skye.orcahandy.core.FilamentSlot
import dev.skye.orcahandy.core.PrinterCommand
import dev.skye.orcahandy.core.withWanted
import dev.skye.orcahandy.core.PrinterId

private sealed interface Route {
    val depth: Int

    /** Its place in the tab bar, for a tab's own screen; null for every other page. */
    val tabIndex: Int?
        get() = when (this) {
            Home -> AppTab.PRINTERS.ordinal
            Spools -> AppTab.SPOOLS.ordinal
            MakerWorld -> AppTab.MAKERWORLD.ordinal
            Slicer -> AppTab.SLICER.ordinal
            Files -> AppTab.FILES.ordinal
            // The Me tab's hub.
            is Settings -> if (section == null) AppTab.ME.ordinal else null
            else -> null
        }

    /** Its cards come in by themselves ([arrives]): the tabs' own lists and everything made as a settings page. */
    val hasCards: Boolean get() = this is Home || this is Files || this is Spools || this is Settings || this is PrinterSettings || this is CameraSources || this is Help

    /** Opened from [before], not come back to: one tab from another, or a page further in. */
    fun isNewAfter(before: Route?): Boolean = before == null || (tabIndex != null && before.tabIndex != null) || before.depth <= depth

    data object Home : Route {
        override val depth = 0
    }

    /** The Spools tab (#12): every spool and what's left on it. */
    data object Spools : Route {
        override val depth = 0
    }

    /** The MakerWorld tab. */
    data object MakerWorld : Route {
        override val depth = 0
    }

    /** The Slicer tab (issue #43). */
    data object Slicer : Route {
        override val depth = 0
    }

    /** The Files tab: slices and models on the phone, and each printer's storage. */
    data object Files : Route {
        override val depth = 0
    }

    data class Detail(val printerId: String) : Route {
        override val depth = 1
    }

    data object Account : Route {
        override val depth = 3
    }

    /** The settings list (no section) or one of its pages. */
    data class Settings(val section: SettingsSection?) : Route {
        override val depth = if (section == null) 1 else 2
    }

    /** How things work, and the app's own information: under the hub. */
    data object Help : Route {
        override val depth = 2
    }

    /** One printer's settings: from its page's menu or from Settings > Printers (one level below both). */
    data class PrinterSettings(val printerId: String) : Route {
        override val depth = 3
    }

    /** Every camera on one screen, reached from the home screen. */
    data object CameraWall : Route {
        override val depth = 1
    }

    /** Groups and cameras, reached from the camera wall or Settings. */
    data object CameraSources : Route {
        override val depth = 3
    }

    /** Add a printer (no id) or change one. The deepest, so it slides in from anywhere. */
    data class Setup(val printerId: String?) : Route {
        override val depth = 4
    }
}

/** Root composable: navigation, snackbars, and wiring of screens to the view model. */
@Composable
fun OrcaHandyApp(
    viewModel: PrintersViewModel,
    preferences: AppPreferences,
    openPrinterRequest: String?,
    onOpenPrinterHandled: () -> Unit,
    camPairingLink: String? = null,
    onCamPairingHandled: () -> Unit = {},
    openTab: String? = null,
    onOpenTabHandled: () -> Unit = {},
    /** Files another app shared to OrcaHandy or opened with it. */
    openModels: List<Uri> = emptyList(),
    onOpenModelsHandled: () -> Unit = {},
) {
    val repositoryState by viewModel.state.collectAsStateWithLifecycle()
    // For smoothness the clock ticks each second, but the whole app only follows it every
    // PRESENT_EVERY_MS; the lines that change each second read it themselves (LocalNow).
    val nowState = viewModel.now.collectAsStateWithLifecycle()
    val now by remember { derivedStateOf { nowState.value / PRESENT_EVERY_MS * PRESENT_EVERY_MS } }
    val busy by viewModel.busy.collectAsStateWithLifecycle()
    val refreshing by viewModel.refreshing.collectAsStateWithLifecycle()
    val lanPrinterIds by viewModel.lanPrinterIds.collectAsStateWithLifecycle()
    val setup by viewModel.setup.collectAsStateWithLifecycle()
    val cloud by viewModel.cloud.collectAsStateWithLifecycle()
    val wantedSettings by viewModel.wantedSettings.collectAsStateWithLifecycle()
    val printerRefreshing by viewModel.printerRefreshing.collectAsStateWithLifecycle()
    val cameraSettings by viewModel.cameraSettings.collectAsStateWithLifecycle()
    val cameraStore = (LocalContext.current.applicationContext as OrcaHandyApplication).container.cameraStore
    val spoolAmounts by (LocalContext.current.applicationContext as OrcaHandyApplication).container.spools.amounts.collectAsStateWithLifecycle()
    val cameraConfig by cameraStore.config.collectAsStateWithLifecycle()
    val printStore = (LocalContext.current.applicationContext as OrcaHandyApplication).container.prints
    val localPrints by printStore.local.collectAsStateWithLifecycle()
    val cloudPrints by printStore.fromCloud.collectAsStateWithLifecycle()
    val cloudHistory by printStore.cloudHistory.collectAsStateWithLifecycle()
    // Every place in the app and the way there (AppNav): Back retraces it.
    val nav = rememberSaveable(saver = AppNav.Saver) { AppNav() }
    val place = nav.place
    val appearance by viewModel.appearanceSettings.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val notifications = rememberNotificationAccess(
        onDenied = { viewModel.showMessage("Notifications are off. Allow them in Android settings.") },
    )
    var promptDismissed by remember { mutableStateOf(preferences.notificationPromptDismissed) }

    val detailId = place.printer
    // The bottom bar's tab.
    val tab = place.tab
    // Set when the user starts signing in here; once signed in, the app goes back to the printers.
    var awaitingSignIn by rememberSaveable { mutableStateOf(false) }
    var hiddenStamp by remember { mutableIntStateOf(0) }
    // Where snapshots, clips and timelapses go: a folder the user picks (the app keeps access to it).
    val pickerContext = LocalContext.current
    val filesController = remember {
        val app = pickerContext.applicationContext as OrcaHandyApplication
        FilesController(pickerContext, app.container, message = viewModel::showMessage, reloadPrinter = { viewModel.loadFiles(PrinterId(it), force = true) })
    }
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        if (tree != null) {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            runCatching { pickerContext.contentResolver.takePersistableUriPermission(tree, flags) }
                .logFailure("OrcaCamera", "keeping the right to the picked media folder")
            val name = folderName(pickerContext, tree)
            viewModel.updateCameraSettings { it.copy(mediaFolder = tree.toString(), mediaFolderName = name) }
        }
    }
    // "Add a camera" from the hub or Settings > Cameras (OrcaHandy Cam first).
    var addingCamera by rememberSaveable { mutableStateOf(false) }
    /** A timelapse playing in OrcaHandy (a content URI): from "Timelapse ready" or Your prints. */
    var playingVideo by rememberSaveable { mutableStateOf<String?>(null) }
    // A print setup from Files or the Slicer: a printer's id and the file as it is there, or a slice still on its way. Kept for
    // the app's run (PrintSetups), so a screen made anew finds it open again; dropped once the app is closed for good.
    val filesPrint by PrintSetups.open.collectAsStateWithLifecycle()
    val setupActivity = LocalActivity.current
    DisposableEffect(Unit) { onDispose { if (setupActivity?.isFinishing == true) PrintSetups.open.value = null } }
    // A print's timelapses to pick from: the group's id while its page is open.
    var choosingTimelapse by rememberSaveable { mutableStateOf<String?>(null) }
    // After a printer is added, offer a Cam for it (first-run setup).
    var offerCamFor by rememberSaveable { mutableStateOf<String?>(null) }
    val knownLanIds = remember { mutableStateOf(lanPrinterIds) }
    LaunchedEffect(lanPrinterIds) {
        val added = lanPrinterIds - knownLanIds.value
        if (added.size == 1) offerCamFor = added.single()
        knownLanIds.value = lanPrinterIds
    }
    // The setup form lives in the view model; after process death there is nothing to restore, so it simply closes.
    val setupOpen = setup != null

    fun closeSetup() {
        viewModel.cancelSetup()
    }

    // A notification's tap opens its own page.
    val pageRequest by OpenRequests.page.collectAsStateWithLifecycle()
    LaunchedEffect(pageRequest) {
        val page = pageRequest ?: return@LaunchedEffect
        OpenRequests.page.value = null
        when (page) {
            OpenRequests.MOTION_ALERTS, OpenRequests.WALL -> {
                nav.go { bare().copy(wall = true) }
                if (page == OpenRequests.MOTION_ALERTS) OpenRequests.alertsSheet.value = true
            }
            OpenRequests.PRINTS -> nav.go { bare().copy(settings = true, section = SettingsSection.STATS) }
            OpenRequests.SPOOLS -> nav.go { Place(AppTab.SPOOLS) }
            OpenRequests.TIMELAPSE -> OpenRequests.video.value?.let {
                playingVideo = it
                OpenRequests.video.value = null
            }
            OpenRequests.TIMELAPSE_CHOICE -> OpenRequests.video.value?.let {
                choosingTimelapse = it
                OpenRequests.video.value = null
            }
            // A makerworld.com link from another app: the tab opens it; Back returns to that app.
            OpenRequests.MAKERWORLD -> nav.startFromOutside(Place(AppTab.MAKERWORLD))
        }
    }
    // The printer page's "2 timelapses to pick from" card.
    val choiceRequest by dev.skye.orcahandy.app.media.TimelapseProgress.openChoice.collectAsStateWithLifecycle()
    LaunchedEffect(choiceRequest) {
        choiceRequest?.let {
            choosingTimelapse = it
            dev.skye.orcahandy.app.media.TimelapseProgress.openChoice.value = null
        }
    }
    LaunchedEffect(openPrinterRequest) {
        if (openPrinterRequest != null) {
            nav.go { Place(tab = tab, printer = openPrinterRequest) }
            onOpenPrinterHandled()
        }
    }
    LaunchedEffect(cloud.phase) {
        when (cloud.phase) {
            BambuCloud.Phase.SIGNED_IN -> if (awaitingSignIn) {
                awaitingSignIn = false
                nav.drop { it.account }
                viewModel.showMessage(cloud.nickname?.let { "Signed in as $it" } ?: "Signed in to Bambu Lab")
            }
            BambuCloud.Phase.SIGNED_OUT, BambuCloud.Phase.FAILED, BambuCloud.Phase.UNAVAILABLE -> awaitingSignIn = false
            else -> Unit
        }
    }
    LaunchedEffect(viewModel) {
        viewModel.messages.collect { message ->
            // Never push an Undo off the screen: a plain message waits its turn behind it.
            if (snackbarHostState.currentSnackbarData?.visuals?.actionLabel == null) snackbarHostState.currentSnackbarData?.dismiss()
            // Brief: the screen itself already shows the change.
            withTimeoutOrNull(2_500) { snackbarHostState.showSnackbar(message) }
        }
    }
    LaunchedEffect(viewModel) {
        // "Print started": a tap on it opens that printer's page.
        viewModel.printerMessages.collect { message ->
            if (snackbarHostState.currentSnackbarData?.visuals?.actionLabel == null) snackbarHostState.currentSnackbarData?.dismiss()
            val result = withTimeoutOrNull(4_000) { snackbarHostState.showSnackbar(TappableMessage(message.text)) }
            if (result == SnackbarResult.ActionPerformed) nav.go { Place(tab = AppTab.PRINTERS, printer = message.printerId.value) }
        }
    }
    LaunchedEffect(viewModel) {
        kotlinx.coroutines.flow.merge(viewModel.undoMessages, UndoBar.messages).collect { message ->
            snackbarHostState.currentSnackbarData?.dismiss()
            // Long enough to read and reach the button (Android's own long snackbar is about 10 s).
            val result = withTimeoutOrNull(10_000) { snackbarHostState.showSnackbar(message.text, actionLabel = "Undo", duration = SnackbarDuration.Indefinite) }
            if (result == SnackbarResult.ActionPerformed) message.undo()
        }
    }
    // Out of the app, or to the one that shared a file to it. Not closed: coming back finds it as it was.
    val activity = LocalActivity.current
    fun goBack() {
        if (!nav.back()) activity?.moveTaskToBack(true)
    }
    // A page's own Back (a file open in Files, the Slicer's layer view) comes before this one.
    BackHandler(enabled = setupOpen || !nav.atStart || nav.fromOutside) {
        when {
            setupOpen -> closeSetup()
            place.account && cloud.phase == BambuCloud.Phase.SIGNING_IN -> viewModel.cancelSignIn()
            else -> goBack()
        }
    }

    // While one of your printers is printing, keep watching it in the background. Starting from here
    // means the app is on screen, which Android requires for a foreground service.
    val context = LocalContext.current
    // Your printers: added by IP address on this phone, or on your Bambu account.
    val ownIds = remember(repositoryState, lanPrinterIds) {
        lanPrinterIds + repositoryState.printers.keys.map { it.value }.filter(viewModel::isCloudPrinter)
    }
    val watchPrint = remember(repositoryState, ownIds) {
        PrintWatchService.hasActivePrint(repositoryState, ownIds)
    }
    LaunchedEffect(watchPrint) {
        if (watchPrint) PrintWatchService.ensureRunning(context)
    }

    // Whether the phone is on Wi-Fi at all: the printer page's first guess at home or away (see `away`).
    val onLocalNetwork = rememberOnLocalNetwork()

    // Online before offline, then by name.
    // MakerWorld's site, kept while the app's screen lives: back on the tab, the page is where it was.
    val taker = (context.applicationContext as OrcaHandyApplication).container.taker
    val signInScope = rememberCoroutineScope()
    val makerWorld = remember {
        dev.skye.orcahandy.app.makerworld.MakerWorldWeb(
            tweaksScript = context.assets.open("makerworld/tweaks.js").bufferedReader().use { it.readText() },
            signIn = { done ->
                val language = java.util.Locale.getDefault().language.takeIf { it.length == 2 } ?: "en"
                val cloud = (context.applicationContext as OrcaHandyApplication).container.cloud
                signInScope.launch {
                    // Opened with the app, the account is often still starting: wait for it.
                    val settled = kotlinx.coroutines.withTimeoutOrNull(30_000) {
                        cloud.account.first { it.phase != dev.skye.orcahandy.app.cloud.BambuCloud.Phase.WORKING }
                    }
                    if (settled?.phase == dev.skye.orcahandy.app.cloud.BambuCloud.Phase.SIGNED_IN) cloud.makerWorldSignIn(language, done) else done(null)
                }
            },
            onTake = taker::take,
            onTakeBytes = taker::takeBytes,
            rest = context.getSharedPreferences("makerworld_rest", android.content.Context.MODE_PRIVATE),
            onExternal = { url -> runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url)).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }.logFailure("OrcaApp", "opening a link outside the app") },
        )
    }
    // The remote pause switches, read when the app starts (and again while the MakerWorld tab is open); signed-in calls and
    // downloads obey them in the site object itself, whatever asks.
    LaunchedEffect(Unit) { (context.applicationContext as OrcaHandyApplication).container.pauseSwitches.refresh() }
    // Cams that film a printer get it to watch themselves as soon as the app is open at home, not at a print.
    LaunchedEffect(Unit) {
        val c = (context.applicationContext as OrcaHandyApplication).container
        // The cameras and printers load from disk a moment after the app opens: wait for a Cam filming one (20 s at most).
        kotlinx.coroutines.withTimeoutOrNull(20_000) {
            c.cameraStore.config.first { cams -> c.lanPrinters().any { p -> cams.camerasOfPrinter(p.id).any { it.isOrcaHandyCam } } }
        } ?: return@LaunchedEffect
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            c.lanPrinters().forEach { cfg ->
                c.cameraStore.config.value.camerasOfPrinter(cfg.id).filter { it.isOrcaHandyCam }.forEach { cam ->
                    runCatching { dev.skye.orcahandy.app.media.CamPrinterHandover.watchesItself(context, cam, cfg) }
                        .logFailure("OrcaCam", "telling a Cam it films ${cfg.name}")
                }
            }
        }
    }
    LaunchedEffect(makerWorld) {
        (context.applicationContext as OrcaHandyApplication).container.pauseSwitches.now.collect {
            makerWorld.allowSignedIn = it.signedIn
            makerWorld.allowDownloads = it.downloads
        }
    }
    val printers = remember(repositoryState, now, ownIds, wantedSettings) {
        repositoryState.printers.values
            .map { summary ->
                val id = summary.id.value
                // Settings just changed show at once, as if the printer had already reported them.
                val status = repositoryState.statuses[summary.id]?.withWanted(wantedSettings[summary.id])
                presentPrinter(summary, status, now).let { ui ->
                    ui.copy(
                        source = when {
                            id in lanPrinterIds -> PrinterSource.LOCAL
                            else -> PrinterSource.CLOUD
                        },
                        // "Error 0700-8011" in Bambu's words, not only the code.
                        stage = errorInWords(ui.stage) { code -> dev.skye.orcahandy.app.HmsTexts.explainError((pickerContext.applicationContext as OrcaHandyApplication).container.serialOf(id), code) },
                    )
                }
            }
            .sortedWith(compareBy<PrinterUi>({ !it.isOnline }, { it.name }))
    }

    // --- The slicer (Slicer and Files tabs) ---
    val slicer = (pickerContext.applicationContext as OrcaHandyApplication).container.slicer
    val uiScope = rememberCoroutineScope()
    val pickModel = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) slicer.open(uri) { error -> error?.let(viewModel::showMessage) }
    }
    var pendingSave by remember { mutableStateOf<SliceRecord?>(null) }
    fun saveNow(record: SliceRecord) {
        uiScope.launch {
            withContext(Dispatchers.IO) { runCatching { slicer.save(record) } }
                .logFailure("OrcaSlicer", "saving the slice to the picked folder")
                .onSuccess { viewModel.showMessage("Saved in ${slicer.state.value.folderName ?: "your folder"}: $it") }
                .onFailure { viewModel.showMessage("Couldn't save the slice: ${it.message}") }
        }
    }
    // Models and slices go to a visible folder picked the first time.
    val pickSliceFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        val record = pendingSave
        pendingSave = null
        if (tree != null) {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            runCatching { pickerContext.contentResolver.takePersistableUriPermission(tree, flags) }
                .logFailure("OrcaSlicer", "keeping the right to the slices' folder")
            slicer.setFolder(tree, folderName(pickerContext, tree))
            record?.let(::saveNow)
        }
    }
    fun saveSlice(record: SliceRecord) {
        if (slicer.folder == null) {
            pendingSave = record
            viewModel.showMessage("Pick a folder for your slices")
            pickSliceFolder.launch(null)
        } else {
            saveNow(record)
        }
    }
    fun shareSlice(record: SliceRecord) {
        runCatching {
            val uri = FileProvider.getUriForFile(pickerContext, "${pickerContext.packageName}.files", java.io.File(record.file3mf))
            val send = Intent(Intent.ACTION_SEND)
                .setType("application/octet-stream")
                .putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            pickerContext.startActivity(Intent.createChooser(send, record.fileName))
        }.logFailure("OrcaSlicer", "sharing a slice").onFailure { viewModel.showMessage("Couldn't share the slice: ${it.message}") }
    }
    // The spools in your printer's AMS, offered first as the slice's filament.
    // Only the presets here: the whole state changes with every progress step of a slice.
    val slicerMachine by remember(slicer) { slicer.state.map { it.machine }.distinctUntilChanged() }
        .collectAsStateWithLifecycle(initialValue = slicer.state.value.machine)
    val amsPrinter = printers.firstOrNull { it.id.value in ownIds && repositoryState.statuses[it.id]?.filament != null }
    val amsChoices = remember(repositoryState.statuses, slicerMachine, amsPrinter?.id) {
        val status = amsPrinter?.let { repositoryState.statuses[it.id]?.filament }
        val machine = slicerMachine
        if (status == null || machine == null) {
            emptyList()
        } else {
            (status.units.flatMap { it.slots } + status.external).filter { it.isSet }.mapNotNull { slot ->
                val preset = machine.filamentFor(slot.filamentId.orEmpty(), slot.type.orEmpty(), slot.name.orEmpty()) ?: return@mapNotNull null
                AmsChoice(
                    printerName = amsPrinter.name,
                    slot = FilamentIds.slotName(slot.slot),
                    label = slot.name ?: slot.type.orEmpty(),
                    preset = preset.name,
                    colour = slot.color?.take(6)?.let { "#$it" },
                    loaded = status.loaded == slot.slot,
                )
            }
        }
    }
    val slicerPrinterLabel = (printers.firstOrNull { it.id.value in ownIds && it.model?.contains("P2S", ignoreCase = true) == true }
        ?.name?.let { "$it · " } ?: "") + "Bambu Lab P2S, 0.4 mm nozzle"
    // "Slicing" notification taps open the Slicer tab; a model opened with or shared to OrcaHandy lands there too.
    LaunchedEffect(openTab) {
        AppTab.fromWire(openTab)?.let {
            nav.go { Place(it) }
        }
        if (openTab != null) onOpenTabHandled()
    }
    // Back from there returns to the app it came from.
    LaunchedEffect(openModels) {
        if (openModels.isEmpty()) return@LaunchedEffect
        nav.startFromOutside(Place(AppTab.SLICER))
        slicer.open(openModels) { error -> error?.let(viewModel::showMessage) }
        onOpenModelsHandled()
    }

    // Where the app opens (Settings > Appearance > Open on): with a single printer, straight on it by
    // default, so its camera and status come up at once; or the list; or the camera wall. Only on a fresh
    // start: going back keeps whatever is behind.
    var openedOnlyPrinter by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!openedOnlyPrinter && appearance.startScreen == StartScreen.CAMERA_WALL && detailId == null && setup == null) {
            openedOnlyPrinter = true
            nav.start(Place(wall = true))
        }
    }
    LaunchedEffect(printers.size) {
        if (!openedOnlyPrinter && appearance.startScreen == StartScreen.ONLY_PRINTER && printers.size == 1 && detailId == null &&
            setup == null && nav.atStart
        ) {
            openedOnlyPrinter = true
            nav.start(Place(printer = printers.single().id.value))
        }
    }

    // --- A file from Files in the Slicer, and its print setup ---
    /** The file that went to the Slicer last, to print it or edit its model from there. */
    var openedItem by remember { mutableStateOf<FileItem?>(null) }
    fun printerName(id: String) = printers.firstOrNull { it.id.value == id }?.name ?: "the printer"
    /**
     * The setup page, with the plate, the spools and the start. A slice on the phone opens it at once, on the phone's own
     * copy, while it goes to the printer; Start waits for it.
     */
    fun printSetup(item: FileItem, printerId: String) {
        when (item) {
            is FileItem.OnPrinter -> PrintSetups.open.value = PrintSetup(printerId, item.file)
            is FileItem.Slice -> {
                val send = kotlinx.coroutines.flow.MutableStateFlow<PrintSend>(PrintSend.Looking)
                filesController.sendForPrint(item.record, printerId, printerName(printerId), send)
                val copy = JobFile(item.record.file3mf, item.record.fileName, File(item.record.file3mf).length(), dev.skye.orcahandy.core.JobSource.PHONE)
                PrintSetups.open.value = PrintSetup(printerId, copy, item.record, send)
            }
            else -> Unit
        }
    }
    /** The sliced file the Slicer shows now: from Files, or one just shared to OrcaHandy. */
    fun openedFile(key: String?): FileItem? =
        if (key == null) null
        else openedItem?.takeIf { it.key == key } ?: slicer.state.value.slices.firstOrNull { "slice:${it.id}" == key }?.let { FileItem.Slice(it) }
    /** The printers that could print [item] now. */
    fun printTargets(item: FileItem): List<PrinterUi> =
        printers.filter { it.id.value in ownIds && it.canStartPrint && (item !is FileItem.OnPrinter || item.printer == it.id.value) }
    var choosingPrinter by remember { mutableStateOf<Pair<FileItem, List<PrinterUi>>?>(null) }
    fun setUpPrint(item: FileItem, targets: List<PrinterUi>) {
        if (targets.size == 1) printSetup(item, targets.single().id.value) else choosingPrinter = item to targets
    }
    // A MakerWorld profile printed as published: once the Slicer has sliced it, the print setup there
    // is, as for any slice in Files. Kept in the Slicer, so turning the phone meanwhile doesn't lose it.
    val toPrint by remember(slicer) { slicer.state.map { it.toPrint }.distinctUntilChanged() }
        .collectAsStateWithLifecycle(initialValue = slicer.state.value.toPrint)
    // A profile with several plates: which one goes to the print setup first (the others wait in Files).
    var choosingPlate by remember { mutableStateOf<List<dev.skye.orcahandy.app.slicer.SliceRecord>?>(null) }
    LaunchedEffect(toPrint) {
        val sliced = toPrint ?: return@LaunchedEffect
        slicer.printShown()
        val first = FileItem.Slice(sliced.first())
        val targets = printTargets(first)
        android.util.Log.i("OrcaSlicer", "a MakerWorld profile to print: ${sliced.size} plate(s); ${targets.size} printer(s) can start it")
        val others = if (sliced.size > 1) " (${sliced.size} plates)" else ""
        if (targets.isEmpty()) viewModel.showMessage("Sliced$others, in Files. No printer can start it now.")
        else {
            // Said first: a send that fails says so after it, and that matters more.
            if (sliced.size > 1) choosingPlate = sliced else setUpPrint(first, targets)
        }
    }
    // What the Slicer did by itself that the owner should know (the designer's settings, §5.2), wherever the app is.
    LaunchedEffect(slicer) { slicer.notes.collect { viewModel.showMessage(it) } }

    val route: Route = when {
        setup != null -> Route.Setup(setup?.editingId)
        place.sources -> Route.CameraSources
        place.wall -> Route.CameraWall
        // A printer opened from the account page sits over it, so back returns there.
        place.printerSettings != null -> Route.PrinterSettings(place.printerSettings)
        place.account -> Route.Account
        place.help -> Route.Help
        place.settings -> Route.Settings(place.section)
        else -> detailId?.let { Route.Detail(it) } ?: when (tab) {
            AppTab.PRINTERS -> Route.Home
            AppTab.SPOOLS -> Route.Spools
            AppTab.MAKERWORLD -> Route.MakerWorld
            AppTab.SLICER -> Route.Slicer
            AppTab.FILES -> Route.Files
            // The Me tab is the hub the avatar used to open.
            AppTab.ME -> Route.Settings(null)
        }
    }
    // The floating bar shows on the tabs' own screens only, the slicer's included; a printer's page and deeper
    // pages keep the screen.
    val showTabBar = route == Route.Home || route == Route.Spools || route == Route.MakerWorld || route == Route.Slicer || route == Route.Files || (route == Route.Settings(null) && !place.settings)

    // On the home screen the first back only asks; a second one within a moment closes the app as usual.
    var closeAsked by remember { mutableStateOf(false) }
    BackHandler(enabled = route == Route.Home && nav.atStart && !nav.fromOutside && !closeAsked) {
        closeAsked = true
    }
    LaunchedEffect(closeAsked) {
        if (closeAsked) {
            snackbarHostState.currentSnackbarData?.dismiss()
            withTimeoutOrNull(CLOSE_AGAIN_MS) { snackbarHostState.showSnackbar("Go back again to close OrcaHandy") }
            closeAsked = false
        }
    }

    // Each settings page's saved state (its scroll, the hub's search), kept while you are anywhere in the
    // settings, the Me tab's hub included, and forgotten once you leave them, so they open fresh next time.
    // (Before, back from a settings page lost the hub's place: it was forgotten whenever a page
    // closed, which on the Me tab is every time.)
    val inSettings = route is Route.Settings
    val settingsStates = rememberSaveableStateHolder()
    LaunchedEffect(inSettings) {
        if (!inSettings) (listOf<SettingsSection?>(null) + SettingsSection.entries).forEach { settingsStates.removeState("settings:$it") }
    }

    val pageStates = rememberSaveableStateHolder()
    // A printer's page keeps its place while you're on a page it opened; opened anew, it starts at the top.
    val openPrinters = (nav.trail + place).mapNotNull { it.printer }.toSet()
    var keptPrinters by remember { mutableStateOf(emptySet<String>()) }
    LaunchedEffect(openPrinters) {
        (keptPrinters - openPrinters).forEach { pageStates.removeState("printer:$it") }
        keptPrinters = openPrinters
    }

    // Expressive springs from the theme's motion scheme drive screen changes.
    val slideSpec = MaterialTheme.motionScheme.defaultSpatialSpec<IntOffset>()
    val fadeSpec = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
    // The camera as fast as can be. On the home screen, the camera each printer's page opens
    // on (and the printer's own) is connected ahead of time and kept paused, so the page starts with a
    // picture instead of a second of connecting (CameraPool). Only where the camera may start by itself.
    val warmCameras = route == Route.Home && when (cameraSettings.autoStart) {
        CameraAutoStart.ALWAYS -> true
        CameraAutoStart.NEVER -> false
        CameraAutoStart.WIFI_ONLY -> onUnmeteredNetwork(context)
    }
    val warmTargets = printers.filter { it.source == PrinterSource.LOCAL && !it.viaCloud && it.isOnline }.map { it.id to it.firmware }
    LaunchedEffect(warmCameras, warmTargets, cameraConfig) {
        if (!warmCameras) return@LaunchedEffect
        warmTargets.forEach { (printerId, firmware) ->
            val builtIn = viewModel.cameraSource(printerId.value, firmware, viaCloud = false).first
            val deck = cameraConfig.deckFor(printerId.value)
            val first = deck.entries.getOrNull(deck.startIndex)?.camera?.let { CameraSource.Custom(it) } ?: builtIn
            listOfNotNull(first, builtIn).distinct().forEach { source ->
                if (source.isRtsp) CameraPool.prewarm(source) { listener -> source.newRtspClient(listener)!! }
            }
        }
    }
    // Every screen's notes go to the one snackbar host, settings pages included.
    // The P2S's own toolhead under its AMS (OrcaSlicer's render, AGPL-3.0, resources/images/fd_calibration_auto_n7.png).
    val p2sToolhead = androidx.compose.ui.graphics.ImageBitmap.imageResource(dev.skye.orcahandy.app.R.drawable.toolhead_p2s)
    val printerModels = printers.associate { it.id.value to it.model }
    val toolheadFor: (String?) -> androidx.compose.ui.graphics.ImageBitmap? = remember(printerModels, p2sToolhead) {
        // The printer names itself "Bambu Lab P2S" (its product name); the serial's table says "P2S" (matching
        // only "P2S" kept the drawn toolhead).
        { id -> if (dev.skye.orcahandy.core.HmsWiki.plainModel(printerModels[id]).equals("P2S", ignoreCase = true)) p2sToolhead else null }
    }
    // The 3D AMS, its light layers read once the app is up (the first printer page then shows it at once).
    val amsPainter = remember { dev.skye.orcahandy.app.AmsPictures(pickerContext) }
    LaunchedEffect(amsPainter) {
        kotlinx.coroutines.delay(1_500)
        amsPainter.warm()
    }
    // "What it means" on an alert: the page for its code in Bambu's list for the printer's model (HmsPages).
    val hmsPage: suspend (dev.skye.orcahandy.core.PrinterAlert, String?) -> String? = remember {
        { alert, printerId ->
            val app = pickerContext.applicationContext as OrcaHandyApplication
            val model = printerId?.let { id -> app.container.serialOf(id)?.let(dev.skye.orcahandy.core.lan.BambuModels::fromSerial) }
            dev.skye.orcahandy.app.HmsPages.find(alert, model)
        }
    }
    CompositionLocalProvider(LocalAppSnackbarHost provides snackbarHostState, LocalNow provides nowState, LocalToolheadPicture provides toolheadFor, LocalAmsPainter provides amsPainter, LocalHmsPage provides hmsPage) {
    // A tap on a tab is always its first page: afresh from another tab, and up to it from within. Only Back
    // and the app's own jumps come back to what was open in one.
    val tabAgain = remember { mutableIntStateOf(0) }
    TabsFrame(tab, visible = showTabBar, onSelect = { to ->
        if (to == tab) tabAgain.intValue++
        else {
            pageStates.removeState("tab:${to.wire}")
            if (to == AppTab.SLICER) { SlicerOpening.tapped(); slicer.closeOpened() }
            nav.go { Place(to) }
        }
    }, over = { PictureInFlight() }) {
    // A tab's own screen runs behind the floating bar and keeps its last row clear of it (LocalTabBarSpace).
    // What a tab's page remembers (the file open in Files, how far a list is scrolled) waits for you to come back.
    @Composable
    fun TabPage(tab: AppTab, content: @Composable () -> Unit) {
        pageStates.SaveableStateProvider("tab:${tab.wire}") {
            CompositionLocalProvider(LocalTabAgain provides tabAgain) { RoomForTabs(content) }
        }
    }
    val cameFrom = remember { arrayOfNulls<Route>(1) }
    AnimatedContent(
        targetState = route,
        contentKey = {
            when (it) {
                is Route.Detail -> "detail"
                is Route.Setup -> "setup"
                is Route.PrinterSettings -> "printer-settings"
                else -> it.toString()
            }
        },
        transitionSpec = {
            // Between two tabs, the way they lie in the bar;
            // otherwise deeper pages come in from the right and shallower ones from the left.
            // Under a picture that stays where it is until its model takes over, the pages only fade.
            if (PictureFlight.leaving != null) return@AnimatedContent fadeIn(fadeSpec) togetherWith fadeOut(fadeSpec)
            val from = initialState.tabIndex
            val to = targetState.tabIndex
            val forward = if (from != null && to != null) to >= from else targetState.depth >= initialState.depth
            val direction = if (forward) 1 else -1
            // A page of cards stays put and its cards do the sliding ([arrives]); come back to, it slides as a whole.
            val cards = targetState.hasCards && targetState.isNewAfter(initialState)
            (if (cards) fadeIn(fadeSpec) else slideInHorizontally(slideSpec) { width -> direction * width / 4 } + fadeIn(fadeSpec)) togetherWith
                (slideOutHorizontally(slideSpec) { width -> -direction * width / 4 } + fadeOut(fadeSpec))
        },
        label = "route",
    ) { target ->
        // Further in, or another tab: its cards come in. Back out again: they're where they were.
        val before = cameFrom[0]
        val arrival = rememberArrival(
            plays = target.isNewAfter(before),
            side = if (before == null) 0 else before.tabIndex?.let { a -> target.tabIndex?.let { b -> if (b >= a) 1 else -1 } } ?: 1,
        )
        SideEffect { cameFrom[0] = route }
        CompositionLocalProvider(LocalArrival provides arrival) {
        when (target) {
            Route.Home -> TabPage(AppTab.PRINTERS) { PrinterListScreen(
                state = ListScreenState(
                    printers = printers,
                    summary = summarize(printers),
                    hasOwnPrinters = ownIds.isNotEmpty(),
                    account = cloud,
                    error = repositoryState.lastError,
                    refreshing = refreshing,
                    showNotificationPrompt = !notifications.granted && !promptDismissed,
                ),
                snackbarHostState = snackbarHostState,
                onOpenPrinter = { nav.go { copy(printer = it.value) } },
                onRefresh = viewModel::refresh,
                onHelp = { nav.go { copy(help = true) } },
                // The Me tab replaced the avatar.
                onAccount = null,
                onSignIn = {
                    nav.go { copy(account = true) }
                    awaitingSignIn = true
                    viewModel.signIn()
                },
                onAddByIp = { viewModel.beginSetup(null) },
                onRetryCloud = viewModel::retryCloud,
                onDismissError = viewModel::dismissError,
                onEnableNotifications = notifications.request,
                onDismissNotificationPrompt = {
                    promptDismissed = true
                    preferences.notificationPromptDismissed = true
                },
                onCameraWall = { nav.go { copy(wall = true) } },
            ) }

            is Route.Detail -> pageStates.SaveableStateProvider("printer:${target.printerId}") {
                val printerId = PrinterId(target.printerId)
                val printer = printers.firstOrNull { it.id == printerId }
                if (printer == null) {
                    // The printer vanished (or a stale notification pointed at one we do not know).
                    LaunchedEffect(printerId) { nav.drop { it.printer == printerId.value } }
                } else {
                    // Local for a printer added by IP address, otherwise through Bambu Cloud.
                    // Home or away by whether the printer answers at home now (1 s), as the Cam's camera
                    // does; until known, by whether the phone is on Wi-Fi at all.
                    val printerHost = remember(printerId, lanPrinterIds) {
                        (context.applicationContext as dev.skye.orcahandy.app.OrcaHandyApplication).container.lanPrinter(printerId.value)?.host
                    }
                    val printerReach = rememberPrinterReach(printerHost)
                    val away = when (printerReach) {
                        CamReach.REMOTE -> true
                        CamReach.LOCAL -> false
                        CamReach.CHECKING -> !onLocalNetwork
                    }
                    // Off, said plainly: its Cam answers on this Wi-Fi, so the phone is at home, but the printer doesn't,
                    // and nothing fresh comes through the cloud either. Not "away, try the cloud" in a loop.
                    val homeCam = remember(printerId, cameraConfig.cameras) { viewModel.homeCam(printerId.value) }
                    val camReach = if (homeCam != null && printerHost != null) rememberCamReach(homeCam) else CamReach.CHECKING
                    val offAtHome = printerReach == CamReach.REMOTE && camReach == CamReach.LOCAL &&
                        (!printer.isOnline || printer.isStale)
                    val shown = if (offAtHome && !printer.isOff) {
                        printer.copy(
                            statusLabel = "Off", tone = StatusTone.OFFLINE, isOnline = false, isOff = true, job = null, stage = null,
                            offlineReason = "${printer.name.trim()} isn't answering. Switched off?",
                        )
                    } else {
                        printer
                    }
                    // The camera list too: the relay goes through a paired Cam (Option 2).
                    // Known to be off: no camera attempts through the Cam or the cloud, just say so.
                    val camera = remember(printerId, cloud.phase, cloud.printerCount, printer.firmware, away, cameraSettings.cloudCameraAsBambuStudio, cameraConfig.cameras, shown.isOff) {
                        if (shown.isOff) null to (shown.offlineReason ?: "${printer.name.trim()} isn't answering. Switched off?")
                        else viewModel.cameraSource(printerId.value, printer.firmware, away)
                    }
                    val cameraDeck = rememberCameraDeck(cameraConfig, printerId.value, camera)
                    PrinterDetailScreen(
                        screenState = DetailScreenState(
                            printer = shown,
                            files = repositoryState.files[printerId],
                            fileProblem = repositoryState.fileProblems[printerId],
                            isBusy = printerId in busy,
                            isOnThisPhone = printerId.value in lanPrinterIds,
                            cameraSource = camera.first,
                            cameraUnavailable = camera.second,
                            cameraDeck = cameraDeck,
                            cameraAutoStart = when (cameraSettings.autoStart) {
                                CameraAutoStart.ALWAYS -> true
                                CameraAutoStart.NEVER -> false
                                CameraAutoStart.WIFI_ONLY -> remember(printerId) { onUnmeteredNetwork(context) }
                            },
                            refreshing = printerRefreshing,
                            filament = repositoryState.statuses[printerId]?.withWanted(wantedSettings[printerId])?.let { status ->
                                status.filament?.let {
                                    FilamentUi(
                                        printerId.value, printer.name, status.state, it, spoolAmounts,
                                        canControl = printer.isOnline && printer.controlsNote == null,
                                        busy = printerId in busy,
                                        likeScreen = appearance.amsLikeScreen,
                                    )
                                }
                            },
                        ),
                        snackbarHostState = snackbarHostState,
                        actions = remember(printerId, viewModel) {
                            detailActions(
                                printerId = printerId,
                                printerName = { printer.name },
                                viewModel = viewModel,
                                onBack = ::goBack,
                                onOpenSettings = { nav.go { copy(printerSettings = printerId.value) } },
                            )
                        },
                    )
                }
            }

            Route.CameraWall -> {
                val wallHeadsUps by (context.applicationContext as OrcaHandyApplication).container.settings.headsUps.collectAsStateWithLifecycle()
                val wallPrinters = remember(printers, cloud.phase, cameraSettings.cloudCameraAsBambuStudio, cameraConfig.cameras) {
                    printers.map { printer ->
                        // Known to be off: no camera attempts, just say so (as on the printer's page), not the printer's
                        // last picture under "Connecting" while it is switched off.
                        if (printer.isOff) return@map WallPrinter(printer.id.value, printer.name, null, "Printer off")
                        // As on the printer's page: at home its own camera; reached through Bambu Cloud (away), the
                        // OrcaHandy Cam's relay first, then Bambu Cloud's camera, not the printer's home address, which
                        // only times out on mobile data.
                        val (source, why) = viewModel.cameraSource(printer.id.value, printer.firmware, viaCloud = printer.viaCloud)
                        WallPrinter(printer.id.value, printer.name, source, why)
                    }
                }
                CameraWallScreen(
                    config = cameraConfig,
                    printers = wallPrinters,
                    onChange = { change -> cameraStore.update(change) },
                    onEditSources = { nav.go { copy(sources = true) } },
                    onBack = ::goBack,
                    onAddCamera = { addingCamera = true },
                    onOpenPrinter = { id -> nav.go { Place(tab = tab, printer = id) } },
                    quietHours = wallHeadsUps.quiet,
                    onQuietHours = { nav.go { bare().copy(settings = true, section = SettingsSection.ALERTS) } },
                    onTestAlerts = { dev.skye.orcahandy.app.CamAlertService.sendTest(context) },
                )
            }

            Route.CameraSources -> CameraSourcesScreen(
                config = cameraConfig,
                printers = printers.map { CameraPrinter(it.id.value, it.name) },
                onChange = { change -> cameraStore.update(change) },
                onBack = ::goBack,
            )

            Route.Account -> AccountScreen(
                state = AccountScreenState(
                    account = cloud,
                    pluginDownloaded = remember(cloud.phase) { viewModel.cloudPluginDownloaded() },
                    printers = printers.filter { viewModel.isCloudPrinter(it.id.value) },
                    hiddenPrinters = remember(cloud, repositoryState, hiddenStamp) { viewModel.hiddenPrinters() },
                    cloudCamera = cameraSettings.cloudCameraAsBambuStudio,
                ),
                page = remember(viewModel) { SignInPageHooks(viewModel::onSignInPageMessage, viewModel::attachSignInPage) },
                onBack = ::goBack,
                onSignIn = {
                    awaitingSignIn = true
                    viewModel.signIn()
                },
                onCancelSignIn = viewModel::cancelSignIn,
                onRetry = viewModel::retryCloud,
                onSignOut = viewModel::signOut,
                more = AccountPageActions(
                    onOpenPrinter = { id -> nav.go { copy(printerSettings = id) } },
                    onShowHidden = { serial ->
                        viewModel.showHiddenPrinter(serial)
                        hiddenStamp++
                    },
                    onCloudCamera = { on -> viewModel.updateCameraSettings { it.copy(cloudCameraAsBambuStudio = on) } },
                ),
            )

            // Back out of a page and the hub is exactly as it was (scroll, search): each settings
            // page keeps its own saved state while the hub is open.
            is Route.Settings -> settingsStates.SaveableStateProvider("settings:${target.section}") {
                // Always the same shape, so the hub's scroll is saved as it really was while it slides away
                // (switching between TabPage and none mid-animation rebuilt it at the top).
                val hub = @Composable { content: @Composable () -> Unit ->
                    val onMeTab = target.section == null && tab == AppTab.ME && !place.settings
                    // The same shape either way: only the room's size changes.
                    val side = rememberWindowShape().isPhoneOnItsSide
                    CompositionLocalProvider(
                        LocalTabBarSpace provides if (onMeTab && !side) TabBarHeight else 0.dp,
                        LocalTabRailSpace provides if (onMeTab && side) TabRailWidth else 0.dp,
                        LocalTabAgain provides if (onMeTab) tabAgain else null,
                    ) { content() }
                }
                hub {
                // As it was when it came: it keeps its title while it slides away.
                val isTab = remember { tab == AppTab.ME && !place.settings }
                SettingsScreen(
                    isTab = isTab,
                    state = SettingsState(
                        appearance = appearance,
                        camera = cameraSettings,
                        notificationsOn = notifications.granted,
                        account = cloud,
                        printers = printers.filter { it.id.value in ownIds },
                        hiddenPrinters = remember(cloud, repositoryState, hiddenStamp) { viewModel.hiddenPrinters() },
                        cameraCount = cameraConfig.cameras.size,
                        cams = cameraConfig.cameras.filter { it.isOrcaHandyCam },
                        turnRelay = cameraConfig.turnRelay,
                        spools = spoolAmounts.list,
                        stats = StatsInput(
                            local = localPrints,
                            cloud = cloudPrints,
                            cloudHistory = cloudHistory,
                            account = cloud,
                            printers = printers.filter { it.id.value in ownIds },
                        ),
                    ),
                    section = target.section,
                    highlight = place.highlight,
                    actions = SettingsActions(
                        onBack = ::goBack,
                        // A page's own arrow asks for no page at all: one step back, like Back.
                        onSection = { page -> if (page == null) goBack() else nav.go { copy(settings = true, section = page, highlight = null) } },
                        onAppearanceChange = viewModel::updateAppearance,
                        onCameraChange = viewModel::updateCameraSettings,
                        onPickFolder = { pickFolder.launch(null) },
                        onNotifications = notifications.request,
                        onOpenPrinter = { nav.go { copy(printerSettings = it.value) } },
                        onShowHiddenPrinter = { serial ->
                            viewModel.showHiddenPrinter(serial)
                            hiddenStamp++
                        },
                        onAccount = { nav.go { copy(account = true) } },
                        onSignOut = viewModel::signOut,
                        onCameras = { nav.go { copy(sources = true) } },
                        onSignIn = {
                            nav.go { copy(account = true) }
                            awaitingSignIn = true
                            viewModel.signIn()
                        },
                        onRetryCloud = viewModel::retryCloud,
                        onAddByIp = { viewModel.beginSetup(null) },
                        onHelp = { nav.go { copy(help = true) } },
                        onRefreshCloudHistory = printStore::refreshCloud,
                        onAddCamera = { addingCamera = true },
                        makerWorldPage = { back ->
                            val c = (context.applicationContext as OrcaHandyApplication).container
                            dev.skye.orcahandy.app.ui.makerworld.MakerWorldSettingsPage(c.tasteKeeper, c.makerWorldBrowser, back)
                        },
                        onTurnRelay = { relay ->
                            cameraStore.update { it.copy(turnRelay = relay) }
                            val cams = cameraConfig.cameras.filter { it.isOrcaHandyCam }
                            Thread({
                                val handed = cams.count { cam -> handTurnRelay(cam, relay) }
                                viewModel.showMessage(
                                    when {
                                        cams.isEmpty() -> "Saved."
                                        handed == cams.size -> "Saved, and given to ${if (cams.size == 1) "your Cam" else "your ${cams.size} Cams"}."
                                        else -> "Saved. ${cams.size - handed} Cam(s) not reached. Save again at home."
                                    },
                                )
                            }, "turn-relay").start()
                        },
                        onOpenVideo = { uri -> playingVideo = uri },
                        onOpenSetting = { entry ->
                            val printerId = entry.printerId
                            if (entry.accountPage) {
                                nav.go { copy(account = true) }
                            } else if (printerId != null) {
                                nav.go { copy(printerSettings = printerId) }
                            } else {
                                // Already on the hub, as the Me tab: lit up there, not a second one without its tabs.
                                if (tab == AppTab.ME && !place.settings && entry.section == null) nav.here { copy(highlight = entry.key) }
                                else nav.go { copy(settings = true, section = entry.section, highlight = entry.key) }
                            }
                        },
                    ),
                )
                }
            }

            Route.Spools -> TabPage(AppTab.SPOOLS) {
                SpoolsPage(
                    spoolAmounts.list,
                    printerName = { id -> printers.firstOrNull { it.id.value == id }?.name?.trim() ?: "a removed printer" },
                    onBack = null,
                )
            }

            Route.MakerWorld -> TabPage(AppTab.MAKERWORLD) {
                val container = (context.applicationContext as OrcaHandyApplication).container
                val mwPictures = remember { container.makerWorldPictures.asSource() }
                // What you have, for For you (§6.6): your printers, AMS and Spools, this phone, and paired Bluetooth names, each with its switch on.
                val tasteVersion by container.tasteKeeper.changes.collectAsStateWithLifecycle()
                val tasteFilament = repositoryState.statuses.values.mapNotNull { it.filament }
                // Filament you still have (loaded or on the shelf), not empty rolls waiting out their month in Used up.
                val tasteSpoolTypes = spoolAmounts.list
                    .filter { it.place != dev.skye.orcahandy.core.stats.SpoolList.Place.USED_UP }
                    .mapNotNull { it.type?.trim()?.takeIf(String::isNotEmpty) }
                    .toSet()
                // Small value keys: a new AMS, slot count, external spool or spool type restarts this, not each status tick.
                val tasteAmsKey = tasteFilament.map { f -> f.units.map { it.kind to it.slots.size } to f.external.isNotEmpty() }
                // Your Bambu print history: prints of MakerWorld models made anywhere teach For you (each once).
                LaunchedEffect(cloudPrints) {
                    container.tasteKeeper.printHistory(cloudPrints)
                    container.makerWorldBrowser.mine?.printHistory(cloudPrints)
                }
                LaunchedEffect(printers.map { it.model }, tasteAmsKey, tasteSpoolTypes, tasteVersion) {
                    val s = container.tasteKeeper.settings()
                    container.tasteKeeper.setThings(dev.skye.orcahandy.app.makerworld.thingsNow(context, printers.mapNotNull { it.model }, tasteFilament, tasteSpoolTypes, s))
                }
                SideEffect {
                    taker.yours = printers.mapNotNull { it.model }.toSet()
                    // Your first printer that MakerWorld knows by name: what "For you" and "For my P2S" mean.
                    container.makerWorldBrowser.printerCode = printers.firstNotNullOfOrNull { p -> p.model?.let(dev.skye.orcahandy.core.sources.makerworld.BambuPrinterCodes::codeOf) }
                }
                dev.skye.orcahandy.app.ui.makerworld.MakerWorldPage(
                    makerWorld, taker, container.pauseSwitches, container.makerWorldBrowser, mwPictures,
                    onOpened = { nav.go { Place(AppTab.SLICER) } },
                    onTaken = { nav.go { Place(AppTab.FILES) } },
                )
            }

            Route.Slicer -> TabPage(AppTab.SLICER) {
                val openedKey by remember(slicer) { slicer.state.map { it.opened?.key }.distinctUntilChanged() }
                    .collectAsStateWithLifecycle(initialValue = slicer.state.value.opened?.key)
                val sliced = openedFile(openedKey)
                Box(Modifier.fillMaxSize()) {
                    SlicerTab(
                        slicer = slicer,
                        ams = amsChoices,
                        printerLabel = slicerPrinterLabel,
                        onOpenModel = { pickModel.launch(arrayOf("*/*")) },
                        onSave = ::saveSlice,
                        onShare = ::shareSlice,
                        onPrint = { record ->
                            val item = FileItem.Slice(record)
                            printTargets(item).takeIf { it.isNotEmpty() }?.let { setUpPrint(item, it) }
                                ?: viewModel.showMessage("No printer can take this print.")
                        },
                        onPrintOpened = sliced?.let { file -> printTargets(file).takeIf { it.isNotEmpty() }?.let { { setUpPrint(file, it) } } },
                        onEditOpened = {
                            when (sliced) {
                                is FileItem.Slice -> slicer.editModelOf(sliced.record, viewModel::showMessage)
                                is FileItem.OnPrinter -> filesController.editModelOf(sliced)
                                else -> Unit
                            }
                        },
                        onMessage = viewModel::showMessage,
                        onLeave = ::goBack,
                    )
                    // The tab had nowhere to show the app's notes (a slice that couldn't be sent, the designer's settings):
                    // under its top buttons, clear of the sheet and the tab bar below.
                    QuietSnackbarHost(snackbarHostState, Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 64.dp))
                }
            }

            Route.Files -> TabPage(AppTab.FILES) {
                val slicerState by slicer.state.collectAsStateWithLifecycle()
                val timelapses by filesController.timelapses.collectAsStateWithLifecycle()
                val printerVideos by filesController.printerVideos.collectAsStateWithLifecycle()
                val transfers by filesController.transfers.collectAsStateWithLifecycle()
                val filesReading by viewModel.filesReading.collectAsStateWithLifecycle()
                val choiceGroups by TimelapseChoices.groups.collectAsStateWithLifecycle()
                LaunchedEffect(choiceGroups) { filesController.refreshTimelapses() }
                val mine = printers.filter { it.id.value in ownIds }
                LaunchedEffect(mine.map { it.id.value to it.isOnline }) {
                    mine.filter { it.isOnline }.forEach { filesController.refreshPrinterVideos(it.id.value) }
                }
                val facts by filesController.facts.collectAsStateWithLifecycle()
                LaunchedEffect(repositoryState.files) {
                    mine.forEach { p -> repositoryState.files[p.id]?.let { filesController.rememberPrints(p.id.value, it) } }
                }
                // A printer's files show at once as they were last time, while they're read again.
                val printed = mine.associate { p -> p.id to filesController.printerPrints(p.id.value, repositoryState.files[p.id]) }
                val items = remember(slicerState.slices, slicerState.recent, timelapses, printed, printerVideos, facts, mine.map { it.id to it.name }) {
                    FileCatalog.build(
                        slices = slicerState.slices,
                        // The shapes added in the Slicer are no files of yours.
                        models = slicerState.recent.filterNot { it.id.startsWith(dev.skye.orcahandy.app.slicer.Slicer.SHAPE) },
                        timelapses = timelapses,
                        printers = mine.map { p ->
                            Triple(p.id.value, p.name, printed[p.id]?.let { it + filesController.printerVideosOf(p.id.value, printerVideos[p.id.value]) })
                        },
                        facts = facts,
                    )
                }
                // Every file's picture, made while the tab is open, a printer's newest first.
                // By what's there, not by what's learned of them on the way: each would start this over.
                LaunchedEffect(items.map { it.key }, mine.filter { it.isOnline }.map { it.id }) {
                    kotlinx.coroutines.delay(1_500) // the cards on screen ask first
                    filesController.fillPictures(items.filter { it !is FileItem.OnPrinter || mine.any { p -> p.id.value == it.printer && p.isOnline } })
                }
                FilesScreen(
                    items = items,
                    printers = mine.map { p ->
                        FilesPrinter(
                            id = p.id.value, name = p.name, online = p.isOnline,
                            listed = printed[p.id] != null,
                            problem = repositoryState.fileProblems[p.id],
                            canPrint = p.canStartPrint,
                            reading = p.id in filesReading,
                        )
                    },
                    choices = TimelapseChoices.asking(choiceGroups).sortedByDescending { it.createdAt }
                        .map { g -> FilesChoice(g.id, g.jobName?.let { dev.skye.orcahandy.app.files.shortTitle(it).replace('_', ' ') } ?: "The last print on ${g.printerName}", g.videos.map { it.uri }) },
                    transfers = transfers,
                    pictures = filesController.pictures,
                    actions = FilesActions(
                        onLoadPrinter = { id, force -> viewModel.loadFiles(PrinterId(id), force) },
                        onReadAgain = { id -> viewModel.loadFiles(PrinterId(id), force = true, say = true) },
                        onOpenPrinter = { nav.go { copy(printer = it) } },
                        onOpenChoice = { TimelapseProgress.openChoice.value = it },
                        onPrint = { item, printerId ->
                            printSetup(item, printerId)
                        },
                        onSend = { slices, printerId -> filesController.send(slices.map { it.record }, printerId, printerName(printerId)) },
                        isHere = filesController::isHere,
                        onOpenInSlicer = { item ->
                            openedItem = item
                            PictureFlight.leave(slicer.plates.state.value.project.plates.flatMap { p -> p.objects.map { it.id } }.toSet())
                            when (item) {
                                is FileItem.Model -> slicer.select(item.model)
                                is FileItem.Slice -> slicer.openSlice(item.record)
                                is FileItem.OnPrinter -> filesController.openInSlicer(item)
                                is FileItem.Video -> Unit
                            }
                            nav.go { Place(AppTab.SLICER) }
                        },
                        onPlay = { item ->
                            when (item) {
                                is FileItem.Video -> playingVideo = item.timelapse.uri
                                is FileItem.OnPrinter -> filesController.play(item) { uri -> playingVideo = uri }
                                else -> Unit
                            }
                        },
                        onShare = { list -> filesController.share(list) { intent -> pickerContext.startActivity(intent) } },
                        onSave = { list ->
                            val slices = list.filterIsInstance<FileItem.Slice>().map { it.record }
                            // The slices' folder is picked once; until then, only the first goes (the picker saves it).
                            if (slicer.folder == null) slices.firstOrNull()?.let(::saveSlice) else slices.forEach(::saveSlice)
                            filesController.saveToPhone(list.filterNot { it is FileItem.Slice })
                        },
                        onDelete = { list -> filesController.delete(list) { record -> slicer.forget(record) } },
                        onRename = { file, name -> filesController.rename(file, name) },
                        onQueue = { files ->
                            files.forEach { queueFile(pickerContext, it.printer, it.file) }
                            val where = files.map { it.printerName }.distinct().singleOrNull()?.let { "$it's queue" } ?: "their printers' queues"
                            viewModel.showMessage(if (files.size == 1) "Added to $where." else "${files.size} added to $where.")
                        },
                    ),
                )
            }

            Route.Help -> HelpScreen(
                versionName = appVersion(LocalContext.current),
                account = cloud,
                onBack = ::goBack,
                // Over Help, so back comes back here (signing in still ends on the printers).
                onSignIn = {
                    nav.go { copy(account = true) }
                    awaitingSignIn = true
                    viewModel.signIn()
                },
                onAddByIp = { viewModel.beginSetup(null) },
                onAddCamera = { addingCamera = true },
                onReport = { nav.go { copy(help = false, settings = true, section = SettingsSection.REPORT) } },
            )

            is Route.PrinterSettings -> {
                val printerId = target.printerId
                val printer = printers.firstOrNull { it.id.value == printerId }
                if (printer == null) {
                    // Removed, hidden, or turned into a local printer: nothing left to show.
                    LaunchedEffect(printerId) { nav.drop { it.printerSettings == printerId } }
                } else {
                    val (host, serial) = remember(printerId, repositoryState) { viewModel.connectionInfo(printerId) }
                    PrinterSettingsScreen(
                        state = PrinterSettingsState(printer, host, serial),
                        snackbarHostState = snackbarHostState,
                        actions = PrinterSettingsActions(
                            onBack = ::goBack,
                            onRename = { viewModel.renamePrinter(printerId, it) },
                            onEditConnection = { viewModel.beginSetup(printerId) },
                            onRemove = {
                                viewModel.removePrinter(printerId)
                                nav.drop { it.printer == printerId || it.printerSettings == printerId }
                            },
                            onConnectLocally = { viewModel.connectLocally(printerId) },
                            onHide = {
                                viewModel.hidePrinter(printerId)
                                nav.drop { it.printer == printerId || it.printerSettings == printerId }
                            },
                            onVideoRecording = { viewModel.setVideoRecording(printer.id, it) },
                        ),
                        camerasSection = {
                            PrinterCamerasSection(
                                printerId = printerId,
                                printerName = printer.name,
                                config = cameraConfig,
                                onChange = { change -> cameraStore.update(change) },
                            )
                        },
                    )
                }
            }

            is Route.Setup -> setup?.let { current ->
                PrinterSetupScreen(
                    state = current,
                    onFormChange = viewModel::updateForm,
                    onConnect = viewModel::connect,
                    onSave = { viewModel.saveFoundPrinter() },
                    onTrustNewCertificate = viewModel::trustNewCertificate,
                    onBack = ::closeSetup,
                    knownSerials = remember(lanPrinterIds) {
                        (pickerContext.applicationContext as OrcaHandyApplication).container.lanPrinters.value.map { it.serial.uppercase() }.toSet()
                    },
                )
            }
        }
        }
    }
    }
    }

    offerCamFor?.let { id ->
        val name = printers.firstOrNull { it.id.value == id }?.name ?: "your printer"
        AppDialog(
            onDismissRequest = { offerCamFor = null },
            icon = { Icon(OrcaIcons.Videocam, contentDescription = null) },
            title = { Text("A second view of $name?") },
            text = {
                Text(
                    "Use a spare phone with OrcaHandy Cam.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    offerCamFor = null
                    addingCamera = true
                }) { Text("Set up a Cam") }
            },
            dismissButton = { TextButton(onClick = { offerCamFor = null }) { Text("Not now") } },
        )
    }

    choosingTimelapse?.let { groupId ->
        val appContext = LocalContext.current.applicationContext
        val container = (appContext as OrcaHandyApplication).container
        val groups by dev.skye.orcahandy.app.media.TimelapseChoices.groups.collectAsStateWithLifecycle()
        LaunchedEffect(groupId) {
            // Videos deleted in the gallery meanwhile leave the page; with one left there's nothing to pick.
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                dev.skye.orcahandy.app.media.TimelapseChoices.load(appContext)
                dev.skye.orcahandy.app.media.TimelapseChoices.refresh(appContext, container.media, groupId)
            }
        }
        val group = groups.firstOrNull { it.id == groupId }
        if (group == null || group.videos.size < 2) {
            LaunchedEffect(group) {
                kotlinx.coroutines.delay(1_500) // the store loads first
                if ((dev.skye.orcahandy.app.media.TimelapseChoices.group(groupId)?.videos?.size ?: 0) < 2) {
                    choosingTimelapse = null
                    viewModel.showMessage("Nothing left to pick.")
                }
            }
        } else {
            TimelapseChoicePage(
                group = group,
                onClose = { choosingTimelapse = null },
                onKeepAll = {
                    choosingTimelapse = null
                    dev.skye.orcahandy.app.media.TimelapseChoices.keepAll(appContext, group.id)
                    viewModel.showMessage("All ${group.videos.size} kept, with your snapshots.")
                },
                onKeep = { video ->
                    choosingTimelapse = null
                    val others = group.videos.size - 1
                    // The others are deleted, after a few seconds to change your mind.
                    uiScope.launch {
                        snackbarHostState.currentSnackbarData?.dismiss()
                        val result = withTimeoutOrNull(6_000) {
                            snackbarHostState.showSnackbar(
                                "Keeping the ${video.label.lowercase()} one. The other${if (others > 1) " $others are" else " is"} deleted.",
                                actionLabel = "Undo",
                                duration = SnackbarDuration.Indefinite,
                            )
                        }
                        if (result == SnackbarResult.ActionPerformed) {
                            choosingTimelapse = group.id
                            return@launch
                        }
                        val failed = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            dev.skye.orcahandy.app.media.TimelapseChoices.keep(appContext, container.media, group.id, video.uri) { old, new ->
                                container.prints.replaceTimelapse(old, new)
                            }
                        }
                        if (failed > 0) viewModel.showMessage("Couldn't delete $failed. Use your gallery.")
                    }
                },
            )
        }
    }
    // Report a problem's sheet, asked for from anywhere (a printer's error), and the crash of the last run offered once.
    val reportReason by ReportRequests.open.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) {
        val crash = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { dev.skye.orcahandy.app.CrashKeeper.read(context) }
        if (crash != null && ReportRequests.open.value == null) {
            ReportRequests.ask(ReportReason("OrcaHandy closed at " + java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date(crash.atMs)), crash = true))
        }
    }
    reportReason?.let { reason ->
        ReportSheet(
            reason,
            say = viewModel::showMessage,
            onDismiss = { ReportRequests.open.value = null },
            onSeeAll = {
                ReportRequests.open.value = null
                nav.go { bare().copy(settings = true, section = SettingsSection.REPORT) }
            },
        )
    }
    val printStartAsk by viewModel.printStartAsk.collectAsStateWithLifecycle()
    if (printStartAsk != null) {
        AppDialog(
            onDismissRequest = { viewModel.answerPrintStart(false) },
            title = { Text("Start prints from this phone?") },
            text = {
                Text(
                    "Untested on a real printer. Watch it the first time.",
                )
            },
            confirmButton = { TextButton(onClick = { viewModel.answerPrintStart(true) }) { Text("Turn on and print") } },
            dismissButton = { TextButton(onClick = { viewModel.answerPrintStart(false) }) { Text("Not now") } },
        )
    }
    choosingPlate?.let { plates ->
        AppDialog(
            onDismissRequest = { choosingPlate = null; viewModel.showMessage("All ${plates.size} plates are sliced, in Files.") },
            title = { Text("Which plate first?") },
            text = {
                androidx.compose.foundation.layout.Column {
                    Text("All ${plates.size} are in Files.", style = MaterialTheme.typography.bodySmall)
                    plates.forEachIndexed { i, r ->
                        TextButton(onClick = {
                            choosingPlate = null
                            val item = FileItem.Slice(r)
                            printTargets(item).takeIf { it.isNotEmpty() }?.let { setUpPrint(item, it) }
                        }) {
                            Text(
                                "Plate ${i + 1}" + listOfNotNull(
                                    r.printSeconds.takeIf { it > 0 }?.let(::formatDuration),
                                    r.weightGrams.takeIf { it > 0 }?.let { "%.0f g".format(it) },
                                ).joinToString("") { " · $it" },
                            )
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { choosingPlate = null; viewModel.showMessage("All ${plates.size} plates are sliced, in Files.") }) { Text("Later") } },
        )
    }
    choosingPrinter?.let { (item, targets) ->
        AppDialog(
            onDismissRequest = { choosingPrinter = null },
            title = { Text("Set up the print on") },
            text = {
                androidx.compose.foundation.layout.Column {
                    targets.forEach { printer ->
                        TextButton(onClick = { choosingPrinter = null; printSetup(item, printer.id.value) }) { Text(printer.name) }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { choosingPrinter = null }) { Text("Cancel") } },
        )
    }
    filesPrint?.let { setup ->
        val printerId = setup.printerId
        val id = PrinterId(printerId)
        val send = setup.send?.collectAsStateWithLifecycle()?.value
        // Outside the app's frame here: the 3D AMS comes along by hand.
        CompositionLocalProvider(LocalToolheadPicture provides toolheadFor, LocalAmsPainter provides amsPainter) { StartPrintScreen(
            printerId = printerId,
            printerName = printers.firstOrNull { it.id == id }?.name ?: "Printer",
            file = setup.file,
            filament = repositoryState.statuses[id]?.withWanted(wantedSettings[id])?.filament,
            send = send,
            // Again with this screen's own Files helper: the one that started the send may belong to a screen made before.
            onSendAgain = { if (setup.slice != null && setup.send != null) filesController.sendForPrint(setup.slice, printerId, printerName(printerId), setup.send) },
            onDismiss = { PrintSetups.open.value = null },
            onStart = { c ->
                // A slice: the file as it is on the printer now, or the phone's own for Bambu Cloud (Start waits for it).
                val file = if (setup.send == null) setup.file else (setup.send.value as? PrintSend.Ready)?.file
                if (file == null) {
                    // Start waits for the file, so this shouldn't come; the setup stays open, its bar saying where the send is.
                    dev.skye.orcahandy.core.log.OrcaLog.w(dev.skye.orcahandy.core.log.LogWords.PRINT, "print setup: Start before the file was ready (${setup.send?.value}), nothing sent")
                } else {
                    viewModel.startPrint(
                        PrintRequest(
                            // A phone file's button reads "Upload and print" (StartPrintScreen): that tap is the consent.
                            id, file, CloudPrintMode.LAN_FIRST, confirmUploadToCloud = file.source == dev.skye.orcahandy.core.JobSource.PHONE,
                            useAms = c.useAms, plate = c.plate, mapping = c.mapping,
                            bedLeveling = c.bedLeveling, flowCalibration = c.flowCalibration, timelapse = c.timelapse,
                        ),
                        gramsPerSpool = c.gramsPerSpool,
                    )
                    PrintSetups.open.value = null
                }
            },
        ) }
    }
    playingVideo?.let { uri ->
        // A new video is a new player (its state, its VideoView).
        androidx.compose.runtime.key(uri) {
            TimelapsePlayer(
            uri = uri,
            onClose = { playingVideo = null },
            onDeleted = { gone ->
                playingVideo = null
                    viewModel.showMessage(if (gone) "Timelapse deleted." else "Couldn't delete it. Use your gallery.")
                },
            )
        }
    }
    if (addingCamera) {
        val mine = printers.filter { it.id.value in ownIds }
        val owners = ownerChoices(mine.map { CameraPrinter(it.id.value, it.name) }, cameraConfig.groups)
        val obvious = mine.singleOrNull()?.id?.value
        if (owners.isEmpty()) {
            LaunchedEffect(Unit) {
                viewModel.showMessage("Add your printer first, then its cameras.")
                addingCamera = false
            }
        } else {
            AddCameraFlow(
                owner = obvious?.let { CameraOwner(printerId = it) } ?: owners.first().owner,
                owners = owners,
                askOwner = obvious == null,
                onSave = { camera ->
                    cameraStore.update { it.withCamera(camera) }
                    viewModel.showMessage("${camera.name} added")
                    addingCamera = false
                },
                onDismiss = { addingCamera = false },
            )
        }
    }

    // OrcaHandy Cam's pairing code, scanned with the phone's camera: "Add a camera", filled in. It
    // goes with the printer on screen, or the only printer; otherwise the page asks where.
    camPairingLink?.let { link ->
        val prefill = remember(link) { camPrefill(link) }
        val mine = printers.filter { it.id.value in ownIds }
        val owners = ownerChoices(mine.map { CameraPrinter(it.id.value, it.name) }, cameraConfig.groups)
        val obvious = detailId?.takeIf { id -> mine.any { it.id.value == id } } ?: mine.singleOrNull()?.id?.value
        when {
            prefill == null -> LaunchedEffect(link) {
                viewModel.showMessage("Not an OrcaHandy Cam code.")
                onCamPairingHandled()
            }
            owners.isEmpty() -> LaunchedEffect(link) {
                viewModel.showMessage("Add your printer first, then scan again.")
                onCamPairingHandled()
            }
            else -> CameraEditorDialog(
                initial = null,
                owner = obvious?.let { CameraOwner(printerId = it) } ?: owners.first().owner,
                askOwner = obvious == null,
                owners = owners,
                prefill = prefill,
                onSave = { camera ->
                    cameraStore.update { it.withCamera(camera) }
                    viewModel.showMessage("${camera.name} added")
                    onCamPairingHandled()
                },
                onDismiss = onCamPairingHandled,
            )
        }
    }
}

private fun detailActions(
    printerId: PrinterId,
    printerName: () -> String,
    viewModel: PrintersViewModel,
    onBack: () -> Unit,
    onOpenSettings: () -> Unit,
) = object : DetailActions {
    override fun back() = onBack()
    override fun openPrinterSettings() = onOpenSettings()
    override fun connectLocally() = viewModel.connectLocally(printerId.value)
    override fun pause() {
        dev.skye.orcahandy.app.LocalPauses.note(printerId.value)
        viewModel.send(PrinterCommand.Pause(printerId))
    }
    override fun resume() = viewModel.send(PrinterCommand.Resume(printerId))
    override fun stop() = viewModel.send(PrinterCommand.Stop(printerId))
    override fun setTemperature(heater: Heater, celsius: Int) {
        // "Heating done" when the printer gets there (only after a preheat started here).
        val now = System.currentTimeMillis()
        when (heater) {
            Heater.NOZZLE -> dev.skye.orcahandy.app.Preheats.watch.asked(printerId, nozzle = celsius, nowEpochMs = now)
            Heater.BED -> dev.skye.orcahandy.app.Preheats.watch.asked(printerId, bed = celsius, nowEpochMs = now)
        }
        viewModel.send(
            when (heater) {
                Heater.NOZZLE -> PrinterCommand.SetNozzleTemperature(printerId, celsius)
                Heater.BED -> PrinterCommand.SetBedTemperature(printerId, celsius)
            },
        )
    }
    override fun startPrint(file: JobFile, mode: CloudPrintMode, consent: Boolean, useAms: Boolean) =
        viewModel.startPrint(PrintRequest(printerId, file, mode, consent, useAms))
    override fun startStoragePrint(file: JobFile, choice: StartChoice) = viewModel.startPrint(
        PrintRequest(
            printerId, file, CloudPrintMode.LAN_FIRST, confirmUploadToCloud = false,
            useAms = choice.useAms, plate = choice.plate, mapping = choice.mapping,
            bedLeveling = choice.bedLeveling, flowCalibration = choice.flowCalibration, timelapse = choice.timelapse,
        ),
        gramsPerSpool = choice.gramsPerSpool,
    )
    override fun reloadFiles() = viewModel.loadFiles(printerId, force = true)
    override fun setLight(on: Boolean) = viewModel.setLight(printerId, on)
    override fun setFan(fanId: Int, percent: Int) = viewModel.setFan(printerId, fanId, percent)
    override fun refresh() = viewModel.refreshPrinter(printerId)
    override fun setSpeed(level: Int) = viewModel.send(PrinterCommand.SetSpeed(printerId, level))
    override fun setAirduct(mode: Int) = viewModel.setAirduct(printerId, mode)
    override fun move(axis: Axis, millimetres: Int): Boolean = viewModel.move(printerId, axis, millimetres)
    override fun home(): Boolean = viewModel.home(printerId)
    override fun calibrate(bedLeveling: Boolean, vibration: Boolean, motorNoise: Boolean): Boolean =
        viewModel.calibrate(printerId, bedLeveling, vibration, motorNoise)
    override fun extrude(millimetres: Int): Boolean = viewModel.extrude(printerId, millimetres)
    override fun saveSnapshot(picture: Bitmap, done: (String) -> Unit) = viewModel.saveSnapshot(printerName(), picture, done)
    override fun newClipFile(): File = viewModel.newClipFile()
    override fun saveClip(file: File, done: (String) -> Unit) = viewModel.saveClip(printerName(), file, done)
    override fun sendFilament(command: FilamentCommand) = viewModel.send(command)
    override fun setSpoolWeight(slot: FilamentSlot, grams: Int) = viewModel.setSpoolWeight(printerId, slot, grams)
}

private fun appVersion(context: Context): String =
    try {
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.packageManager.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(context.packageName, 0)
        }
        info.versionName ?: "unknown"
    } catch (missing: PackageManager.NameNotFoundException) {
        "unknown"
    }

class NotificationAccess(val granted: Boolean, val request: () -> Unit)

/** Tracks notification permission and asks for it (or opens settings) on request. */
@Composable
fun rememberNotificationAccess(onDenied: () -> Unit): NotificationAccess {
    val context = LocalContext.current
    var granted by remember { mutableStateOf(notificationsAllowed(context)) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        granted = notificationsAllowed(context)
        if (!ok) onDenied()
    }
    LifecycleResumeEffect(Unit) {
        granted = notificationsAllowed(context)
        onPauseOrDispose { }
    }
    return NotificationAccess(granted) {
        val needsRuntimePermission = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        if (needsRuntimePermission) {
            launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            context.startActivity(
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }
}

/** Wi-Fi or another network that does not count against a data plan. */
private fun onUnmeteredNetwork(context: Context): Boolean {
    val connectivity = context.getSystemService(ConnectivityManager::class.java) ?: return false
    val capabilities = connectivity.getNetworkCapabilities(connectivity.activeNetwork) ?: return false
    return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
}

/** The picked folder's own name, for Settings ("Recordings"), or a generic one. */
private fun folderName(context: Context, tree: Uri): String =
    runCatching {
        val document = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        context.contentResolver.query(document, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    }.getOrNull() ?: "Picked folder"


/** How long the home screen waits for the second back that closes the app. */
private const val CLOSE_AGAIN_MS = 2_000L

/** True once [value] has stayed true for [afterMs]; false again at once. */
/**
 * Whether the phone is on a Wi-Fi or wired network now, where a printer at home can be reached
 * (on mobile data alone it cannot). Follows changes as they happen.
 */
@Composable
private fun rememberOnLocalNetwork(): Boolean {
    val context = LocalContext.current.applicationContext
    var onLan by remember { mutableStateOf(hasLocalNetwork(context)) }
    androidx.compose.runtime.DisposableEffect(context) {
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: android.net.Network) {
                onLan = hasLocalNetwork(context)
            }

            override fun onLost(network: android.net.Network) {
                onLan = hasLocalNetwork(context)
            }
        }
        val request = android.net.NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
            .build()
        runCatching { connectivity?.registerNetworkCallback(request, callback) }
        onDispose { runCatching { connectivity?.unregisterNetworkCallback(callback) } }
    }
    return onLan
}

@Suppress("DEPRECATION") // allNetworks: every network, not only the default one (mobile data can be the default)
private fun hasLocalNetwork(context: Context): Boolean {
    val connectivity = context.getSystemService(ConnectivityManager::class.java) ?: return true
    return connectivity.allNetworks.any { network ->
        connectivity.getNetworkCapabilities(network)?.let {
            it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || it.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
        } == true
    }
}
