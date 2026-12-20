// OrcaHandy's root on iOS: Android's OrcaHandyApp.kt with what iOS can't do taken out (the Bambu account, the slicer
// and the phone's files, Android's pickers). The same view model and the same screens; the routes, back and the tab bar
// as on Android. (OrcaHandy on iOS.)
package dev.skye.orcahandy.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import dev.skye.orcahandy.app.CameraAutoStart
import dev.skye.orcahandy.app.OrcaHandyApplication
import dev.skye.orcahandy.app.PrintersViewModel
import dev.skye.orcahandy.core.PrinterCommand
import dev.skye.orcahandy.core.PrinterId
import dev.skye.orcahandy.core.withWanted
import kotlinx.coroutines.withTimeoutOrNull

private sealed interface IosRoute {
    val depth: Int

    /** Its place in the tab bar, for a tab's own screen; null for every other page (as Android's Route). */
    val tabIndex: Int?
        get() = when (this) {
            Home -> AppTab.PRINTERS.ordinal
            Spools -> AppTab.SPOOLS.ordinal
            MakerWorld -> AppTab.MAKERWORLD.ordinal
            Slicer -> AppTab.SLICER.ordinal
            Files -> AppTab.FILES.ordinal
            is Settings -> if (section == null) AppTab.ME.ordinal else null
            else -> null
        }

    data object Home : IosRoute {
        override val depth = 0
    }

    data object Spools : IosRoute {
        override val depth = 0
    }

    data object MakerWorld : IosRoute {
        override val depth = 0
    }

    data object Slicer : IosRoute {
        override val depth = 0
    }

    data object Files : IosRoute {
        override val depth = 0
    }

    data class Detail(val printerId: String) : IosRoute {
        override val depth = 1
    }

    data class Settings(val section: SettingsSection?) : IosRoute {
        override val depth = if (section == null) 1 else 2
    }

    data object Help : IosRoute {
        override val depth = 2
    }

    data class PrinterSettings(val printerId: String) : IosRoute {
        override val depth = 3
    }

    data object CameraWall : IosRoute {
        override val depth = 1
    }

    data object CameraSources : IosRoute {
        override val depth = 3
    }

    data class Setup(val printerId: String?) : IosRoute {
        override val depth = 4
    }
}

