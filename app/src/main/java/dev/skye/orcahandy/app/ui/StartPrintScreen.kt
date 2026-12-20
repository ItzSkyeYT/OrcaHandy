@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package dev.skye.orcahandy.app.ui

import android.graphics.BitmapFactory
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.skye.orcahandy.app.OrcaHandyApplication
import dev.skye.orcahandy.core.FilamentIds
import dev.skye.orcahandy.core.FilamentSlot
import dev.skye.orcahandy.core.FilamentStatus
import dev.skye.orcahandy.core.JobFile
import dev.skye.orcahandy.core.JobSource
import dev.skye.orcahandy.core.NeededFilament
import dev.skye.orcahandy.core.PrintMapping
import dev.skye.orcahandy.core.PrinterState
import dev.skye.orcahandy.core.Shortfall
import dev.skye.orcahandy.core.SlotRef
import dev.skye.orcahandy.core.lan.BambuLanTransport
import dev.skye.orcahandy.core.lan.PlateDetails
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** What the Start print screen chose. [mapping] is null when the file's plates couldn't be read. */
data class StartChoice(
    val plate: Int,
    val mapping: PrintMapping?,
    val useAms: Boolean,
    val bedLeveling: Boolean,
    val flowCalibration: Boolean,
    val timelapse: Boolean,
    /** What the plate takes from each picked spool, by the file's grams (#13): for OrcaHandy's grams-left estimate. */
    val gramsPerSpool: Map<SlotRef, Double> = emptyMap(),
)

/**
 * A slice on its way to the printer while its print setup is already open (else the setup came only once the file
 * had gone, and the wait looked like nothing was happening). [dev.skye.orcahandy.app.files.FilesController.sendForPrint]
 * moves it on.
 */
sealed interface PrintSend {
    /** A home printer shown through the cloud: a few seconds for it to come back on this network. */
    data object Looking : PrintSend

    /** Going to the printer's storage, [progress] 0 to 1. */
    data class Sending(val progress: Float) : PrintSend

    /** On the printer; or a phone file ([JobSource.PHONE]), which Start uploads through Bambu Cloud. A send ends here for good. */
    data class Ready(val file: JobFile) : PrintSend

    /** It didn't get there. */
    data object Failed : PrintSend
}

private sealed interface FileState {
    data object Reading : FileState
    data class Read(val info: BambuLanTransport.FileInfo, val pictures: Map<Int, ImageBitmap>) : FileState
    data object Unreadable : FileState
}

/**
 * Starting a print (in the app's own look): the
 * file's plates with their pictures, each filament the chosen plate uses with the spool that prints it, picked on the AMS
 * as the printer draws it or on its tiles (whichever Settings › Appearance says, then and there), Bambu Studio's three
 * options, and a double warning for a spool of another material or with too little left (a note under the pick, then
 * "Print anyway?"). A slice still going to the printer ([send]) shows how far it is, and Start waits for it.
 */
