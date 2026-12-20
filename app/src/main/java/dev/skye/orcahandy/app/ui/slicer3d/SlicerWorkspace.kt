@file:OptIn(ExperimentalMaterial3Api::class)

package dev.skye.orcahandy.app.ui.slicer3d

import dev.skye.orcahandy.core.log.logFailure
import dev.skye.orcahandy.app.ui.AppSheet
import dev.skye.orcahandy.app.ui.PictureGround
import dev.skye.orcahandy.app.ui.PictureFlight
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import dev.skye.orcahandy.app.slicer.SlicerOpening
import kotlinx.coroutines.delay
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.withFrameNanos
import dev.skye.orcahandy.core.slicer.scene.Shape
import dev.skye.orcahandy.app.ui.OnTabAgain
import dev.skye.orcahandy.app.ui.ChoicePills
import dev.skye.orcahandy.app.ui.Named
import dev.skye.orcahandy.app.ui.AppDialog
import dev.skye.orcahandy.app.ui.AppMenu
import dev.skye.orcahandy.app.ui.AppSwitch
import dev.skye.orcahandy.app.slicer.EditFrom
import dev.skye.orcahandy.app.slicer.OpenedSlice
import androidx.compose.runtime.DisposableEffect
import android.os.Build
import androidx.compose.runtime.SideEffect
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.VerticalSlider
import androidx.compose.material3.SliderState
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material3.Button
import androidx.compose.material3.FilledIconToggleButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.layout
import dev.skye.orcahandy.app.slicer.view.CameraView
import dev.skye.orcahandy.app.ui.SliceButton
import dev.skye.orcahandy.app.ui.formatDuration
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateStartPadding
import dev.skye.orcahandy.app.ui.LocalTabRailSpace
import dev.skye.orcahandy.app.ui.LocalTabBarSpace
import kotlin.math.max
import android.view.HapticFeedbackConstants
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.skye.orcahandy.app.slicer.AddMode
import dev.skye.orcahandy.app.slicer.AmsChoice
import dev.skye.orcahandy.app.slicer.PlateEditor
import dev.skye.orcahandy.app.slicer.PlateRules
import dev.skye.orcahandy.app.slicer.arrangeGap
import dev.skye.orcahandy.app.slicer.arrangePlate
import dev.skye.orcahandy.core.slicer.scene.ArrangeSettings
import dev.skye.orcahandy.app.slicer.SliceJob
import dev.skye.orcahandy.app.slicer.SliceRecord
import dev.skye.orcahandy.app.slicer.Slicer
import dev.skye.orcahandy.app.slicer.SlicerState
import dev.skye.orcahandy.app.slicer.view.BedLook
import dev.skye.orcahandy.app.slicer.view.Haptic
import dev.skye.orcahandy.app.slicer.view.PreviewView
import dev.skye.orcahandy.app.slicer.view.Scene3DController
import dev.skye.orcahandy.app.slicer.view.Tool
import dev.skye.orcahandy.app.ui.ColourDot
import dev.skye.orcahandy.app.ui.OrcaIcons
import dev.skye.orcahandy.app.ui.SettingSource
import dev.skye.orcahandy.app.ui.SettingsGroup
import dev.skye.orcahandy.app.ui.SettingsHeader
import dev.skye.orcahandy.app.ui.SettingsRow
import dev.skye.orcahandy.app.ui.SlicerActions
import dev.skye.orcahandy.app.ui.SlicerSettingsList
import dev.skye.orcahandy.app.ui.parseColour
import dev.skye.orcahandy.app.ui.plateSettings
import dev.skye.orcahandy.core.slicer.SlicerProfiles
import dev.skye.orcahandy.core.slicer.preview.Preview
import dev.skye.orcahandy.core.slicer.preview.PreviewRoles
import dev.skye.orcahandy.core.slicer.scene.AutoOrient
import dev.skye.orcahandy.core.slicer.scene.Mesh
import dev.skye.orcahandy.core.slicer.scene.PlateObject
import dev.skye.orcahandy.core.slicer.scene.Quat
import dev.skye.orcahandy.core.slicer.scene.Vec2
import dev.skye.orcahandy.core.slicer.scene.Vec3
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/**
 * The Slicer tab. The 3D plate fills the
 * screen. In portrait the printer, plate and settings sit in a sheet like Google Maps' (peeking with
 * the Slice button, half or fully open); in landscape in a panel on the left that can be pushed away.
 * Object tools show only while something is selected, there is no view cube, and back from the layer
 * preview returns to the plate. The bottom bar stays hidden here: back or × goes out to the tabs.
 */
