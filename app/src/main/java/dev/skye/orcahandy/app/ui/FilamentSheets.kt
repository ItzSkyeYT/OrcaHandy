@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package dev.skye.orcahandy.app.ui

import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.skye.orcahandy.app.ui.theme.numeric
import dev.skye.orcahandy.core.AmsUnit
import dev.skye.orcahandy.core.DryingAdviser
import dev.skye.orcahandy.core.FilamentCatalog
import dev.skye.orcahandy.core.FilamentCommand
import dev.skye.orcahandy.core.FilamentIds
import dev.skye.orcahandy.core.FilamentPreset
import dev.skye.orcahandy.core.FilamentRules
import dev.skye.orcahandy.core.FilamentSlot
import dev.skye.orcahandy.core.PrinterId
import dev.skye.orcahandy.core.PrinterState
import dev.skye.orcahandy.core.SlotRef

/**
 * The sheets and dialogs behind the AMS card and the Filament page: a spool's sheet, confirming a
 * load or unload (the first time per session), clearing, editing a third-party spool, drying, and a
 * spool's weight. Every button says why when Bambu wouldn't allow it.
 */
@Stable
class FilamentSheets internal constructor(private val current: State<FilamentUi>, private val actionsState: State<FilamentActions>) {
    private sealed interface Confirm {
        data class Load(val slot: SlotRef) : Confirm
        data object Unload : Confirm
    }

    private var open by mutableStateOf<SlotRef?>(null)
    private var editing by mutableStateOf<SlotRef?>(null)
    private var clearing by mutableStateOf<SlotRef?>(null)
    private var weightFor by mutableStateOf<SlotRef?>(null)
    private var dryingUnit by mutableStateOf<Int?>(null)
    private var confirm by mutableStateOf<Confirm?>(null)

    private val ui get() = current.value
    private val printer get() = PrinterId(ui.printerId)

    fun spool(slot: SlotRef) {
        open = slot
    }

    fun unload() = ask(Confirm.Unload)

    // The menu beside a spool, as on the printer's screen: Edit, Load, Re-read, and More for the full sheet.

    /** Why [ref] can't be edited now, or null. RFID spools are read-only. */
    fun editProblem(ref: SlotRef): String? {
        val slot = ui.filament.slot(ref) ?: return "No such slot."
        return if (slot.rfid) "A Bambu spool's tag sets it." else ui.editProblem(ref)
    }

    fun edit(ref: SlotRef) {
        editing = ref
    }

    /** Why [ref] can't be loaded now, or null (an unloaded, present spool). */
    fun loadProblem(ref: SlotRef): String? {
        val slot = ui.filament.slot(ref) ?: return "No such slot."
        if (slot.present == false) return "This slot is empty."
        if (ui.filament.loaded == ref) return "Already loaded."
        return ui.loadProblem(ref) ?: if (ref.isExternal && !slot.isSet) "Set what's on the external spool first." else null
    }

    fun load(ref: SlotRef) = ask(Confirm.Load(ref))

    /** Why [ref]'s tag can't be read again now, or null. */
    fun rereadProblem(ref: SlotRef): String? {
        val slot = ui.filament.slot(ref) ?: return "No such slot."
        if (!FilamentIds.isAms(ref.amsId) || slot.present == false) return "Only an AMS spool has a tag to read."
        return ui.rfidProblem(ref)
    }

    fun reread(ref: SlotRef) {
        actionsState.value.send(FilamentCommand.ReadRfid(printer, ref))
    }

    fun drying(unit: AmsUnit) {
        dryingUnit = unit.id
    }

    private fun ask(what: Confirm) {
        if (FilamentSession.confirmed) go(what) else confirm = what
    }

    private fun go(what: Confirm) {
        open = null
        actionsState.value.send(
            when (what) {
                is Confirm.Load -> FilamentCommand.Load(printer, what.slot)
                Confirm.Unload -> FilamentCommand.Unload(printer)
            },
        )
    }