@Composable
fun StartPrintScreen(
    printerId: String,
    printerName: String,
    file: JobFile,
    filament: FilamentStatus?,
    onDismiss: () -> Unit,
    onStart: (StartChoice) -> Unit,
    /** Instead of asking the printer, for drawing the page without one. */
    given: BambuLanTransport.FileInfo? = null,
    /** A slice still going to the printer: [file] is then the phone's own copy, read for the plates and colours. */
    send: PrintSend? = null,
    /** Sends a slice that didn't get there again. */
    onSendAgain: () -> Unit = {},
) {
    val context = LocalContext.current
    val container = (context.applicationContext as OrcaHandyApplication).container
    var tries by remember(file.id) { mutableStateOf(0) }
    val state by produceState<FileState>(FileState.Reading, printerId, file.id, tries) {
        value = FileState.Reading
        value = withContext(Dispatchers.IO) {
            // A slice the phone just sent: its colours from the phone's own copy, not read back from the printer (when
            // that read failed, the print went out with no AMS map and the printer stopped on "Failed to get AMS mapping
            // table").
            val sent = if (file.source == dev.skye.orcahandy.core.JobSource.PHONE) null else dev.skye.orcahandy.app.makerworld.SentForPrint.of(printerId, file.id)
            val info = given ?: runCatching {
                when {
                    file.source == dev.skye.orcahandy.core.JobSource.PHONE -> container.phoneFileInfo(file.id)
                    sent != null -> container.phoneFileInfo(sent.path) ?: container.printFileInfo(printerId, file.id)
                    else -> container.printFileInfo(printerId, file.id)
                }
            }.onFailure { android.util.Log.w("OrcaPrint", "reading ${file.name}'s plates failed", it) }.getOrNull()
            android.util.Log.i("OrcaPrint", "print setup: ${file.name} (${file.source}) read ${if (info != null) "${info.details.plates.size} plate(s), ${info.details.projectFilaments} filament(s)" else "nothing"}${if (sent != null) ", from the phone's copy" else ""}")
            if (info == null) {
                FileState.Unreadable
            } else {
                val pictures = info.pictures.mapNotNull { (plate, png) ->
                    runCatching { BitmapFactory.decodeByteArray(png, 0, png.size)?.asImageBitmap() }.getOrNull()?.let { plate to it }
                }.toMap()
                FileState.Read(info, pictures)
            }
        }
    }
    var plate by rememberSaveable(file.id) { mutableStateOf(1) }
    // Project filament number -> chosen spool, per plate; filled with Studio's best match when a plate shows. Kept, like the
    // other choices, when Android makes the screen anew (a changed system font or language, the app closed in the background).
    val picks = rememberSaveable(file.id, saver = PicksSaver) { mutableStateMapOf<Int, SlotRef>() }
    // The plate Studio's match was made for: made anew, the screen finds it done and keeps the picks as they were.
    var suggestedFor by rememberSaveable(file.id) { mutableStateOf<Int?>(null) }
    var active by rememberSaveable(file.id) { mutableStateOf<Int?>(null) }
    // The AMS whose spools show, when there are several (as tiles, the external spool has its own chip too); null until one
    // is: then the first AMS ([spoolsShown]).
    var shown by rememberSaveable { mutableStateOf<Int?>(null) }
    // On by default: the printer's own video is the print's timelapse; the phone no longer films it.
    var timelapse by rememberSaveable(file.id) { mutableStateOf(true) }
    var bedLeveling by rememberSaveable(file.id) { mutableStateOf(true) }
    var flowCalibration by rememberSaveable(file.id) { mutableStateOf(false) }
    var useAmsWithoutPlates by rememberSaveable(file.id) { mutableStateOf(filament?.units?.isNotEmpty() != false) }
    var askAnyway by rememberSaveable(file.id) { mutableStateOf(false) }
    // The AMS as the printer's screen draws it, or its tiles: as Settings › Appearance says now.
    val appearance by container.settings.appearanceSettings.collectAsState()

    val read = state as? FileState.Read
    val plates = read?.info?.details?.plates.orEmpty()
    val shownPlate = plates.firstOrNull { it.index == plate } ?: plates.firstOrNull()
    val needed = shownPlate?.filaments.orEmpty().map { NeededFilament(it.id, it.type, it.color, it.filamentId, it.usedGrams) }
    val spools = filament?.let { status -> status.units.flatMap { it.slots } + status.external }.orEmpty()

    // The AMS holding the spool of filament [id] comes up.
    fun showPickOf(id: Int?) {
        val ref = id?.let { picks[it] } ?: return
        shown = if (ref.isExternal) FilamentIds.EXTERNAL_MAIN else ref.amsId
    }
    LaunchedEffect(shownPlate?.index, read) {
        val shownIndex = shownPlate?.index ?: return@LaunchedEffect
        if (suggestedFor == shownIndex) return@LaunchedEffect
        suggestedFor = shownIndex
        picks.clear()
        picks.putAll(PrintMapping.suggest(needed, spools))
        // The first one Studio found no spool for, if any: that's the one to pick.
        active = (needed.firstOrNull { it.id !in picks } ?: needed.firstOrNull())?.id
    }
    LaunchedEffect(active) { showPickOf(active) }
    // The printer's spools came after the file (its first report can be late): Studio's match for what has no spool yet, once
    // there are spools at all. Not on every AMS report, which would undo the picks made by hand.
    val haveSpools = spools.any { it.present != false && !it.type.isNullOrBlank() }
    LaunchedEffect(haveSpools, suggestedFor) {
        if (!haveSpools || shownPlate == null || suggestedFor != shownPlate.index) return@LaunchedEffect
        val more = PrintMapping.suggestMissing(needed, picks.toMap(), spools)
        if (more.isEmpty()) return@LaunchedEffect
        picks.putAll(more)
        if (active == null || active?.let { it in more } == true) active = (needed.firstOrNull { it.id !in picks } ?: needed.firstOrNull())?.id
        showPickOf(active)
    }

    val mismatches = needed.filter { PrintMapping.mismatched(it, picks[it.id]?.let { ref -> filament?.slot(ref) }) && picks[it.id] != null }
    // #16: a spool with less left than the plate takes from it, by OrcaHandy's own estimate.
    val amounts by container.spools.amounts.collectAsState()
    val shortfalls = PrintMapping.shortfalls(needed, picks.toMap()) { ref -> filament?.slot(ref)?.let { amounts.grams(printerId, it) } }
    val missing = needed.filter { picks[it.id] == null }

    fun choice(): StartChoice {
        val details = read?.info?.details
        dev.skye.orcahandy.core.log.OrcaLog.i(dev.skye.orcahandy.core.log.LogWords.PRINT, "start screen: \"${file.name}\" on $printerName, plate ${shownPlate?.index ?: "?"} of ${plates.size}, ${details?.projectFilaments ?: "?"} project filaments; needed -> picked: " + dev.skye.orcahandy.core.log.LogWords.needs(needed, picks.toMap()) { ref -> filament?.slot(ref) })
        return if (details != null && shownPlate != null) {
            val mapping = PrintMapping(details.projectFilaments, needed.mapNotNull { f -> picks[f.id]?.let { f.id to it } }.toMap())
            StartChoice(shownPlate.index, mapping, mapping.usesAms, bedLeveling, flowCalibration, timelapse, PrintMapping.gramsPerSpool(needed, picks.toMap()))
        } else {
            StartChoice(1, null, useAmsWithoutPlates, bedLeveling, flowCalibration, timelapse)
        }
    }

    fun pick(ref: SlotRef) {
        val id = active ?: return
        picks[id] = ref
        // On to the next filament still without a spool, if any.
        active = needed.firstOrNull { it.id != id && picks[it.id] == null }?.id ?: id
    }

    // Where the print starts from: the printer's storage, or (a phone file) Bambu Cloud. A slice still on its way: not yet.
    val ready = when (send) {
        null -> file
        is PrintSend.Ready -> send.file
        else -> null
    }
    val canStart = ready != null && state !is FileState.Reading && missing.isEmpty() && !(state is FileState.Unreadable && useAmsWithoutPlates)
    // A file still on the phone goes up to Bambu Cloud: the button says so, and tapping it is the consent.
    val startLabel = if (ready?.source == JobSource.PHONE) "Upload and print" else "Start print"
    val ui = filament?.let { FilamentUi(printerId, printerName, PrinterState.IDLE, it, amounts, canControl = false, likeScreen = appearance.amsLikeScreen) }

    val shape = rememberWindowShape()
    val side = shape.hasTwoColumns
    PageDialog(onDismiss) {
        val bar: @Composable (Boolean, Modifier) -> Unit = { compact, modifier ->
            StartBar(
                send = send, printerName = printerName, missing = missing, plate = shownPlate, label = startLabel, enabled = canStart, compact = compact,
                onStart = { if (mismatches.isNotEmpty() || shortfalls.isNotEmpty()) askAnyway = true else onStart(choice()) },
                onSendAgain = onSendAgain, modifier = modifier,
            )
        }
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = MaterialTheme.colorScheme.surface,
            contentWindowInsets = WindowInsets.safeDrawing,
            topBar = {
                TopAppBar(
                    expandedHeight = barHeight(),
                    windowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
                    navigationIcon = { Named("Close") { IconButton(onClick = onDismiss) { Icon(OrcaIcons.Close, contentDescription = "Close") } } },
                    title = {
                        Column {
                            Text("Start print", style = MaterialTheme.typography.titleLargeEmphasized, maxLines = 1)
                            Text(
                                file.name.removeSuffix(".3mf").removeSuffix(".gcode") + " · $printerName",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    },
                    // On its side the button is up here: a bar at the bottom would take a quarter of the height.
                    actions = { if (side) bar(true, Modifier.padding(end = 12.dp)) },
                )
            },
            bottomBar = {
                if (!side) Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
                    bar(false, Modifier.fillMaxWidth().navigationBarsPadding().heightIn(min = 80.dp).padding(start = 20.dp, end = 16.dp, top = 12.dp, bottom = 12.dp))
                }
            },
        ) { padding ->
            // The file's plates and the filaments the chosen one takes.
            val picking: @Composable ColumnScope.() -> Unit = {
                when (val now = state) {
                    FileState.Reading -> Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        LoadingIndicator(Modifier.size(36.dp))
                        Spacer(Modifier.width(12.dp))
                        Text("Reading its plates…", style = MaterialTheme.typography.bodyMedium)
                    }
                    FileState.Unreadable -> {
                        // Without its colours there's no AMS map, and the printer stops on "Failed to get AMS mapping table".
                        // Red while that holds Start back; calm once it prints from the back spool.
                        Banner(
                            kind = if (useAmsWithoutPlates) BannerKind.ERROR else BannerKind.INFO,
                            icon = OrcaIcons.Warning,
                            title = "Couldn't read its colours.",
                            body = if (useAmsWithoutPlates) "Try again, or print from the back spool." else "Prints plate 1 from the back spool.",
                            actionLabel = "Try again",
                            onAction = { tries++ },
                        )
                        SettingsGroup(Modifier.padding(top = 4.dp)) {
                            SettingsSwitchRow(FilamentIcons.Spool, "Use the AMS", "Off: the spool at the back", useAmsWithoutPlates) { useAmsWithoutPlates = it }
                        }
                    }
                    is FileState.Read -> {
                        if (plates.size > 1) {
                            SettingsHeader("Plate")
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                items(plates, key = { it.index }) { p ->
                                    PlateCard(p, now.pictures[p.index], selected = p.index == shownPlate?.index, small = side) { plate = p.index }
                                }
                            }
                        } else {
                            shownPlate?.let { PlateSummary(it, now.pictures[it.index], small = side) }
                        }
                        if (needed.isNotEmpty()) {
                            SettingsHeader("Filaments")
                            SettingsGroup {
                                needed.forEach { f ->
                                    val ref = picks[f.id]
                                    val spool = ref?.let { filament?.slot(it) }
                                    FilamentPickRow(
                                        need = f,
                                        spool = spool,
                                        spoolName = ref?.let { FilamentIds.slotName(it) },
                                        active = active == f.id,
                                        mismatch = spool != null && PrintMapping.mismatched(f, spool),
                                        short = shortfalls.firstOrNull { it.spool == ref },
                                        onClick = { active = f.id },
                                    )
                                }
                            }
                        }
                    }
                }
            }
            // The spools, where a tap picks the one for the filament being set.
            val spoolsShown = read != null && needed.isNotEmpty()
            val rolls: @Composable ColumnScope.() -> Unit = {
                SpoolPicker(
                    ui = ui,
                    printerName = printerName,
                    likeScreen = appearance.amsLikeScreen,
                    compact = side,
                    shown = shown,
                    onShow = { shown = it },
                    need = active?.let { id -> needed.firstOrNull { it.id == id } },
                    chosen = active?.let { picks[it] },
                    onPick = ::pick,
                    // On its side, the whole drawing in view at once: its width follows the height there is.
                    sceneWidth = if (side) (shape.height - 180.dp) * AMS_SCENE_SHAPE else 720.dp,
                )
            }
            val options: @Composable ColumnScope.() -> Unit = {
                SettingsHeader("Options")
                SettingsGroup {
                    SettingsSwitchRow(OrcaIcons.Videocam, "Timelapse", "Filmed by the printer", timelapse) { timelapse = it }
                    SettingsSwitchRow(OrcaIcons.HeatedBed, "Bed levelling", "Before it starts", bedLeveling) { bedLeveling = it }
                    SettingsSwitchRow(OrcaIcons.Nozzle, "Flow calibration", "Adds a few minutes", flowCalibration) { flowCalibration = it }
                }
                when {
                    ready == null -> Unit
                    ready.source == JobSource.PHONE -> SettingsNote("Through Bambu Cloud. Experimental: watch the printer.")
                    else -> SettingsNote("Already on $printerName.")
                }
            }
            @Composable
            fun Page(modifier: Modifier, edges: PaddingValues, content: @Composable ColumnScope.() -> Unit) =
                Column(modifier.verticalScroll(rememberScrollState()).padding(edges), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
            if (side) {
                // The spools stay in view while the plate, its filaments and the options scroll beside them.
                val edges = padding.insideEdges(side = 0.dp, top = 8.dp, bottom = 8.dp)
                Row(
                    Modifier.padding(padding.withoutBottom()).fillMaxSize().padding(horizontal = centeredSidePadding(shape.width, maxContentWidth = 1100.dp)),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Page(Modifier.weight(1f).fillMaxHeight(), edges) { if (spoolsShown) rolls() else picking() }
                    Page(Modifier.weight(1f).fillMaxHeight(), edges) {
                        if (spoolsShown) picking()
                        options()
                    }
                }
            } else {
                Page(Modifier.padding(padding.withoutBottom()).fillMaxSize(), padding.insideEdges(side = centeredSidePadding(shape.width), top = 8.dp, bottom = 24.dp)) {
                    picking()
                    if (spoolsShown) rolls()
                    options()
                }
            }
        }
    }

    // The second warning: the note under the pick was the first. It goes if Start can't any more.
    LaunchedEffect(canStart) { if (!canStart) askAnyway = false }
    if (askAnyway) {
        AppDialog(
            onDismissRequest = { askAnyway = false },
            icon = { Icon(OrcaIcons.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
            title = { Text(if (mismatches.isNotEmpty()) "Print with another material?" else "Not enough filament?") },
            text = {
                val lines = mismatches.map { f ->
                    val ref = picks[f.id]
                    val spool = ref?.let { filament?.slot(it) }
                    "The plate wants ${f.type}; ${ref?.let { FilamentIds.slotName(it) } ?: "the spool"} holds ${spool?.type ?: "something else"}."
                } + shortfalls.map { short ->
                    "About ${short.haveGrams} g left on ${FilamentIds.slotName(short.spool)}; the plate needs ${Math.round(short.needGrams)} g."
                }
                val why = listOfNotNull(
                    "A wrong material can fail the print or clog the nozzle.".takeIf { mismatches.isNotEmpty() },
                    "A spool that runs out pauses the print.".takeIf { shortfalls.isNotEmpty() },
                )
                Text((lines + "" + why).joinToString("\n"))
            },
            confirmButton = {
                TextButton(onClick = {
                    askAnyway = false
                    // As Start itself: what holds it back (a send gone wrong meanwhile) stays on the screen, with Try again.
                    if (canStart) onStart(choice())
                }) { Text("Print anyway", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { askAnyway = false }) { Text("Change") } },
        )
    }
}

/**
 * Start, and what holds it back: a slice on its way ("Sending to Workshop P2S… 45%"), one that didn't get there (and Try
 * again), a filament without a spool; else what the plate takes. [compact]: in the top bar, on a phone on its side.
 */
@Composable
private fun StartBar(
    send: PrintSend?,
    printerName: String,
    missing: List<NeededFilament>,
    plate: PlateDetails?,
    label: String,
    enabled: Boolean,
    compact: Boolean,
    onStart: () -> Unit,
    onSendAgain: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val line = if (compact) MaterialTheme.typography.titleSmall else MaterialTheme.typography.titleMedium
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Column(if (compact) Modifier.widthIn(max = 230.dp) else Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            when {
                send == PrintSend.Failed -> Text("Couldn't send.", style = line, color = scheme.error)
                send == PrintSend.Looking -> {
                    Text("Looking for $printerName…", style = line, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                send is PrintSend.Sending -> {
                    Text("Sending to $printerName… ${Math.round(send.progress * 100)}%", style = line, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    LinearProgressIndicator(progress = { send.progress }, modifier = Modifier.fillMaxWidth())
                }
                missing.isNotEmpty() -> Text(
                    "Pick a spool for ${missing.joinToString { it.type }}.",
                    style = MaterialTheme.typography.bodyMedium, color = scheme.error, maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
                !compact && plate != null -> Text(plateFacts(plate), style = line, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Spacer(Modifier.width(12.dp))
        // Below, Material's medium button (56 high, as the account page's Sign in); up in the bar, its usual one.
        val big = if (compact) Modifier else Modifier.heightIn(min = 56.dp)
        val inside = if (compact) ButtonDefaults.ContentPadding else PaddingValues(horizontal = 24.dp)
        val words = if (compact) MaterialTheme.typography.labelLarge else MaterialTheme.typography.titleMedium
        if (send == PrintSend.Failed) {
            Button(onClick = onSendAgain, shapes = ButtonDefaults.shapes(), contentPadding = inside, modifier = big) { Text("Try again", style = words) }
        } else {
            Button(onClick = onStart, enabled = enabled, shapes = ButtonDefaults.shapes(), contentPadding = inside, modifier = big) { Text(label, style = words) }
        }
    }
}

/** "3 h 37 min · 75 g". */
private fun plateFacts(plate: PlateDetails): String =
    listOfNotNull(plate.predictionSeconds?.let(::formatDuration), plate.weightGrams?.let { "${Math.round(it)} g" }).joinToString(" · ")

/** The spools picked, kept when the screen is made anew: filament, AMS and slot, three numbers each. */
internal val PicksSaver = Saver<SnapshotStateMap<Int, SlotRef>, List<Int>>(
    save = { picks -> picks.flatMap { (id, ref) -> listOf(id, ref.amsId, ref.slotId) } },
    restore = { saved -> mutableStateMapOf<Int, SlotRef>().apply { saved.chunked(3).filter { it.size == 3 }.forEach { (id, ams, slot) -> put(id, SlotRef(ams, slot)) } } },
)

/**
 * The AMS (or [FilamentIds.EXTERNAL_MAIN], the external spool) whose spools show: [shown] when it's there, else the first AMS
 * (a screen opened before the printer reported its spools has none chosen; an external spool that isn't there shows nothing).
 */
internal fun spoolsShown(shown: Int?, filament: FilamentStatus): Int = when {
    shown != null && filament.units.any { it.id == shown } -> shown
    shown == FilamentIds.EXTERNAL_MAIN && filament.external.isNotEmpty() -> FilamentIds.EXTERNAL_MAIN
    else -> filament.units.firstOrNull()?.id ?: FilamentIds.EXTERNAL_MAIN
}

/**
 * One plate of several: its picture, name and what it takes; the chosen one marked. [small], on a phone on its side: the
 * picture beside the words, so the filaments under it still show.
 */
@Composable
private fun PlateCard(plate: PlateDetails, picture: ImageBitmap?, selected: Boolean, small: Boolean, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val ground by animateColorAsState(if (selected) scheme.secondaryContainer else scheme.surfaceContainerLow, Springs.calm(), label = "plate")
    val edge by animateColorAsState(if (selected) scheme.primary else Color.Transparent, Springs.calm(), label = "plate edge")
    val name: @Composable (Modifier) -> Unit = { modifier ->
        Column(modifier) {
            Text(plate.name ?: "Plate ${plate.index}", style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(plateFacts(plate), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
    Surface(
        onClick = onClick,
        shape = MaterialTheme.shapes.large,
        color = ground,
        border = BorderStroke(2.dp, edge),
        modifier = (if (small) Modifier else Modifier.width(132.dp)).semantics { this.selected = selected },
    ) {
        if (small) {
            Row(Modifier.padding(start = 6.dp, top = 6.dp, bottom = 6.dp, end = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                PlatePicture(plate, picture, Modifier.size(56.dp))
                Spacer(Modifier.width(10.dp))
                name(Modifier)
            }
        } else {
            Column(Modifier.padding(8.dp)) {
                PlatePicture(plate, picture, Modifier.fillMaxWidth().aspectRatio(1f))
                name(Modifier.padding(start = 4.dp, end = 4.dp, top = 8.dp))
            }
        }
    }
}

/** The file's only plate: its picture, name and what it takes. */
@Composable
private fun PlateSummary(plate: PlateDetails, picture: ImageBitmap?, small: Boolean) {
    Card(shape = MaterialTheme.shapes.extraLarge, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            PlatePicture(plate, picture, Modifier.size(if (small) 64.dp else 96.dp))
            Spacer(Modifier.width(16.dp))
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(plate.name ?: "Plate ${plate.index}", style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                plate.predictionSeconds?.let { Fact(OrcaIcons.Schedule, formatDuration(it)) }
                plate.weightGrams?.let { Fact(FilamentIcons.Spool, "${Math.round(it)} g") }
            }
        }
    }
}

@Composable
private fun PlatePicture(plate: PlateDetails, picture: ImageBitmap?, modifier: Modifier) {
    Box(modifier.clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest), contentAlignment = Alignment.Center) {
        if (picture != null) {
            Image(picture, contentDescription = "Plate ${plate.index}", contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize().padding(4.dp))
        } else {
            Icon(OrcaIcons.Layers, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(32.dp))
        }
    }
}

/**
 * One filament the plate uses, numbered on its colour as in Bambu Studio, and the spool that prints it. The one being set
 * is lit; a spool of another material or with too little left says so under it, in red (the first warning).
 */
@Composable
private fun FilamentPickRow(
    need: NeededFilament,
    spool: FilamentSlot?,
    spoolName: String?,
    active: Boolean,
    mismatch: Boolean,
    short: Shortfall?,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val ground by animateColorAsState(if (active) scheme.secondaryContainer else Color.Transparent, Springs.calm(), label = "picking")
    ListItem(
        headlineContent = { Text(need.type) },
        supportingContent = {
            Column {
                need.grams?.let { Text("${"%.1f".format(it)} g") }
                if (mismatch && spool != null && spoolName != null) {
                    Text("$spoolName is ${spool.type ?: "another material"}, not ${need.type}.", color = scheme.error)
                }
                if (short != null) Text("About ${short.haveGrams} g left. Needs ${Math.round(short.needGrams)} g.", color = scheme.error)
            }
        },
        leadingContent = { FilamentNumber(need.id, need.color) },
        trailingContent = {
            if (spool != null && spoolName != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(OrcaIcons.ChevronRight, contentDescription = null, tint = scheme.outline, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(6.dp))
                    SpoolDot(spool.color)
                    Spacer(Modifier.width(10.dp))
                    Column(horizontalAlignment = Alignment.End) {
                        Text(spoolName, style = MaterialTheme.typography.titleSmall, color = if (mismatch || short != null) scheme.error else scheme.onSurface)
                        Text(
                            spool.displayName()?.takeIf { it.isNotBlank() } ?: "Not set",
                            style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant,
                            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 120.dp),
                        )
                    }
                }
            } else {
                Text("Pick a spool", style = MaterialTheme.typography.labelLarge, color = scheme.error)
            }
        },
        colors = ListItemDefaults.colors(containerColor = ground),
        modifier = Modifier.selectable(selected = active, role = Role.RadioButton, onClick = onClick),
    )
}

/**
 * The spools, in a card like the printer page's: drawn as the printer's screen draws its AMS, or as tiles, one per spool
 * (Settings › Appearance). A tap picks the spool for the filament being set, said at the top. [compact], on a phone on its
 * side: the tiles' chips and their AMS's name share a row, so the whole card shows.
 */
@Composable
private fun SpoolPicker(
    ui: FilamentUi?,
    printerName: String,
    likeScreen: Boolean,
    compact: Boolean,
    shown: Int?,
    onShow: (Int) -> Unit,
    need: NeededFilament?,
    chosen: SlotRef?,
    onPick: (SlotRef) -> Unit,
    sceneWidth: Dp,
) {
    Card(shape = MaterialTheme.shapes.extraLarge, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Column(
            Modifier.fillMaxWidth().padding(if (likeScreen || compact) 12.dp else 16.dp),
            verticalArrangement = Arrangement.spacedBy(if (likeScreen) 12.dp else if (compact) 10.dp else 14.dp),
        ) {
            Row(Modifier.padding(start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                if (need != null) {
                    FilamentNumber(need.id, need.color, size = 24.dp)
                    Spacer(Modifier.width(10.dp))
                }
                Text(
                    need?.let { "Tap the spool for this ${it.type}." } ?: "Tap a filament, then its spool.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            val filament = ui?.filament
            if (ui == null || filament == null || (filament.units.isEmpty() && filament.external.isEmpty())) {
                Text("No spools from $printerName yet.", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(start = 4.dp))
            } else if (likeScreen) {
                // Several AMS: a chip each (the external spool is always in the drawing, as on the printer).
                val now = spoolsShown(shown, filament)
                if (filament.units.size > 1) UnitChips(ui, selected = now, onSelect = onShow, withExternal = false)
                AmsScene(
                    filament = filament,
                    unit = filament.units.firstOrNull { it.id == now } ?: filament.units.firstOrNull(),
                    modifier = Modifier.align(Alignment.CenterHorizontally).widthIn(max = sceneWidth),
                    printerId = ui.printerId,
                    chosen = chosen,
                    onTap = { ref, _ -> onPick(ref) },
                    gramsOn = { ui.amounts.gramsOn(ui.printerId, it) },
                )
            } else {
                // The tiles, as the printer page shows them: a chip per AMS and one for the external spool.
                val now = spoolsShown(shown, filament)
                val unit = filament.units.firstOrNull { it.id == now }
                val header: @Composable () -> Unit = {
                    if (unit != null) UnitHeader(unit, onDry = null) else Text("External spool", style = MaterialTheme.typography.titleMedium)
                }
                if (compact) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        UnitChips(ui, selected = now, onSelect = onShow)
                        Spacer(Modifier.width(16.dp))
                        Box(Modifier.weight(1f)) { header() }
                    }
                } else {
                    UnitChips(ui, selected = now, onSelect = onShow)
                    header()
                }
                if (unit != null) {
                    SpoolRow(ui, unit.slots, onOpen = onPick, picking = true, chosen = chosen)
                } else {
                    SpoolRow(ui, filament.external, onOpen = onPick, columns = maxOf(4, filament.external.size), picking = true, chosen = chosen)
                }
            }
        }
    }
}

/** The file's filament [id] on its colour, as Bambu Studio numbers them. */
@Composable
private fun FilamentNumber(id: Int, rgba: String?, size: Dp = 40.dp) {
    val colour = spoolColor(rgba)
    Box(
        Modifier
            .size(size)
            .clip(CircleShape)
            .background(colour ?: MaterialTheme.colorScheme.surfaceContainerHighest)
            .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.5f), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            "$id",
            style = if (size >= 32.dp) MaterialTheme.typography.titleMedium else MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
            color = colour?.let(::onSpool) ?: MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun SpoolDot(rgba: String?) {
    Box(
        Modifier
            .size(22.dp)
            .clip(CircleShape)
            .background(spoolColor(rgba) ?: MaterialTheme.colorScheme.surfaceVariant)
            .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.6f), CircleShape),
    )
}