@Composable
fun SlicerTab(
    slicer: Slicer,
    ams: List<AmsChoice>,
    printerLabel: String,
    onOpenModel: () -> Unit,
    onSave: (SliceRecord) -> Unit,
    onShare: (SliceRecord) -> Unit,
    /** The print setup for a fresh slice; null when no printer can take one. */
    onPrint: ((SliceRecord) -> Unit)?,
    /** The print setup for the sliced file open now; null when no printer can take it. */
    onPrintOpened: (() -> Unit)?,
    /** Its 3D model onto the plate, to slice it again. */
    onEditOpened: () -> Unit,
    onMessage: (String) -> Unit,
    onLeave: () -> Unit,
) {
    val state by slicer.state.collectAsStateWithLifecycle()
    val plates by slicer.plates.state.collectAsStateWithLifecycle()
    LaunchedEffect(ams) { slicer.useAmsDefault(ams) }
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val controller = remember {
        Scene3DController(slicer.plates) { kind ->
            val constant = when (kind) {
                Haptic.SELECT -> HapticFeedbackConstants.KEYBOARD_TAP
                Haptic.SNAP -> HapticFeedbackConstants.CLOCK_TICK
                Haptic.EDGE -> if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.REJECT else HapticFeedbackConstants.LONG_PRESS
            }
            view.performHapticFeedback(constant)
        }
    }
    LaunchedEffect(state.machine) { controller.bed = slicer.bedShape() }
    // The purge tower as Orca has it: its size and place from the presets (PlateRules).
    SideEffect { controller.towerOf = slicer::towerOnScreen }
    // A tower worked out on its own thread: the bar and the 3D view look again.
    val towersDone by slicer.towersDone.collectAsStateWithLifecycle()
    // Arrange's options (⋮, and the word after an arrange), and that word.
    var arrangeOptions by remember { mutableStateOf(false) }
    var arranged by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(arranged) { if (arranged != null) { delay(5_000); arranged = null } }
    LaunchedEffect(controller.note) { if (controller.note != null) { delay(4_500); controller.note = null } }
    val bedModel by slicer.bedModel.collectAsStateWithLifecycle()
    // The page first, then the 3D view, and the settings under the sheet once it has come in (or the sheet is pulled up):
    // all of it at once held the tap up for 0.4 s on a test phone.
    var stage by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        withFrameNanos {}
        stage = 1
        withFrameNanos {}
        SlicerOpening.shown("the page")
        delay(450)
        // Not while a model is on its way: building them holds the screen up for a moment.
        withTimeoutOrNull(4_000) { snapshotFlow { controller.flights == null && PictureFlight.leaving == null }.first { it } }
        stage = 2
        withFrameNanos {}
        SlicerOpening.shown("the settings")
    }
    val bedLook = remember(bedModel, state.machine) {
        BedLook(bedModel, state.machine?.bedWidth?.toFloat() ?: 256f, state.machine?.bedDepth?.toFloat() ?: 256f)
    }
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f

    // Why a model couldn't be put on the plate.
    LaunchedEffect(plates.problem) {
        plates.problem?.let { onMessage(it); slicer.problemShown() }
    }

    val plateIndex = plates.project.current
    // A file that's already sliced (from Files) takes the plate's place until it's closed.
    val opened = state.opened
    val preview: Preview? = if (opened != null) opened.preview ?: EMPTY_PREVIEW else state.previews[plateIndex]
    // Left by Back, it's done with; a tap on another tab only leaves it for a moment.
    var leaving by remember { mutableStateOf(false) }
    DisposableEffect(Unit) { onDispose { if (leaving) slicer.closeOpened() } }
    // The preview opens by itself only after a slice you asked for; a slice that comes back from the cache
    // (an undo) just offers its Preview button.
    var showPreview by remember { mutableStateOf(false) }
    var openWhenDone by remember { mutableStateOf(false) }
    LaunchedEffect(preview) { if (preview == null) showPreview = false }
    LaunchedEffect(state.job, preview) {
        if (openWhenDone && state.job is SliceJob.Done && preview != null) {
            showPreview = true
            openWhenDone = false
        }
        // Idle again without one: something changed while it was sliced.
        if (state.job is SliceJob.Failed || state.job is SliceJob.Idle) openWhenDone = false
    }
    var minLayer by remember(preview) { mutableIntStateOf(0) }
    var maxLayer by remember(preview) { mutableIntStateOf((preview?.layers?.size ?: 1) - 1) }
    var topMoves by remember(preview, maxLayer) { mutableIntStateOf(-1) }
    var travel by remember { mutableStateOf(false) }
    var hiddenRoles by remember { mutableStateOf(emptySet<Int>()) }
    val previewView = if ((showPreview || opened != null) && preview != null) PreviewView(preview, minLayer, maxLayer, topMoves, travel, hiddenRoles) else null
    controller.looking = previewView != null

    var objectList by remember { mutableStateOf(false) }
    var addingShape by remember { mutableStateOf(false) }
    var objectScope by remember { mutableStateOf<Long?>(null) }
    val scoped = objectScope?.let { id -> plates.plate.objects.firstOrNull { it.id == id } }
    if (objectScope != null && scoped == null) objectScope = null
    val hasObjects = plates.plate.objects.isNotEmpty()
    val hasSelection = plates.selection.isNotEmpty()
    // Nothing selected: the handles go too.
    LaunchedEffect(hasSelection) { if (!hasSelection) controller.tool = Tool.SELECT }

    fun colourOf(extruder: Int): Int =
        state.filaments.getOrNull(extruder - 1)?.colour?.let(::parseColour)?.let { c -> argbOf(c) }
            ?: (state.filament?.colour?.let(::parseColour)?.let { argbOf(it) } ?: 0xFF00AE42.toInt())

    Arrivals(controller, plates, opened, asking = state.pendingModels.isNotEmpty(), colourOf = ::colourOf)

    // A file with colours the printer hasn't got loaded: which spool prints each, asked as it arrives.
    if (state.askColours && state.pendingModels.isEmpty()) {
        val used = plates.project.plates.flatMap { p -> p.objects }.map { it.extruder }.distinct().sorted()
        AppSheet(onDismissRequest = slicer::coloursAsked) {
            Column(Modifier.padding(horizontal = 8.dp).padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Colours", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 16.dp))
                Text(
                    "Not loaded ones show see-through.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
                ColourRows(slicer, state, used)
                Button(onClick = slicer::coloursAsked, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)) { Text("Done") }
            }
        }
    }

    val actions = SlicerActions(
        onOpenModel = onOpenModel,
        onSelectRecent = slicer::select,
        onCloseModel = slicer::closeModel,
        onProcess = slicer::setProcess,
        onFilament = { slicer.setFilament(it) },
        onBed = slicer::setBedType,
        onSet = slicer::set,
        onReset = slicer::resetSettings,
        onSlice = { openWhenDone = true; slicer.slice() },
        onSliceAll = { openWhenDone = true; slicer.sliceAll() },
        onCancel = slicer::cancel,
        onSave = onSave,
        onPrint = onPrint,
        onShare = onShare,
        onDismissResult = slicer::dismissResult,
    )
    val src: SettingSource = scoped?.let { o -> objectSettings(slicer, state, o) } ?: plateSettings(state, slicer::set, slicer::resetSetting)
    val sheet = rememberMapsSheetState(SheetStop.PEEK)
    var panelOpen by rememberSaveable { mutableStateOf(true) }
    var landscapeNow by remember { mutableStateOf(false) }

    OnTabAgain {
        showPreview = false
        if (opened != null) slicer.closeOpened()
        objectList = false
        objectScope = null
        slicer.plates.select(emptySet())
        sheet.animateTo(scope, SheetStop.PEEK)
    }
    // Back: from the preview to the plate first, then closes what is open, then out to the tabs.
    BackHandler {
        when {
            opened != null && (landscapeNow || sheet.stop == SheetStop.PEEK) -> { leaving = true; onLeave() }
            opened == null && previewView != null -> showPreview = false
            objectList && opened == null -> objectList = false
            !landscapeNow && sheet.stop != SheetStop.PEEK -> sheet.animateTo(scope, SheetStop.PEEK)
            else -> onLeave()
        }
    }

    val settingsList: @Composable (Modifier) -> Unit = { modifier ->
        if (opened != null) OpenedDetails(opened, modifier)
        else SlicerSettingsList(
            state = state, src = src, ams = ams, printerLabel = printerLabel,
            hasObjects = hasObjects, actions = actions,
            modifier = modifier,
            top = {
                val one = if (plates.selection.size == 1 || scoped != null) scoped ?: plates.selected.firstOrNull() else null
                if (one != null) ScopeSwitch(one, scoped != null, onScope = { on -> objectScope = if (on) one.id else null })
                when (val job = state.job) {
                    is SliceJob.Done -> SliceDetails(job.record, job.seconds)
                    is SliceJob.Failed -> SliceProblem(job.error)
                    else -> Unit
                }
            },
            extra = {
                // Every colour the project prints in, the plate's own first.
                val here = plates.plate.objects.map { it.extruder }.distinct().sorted()
                val used = (here + plates.project.plates.flatMap { p -> p.objects }.map { it.extruder }.distinct().sorted()).distinct()
                val missing = used.any { state.filaments.getOrNull(it - 1)?.missing == true }
                if (used.size > 1 || missing) {
                    item(key = "colours-header") { SettingsHeader("Colours") }
                    item(key = "colours") { ColourRows(slicer, state, used) }
                    if (here.size > 1) item(key = "flushing") { FlushingRow(slicer, state) }
                }
            },
        )
    }
    val sliceBar: @Composable (Modifier) -> Unit = { modifier ->
        if (opened != null) OpenedBar(opened, onPrintOpened, onEditOpened, modifier)
        else SliceBar(state, plates.project.plates.size, plateIndex + 1, hasObjects, printerLabel, actions, modifier)
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val landscape = maxWidth > maxHeight && maxWidth >= 600.dp
        SideEffect { landscapeNow = landscape }
        // The floating tab bar's room: the docked Slice bar, the side panel and the tools keep clear of it.
        val tabBar = LocalTabBarSpace.current
        // The side tabs' room, and the camera hole's, at the start on a phone on its side.
        val rail = LocalTabRailSpace.current
        val edge = WindowInsets.safeDrawing.asPaddingValues().calculateStartPadding(androidx.compose.ui.platform.LocalLayoutDirection.current)
        val panelWidth = (maxWidth * 0.36f).coerceIn(300.dp, 400.dp) + rail + edge
        val panelShown by animateDpAsState(if (landscape && panelOpen) panelWidth else 0.dp, label = "panel")
        val density = LocalDensity.current
        // The view's centre follows the part the sheet or the panel leaves visible.
        LaunchedEffect(landscape) {
            var first = true
            snapshotFlow {
                val left = with(density) { panelShown.toPx() }
                val bottom = if (landscape || sheet.offset.isNaN()) Float.NaN else max(sheet.offset, sheet.halfY)
                left to bottom
            }.collect { (left, bottom) ->
                controller.cover(left, bottom)
                // The phone turned: the plate is framed again for the new shape.
                if (first) controller.refit()
                first = false
            }
        }

        if (stage == 0) Box(Modifier.fillMaxSize().background(sceneCover()))
        else Scene3DView(
            controller = controller,
            frame = { controller.frame(dark, bedLook, ::colourOf, previewView) { e -> state.filaments.getOrNull(e - 1)?.missing == true } },
            frameKey = listOf(plates, bedLook, dark, previewView?.let { listOf(it.minLayer, it.maxLayer, it.movesInTopLayer, it.showTravel, it.hiddenRoles, it.preview) }, state.filaments,
                // The purge tower follows the settings too (one object at a time has none), and comes when worked out.
                state.overrides, state.processName, towersDone),
            modifier = Modifier.fillMaxSize(),
        )
        PictureGround(sceneCover())

        // What floats over the plate sits in the part the sheet (or the panel) leaves visible.
        val insets = if (landscape) WindowInsets.safeDrawing.only(WindowInsetsSides.Vertical + WindowInsetsSides.End) else WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
        Box(
            Modifier
                .fillMaxSize()
                .padding(start = if (landscape) maxOf(panelShown, rail + edge) else 0.dp)
                .then(if (landscape) Modifier else Modifier.aboveSheet(sheet))
                .windowInsetsPadding(insets)
                .padding(bottom = if (landscape) tabBar + (if (panelOpen) 0.dp else 84.dp) else 0.dp),
        ) {
            TopBar(
                inPreview = previewView != null,
                hasPreview = preview != null,
                canUndo = plates.canUndo,
                canRedo = plates.canRedo,
                hasObjects = hasObjects,
                onPlate = { showPreview = false; if (opened != null) slicer.closeOpened() },
                onPreview = { showPreview = true },
                onAdd = onOpenModel,
                onArrange = { arranged = arrange(slicer) },
                onUndo = slicer.plates::undo,
                onRedo = slicer.plates::redo,
                menu = { close ->
                    DropdownMenuItem(text = { Text("Objects on this plate") }, leadingIcon = { Icon(OrcaIcons.ListBulleted, null) }, onClick = { close(); objectList = true })
                    DropdownMenuItem(text = { Text("Select all") }, leadingIcon = { Icon(OrcaIcons.SelectAll, null) }, enabled = hasObjects, onClick = { close(); slicer.plates.selectAll() })
                    DropdownMenuItem(text = { Text("Add a shape") }, leadingIcon = { Icon(OrcaIcons.Cube, null) }, onClick = { close(); addingShape = true })
                    DropdownMenuItem(text = { Text("Arrange options") }, leadingIcon = { Icon(OrcaIcons.Arrange, null) }, onClick = { close(); arrangeOptions = true })
                    // The ones picked, or the whole plate with none or one picked.
                    val together = plates.selection.takeIf { it.size > 1 } ?: plates.plate.objects.map { it.id }.toSet()
                    if (together.size > 1) DropdownMenuItem(
                        text = { Text(if (plates.selection.size > 1) "Join the ${together.size} picked" else "Join all ${together.size} into one") },
                        leadingIcon = { Icon(OrcaIcons.Layers, null) }, onClick = { close(); slicer.join(together) },
                    )
                    DropdownMenuItem(text = { Text("Add a plate") }, leadingIcon = { Icon(OrcaIcons.Add, null) }, onClick = { close(); slicer.plates.addPlate() })
                    DropdownMenuItem(
                        text = { Text("Delete plate ${plateIndex + 1}") }, leadingIcon = { Icon(OrcaIcons.Delete, null) },
                        enabled = plates.project.plates.size > 1 || hasObjects,
                        onClick = { close(); slicer.plates.deletePlate(plateIndex) },
                    )
                },
                modifier = Modifier.align(Alignment.TopCenter),
            )
            if (plates.project.plates.size > 1 && previewView == null) {
                PlatePill(plates, slicer, Modifier.align(Alignment.TopCenter).padding(top = 60.dp))
            }
            controller.dragLabel?.let { label ->
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.inverseSurface.copy(alpha = 0.85f),
                    modifier = Modifier.align(Alignment.TopCenter).padding(top = 104.dp),
                ) {
                    Text(label, color = MaterialTheme.colorScheme.inverseOnSurface, modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp))
                }
            }
            // After Arrange: how far apart, and its options; a tapped purge tower: what it is.
            if (controller.dragLabel == null && previewView == null) {
                val words = arranged ?: controller.note
                if (words != null) ArrangeNote(
                    words, onOptions = if (arranged != null) ({ arrangeOptions = true; arranged = null }) else null,
                    modifier = Modifier.align(Alignment.TopCenter).padding(top = 104.dp, start = 16.dp, end = 16.dp),
                )
            }
            // The purge tower on an object: said for as long as it is (Orca warns "Prime tower is too close to others").
            val towerNow = remember(plates.plate, plates.meshes, state.overrides, state.processName, state.filaments, state.machine, towersDone) { slicer.towerOnScreen(plates.plate) }
            val under = towerNow?.overlapping.orEmpty()
            if (under.isNotEmpty() && previewView == null && opened == null) {
                TowerWarning(under, Modifier.align(Alignment.TopCenter).padding(top = 148.dp, start = 16.dp, end = 16.dp))
            }
            if (arrangeOptions) {
                val choices by slicer.arrangeChoices.collectAsStateWithLifecycle()
                val byObject = slicer.rules.byObject(state)
                val settings = choices.of(byObject)
                val machine = state.machine
                ArrangeOptionsDialog(
                    byObject = byObject,
                    settings = settings,
                    gap = remember(byObject, settings, plates.plate, state.overrides) { slicer.arrangeGap(byObject, settings) },
                    reach = if (byObject && machine != null) remember(state.overrides, plates.plate) { slicer.arrangeGap(true, ArrangeSettings()) } else null,
                    onByObject = { on -> slicer.set("print_sequence", if (on) PlateRules.BY_OBJECT else PlateRules.BY_LAYER) },
                    onSettings = { slicer.setArrangeSettings(byObject, it) },
                    onArrange = { arrangeOptions = false; arranged = arrange(slicer) },
                    onDismiss = { arrangeOptions = false },
                )
            }
            if (previewView != null) {
                PreviewControls(
                    preview = preview!!,
                    minLayer = minLayer, maxLayer = maxLayer, topMoves = topMoves,
                    onLayers = { lo, hi -> minLayer = lo; maxLayer = hi },
                    onTopMoves = { topMoves = it },
                    travel = travel, onTravel = { travel = it },
                    hidden = hiddenRoles, onHidden = { hiddenRoles = it },
                )
            }
            if (objectList && previewView == null) {
                ObjectListPanel(
                    state = state, plates = plates, slicer = slicer,
                    onClose = { objectList = false },
                    onSettings = { id -> objectScope = id; if (!landscape) sheet.animateTo(scope, SheetStop.HALF) else panelOpen = true },
                    modifier = Modifier.align(Alignment.TopStart).padding(top = 60.dp, start = 8.dp),
                )
            }
            if (opened?.problem != null) {
                ScenePill(opened.problem, Modifier.align(Alignment.Center).padding(horizontal = 32.dp))
            } else if (opened != null && opened.preview == null) {
                ScenePill("Reading ${opened.name}…", Modifier.align(Alignment.Center).padding(horizontal = 32.dp).comesUp(after = 700))
            } else if (plates.loading) {
                ScenePill("Reading the model…", Modifier.align(Alignment.Center).comesUp(after = 700))
            } else if (state.job is SliceJob.Done && preview == null && state.results[plateIndex] != null) {
                // Sliced, but its layers aren't here: on their way, or too many of them. Never without a word.
                val none = Slicer.NO_LAYERS in state.results.getValue(plateIndex).warnings
                ScenePill(if (none) "Sliced. Too big to preview here." else "Reading its layers…", Modifier.align(Alignment.TopCenter).padding(top = 104.dp, start = 32.dp, end = 32.dp))
            } else if (previewView != null && preview!!.outsideOnlyOf > 0) {
                ScenePill("Outside only: %.1f million lines are too many.".format(preview.outsideOnlyOf / 1e6), Modifier.align(Alignment.TopCenter).padding(top = 60.dp, start = 16.dp, end = 72.dp))
            } else if (!hasObjects && previewView == null) {
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer, contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.align(Alignment.Center).clickable(onClick = onOpenModel),
                ) {
                    Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(OrcaIcons.Add, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("Open a model")
                    }
                }
            }
            val toolsShown = previewView == null && hasSelection
            if (toolsShown) {
                Column(
                    Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    TransformPanel(controller, slicer.plates, plates)
                    ObjectTools(
                        controller = controller, state = state, plates = plates,
                        onOrient = { scope.launch { orient(slicer) } },
                        onSpool = { e -> slicer.setExtruder(plates.selection, e) },
                        onDelete = { slicer.plates.deleteSelected() },
                    )
                }
            }
            SceneButton(
                OrcaIcons.ZoomFit, "Reset the view",
                onClick = { controller.view(CameraView.ISO); controller.zoomToFit() },
                modifier = Modifier.align(Alignment.BottomEnd).padding(end = 8.dp, bottom = if (toolsShown) 64.dp else 8.dp),
            )
        }

        if (landscape) {
            AnimatedVisibility(
                visible = panelOpen,
                enter = slideInHorizontally { -it },
                exit = slideOutHorizontally { -it },
                modifier = Modifier.align(Alignment.TopStart),
            ) {
                Surface(
                    shape = RoundedCornerShape(topEnd = 28.dp, bottomEnd = 28.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    shadowElevation = 8.dp,
                    modifier = Modifier.width(panelWidth).fillMaxHeight(),
                ) {
                    Column(Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Vertical)).padding(start = rail + edge)) {
                        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 4.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("Slicer", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                            Named("Hide the settings") { IconButton(onClick = { panelOpen = false }) { Icon(OrcaIcons.ArrowBack, contentDescription = "Hide the settings") } }
                        }
                        settingsList(Modifier.weight(1f).fillMaxWidth())
                        sliceBar(Modifier.padding(top = 8.dp, bottom = tabBar))
                    }
                }
            }
            if (!panelOpen) {
                Surface(
                    shape = RoundedCornerShape(28.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    shadowElevation = 8.dp,
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .windowInsetsPadding(WindowInsets.safeDrawing)
                        .padding(start = 12.dp + rail, end = 12.dp, top = 12.dp, bottom = 12.dp + tabBar)
                        .widthIn(max = 460.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Named("Show the settings") { IconButton(onClick = { panelOpen = true }, modifier = Modifier.padding(start = 6.dp)) {
                            Icon(OrcaIcons.Tune, contentDescription = "Show the settings")
                        } }
                        sliceBar(Modifier.padding(top = 12.dp))
                    }
                }
            }
        } else {
            MapsSheet(
                state = sheet,
                modifier = Modifier.fillMaxSize(),
                footer = { sliceBar(Modifier.padding(top = 12.dp)) },
            ) { connection ->
                val pulledUp by remember { derivedStateOf { !sheet.offset.isNaN() && sheet.offset < sheet.peekY - 1f } }
                if (stage == 2 || pulledUp) settingsList(Modifier.fillMaxSize().nestedScroll(connection)) else Box(Modifier.fillMaxSize())
            }
        }
    }

    if (addingShape) AddShapeDialog(onPick = { addingShape = false; slicer.addShape(it) }, onDismiss = { addingShape = false })

    state.pendingModels.takeIf { it.isNotEmpty() }?.let { waiting ->
        AppDialog(
            onDismissRequest = slicer::dismissPending,
            title = { Text(if (waiting.size == 1) "Where should ${waiting[0].name} go?" else "Where should these ${waiting.size} models go?") },
            text = {
                Column {
                    AddChoice("Add to this plate", "Next to what's there") { slicer.addPending(AddMode.THIS_PLATE) }
                    AddChoice("On a new plate", "Plate ${plates.project.plates.size + 1}") { slicer.addPending(AddMode.NEW_PLATE) }
                    AddChoice("Replace this plate's objects", null) { slicer.addPending(AddMode.REPLACE) }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = slicer::dismissPending) { Text("Cancel") } },
        )
    }

    // A zip with several models (a model site's raw files): all in Files already; one goes on the plate if you like.
    state.zipChoice?.let { zip ->
        AppDialog(
            onDismissRequest = { slicer.pickFromZip(null) },
            title = { Text("Which one goes on the plate?") },
            text = {
                Column(Modifier.heightIn(max = 420.dp).verticalScroll(androidx.compose.foundation.rememberScrollState())) {
                    Text(
                        "All ${zip.models.size + zip.slices.size} from ${zip.zipName} are in Files." +
                            (if (zip.stepsLeftOut > 0) " STEP files skipped: not supported yet." else ""),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    zip.slices.forEach { s -> AddChoice(s.modelName, "Already sliced") { slicer.pickFromZip(null, s) } }
                    zip.models.forEach { m -> AddChoice(m.name, dev.skye.orcahandy.app.ui.formatSize(m.sizeBytes)) { slicer.pickFromZip(m) } }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { slicer.pickFromZip(null) }) { Text("Keep them in Files") } },
        )
    }
}