    @Composable
    fun Host() {
        val ui = current.value
        // A sheet whose slot went away (the AMS was unplugged) simply isn't shown.
        open?.let(ui.filament::slot)?.let { slot -> SpoolSheet(ui, slot) }
        editing?.let { ref ->
            ui.filament.slot(ref)?.let { slot ->
                EditSlotSheet(
                    ui = ui,
                    slot = slot,
                    onSave = { preset, color ->
                        editing = null
                        actionsState.value.send(FilamentCommand.SetSlot(printer, ref, preset.setting(color)))
                    },
                    onDismiss = { editing = null },
                )
            }
        }
        clearing?.let { ref ->
            AppDialog(
                onDismissRequest = { clearing = null },
                title = { Text("Clear ${ui.name(ref)}?") },
                text = {
                    Text(
                        "Its filament settings are wiped. The spool stays.",
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        clearing = null
                        open = null
                        actionsState.value.send(FilamentCommand.ClearSlot(printer, ref))
                    }) { Text("Clear") }
                },
                dismissButton = { TextButton(onClick = { clearing = null }) { Text("Keep it") } },
            )
        }
        weightFor?.let { ref ->
            ui.filament.slot(ref)?.let { slot -> WeightDialog(ui, slot, actions = actionsState.value, onDone = { weightFor = null }) }
        }
        dryingUnit?.let { id ->
            ui.filament.unit(id)?.let { unit -> DryingDialog(ui, unit, actionsState.value, onDone = { dryingUnit = null }) }
        }
        confirm?.let { what -> ConfirmDialog(ui, what, onDismiss = { confirm = null }) }
    }

    @Composable
    private fun ConfirmDialog(ui: FilamentUi, what: Confirm, onDismiss: () -> Unit) {
        val (title, body, action) = when (what) {
            is Confirm.Load -> {
                val spool = ui.filament.slot(what.slot)
                val target = FilamentRules.loadTemperatures(ui.filament, what.slot).second.takeIf { it > 0 }
                Triple(
                    "Load ${ui.name(what.slot)}?",
                    "Heats" + (target?.let { " to $it°" } ?: "") + " and loads " +
                        ui.name(what.slot) + (spool?.displayName()?.let { ", $it" } ?: "") + ". " +
                        (if (ui.filament.unloadFrom != null) "Unloads the nozzle first. " else "") +
                        "About a minute.",
                    "Load",
                )
            }
            Confirm.Unload -> Triple(
                "Unload ${ui.filament.unloadFrom?.let(ui::name).orEmpty()}?".replace(" ?", "?"),
                "Heats, cuts the filament and pulls it back. About a minute.",
                "Unload",
            )
        }
        AppDialog(
            onDismissRequest = onDismiss,
            icon = { Icon(if (what is Confirm.Unload) FilamentIcons.Eject else FilamentIcons.Download, contentDescription = null) },
            title = { Text(title) },
            text = {
                Text(body, modifier = Modifier.verticalScroll(rememberScrollState()))
            },
            confirmButton = {
                TextButton(onClick = {
                    confirm = null
                    FilamentSession.confirmed = true
                    go(what)
                }) { Text(action) }
            },
            dismissButton = { TextButton(onClick = onDismiss) { Text("Not now") } },
        )
    }

    /** A spool's details and what can be done with it. */
    @Composable
    private fun SpoolSheet(ui: FilamentUi, slot: FilamentSlot) {
        val ref = slot.slot
        val color = spoolColor(slot.color)
        val loaded = ui.filament.loaded == ref
        val side = rememberWindowShape().isPhoneOnItsSide
        AppSheet(
            onDismissRequest = { open = null },
            whole = side,
            maxWidth = if (side) 820.dp else androidx.compose.material3.BottomSheetDefaults.SheetMaxWidth,
        ) {
            SheetParts(side, about = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SpoolDrawing(color = color, present = slot.present != false, colors = slot.colors.mapNotNull(::spoolColor), width = 56.dp, height = 72.dp)
                    Spacer(Modifier.width(16.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            when {
                                slot.present == false -> "Empty slot"
                                !slot.isSet -> if (ref.isExternal) "Nothing set" else "Unknown spool"
                                else -> slot.displayName().orEmpty()
                            },
                            style = MaterialTheme.typography.titleLargeEmphasized,
                        )
                        Text(
                            listOfNotNull(ui.name(ref), if (ref.isExternal) "external spool" else FilamentIds.unitName(ref.amsId)).joinToString(" · "),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (slot.isSet) {
                            Text(
                                if (slot.rfid) "Bambu spool, read from its tag" else "Set by hand",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }
                if (slot.isSet) {
                    Column {
                        val grams = ui.amounts.grams(ui.printerId, slot)
                        val net = ui.amounts.netGrams(ui.printerId, slot) ?: slot.weightGrams
                        FactRow("Left", when {
                            slot.remainPercent != null && grams != null -> "${slot.remainPercent} % · about $grams g" + (net?.let { " of $it g" } ?: "")
                            slot.remainPercent != null -> "${slot.remainPercent} %"
                            grams != null -> "about $grams g"
                            else -> "Not measured"
                        })
                        if (!slot.rfid) {
                            FactRow("Spool weight", net?.let { "$it g" } ?: "1000 g", actionLabel = "Change") { weightFor = ref }
                        }
                        if (slot.nozzleMinCelsius != null && slot.nozzleMaxCelsius != null) {
                            FactRow("Nozzle", "${slot.nozzleMinCelsius} to ${slot.nozzleMaxCelsius} °C")
                        }
                        val drying = slot.dryingCelsius?.let { c -> "$c °C" + (slot.dryingHours?.let { h -> " for $h h" } ?: "") }
                            ?: FilamentCatalog.byId(slot.filamentId)?.ams2Pro?.let { a -> a.idleCelsius?.let { "$it °C" + (a.idleHours?.let { h -> " for $h h" } ?: "") } }
                        drying?.let { FactRow("Drying", it) }
                        slot.color?.let { FactRow("Colour", "#" + it.take(6)) }
                    }
                }
            }, todo = {
                // Load, or Unload for the spool in the nozzle: Bambu's rules say when.
                if (loaded) {
                    val problem = ui.unloadProblem()
                    Action(problem) {
                        Button(onClick = { unload() }, enabled = problem == null, modifier = Modifier.fillMaxWidth()) {
                            Icon(FilamentIcons.Eject, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Unload")
                        }
                    }
                } else if (slot.present != false) {
                    val problem = ui.loadProblem(ref) ?: if (ref.isExternal && !slot.isSet) "Set what's on the external spool first." else null
                    Action(problem) {
                        Button(onClick = { ask(Confirm.Load(ref)) }, enabled = problem == null, modifier = Modifier.fillMaxWidth()) {
                            Icon(FilamentIcons.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Load")
                        }
                    }
                }
                val edit = if (slot.rfid) null else ui.editProblem(ref)
                val clear = if (slot.isSet) ui.clearProblem(ref) else null
                val reread = if (FilamentIds.isAms(ref.amsId) && slot.present != false) ui.rfidProblem(ref) else null
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!slot.rfid) {
                        OutlinedButton(onClick = { editing = ref }, enabled = edit == null) {
                            Icon(OrcaIcons.Edit, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(if (slot.isSet) "Edit" else "Set filament")
                        }
                    }
                    if (slot.isSet) {
                        OutlinedButton(onClick = { clearing = ref }, enabled = clear == null) { Text("Clear") }
                    }
                    if (FilamentIds.isAms(ref.amsId) && slot.present != false) {
                        OutlinedButton(
                            onClick = {
                                open = null
                                actionsState.value.send(FilamentCommand.ReadRfid(printer, ref))
                            },
                            enabled = reread == null,
                        ) {
                            Icon(FilamentIcons.Nfc, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Read tag again")
                        }
                    }
                }
                // One reason for the smaller buttons, the first that applies.
                listOfNotNull(edit.takeIf { !slot.rfid }, clear, reread).firstOrNull()?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            })
        }
    }
}

/** A sheet's inside: what it's about, then what can be done; beside each other on a phone on its side. */
@Composable
private fun SheetParts(side: Boolean, about: @Composable ColumnScope.() -> Unit, todo: @Composable ColumnScope.() -> Unit) {
    val edges = Modifier.notesTaps().fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 24.dp, end = 24.dp, bottom = 24.dp)
    if (side) {
        Row(edges, horizontalArrangement = Arrangement.spacedBy(32.dp)) {
            Column(Modifier.weight(1.2f), verticalArrangement = Arrangement.spacedBy(16.dp), content = about)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(16.dp), content = todo)
        }
    } else {
        Column(edges, verticalArrangement = Arrangement.spacedBy(16.dp)) {
            about()
            todo()
        }
    }
}

@Composable
fun rememberFilamentSheets(ui: FilamentUi, actions: FilamentActions): FilamentSheets {
    val current = rememberUpdatedState(ui)
    val actionsState = rememberUpdatedState(actions)
    return remember(ui.printerId) { FilamentSheets(current, actionsState) }
}

/** A button, and under it why it's off. */
@Composable
private fun Action(problem: String?, button: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        button()
        problem?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

@Composable
private fun FactRow(label: String, value: String, actionLabel: String? = null, onAction: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(112.dp))
        Text(value, style = MaterialTheme.typography.bodyLarge.numeric(), modifier = Modifier.weight(1f))
        if (actionLabel != null && onAction != null) TextButton(onClick = onAction) { Text(actionLabel) }
    }
}