@Composable
fun IosOrcaHandyApp(viewModel: PrintersViewModel) {
    val container = OrcaHandyApplication.instance.container
    val repositoryState by viewModel.state.collectAsState()
    val nowState = viewModel.now.collectAsState()
    val now by remember { derivedStateOf { nowState.value / PRESENT_EVERY_MS * PRESENT_EVERY_MS } }
    val busy by viewModel.busy.collectAsState()
    val refreshing by viewModel.refreshing.collectAsState()
    val lanPrinterIds by viewModel.lanPrinterIds.collectAsState()
    val setup by viewModel.setup.collectAsState()
    val cloud by viewModel.cloud.collectAsState()
    val wantedSettings by viewModel.wantedSettings.collectAsState()
    val printerRefreshing by viewModel.printerRefreshing.collectAsState()
    val cameraSettings by viewModel.cameraSettings.collectAsState()
    val spoolAmounts by container.spools.amounts.collectAsState()
    val cameraConfig by container.cameraStore.config.collectAsState()
    val localPrints by container.prints.local.collectAsState()
    val cloudPrints by container.prints.fromCloud.collectAsState()
    val cloudHistory by container.prints.cloudHistory.collectAsState()
    val appearance by viewModel.appearanceSettings.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }

    var detailId by rememberSaveable { mutableStateOf<String?>(null) }
    var tab by rememberSaveable { mutableStateOf(AppTab.PRINTERS) }
    var settingsOpen by rememberSaveable { mutableStateOf(false) }
    var settingsSection by rememberSaveable { mutableStateOf<SettingsSection?>(null) }
    var settingsHighlight by rememberSaveable { mutableStateOf<String?>(null) }
    var showHelp by rememberSaveable { mutableStateOf(false) }
    var printerSettingsId by rememberSaveable { mutableStateOf<String?>(null) }
    var hiddenStamp by remember { mutableIntStateOf(0) }
    var showWall by rememberSaveable { mutableStateOf(false) }
    var showSources by rememberSaveable { mutableStateOf(false) }
    var addingCamera by rememberSaveable { mutableStateOf(false) }
    val cameraStore = container.cameraStore
    val headsUps by container.settings.headsUps.collectAsState()
    val notificationsOn by dev.skye.orcahandy.app.IosNotificationPermission.granted.collectAsState()

    LaunchedEffect(viewModel) {
        viewModel.messages.collect { message ->
            if (dev.skye.orcahandy.ios.IosTesting.reportTo != null) android.util.Log.i("Message", message)
            if (snackbarHostState.currentSnackbarData?.visuals?.actionLabel == null) snackbarHostState.currentSnackbarData?.dismiss()
            withTimeoutOrNull(2_500) { snackbarHostState.showSnackbar(message) }
        }
    }
    LaunchedEffect(Unit) {
        dev.skye.orcahandy.ios.UiMessages.messages.collect { message -> viewModel.showMessage(message) }
    }
    LaunchedEffect(viewModel) {
        kotlinx.coroutines.flow.merge(viewModel.undoMessages, UndoBar.messages).collect { message ->
            snackbarHostState.currentSnackbarData?.dismiss()
            val result = withTimeoutOrNull(10_000) {
                snackbarHostState.showSnackbar(message.text, actionLabel = "Undo", duration = androidx.compose.material3.SnackbarDuration.Indefinite)
            }
            if (result == androidx.compose.material3.SnackbarResult.ActionPerformed) message.undo()
        }
    }

    val setupOpen = setup != null
    BackHandler(enabled = setupOpen || showSources || showWall || printerSettingsId != null || showHelp || settingsOpen || detailId != null) {
        when {
            setupOpen -> viewModel.cancelSetup()
            showSources -> showSources = false
            showWall -> showWall = false
            printerSettingsId != null -> printerSettingsId = null
            showHelp -> showHelp = false
            settingsOpen && settingsSection != null -> {
                settingsSection = null
                settingsHighlight = null
                if (tab == AppTab.ME) settingsOpen = false
            }
            settingsOpen -> settingsOpen = false
            else -> detailId = null
        }
    }

    val ownIds = remember(repositoryState, lanPrinterIds) { lanPrinterIds }
    val printers = remember(repositoryState, now, ownIds, wantedSettings) {
        repositoryState.printers.values
            .map { summary ->
                val status = repositoryState.statuses[summary.id]?.withWanted(wantedSettings[summary.id])
                presentPrinter(summary, status, now).copy(source = PrinterSource.LOCAL)
            }
            .sortedWith(compareBy<PrinterUi>({ !it.isOnline }, { it.name }))
    }

    val route: IosRoute = when {
        setup != null -> IosRoute.Setup(setup?.editingId)
        showSources -> IosRoute.CameraSources
        showWall -> IosRoute.CameraWall
        printerSettingsId != null -> IosRoute.PrinterSettings(printerSettingsId.orEmpty())
        showHelp -> IosRoute.Help
        settingsOpen -> IosRoute.Settings(settingsSection)
        else -> detailId?.let { IosRoute.Detail(it) } ?: when (tab) {
            AppTab.PRINTERS -> IosRoute.Home
            AppTab.SPOOLS -> IosRoute.Spools
            AppTab.MAKERWORLD -> IosRoute.MakerWorld
            AppTab.SLICER -> IosRoute.Slicer
            AppTab.FILES -> IosRoute.Files
            AppTab.ME -> IosRoute.Settings(null)
        }
    }
    val showTabBar = route == IosRoute.Home || route == IosRoute.Spools || route == IosRoute.MakerWorld || route == IosRoute.Slicer || route == IosRoute.Files ||
        (route == IosRoute.Settings(null) && !settingsOpen)
    BackHandler(enabled = showTabBar && tab != AppTab.PRINTERS) { tab = AppTab.PRINTERS }

    // A tap on the tab you're in goes to its first page; from another tab it starts afresh by itself here.
    val tabAgain = remember { mutableIntStateOf(0) }
    val settingsStates = rememberSaveableStateHolder()
    val inSettings = route is IosRoute.Settings
    LaunchedEffect(inSettings) {
        if (!inSettings) (listOf<SettingsSection?>(null) + SettingsSection.entries).forEach { settingsStates.removeState("settings:$it") }
    }

    val slideSpec = MaterialTheme.motionScheme.defaultSpatialSpec<IntOffset>()
    val fadeSpec = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
    CompositionLocalProvider(LocalAppSnackbarHost provides snackbarHostState, LocalNow provides nowState) {
        Box(Modifier.fillMaxSize()) {
            @Composable
            fun TabPage(content: @Composable () -> Unit) {
                CompositionLocalProvider(LocalTabBarSpace provides TabBarHeight, LocalTabAgain provides tabAgain) { content() }
            }
            AnimatedContent(
                targetState = route,
                contentKey = {
                    when (it) {
                        is IosRoute.Detail -> "detail"
                        is IosRoute.Setup -> "setup"
                        is IosRoute.PrinterSettings -> "printer-settings"
                        else -> it.toString()
                    }
                },
                transitionSpec = {
                    // Between two tabs, the way they lie in the bar.
                    val from = initialState.tabIndex
                    val to = targetState.tabIndex
                    val forward = if (from != null && to != null) to >= from else targetState.depth >= initialState.depth
                    val direction = if (forward) 1 else -1
                    (slideInHorizontally(slideSpec) { width -> direction * width / 4 } + fadeIn(fadeSpec)) togetherWith
                        (slideOutHorizontally(slideSpec) { width -> -direction * width / 4 } + fadeOut(fadeSpec))
                },
                label = "route",
            ) { target ->
                when (target) {
                    IosRoute.Home -> TabPage {
                        PrinterListScreen(
                            state = ListScreenState(
                                printers = printers,
                                summary = summarize(printers),
                                hasOwnPrinters = ownIds.isNotEmpty(),
                                account = cloud,
                                error = repositoryState.lastError,
                                refreshing = refreshing,
                                showNotificationPrompt = false,
                            ),
                            snackbarHostState = snackbarHostState,
                            onOpenPrinter = { detailId = it.value },
                            onRefresh = viewModel::refresh,
                            onHelp = { showHelp = true },
                            onAccount = null,
                            onSignIn = { viewModel.showMessage(dev.skye.orcahandy.app.cloud.BambuCloud.NOT_ON_IOS) },
                            onAddByIp = { viewModel.beginSetup(null) },
                            onRetryCloud = viewModel::retryCloud,
                            onDismissError = viewModel::dismissError,
                            onEnableNotifications = {},
                            onDismissNotificationPrompt = {},
                            onCameraWall = { showWall = true },
                        )
                    }

                    is IosRoute.Detail -> {
                        val printerId = PrinterId(target.printerId)
                        val printer = printers.firstOrNull { it.id == printerId }
                        LaunchedEffect(printerId) { viewModel.loadFiles(printerId) }
                        if (printer == null) {
                            LaunchedEffect(Unit) { detailId = null }
                        } else {
                            val camera = remember(printerId, printer.firmware, cameraConfig.cameras) {
                                viewModel.cameraSource(printerId.value, printer.firmware, false)
                            }
                            val cameraDeck = rememberCameraDeck(cameraConfig, printerId.value, camera)
                            PrinterDetailScreen(
                                screenState = DetailScreenState(
                                    printer = printer,
                                    files = repositoryState.files[printerId],
                                    listFiles = true,
                                    fileProblem = repositoryState.fileProblems[printerId],
                                    isBusy = printerId in busy,
                                    isOnThisPhone = printerId.value in lanPrinterIds,
                                    cameraSource = camera.first,
                                    cameraUnavailable = camera.second,
                                    cameraDeck = cameraDeck,
                                    cameraAutoStart = cameraSettings.autoStart != CameraAutoStart.NEVER,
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
                                    iosDetailActions(printerId, { printer.name }, viewModel, onBack = { detailId = null }, onOpenSettings = { printerSettingsId = printerId.value })
                                },
                            )
                        }
                    }

                    is IosRoute.Settings -> settingsStates.SaveableStateProvider("settings:${target.section}") {
                        LaunchedEffect(target.section) { dev.skye.orcahandy.app.IosNotificationPermission.refresh() }
                        val onMeTab = target.section == null && tab == AppTab.ME && !settingsOpen
                        CompositionLocalProvider(LocalTabBarSpace provides if (onMeTab) TabBarHeight else 0.dp, LocalTabAgain provides if (onMeTab) tabAgain else null) {
                            SettingsScreen(
                                state = SettingsState(
                                    appearance = appearance,
                                    camera = cameraSettings,
                                    notificationsOn = notificationsOn,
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
                                highlight = settingsHighlight,
                                actions = SettingsActions(
                                    onBack = {
                                        if (!settingsOpen && tab == AppTab.ME) tab = AppTab.PRINTERS
                                        settingsOpen = false
                                        settingsHighlight = null
                                    },
                                    onSection = {
                                        settingsOpen = true
                                        settingsSection = it
                                        settingsHighlight = null
                                    },
                                    onAppearanceChange = viewModel::updateAppearance,
                                    onCameraChange = viewModel::updateCameraSettings,
                                    onPickFolder = { viewModel.showMessage("On iOS, pictures and clips go to OrcaHandy's folder in the Files app.") },
                                    onNotifications = { dev.skye.orcahandy.app.IosNotificationPermission.change() },
                                    onOpenPrinter = { printerSettingsId = it.value },
                                    onShowHiddenPrinter = { serial ->
                                        viewModel.showHiddenPrinter(serial)
                                        hiddenStamp++
                                    },
                                    onAccount = { viewModel.showMessage(dev.skye.orcahandy.app.cloud.BambuCloud.NOT_ON_IOS) },
                                    onSignOut = viewModel::signOut,
                                    onCameras = { showSources = true },
                                    onSignIn = { viewModel.showMessage(dev.skye.orcahandy.app.cloud.BambuCloud.NOT_ON_IOS) },
                                    onRetryCloud = viewModel::retryCloud,
                                    onAddByIp = { viewModel.beginSetup(null) },
                                    onHelp = { showHelp = true },
                                    onRefreshCloudHistory = container.prints::refreshCloud,
                                    onOpenSetting = { entry ->
                                        val printerId = entry.printerId
                                        if (printerId != null) {
                                            printerSettingsId = printerId
                                        } else {
                                            settingsOpen = true
                                            settingsSection = entry.section
                                            settingsHighlight = entry.key
                                        }
                                    },
                                ),
                            )
                        }
                    }

                    IosRoute.CameraWall -> {
                        val wallPrinters = remember(printers, cameraConfig.cameras) {
                            printers.map { printer ->
                                val (source, why) = viewModel.cameraSource(printer.id.value, printer.firmware, false)
                                WallPrinter(printer.id.value, printer.name, source, why)
                            }
                        }
                        CameraWallScreen(
                            config = cameraConfig,
                            printers = wallPrinters,
                            onChange = { change -> cameraStore.update(change) },
                            onEditSources = { showSources = true },
                            onBack = { showWall = false },
                            onAddCamera = { addingCamera = true },
                            onOpenPrinter = { id ->
                                showWall = false
                                detailId = id
                            },
                            quietHours = headsUps.quiet,
                            onQuietHours = {
                                showWall = false
                                settingsOpen = true
                                settingsSection = SettingsSection.ALERTS
                            },
                            onTestAlerts = { viewModel.showMessage("Motion alerts from a Cam come to iOS later.") },
                        )
                    }

                    IosRoute.CameraSources -> CameraSourcesScreen(
                        config = cameraConfig,
                        printers = printers.map { CameraPrinter(it.id.value, it.name) },
                        onChange = { change -> cameraStore.update(change) },
                        onBack = { showSources = false },
                    )

                    IosRoute.MakerWorld -> TabPage {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("MakerWorld is coming to the iPhone later.") }
                    }
                    IosRoute.Spools -> TabPage {
                        SpoolsPage(
                            spoolAmounts.list,
                            printerName = { id -> printers.firstOrNull { it.id.value == id }?.name?.trim() ?: "a removed printer" },
                            onBack = null,
                        )
                    }

                    IosRoute.Slicer -> TabPage { NotOnIos("Slicer", "OrcaSlicer's engine runs on Android only for now. Slice on Android or your computer, then start the print from the printer's page.") }

                    IosRoute.Files -> TabPage { NotOnIos("Files", "Each printer's files are on its page, under Files. Models and slices on the phone come with the slicer.") }

                    IosRoute.Help -> HelpScreen(
                        versionName = "iOS preview",
                        account = cloud,
                        onBack = { showHelp = false },
                        onSignIn = { viewModel.showMessage(dev.skye.orcahandy.app.cloud.BambuCloud.NOT_ON_IOS) },
                        onAddByIp = { viewModel.beginSetup(null) },
                        onAddCamera = { addingCamera = true },
                    )

                    is IosRoute.PrinterSettings -> {
                        val printerId = target.printerId
                        val printer = printers.firstOrNull { it.id.value == printerId }
                        if (printer == null) {
                            LaunchedEffect(printerId) { printerSettingsId = null }
                        } else {
                            val (host, serial) = remember(printerId, repositoryState) { viewModel.connectionInfo(printerId) }
                            PrinterSettingsScreen(
                                state = PrinterSettingsState(printer, host, serial),
                                snackbarHostState = snackbarHostState,
                                actions = PrinterSettingsActions(
                                    onBack = { printerSettingsId = null },
                                    onRename = { viewModel.renamePrinter(printerId, it) },
                                    onEditConnection = { viewModel.beginSetup(printerId) },
                                    onRemove = {
                                        viewModel.removePrinter(printerId)
                                        printerSettingsId = null
                                        detailId = null
                                    },
                                    onConnectLocally = { viewModel.connectLocally(printerId) },
                                    onHide = {
                                        viewModel.hidePrinter(printerId)
                                        printerSettingsId = null
                                        detailId = null
                                    },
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

                    is IosRoute.Setup -> setup?.let { current ->
                        PrinterSetupScreen(
                            state = current,
                            onFormChange = viewModel::updateForm,
                            onConnect = viewModel::connect,
                            onSave = { viewModel.saveFoundPrinter() },
                            onTrustNewCertificate = viewModel::trustNewCertificate,
                            onBack = viewModel::cancelSetup,
                            knownSerials = remember(lanPrinterIds) { container.lanPrinters.value.map { it.serial.uppercase() }.toSet() },
                        )
                    }
                }
            }
            AnimatedVisibility(
                visible = showTabBar,
                modifier = Modifier.align(Alignment.BottomCenter),
                enter = slideInVertically { it } + fadeIn(),
                exit = slideOutVertically { it } + fadeOut(),
            ) {
                FloatingTabBar(selected = tab, onSelect = { if (it == tab) tabAgain.intValue++ else tab = it })
            }
            SnackbarHost(snackbarHostState, Modifier.align(Alignment.BottomCenter).padding(bottom = if (showTabBar) TabBarHeight else 16.dp))
        }
    }
    // "Add a camera" from the wall, Help or Settings > Cameras, as on Android.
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
}

/** A tab that isn't on iOS yet: its name and why, centred. */
@Composable
private fun NotOnIos(title: String, why: String) {
    Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.headlineSmall)
            Text(why, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        }
    }
}

/** Android's detailActions, the same calls. */
private fun iosDetailActions(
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
        val now = dev.skye.orcahandy.core.epochMillisNow()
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
    override fun startPrint(file: dev.skye.orcahandy.core.JobFile, mode: dev.skye.orcahandy.core.CloudPrintMode, consent: Boolean, useAms: Boolean) =
        viewModel.startPrint(dev.skye.orcahandy.core.PrintRequest(printerId, file, mode, consent, useAms))
    override fun startStoragePrint(file: dev.skye.orcahandy.core.JobFile, choice: StartChoice) {
        if (dev.skye.orcahandy.ios.IosTesting.reportTo != null) android.util.Log.i("Print", "start ${file.name}, plate ${choice.plate}")
        // LAN_ONLY: iOS has no cloud, and LAN_FIRST without the cloud consent is refused by BridgePrinterGateway
        // ("Confirm the cloud upload before sending this print."), though nothing is uploaded.
        viewModel.startPrint(
            dev.skye.orcahandy.core.PrintRequest(
                printerId, file, dev.skye.orcahandy.core.CloudPrintMode.LAN_ONLY, confirmUploadToCloud = false,
                useAms = choice.useAms, plate = choice.plate, mapping = choice.mapping,
                bedLeveling = choice.bedLeveling, flowCalibration = choice.flowCalibration, timelapse = choice.timelapse,
            ),
            gramsPerSpool = choice.gramsPerSpool,
        )
    }
    override fun reloadFiles() = viewModel.loadFiles(printerId, force = true)
    override fun setLight(on: Boolean) = viewModel.setLight(printerId, on)
    override fun setFan(fanId: Int, percent: Int) = viewModel.setFan(printerId, fanId, percent)
    override fun refresh() = viewModel.refreshPrinter(printerId)
    override fun setSpeed(level: Int) = viewModel.send(PrinterCommand.SetSpeed(printerId, level))
    override fun move(axis: dev.skye.orcahandy.core.Axis, millimetres: Int): Boolean = viewModel.move(printerId, axis, millimetres)
    override fun home(): Boolean = viewModel.home(printerId)
    override fun calibrate(bedLeveling: Boolean, vibration: Boolean, motorNoise: Boolean): Boolean =
        viewModel.calibrate(printerId, bedLeveling, vibration, motorNoise)
    override fun extrude(millimetres: Int): Boolean = viewModel.extrude(printerId, millimetres)
    override fun saveSnapshot(picture: android.graphics.Bitmap, done: (String) -> Unit) = viewModel.saveSnapshot(printerName(), picture, done)
    override fun newClipFile(): java.io.File = viewModel.newClipFile()
    override fun saveClip(file: java.io.File, done: (String) -> Unit) = viewModel.saveClip(printerName(), file, done)
    override fun sendFilament(command: dev.skye.orcahandy.core.FilamentCommand) = viewModel.send(command)
    override fun setSpoolWeight(slot: dev.skye.orcahandy.core.FilamentSlot, grams: Int) = viewModel.setSpoolWeight(printerId, slot, grams)
}