/** Lays out what floats over the plate in the part above the sheet (never higher than half way). */
private fun Modifier.aboveSheet(sheet: MapsSheetState): Modifier = layout { measurable, constraints ->
    val bottom = if (sheet.offset.isNaN()) constraints.maxHeight else max(sheet.offset, sheet.halfY).roundToInt().coerceIn(0, constraints.maxHeight)
    val placeable = measurable.measure(constraints.copy(minHeight = bottom, maxHeight = bottom))
    layout(constraints.maxWidth, constraints.maxHeight) { placeable.place(0, 0) }
}

/**
 * The few buttons that stay: ← Plate in the preview on the left; add, arrange, undo,
 * redo and ⋮ on the right. No ×: the tab bar shows in the slicer again.
 */
@Composable
private fun TopBar(
    inPreview: Boolean,
    hasPreview: Boolean,
    canUndo: Boolean,
    canRedo: Boolean,
    hasObjects: Boolean,
    onPlate: () -> Unit,
    onPreview: () -> Unit,
    onAdd: () -> Unit,
    onArrange: () -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    menu: @Composable (close: () -> Unit) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (inPreview) {
            FilledTonalButton(onClick = onPlate, contentPadding = PaddingValues(start = 12.dp, end = 16.dp)) {
                Icon(OrcaIcons.ArrowBack, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Plate")
            }
        }
        Spacer(Modifier.weight(1f))
        if (!inPreview) {
            if (hasPreview) {
                FilledTonalButton(onClick = onPreview, contentPadding = PaddingValues(horizontal = 14.dp)) { Text("Preview") }
            }
            SceneButton(OrcaIcons.Add, "Add a model", onClick = onAdd)
            SceneButton(OrcaIcons.Arrange, "Arrange", enabled = hasObjects, onClick = onArrange)
            SceneButton(OrcaIcons.Undo, "Undo", enabled = canUndo, onClick = onUndo)
            SceneButton(OrcaIcons.Redo, "Redo", enabled = canRedo, onClick = onRedo)
            var open by remember { mutableStateOf(false) }
            Box {
                SceneButton(OrcaIcons.MoreVert, "More", onClick = { open = true })
                AppMenu(expanded = open, onDismissRequest = { open = false }) { menu { open = false } }
            }
        }
    }
}