/**
 * Setting a third-party spool: every filament Bambu Studio lists, searchable, and a
 * colour from Bambu's palette or any colour by its hex code.
 */
@Composable
private fun EditSlotSheet(ui: FilamentUi, slot: FilamentSlot, onSave: (FilamentPreset, String) -> Unit, onDismiss: () -> Unit) {
    var query by remember { mutableStateOf("") }
    var chosen by remember { mutableStateOf(FilamentCatalog.byId(slot.filamentId)) }
    var color by remember { mutableStateOf(slot.color?.takeIf { spoolColor(it) != null } ?: BAMBU_PALETTE.first()) }
    var custom by remember { mutableStateOf(false) }
    val presets = remember(query) { FilamentCatalog.search(query) }
    val scroll = rememberLazyListState()
    val side = rememberWindowShape().isPhoneOnItsSide
    val title: @Composable () -> Unit = {
        Text(
            if (slot.slot.isExternal) "Set the external spool" else "Set ${ui.name(slot.slot)}",
            style = MaterialTheme.typography.titleLargeEmphasized,
        )
    }
    val search: @Composable () -> Unit = {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            label = { Text("Search filaments") },
            leadingIcon = { Icon(OrcaIcons.Search, contentDescription = null) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
    }
    val list: @Composable (Modifier) -> Unit = { modifier ->
        LazyColumn(modifier, state = scroll, contentPadding = PaddingValues(vertical = 8.dp)) {
            items(presets, key = { it.name }) { preset ->
                val selected = preset == chosen
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(MaterialTheme.shapes.medium)
                        .clickable(role = Role.RadioButton) { chosen = preset }
                        .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(preset.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            "${preset.vendor} · ${preset.type} · ${preset.nozzleMinCelsius} to ${preset.nozzleMaxCelsius} °C",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (selected) Icon(FilamentIcons.Check, contentDescription = "Chosen", tint = MaterialTheme.colorScheme.primary)
                }
            }
            if (presets.isEmpty()) {
                item { Text("Nothing matches.", modifier = Modifier.padding(12.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        }
    }
    val swatch: @Composable (String) -> Unit = { rgba -> Swatch(spoolColor(rgba)!!, selected = rgba == color, label = "#" + rgba.take(6)) { color = rgba } }
    val other: @Composable () -> Unit = {
        val isCustom = color !in BAMBU_PALETTE
        Box(
            Modifier
                .size(36.dp)
                .clip(CircleShape)
                .background(if (isCustom) spoolColor(color) ?: Color.Transparent else MaterialTheme.colorScheme.surfaceContainerHighest)
                .border(if (isCustom) 3.dp else 1.dp, if (isCustom) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline, CircleShape)
                .clickable(role = Role.Button) { custom = true }
                .semantics { contentDescription = "Custom colour" },
            contentAlignment = Alignment.Center,
        ) { if (!isCustom) Icon(OrcaIcons.Add, contentDescription = null, modifier = Modifier.size(18.dp)) }
    }
    val done: @Composable () -> Unit = {
        val preset = chosen
        Button(
            onClick = { if (preset != null) onSave(preset, color) },
            enabled = preset != null,
            modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp),
        ) { Text(preset?.let { "Set to ${it.name}" } ?: "Pick a filament", maxLines = 1, overflow = TextOverflow.Ellipsis) }
    }
    AppSheet(
        onDismissRequest = onDismiss,
        whole = true,
        maxWidth = if (side) 820.dp else androidx.compose.material3.BottomSheetDefaults.SheetMaxWidth,
    ) {
        if (side) {
            // On its side the list gets the whole height, and every colour is in view beside it.
            Row(Modifier.notesTaps().fillMaxWidth().fillMaxHeight(0.96f).padding(horizontal = 24.dp), horizontalArrangement = Arrangement.spacedBy(28.dp)) {
                // The keyboard leaves one line of it: what's found goes beside the search then, in place of the colours.
                val typing = WindowInsets.ime.getBottom(LocalDensity.current) > 0
                Column(Modifier.weight(1.15f)) {
                    search()
                    if (!typing) list(Modifier.weight(1f))
                }
                if (typing) list(Modifier.weight(1f)) else Column(Modifier.weight(1f)) {
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        title()
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            BAMBU_PALETTE.forEach { swatch(it) }
                            other()
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    done()
                }
            }
        } else {
            Column(Modifier.notesTaps().fillMaxWidth().fillMaxHeight(0.92f).padding(horizontal = 24.dp)) {
                title()
                Spacer(Modifier.height(12.dp))
                search()
                list(Modifier.weight(1f))
                HorizontalDivider()
                Spacer(Modifier.height(10.dp))
                Text("Colour", style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(8.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(BAMBU_PALETTE) { swatch(it) }
                    item { other() }
                }
                Spacer(Modifier.height(12.dp))
                done()
            }
        }
    }
    if (custom) CustomColorDialog(color, onPick = { color = it; custom = false }, onDismiss = { custom = false })
}

@Composable
internal fun Swatch(fill: Color, selected: Boolean, label: String, onClick: () -> Unit) {
    Box(
        Modifier
            .size(36.dp)
            .clip(CircleShape)
            .background(fill)
            .border(if (selected) 3.dp else 1.dp, if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant, CircleShape)
            .clickable(role = Role.RadioButton, onClick = onClick)
            .semantics { contentDescription = label + if (selected) ", chosen" else "" },
    )
}

/** Any colour: its hex code, or red, green and blue. */
@Composable
internal fun CustomColorDialog(start: String, onPick: (String) -> Unit, onDismiss: () -> Unit) {
    val initial = spoolColor(start) ?: Color.White
    var red by remember { mutableFloatStateOf(initial.red) }
    var green by remember { mutableFloatStateOf(initial.green) }
    var blue by remember { mutableFloatStateOf(initial.blue) }
    var hex by remember { mutableStateOf(start.take(6)) }
    val picked = Color(red, green, blue)
    fun fromHex(text: String) {
        hex = text.uppercase().filter { it in "0123456789ABCDEF" }.take(6)
        if (hex.length == 6) spoolColor(hex + "FF")?.let { red = it.red; green = it.green; blue = it.blue }
    }
    val short = rememberWindowShape().isShort
    val code: @Composable () -> Unit = {
        Box(Modifier.fillMaxWidth().height(if (short) 72.dp else 40.dp).clip(MaterialTheme.shapes.medium).background(picked))
        OutlinedTextField(
            value = hex,
            onValueChange = ::fromHex,
            label = { Text("Hex code") },
            prefix = { Text("#") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
            modifier = Modifier.fillMaxWidth(),
        )
    }
    val sliders: @Composable () -> Unit = {
                listOf("Red" to red, "Green" to green, "Blue" to blue).forEach { (name, value) ->
                    Text("$name ${Math.round(value * 255)}", style = MaterialTheme.typography.labelMedium.numeric())
                    Slider(value = value, onValueChange = { v ->
                        when (name) {
                            "Red" -> red = v
                            "Green" -> green = v
                            else -> blue = v
                        }
                        hex = Color(if (name == "Red") v else red, if (name == "Green") v else green, if (name == "Blue") v else blue).toRgba().take(6)
                    })
                }
    }
    AppDialog(
        onDismissRequest = onDismiss,
        wide = true,
        title = { Text("Custom colour") },
        text = {
            // On its side the sliders go beside the colour: under it, green and blue were squashed into each other.
            if (short) {
                Row(Modifier.verticalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(24.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(0.7f), verticalArrangement = Arrangement.spacedBy(8.dp)) { code() }
                    Column(Modifier.weight(1f)) { sliders() }
                }
            } else {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) { code(); sliders() }
            }
        },
        confirmButton = { TextButton(onClick = { onPick(picked.toRgba()) }) { Text("Use it") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** A third-party spool's net weight, for the grams estimate (1000 g until set). */
@Composable
private fun WeightDialog(ui: FilamentUi, slot: FilamentSlot, actions: FilamentActions, onDone: () -> Unit) {
    var text by remember { mutableStateOf((ui.amounts.netGrams(ui.printerId, slot) ?: 1000).toString()) }
    val grams = text.toIntOrNull()?.takeIf { it in 50..10_000 }
    AppDialog(
        onDismissRequest = onDone,
        title = { Text("Spool weight") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Filament on a full spool, without the spool.")
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it.filter(Char::isDigit).take(5) },
                    suffix = { Text("g") },
                    singleLine = true,
                    isError = grams == null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = {
                grams?.let { actions.setNetGrams(slot, it) }
                onDone()
            }, enabled = grams != null) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDone) { Text("Cancel") } },
    )
}

/**
 * Drying an AMS 2 Pro or AMS HT: prefilled from the spools' own advice, the lowest when
 * types differ; temperature and hours adjustable within what the unit can do.
 */
@Composable
private fun DryingDialog(ui: FilamentUi, unit: AmsUnit, actions: FilamentActions, onDone: () -> Unit) {
    val printer = PrinterId(ui.printerId)
    val name = FilamentIds.unitName(unit.id)
    if (unit.isDrying) {
        AppDialog(
            onDismissRequest = onDone,
            icon = { Icon(FilamentIcons.Sun, contentDescription = null) },
            title = { Text("$name is drying") },
            text = {
                Text(
                    listOfNotNull(unit.dryingCelsius?.let { "At $it °C" }, unit.dryingMinutesLeft?.let { "${hoursAndMinutes(it)} left" })
                        .joinToString(", ") + ".",
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        actions.send(FilamentCommand.StopDrying(printer, unit.id))
                        onDone()
                    },
                    enabled = ui.canControl,
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) { Text("Stop drying") }
            },
            dismissButton = { TextButton(onClick = onDone) { Text("Keep drying") } },
        )
        return
    }
    val range = unit.dryingRange ?: return
    val printing = ui.state == PrinterState.PRINTING || ui.state == PrinterState.PREPARING || ui.state == PrinterState.PAUSED
    val advice = remember(unit, printing) { DryingAdviser.suggest(unit, printing) }
    var celsius by remember { mutableFloatStateOf((advice?.celsius ?: range.first).toFloat()) }
    var hours by remember { mutableFloatStateOf((advice?.hours ?: 8).toFloat()) }
    val problem = (if (ui.canControl) null else "${ui.printerName} isn't taking commands right now.")
        ?: (if (ui.busy) "Waiting for ${ui.printerName} to answer the last command." else null)
        ?: FilamentRules.dryingProblem(ui.filament, unit.id, Math.round(celsius), Math.round(hours))
    val short = rememberWindowShape().isShort
    AppDialog(
        onDismissRequest = onDone,
        wide = short,
        icon = if (short) null else ({ Icon(FilamentIcons.Sun, contentDescription = null) }),
        title = { Text("Dry $name") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    (advice?.filamentType?.takeIf { it.isNotEmpty() }?.let { "From the $it spools' own advice." } ?: "No spool is set in it yet.") +
                        if (printing) " Cooler during a print." else "",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(Modifier.height(4.dp))
                val heat: @Composable () -> Unit = {
                    Text("${Math.round(celsius)} °C", style = MaterialTheme.typography.titleMedium.numeric())
                    Slider(
                        value = celsius,
                        onValueChange = { celsius = it },
                        valueRange = range.first.toFloat()..range.last.toFloat(),
                        steps = (range.last - range.first - 1).coerceAtLeast(0),
                    )
                }
                val time: @Composable () -> Unit = {
                    Text("${Math.round(hours)} h", style = MaterialTheme.typography.titleMedium.numeric())
                    Slider(value = hours, onValueChange = { hours = it }, valueRange = 1f..24f, steps = 22)
                }
                // Side by side on a phone on its side, where the second fell off the bottom.
                if (short) {
                    Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                        Column(Modifier.weight(1f)) { heat() }
                        Column(Modifier.weight(1f)) { time() }
                    }
                } else {
                    heat()
                    time()
                }
                // A mix of filaments warns; red once the heat can soften one of them.
                DryingAdviser.mixedWarning(unit, printing, Math.round(celsius))?.let { warning ->
                    Text(
                        warning.text,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (warning.serious) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.tertiary,
                    )
                }
                problem?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    actions.send(
                        FilamentCommand.StartDrying(
                            printer,
                            unit.id,
                            Math.round(celsius),
                            Math.round(hours),
                            advice?.filamentType.orEmpty(),
                            advice?.coolingCelsius ?: 50,
                        ),
                    )
                    onDone()
                },
                enabled = problem == null,
            ) { Text("Start drying") }
        },
        dismissButton = { TextButton(onClick = onDone) { Text("Cancel") } },
    )
}