/** A round button over the plate, in the app's own colours. */
@Composable
private fun SceneButton(icon: ImageVector, label: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.secondaryContainer, contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        shadowElevation = 2.dp,
        modifier = modifier.size(40.dp),
    ) {
        Named(label) { IconButton(onClick = onClick, enabled = enabled) { Icon(icon, contentDescription = label, modifier = Modifier.size(20.dp)) } }
    }
}

/** The selected object's tools, in one row above the sheet; only while something is selected. */
@Composable
private fun ObjectTools(
    controller: Scene3DController,
    state: SlicerState,
    plates: PlateEditor.State,
    onOrient: () -> Unit,
    onSpool: (Int) -> Unit,
    onDelete: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.secondaryContainer, contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        shadowElevation = 3.dp,
    ) {
        Row(Modifier.padding(horizontal = 6.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            ToolToggle(OrcaIcons.Move, Tool.MOVE, controller)
            ToolToggle(OrcaIcons.Rotate, Tool.ROTATE, controller)
            ToolToggle(OrcaIcons.Scale, Tool.SCALE, controller)
            ToolToggle(OrcaIcons.LayFlat, Tool.LAY_FLAT, controller)
            Named("Auto-orient") { IconButton(onClick = onOrient) { Icon(OrcaIcons.Orient, contentDescription = "Auto-orient", modifier = Modifier.size(20.dp)) } }
            plates.selected.firstOrNull()?.let { first -> SpoolPicker(state, first.extruder, onSpool) }
            Named("Delete") { IconButton(onClick = onDelete) { Icon(OrcaIcons.Delete, contentDescription = "Delete", modifier = Modifier.size(20.dp)) } }
        }
    }
}

@Composable
private fun ToolToggle(icon: ImageVector, tool: Tool, controller: Scene3DController) {
    Named(tool.label) { FilledIconToggleButton(
        checked = controller.tool == tool,
        onCheckedChange = { on -> controller.tool = if (on) tool else Tool.SELECT },
        colors = IconButtonDefaults.filledIconToggleButtonColors(
            containerColor = Color.Transparent, checkedContainerColor = MaterialTheme.colorScheme.primary, checkedContentColor = MaterialTheme.colorScheme.onPrimary,
        ),
    ) { Icon(icon, contentDescription = tool.label, modifier = Modifier.size(20.dp)) } }
}

/**
 * The sheet's edge (Slice always visible, with the printer, plate and time beside it):
 * the Slice button; while slicing, the progress; once sliced, the time and grams with Save and Share.
 */
@Composable
private fun SliceBar(
    state: SlicerState,
    plateCount: Int,
    plateNumber: Int,
    hasObjects: Boolean,
    printerLabel: String,
    actions: SlicerActions,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 64.dp).padding(start = 20.dp, end = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        when (val job = state.job) {
            is SliceJob.Running -> {
                Column(Modifier.weight(1f)) {
                    Text(
                        (if (job.plateCount > 1) "Plate ${job.plate + 1} (${job.plateNumber} of ${job.plateCount}) " else "Slicing ") + "${job.percent}%",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    LinearProgressIndicator(progress = { job.percent / 100f }, modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
                    Text(job.text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
                }
                Spacer(Modifier.width(12.dp))
                OutlinedButton(onClick = actions.onCancel) { Text("Stop") }
            }
            is SliceJob.Done -> {
                val r = job.record
                Column(Modifier.weight(1f)) {
                    Text(formatDuration(r.printSeconds) + " · " + "%.1f g".format(r.weightGrams), style = MaterialTheme.typography.titleMedium)
                    Text(
                        "${r.layers} layers · ${r.bedType}",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                actions.onPrint?.let { print ->
                    Button(onClick = { print(r) }) { Text("Print…") }
                    Spacer(Modifier.width(8.dp))
                }
                FilledTonalButton(onClick = { actions.onSave(r) }) { Text(if (r.savedAs != null) "Saved" else "Save") }
                Named("Share") { IconButton(onClick = { actions.onShare(r) }) { Icon(OrcaIcons.Share, contentDescription = "Share") } }
            }
            is SliceJob.Failed -> {
                // With why, right there: the sheet below has it in full.
                Column(Modifier.weight(1f).padding(end = 12.dp)) {
                    Text("Slicing didn't work", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.error)
                    Text(job.error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 3, overflow = TextOverflow.Ellipsis)
                }
                Button(onClick = actions.onSlice) { Text("Try again") }
            }
            SliceJob.Idle -> {
                Column(Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(printerLabel, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        listOfNotNull(state.bedType, state.filament?.let { SlicerProfiles.shortName(it.preset) }).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                SliceButton(state, plateCount, plateNumber, hasObjects, actions, Modifier.widthIn(max = if (plateCount > 1) 210.dp else 150.dp))
            }
        }
    }
}

private val EMPTY_PREVIEW = Preview(emptyList(), 1, ByteArray(0), ByteArray(0), ByteArray(0), ByteArray(0), FloatArray(0), FloatArray(0), FloatArray(0), FloatArray(0), FloatArray(0))

/**
 * The sheet's edge for a file that's already sliced: what it takes to print, and what can be done with it. Printing
 * opens its setup, never a print by itself.
 */
@Composable
private fun OpenedBar(opened: OpenedSlice, onPrint: (() -> Unit)?, onEdit: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 64.dp).padding(start = 20.dp, end = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(opened.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                listOfNotNull(opened.printSeconds?.let(::formatDuration), opened.grams?.let { "%.1f g".format(it) }).joinToString(" · ").ifEmpty { "Already sliced" },
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        if (opened.edit != null) OutlinedButton(onClick = onEdit, enabled = !opened.working) { Text(if (opened.working) "Working…" else "Edit") }
        if (onPrint != null) FilledTonalButton(onClick = onPrint) { Text("Print…") }
    }
}

/** The sheet's inside for it: no settings, as they're already worked into its moves. */
@Composable
private fun OpenedDetails(opened: OpenedSlice, modifier: Modifier = Modifier) {
    Column(modifier.verticalScroll(rememberScrollState()).padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SettingsGroup(Modifier.padding(top = 4.dp)) {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(opened.name, style = MaterialTheme.typography.titleMedium)
                opened.preview?.layers?.let { layers -> if (layers.isNotEmpty()) Text("${layers.size} layers, %.1f mm high".format(layers.last().z)) }
                opened.filament?.let { Text(it) }
                Text(
                    "This file is already sliced." + when (opened.edit) {
                        EditFrom.PLATE -> " Edit reopens its plate and settings."
                        EditFrom.MODEL -> " Edit puts its model back on the plate."
                        EditFrom.LAYERS -> " Edit rebuilds a model from its layers."
                        null -> ""
                    },
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        opened.design?.let { design ->
            val context = LocalContext.current
            SettingsGroup {
                SettingsRow(OrcaIcons.Cloud, "Look for it on MakerWorld", design.title + (design.designer?.let { " by $it" } ?: "")) {
                    Named("Look for it on MakerWorld") { IconButton(onClick = { context.lookOnMakerWorld(design.title) }) { Icon(OrcaIcons.OpenInNew, contentDescription = "Look for it on MakerWorld") } }
                }
            }
        }
    }
}

/** The design's page, where its own model files and its other versions are. A sliced file has its title, not its address. */
private fun android.content.Context.lookOnMakerWorld(title: String) {
    val address = android.net.Uri.parse("https://makerworld.com/en/search/models").buildUpon().appendQueryParameter("keyword", title).build()
    runCatching { startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, address)) }
        .logFailure("OrcaSlicer", "opening MakerWorld's search")
}

/** Once sliced, at the top of the settings: how it was sliced and what to watch out for. */
@Composable
private fun SliceDetails(record: SliceRecord, seconds: Double) {
    SettingsGroup(Modifier.padding(top = 4.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                "Sliced in " + (if (seconds < 60) "%.1f s".format(seconds) else formatDuration(seconds.toLong())) +
                    " · ${SlicerProfiles.shortName(record.process)} · ${SlicerProfiles.shortName(record.filament)} · " + "%.2f m".format(record.filamentMm / 1000),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            record.warnings.forEach { warning -> Text("• $warning", style = MaterialTheme.typography.bodySmall) }
            record.savedAs?.let { Text("In your folder as $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}

@Composable
private fun SliceProblem(error: String) {
    Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.errorContainer, modifier = Modifier.fillMaxWidth().padding(top = 4.dp)) {
        Text(error, color = MaterialTheme.colorScheme.onErrorContainer, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(16.dp))
    }
}

private fun argbOf(c: Color): Int =
    (0xFF shl 24) or ((c.red * 255).roundToInt() shl 16) or ((c.green * 255).roundToInt() shl 8) or (c.blue * 255).roundToInt()

/** The bodies to put to a model, and how they become part of it. */
@Composable
internal fun AddShapeDialog(onPick: (Shape) -> Unit, onDismiss: () -> Unit) {
    AppDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add a shape") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Shape.entries.forEach { shape ->
                        Column(
                            Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(16.dp))
                                .background(MaterialTheme.colorScheme.surfaceContainerLow)
                                .clickable(role = androidx.compose.ui.semantics.Role.Button) { onPick(shape) }
                                .padding(vertical = 12.dp),
                            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            ShapePicture(shape, MaterialTheme.colorScheme.primary, Modifier.size(44.dp))
                            Text(shape.label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurface, maxLines = 1)
                        }
                    }
                }
                Text(
                    "20 mm, beside your model. Scale and Move it, then Join.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        wide = true,
    )
}

/** The four bodies as little drawings, lit from the top left. */
@Composable
private fun ShapePicture(shape: Shape, colour: Color, modifier: Modifier) {
    androidx.compose.foundation.Canvas(modifier) {
        val w = size.width
        val h = size.height
        val light = androidx.compose.ui.graphics.lerp(colour, Color.White, 0.35f)
        val dark = androidx.compose.ui.graphics.lerp(colour, Color.Black, 0.35f)
        fun face(c: Color, vararg at: Pair<Float, Float>) = drawPath(
            androidx.compose.ui.graphics.Path().apply { at.forEachIndexed { i, (x, y) -> if (i == 0) moveTo(x * w, y * h) else lineTo(x * w, y * h) }; close() }, c,
        )
        fun oval(c: Color, y: Float) = drawOval(c, androidx.compose.ui.geometry.Offset(0.14f * w, (y - 0.13f) * h), androidx.compose.ui.geometry.Size(0.72f * w, 0.26f * h))
        when (shape) {
            Shape.BLOCK -> {
                face(light, 0.5f to 0.06f, 0.9f to 0.28f, 0.5f to 0.5f, 0.1f to 0.28f)
                face(colour, 0.1f to 0.28f, 0.5f to 0.5f, 0.5f to 0.94f, 0.1f to 0.72f)
                face(dark, 0.9f to 0.28f, 0.5f to 0.5f, 0.5f to 0.94f, 0.9f to 0.72f)
            }
            Shape.CYLINDER -> {
                val side = androidx.compose.ui.graphics.Brush.horizontalGradient(listOf(colour, dark))
                drawOval(side, androidx.compose.ui.geometry.Offset(0.14f * w, 0.68f * h), androidx.compose.ui.geometry.Size(0.72f * w, 0.26f * h))
                drawRect(side, androidx.compose.ui.geometry.Offset(0.14f * w, 0.19f * h), androidx.compose.ui.geometry.Size(0.72f * w, 0.62f * h))
                oval(light, 0.19f)
            }
            Shape.BALL -> drawCircle(
                androidx.compose.ui.graphics.Brush.radialGradient(listOf(light, colour, dark), androidx.compose.ui.geometry.Offset(0.36f * w, 0.32f * h), 0.72f * w), 0.43f * w,
            )
            Shape.CONE -> {
                val side = androidx.compose.ui.graphics.Brush.horizontalGradient(listOf(light, colour, dark), 0.14f * w, 0.86f * w)
                drawOval(side, androidx.compose.ui.geometry.Offset(0.14f * w, 0.68f * h), androidx.compose.ui.geometry.Size(0.72f * w, 0.26f * h))
                drawPath(androidx.compose.ui.graphics.Path().apply { moveTo(0.5f * w, 0.05f * h); lineTo(0.86f * w, 0.81f * h); lineTo(0.14f * w, 0.81f * h); close() }, side)
            }
        }
    }
}

@Composable
private fun AddChoice(title: String, detail: String?, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 12.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        detail?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

/** Orca's object settings: the object's own value on top of the plate's. */
private fun objectSettings(slicer: Slicer, state: SlicerState, o: PlateObject) = SettingSource(
    label = o.name,
    value = { key -> o.overrides[key] ?: state.value(key) },
    isChanged = { key -> key in o.overrides },
    set = { key, value -> slicer.setObjectSetting(o.id, key, value) },
    original = { key -> state.value(key) },
    // The plate's own value clears the object's (setObjectSetting).
    reset = { key -> slicer.setObjectSetting(o.id, key, state.value(key)) },
)

@Composable
private fun ScopeSwitch(o: PlateObject, scoped: Boolean, onScope: (Boolean) -> Unit) {
    ChoicePills(listOf("Whole plate", o.name), if (scoped) 1 else 0, { onScope(it == 1) }, Modifier.fillMaxWidth().padding(horizontal = 16.dp))
}

/** ‹ Plate 2 of 3 ›, only with two or more plates: swipe it or tap the arrows. */
@Composable
private fun PlatePill(plates: PlateEditor.State, slicer: Slicer, modifier: Modifier = Modifier) {
    val count = plates.project.plates.size
    val current = plates.project.current
    var dragged by remember { mutableFloatStateOf(0f) }
    val threshold = with(LocalDensity.current) { 48.dp.toPx() }
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.secondaryContainer, contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        shadowElevation = 2.dp,
        modifier = modifier,
    ) {
        Row(
            Modifier.pointerInput(count, current) {
                detectHorizontalDragGestures(
                    onDragStart = { dragged = 0f },
                    onDragEnd = {
                        if (dragged < -threshold) slicer.plates.showPlate(current + 1)
                        if (dragged > threshold) slicer.plates.showPlate(current - 1)
                        dragged = 0f
                    },
                ) { _, dx -> dragged += dx }
            },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Named("Previous plate") { IconButton(onClick = { slicer.plates.showPlate(current - 1) }, enabled = current > 0, modifier = Modifier.size(36.dp)) {
                Icon(OrcaIcons.ArrowBack, contentDescription = "Previous plate", modifier = Modifier.size(18.dp))
            } }
            Text("Plate ${current + 1} of $count", style = MaterialTheme.typography.labelLarge)
            Named("Next plate") { IconButton(onClick = { slicer.plates.showPlate(current + 1) }, enabled = current < count - 1, modifier = Modifier.size(36.dp)) {
                Icon(OrcaIcons.ChevronRight, contentDescription = "Next plate", modifier = Modifier.size(18.dp))
            } }
        }
    }
}

/** The plate's objects (Orca's object list): tick to select, the spool, rename, settings, delete. */
@Composable
private fun ObjectListPanel(
    state: SlicerState,
    plates: PlateEditor.State,
    slicer: Slicer,
    onClose: () -> Unit,
    onSettings: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    var renaming by remember { mutableStateOf<PlateObject?>(null) }
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.96f), contentColor = MaterialTheme.colorScheme.onSurface,
        shadowElevation = 4.dp,
        modifier = modifier.widthIn(max = 300.dp).heightIn(max = 280.dp),
    ) {
        Column {
            Row(Modifier.padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Objects on plate ${plates.project.current + 1}", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                Named("Close") { IconButton(onClick = onClose) { Icon(OrcaIcons.Close, contentDescription = "Close") } }
            }
            HorizontalDivider()
            if (plates.plate.objects.isEmpty()) {
                Text("Nothing on this plate yet.", modifier = Modifier.padding(12.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            LazyColumn {
                items(plates.plate.objects, key = { it.id }) { o ->
                    Row(Modifier.fillMaxWidth().padding(end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = o.id in plates.selection, onCheckedChange = { slicer.plates.toggle(o.id) })
                        SpoolPicker(state, o.extruder) { e -> slicer.setExtruder(setOf(o.id), e) }
                        Text(
                            o.name + if (o.overrides.isNotEmpty()) " ·" else "",
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f).padding(start = 8.dp).clickable { slicer.plates.select(setOf(o.id)) },
                        )
                        Named("Rename") { IconButton(onClick = { renaming = o }, modifier = Modifier.size(36.dp)) { Icon(OrcaIcons.Edit, contentDescription = "Rename", modifier = Modifier.size(18.dp)) } }
                        Named("Settings for this object") { IconButton(onClick = { slicer.plates.select(setOf(o.id)); onSettings(o.id) }, modifier = Modifier.size(36.dp)) {
                            Icon(OrcaIcons.Tune, contentDescription = "Settings for this object", modifier = Modifier.size(18.dp))
                        } }
                        Named("Delete") { IconButton(onClick = { slicer.plates.select(setOf(o.id)); slicer.plates.deleteSelected() }, modifier = Modifier.size(36.dp)) {
                            Icon(OrcaIcons.Delete, contentDescription = "Delete", modifier = Modifier.size(18.dp))
                        } }
                    }
                }
            }
        }
    }
    renaming?.let { o ->
        var text by remember(o.id) { mutableStateOf(o.name) }
        AppDialog(
            onDismissRequest = { renaming = null },
            title = { Text("Rename") },
            text = { OutlinedTextField(value = text, onValueChange = { text = it }, singleLine = true) },
            confirmButton = {
                TextButton(onClick = {
                    val name = text.trim()
                    if (name.isNotEmpty()) slicer.plates.edit { p -> p.withObject(o.copy(name = name)) }
                    renaming = null
                }) { Text("Rename") }
            },
            dismissButton = { TextButton(onClick = { renaming = null }) { Text("Cancel") } },
        )
    }
}

/** The spool dot: tap to pick one of the plate's spools (the printer's AMS slots), its number in the list on it. */
@Composable
private fun SpoolPicker(state: SlicerState, extruder: Int, onPick: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        Named("Filament") {
            Box(Modifier.size(48.dp).clip(CircleShape).clickable(onClickLabel = "Pick its filament") { open = true }, contentAlignment = Alignment.Center) {
                val spool = state.filaments.getOrNull(extruder - 1)
                ColourDot(spool?.colour ?: state.filament?.colour, size = 24, number = extruder.takeIf { spool != null })
            }
        }
        AppMenu(expanded = open, onDismissRequest = { open = false }) {
            state.filaments.forEachIndexed { i, f ->
                DropdownMenuItem(
                    leadingIcon = { ColourDot(f.colour, size = 20) },
                    text = { Text("${i + 1}. " + listOfNotNull(f.slot, SlicerProfiles.shortName(f.preset)).joinToString(" · ")) },
                    onClick = { open = false; onPick(i + 1) },
                )
            }
            if (state.filaments.isEmpty()) DropdownMenuItem(text = { Text("No spools known yet") }, onClick = { open = false })
        }
    }
}

/** Typed values for the selected object (handles + numbers). */
@Composable
private fun TransformPanel(controller: Scene3DController, editor: PlateEditor, plates: PlateEditor.State) {
    val o = plates.selected.singleOrNull() ?: return
    val tool = controller.tool
    if (tool != Tool.MOVE && tool != Tool.ROTATE && tool != Tool.SCALE) return
    val mesh = plates.meshOf(o) ?: return
    var editing by remember { mutableStateOf<Pair<String, (Float) -> Unit>?>(null) }
    var editValue by remember { mutableStateOf("") }
    var uniform by remember { mutableStateOf(true) }
    fun ask(label: String, value: Float, apply: (Float) -> Unit) {
        editValue = "%.2f".format(value).trimEnd('0').trimEnd('.')
        editing = label to apply
    }
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.secondaryContainer, contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        shadowElevation = 2.dp,
    ) {
        Row(Modifier.padding(horizontal = 6.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            when (tool) {
                Tool.MOVE -> {
                    ValueChip("X", "%.1f mm".format(o.position.x)) { ask("X position (mm)", o.position.x) { v -> editor.edit { p -> p.withObject(o.copy(position = Vec2(v, o.position.y))) } } }
                    ValueChip("Y", "%.1f mm".format(o.position.y)) { ask("Y position (mm)", o.position.y) { v -> editor.edit { p -> p.withObject(o.copy(position = Vec2(o.position.x, v))) } } }
                    // Over the plate, to join it to another there.
                    ValueChip("Z", "%.1f mm".format(o.raised)) { ask("Height over the plate (mm)", o.raised) { v -> editor.edit { p -> p.withObject(o.copy(raised = v.coerceIn(0f, 400f))) } } }
                }
                Tool.ROTATE -> {
                    val e = o.rotation.toEulerDeg()
                    ValueChip("X", "%.0f°".format(e.x)) { ask("Rotation around X (°)", e.x) { v -> editor.edit { p -> p.withObject(o.copy(rotation = Quat.fromEulerDeg(v, e.y, e.z))) } } }
                    ValueChip("Y", "%.0f°".format(e.y)) { ask("Rotation around Y (°)", e.y) { v -> editor.edit { p -> p.withObject(o.copy(rotation = Quat.fromEulerDeg(e.x, v, e.z))) } } }
                    ValueChip("Z", "%.0f°".format(e.z)) { ask("Rotation around Z (°)", e.z) { v -> editor.edit { p -> p.withObject(o.copy(rotation = Quat.fromEulerDeg(e.x, e.y, v))) } } }
                }
                else -> {
                    val size = mesh.transformedBounds(o.transform(mesh)).size
                    Named(if (uniform) "Uniform scale on" else "Uniform scale off") { IconButton(onClick = { uniform = !uniform }, modifier = Modifier.size(32.dp)) {
                        Icon(OrcaIcons.Lock, contentDescription = if (uniform) "Uniform scale on" else "Uniform scale off", modifier = Modifier.size(16.dp),
                            tint = if (uniform) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline)
                    } }
                    if (uniform) {
                        ValueChip("", "%.0f %%".format(o.scale.x * 100f)) { ask("Scale (%)", o.scale.x * 100f) { v -> editor.edit { p -> p.withObject(o.copy(scale = Vec3(v / 100f, v / 100f, v / 100f))) } } }
                    }
                    listOf("X" to size.x, "Y" to size.y, "Z" to size.z).forEachIndexed { i, (axis, mm) ->
                        ValueChip(axis, "%.1f".format(mm)) {
                            ask("Size along $axis (mm)", mm) { v ->
                                if (mm <= 0f || v <= 0f) return@ask
                                val f = v / mm
                                val s = o.scale
                                val next = if (uniform) s * f else when (i) { 0 -> Vec3(s.x * f, s.y, s.z); 1 -> Vec3(s.x, s.y * f, s.z); else -> Vec3(s.x, s.y, s.z * f) }
                                editor.edit { p -> p.withObject(o.copy(scale = next)) }
                            }
                        }
                    }
                }
            }
        }
    }
    editing?.let { (label, apply) ->
        AppDialog(
            onDismissRequest = { editing = null },
            title = { Text(label) },
            text = {
                OutlinedTextField(value = editValue, onValueChange = { editValue = it }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
            },
            confirmButton = {
                TextButton(onClick = {
                    editValue.replace(',', '.').toFloatOrNull()?.let(apply)
                    editing = null
                }) { Text("Set") }
            },
            dismissButton = { TextButton(onClick = { editing = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun ValueChip(axis: String, value: String, onClick: () -> Unit) {
    TextButton(onClick = onClick, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp)) {
        if (axis.isNotEmpty()) Text("$axis ", color = when (axis) { "X" -> Color(0xFFE53935); "Y" -> Color(0xFF43A047); else -> Color(0xFF1E88E5) })
        Text(value)
    }
}

/**
 * Orca's two sliders, as plain Material sliders with nothing behind them (the old ones
 * were hard to grab): the layer on the right (top = last layer), the moves of that layer along the bottom,
 * and the legend.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun PreviewControls(
    preview: Preview,
    minLayer: Int,
    maxLayer: Int,
    topMoves: Int,
    onLayers: (Int, Int) -> Unit,
    onTopMoves: (Int) -> Unit,
    travel: Boolean,
    onTravel: (Boolean) -> Unit,
    hidden: Set<Int>,
    onHidden: (Set<Int>) -> Unit,
) {
    val layers = preview.layers
    if (layers.isEmpty()) return
    var legend by remember { mutableStateOf(false) }
    val top = layers[maxLayer.coerceIn(0, layers.lastIndex)]
    Box(Modifier.fillMaxSize().comesUp()) {
        // The layer: a tall Material slider on the right, its number and height above it.
        Column(
            Modifier.align(Alignment.CenterEnd).padding(end = 4.dp, top = 60.dp, bottom = 64.dp).fillMaxHeight(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            ScenePill("${maxLayer + 1}\n%.1f".format(top.z))
            val layerState = remember(layers.size) {
                SliderState(maxLayer.toFloat(), 0, 0f..(layers.size - 1).coerceAtLeast(1).toFloat())
            }
            LaunchedEffect(maxLayer) { if (layerState.value.roundToInt() != maxLayer) layerState.value = maxLayer.toFloat() }
            // In order: state, value change, modifier, enabled, change finished, and the direction (false: the
            // last layer at the top, as seen on a phone).
            VerticalSlider(
                layerState,
                { v ->
                    layerState.value = v
                    val i = v.roundToInt().coerceIn(0, layers.lastIndex)
                    if (i != maxLayer) onLayers(minLayer.coerceAtMost(i), i)
                },
                Modifier.weight(1f).padding(top = 6.dp),
                true,
                {},
                false,
            )
        }
        // The moves of the top layer, along the bottom; the legend beside it.
        Row(
            Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(start = 12.dp, end = 56.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val count = top.moveCount.coerceAtLeast(1)
            Slider(
                value = (if (topMoves < 0) count else topMoves.coerceIn(0, count)).toFloat(),
                onValueChange = { onTopMoves(it.roundToInt()) },
                valueRange = 0f..count.toFloat(),
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            FilledTonalButton(onClick = { legend = !legend }, contentPadding = PaddingValues(horizontal = 14.dp)) { Text("Legend") }
        }
        if (legend) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.95f), contentColor = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.align(Alignment.TopStart).padding(top = 60.dp, start = 8.dp, bottom = 72.dp).widthIn(max = 230.dp),
            ) {
                val present = remember(preview) { preview.role.map { it.toInt() and 0xFF }.toSet() }
                Column(Modifier.verticalScroll(rememberScrollState()).padding(8.dp)) {
                    Text("Line types", style = MaterialTheme.typography.titleSmall)
                    PreviewRoles.names.forEachIndexed { i, name ->
                        if (i == 0 || i !in present) return@forEachIndexed
                        val shown = i !in hidden
                        Row(
                            Modifier.fillMaxWidth().clickable { onHidden(if (shown) hidden + i else hidden - i) }.padding(vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            val c = PreviewRoles.colours[i]
                            Box(Modifier.size(14.dp).background(Color(c).copy(alpha = if (shown) 1f else 0.25f), RoundedCornerShape(3.dp)))
                            Spacer(Modifier.width(8.dp))
                            Text(name, style = MaterialTheme.typography.bodySmall, color = if (shown) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline)
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Travel moves", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                        AppSwitch(checked = travel, onCheckedChange = onTravel)
                    }
                }
            }
        }
    }
}

/** The flushing volumes row: Orca's automatic values, its table behind a button. */
/**
 * The project's colours and what prints each: the spool, or "Not loaded" for a colour the file
 * asks for that the printer hasn't got (its objects are drawn a bit see-through). Tap one to print it with a loaded spool.
 */
@Composable
private fun ColourRows(slicer: Slicer, state: SlicerState, used: List<Int>) {
    SettingsGroup {
        for (e in used) {
            val f = state.filaments.getOrNull(e - 1)
            var open by remember(e) { mutableStateOf(false) }
            val others = state.filaments.withIndex().filter { (i, c) -> !c.missing && i + 1 != e }
            Box {
                SettingsRow(
                    OrcaIcons.Palette,
                    f?.let { SlicerProfiles.shortName(it.preset) } ?: "Filament $e",
                    when {
                        f == null -> "Unknown"
                        f.missing -> "Not loaded"
                        f.slot != null -> f.slot
                        else -> "Picked by hand"
                    },
                    onClick = if (others.isEmpty()) null else ({ open = true }),
                    tint = f?.colour?.let(::parseColour) ?: MaterialTheme.colorScheme.primary,
                    trailing = { ColourDot(f?.colour, size = 22) },
                )
                AppMenu(expanded = open, onDismissRequest = { open = false }) {
                    for ((i, c) in others) {
                        DropdownMenuItem(
                            leadingIcon = { ColourDot(c.colour, size = 20) },
                            text = { Text(listOfNotNull(c.slot, SlicerProfiles.shortName(c.preset)).joinToString(" · ")) },
                            onClick = { open = false; slicer.printColourWith(e, i + 1) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun FlushingRow(slicer: Slicer, state: SlicerState) {
    var open by remember { mutableStateOf(false) }
    SettingsGroup {
        SettingsRow(
            OrcaIcons.Palette, "Flushing volumes",
            (if (state.flushVolumes == null) "Orca's automatic values from the colours" else "Your table") + ", multiplier ${state.flushMultiplier}",
            onClick = { open = true },
        )
    }
    if (open) FlushingDialog(slicer, state, onDismiss = { open = false })
}

@Composable
private fun FlushingDialog(slicer: Slicer, state: SlicerState, onDismiss: () -> Unit) {
    val n = state.filaments.size
    val auto = remember(state.filaments) { slicer.autoFlushing() }
    val start = state.flushVolumes?.takeIf { it.size == n * n } ?: (0 until n * n).map { auto[it / n][it % n] }
    var values by remember { mutableStateOf(start.map { it.roundToInt().toString() }) }
    var multiplier by remember { mutableStateOf(state.flushMultiplier.toString()) }
    AppDialog(
        onDismissRequest = onDismiss,
        title = { Text("Flushing volumes (mm³)") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("Row: from this spool. Column: to this spool.", style = MaterialTheme.typography.bodySmall)
                Row {
                    Spacer(Modifier.width(32.dp))
                    state.filaments.forEach { f -> Box(Modifier.width(64.dp), contentAlignment = Alignment.Center) { ColourDot(f.colour, size = 18) } }
                }
                for (from in 0 until n) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.width(32.dp)) { ColourDot(state.filaments[from].colour, size = 18) }
                        for (to in 0 until n) {
                            val k = from * n + to
                            if (from == to) {
                                Box(Modifier.width(64.dp), contentAlignment = Alignment.Center) { Text("—") }
                            } else {
                                OutlinedTextField(
                                    value = values[k], onValueChange = { v -> values = values.toMutableList().also { it[k] = v } },
                                    singleLine = true, modifier = Modifier.width(64.dp),
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    textStyle = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                    }
                }
                OutlinedTextField(value = multiplier, onValueChange = { multiplier = it }, label = { Text("Multiplier") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val m = multiplier.replace(',', '.').toFloatOrNull()?.coerceIn(0f, 3f) ?: 0.3f
                slicer.setFlushing(values.map { it.toFloatOrNull() ?: 0f }, m)
                onDismiss()
            }) { Text("Use these") }
        },
        dismissButton = {
            TextButton(onClick = { slicer.setFlushing(null, multiplier.replace(',', '.').toFloatOrNull() ?: 0.3f); onDismiss() }) { Text("Automatic") }
        },
    )
}

/**
 * Orca's arrange (PlateArranging.kt): the selection if any (else everything), with Orca's spacing, clear of the purge
 * tower; overflow goes to new plates. Gives the few words to say after it.
 */
private fun arrange(slicer: Slicer): String? =
    slicer.arrangePlate()?.let { arrangedWords(it.gap, it.byObject, it.toNewPlates) }

/** Orca's auto-orient for the selected objects, worked out off the main thread. */
private suspend fun orient(slicer: Slicer) {
    val s = slicer.plates.state.value
    val turned = withContext(Dispatchers.Default) {
        s.selected.mapNotNull { o -> s.meshOf(o)?.let { m -> o.id to AutoOrient.best(m, o.rotation, o.scale) } }
    }
    slicer.plates.edit { p0 ->
        turned.fold(p0) { p, (id, rotation) ->
            val o = p.currentPlate().objects.firstOrNull { it.id == id } ?: return@fold p
            p.withObject(o.copy(rotation = rotation, raised = 0f))
        }
    }
}
