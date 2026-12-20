@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package dev.skye.orcahandy.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.skye.orcahandy.app.filament.SpoolAmounts
import dev.skye.orcahandy.app.ui.theme.numeric
import dev.skye.orcahandy.core.AmsUnit
import dev.skye.orcahandy.core.FilamentCommand
import dev.skye.orcahandy.core.FilamentIds
import dev.skye.orcahandy.core.FilamentRules
import dev.skye.orcahandy.core.FilamentSlot
import dev.skye.orcahandy.core.FilamentStatus
import dev.skye.orcahandy.core.FilamentStep
import dev.skye.orcahandy.core.PrinterState
import dev.skye.orcahandy.core.SlotRef

/** What the AMS card and the Filament page show for one printer. */
data class FilamentUi(
    val printerId: String,
    val printerName: String,
    val state: PrinterState,
    val filament: FilamentStatus,
    val amounts: SpoolAmounts,
    /** Online and taking commands; otherwise everything is shown and nothing can be pressed. */
    val canControl: Boolean,
    /** A command to this printer is still waiting for its answer: no second load or unload meanwhile. */
    val busy: Boolean = false,
    /** The AMS as the printer's screen draws it; false: a tile per spool, like Bambu Handy (Settings, Appearance). */
    val likeScreen: Boolean = true,
) {
    val twoExternal: Boolean get() = filament.external.size > 1

    fun name(slot: SlotRef): String = FilamentIds.slotName(slot, twoExternal)

    /** Why a button is off: Bambu's own rule, or that the printer can't take commands now. */
    fun loadProblem(slot: SlotRef): String? = offline() ?: FilamentRules.loadProblem(state, filament, slot)
    fun unloadProblem(): String? = offline() ?: FilamentRules.unloadProblem(state, filament)
    fun editProblem(slot: SlotRef): String? = offline() ?: FilamentRules.editProblem(state, filament, slot)
    fun clearProblem(slot: SlotRef): String? = offline() ?: FilamentRules.clearProblem(state, filament, slot)
    fun rfidProblem(slot: SlotRef): String? = offline() ?: FilamentRules.rfidProblem(state, filament, slot)

    private fun offline(): String? = when {
        !canControl -> "$printerName isn't taking commands right now."
        busy -> "Waiting for $printerName to answer the last command."
        else -> null
    }
}

/** The filament actions of the printer page and the Filament page. */
interface FilamentActions {
    fun send(command: FilamentCommand)

    /** The net weight of a third-party spool, for OrcaHandy's grams estimate. */
    fun setNetGrams(slot: FilamentSlot, grams: Int)
}

/** Load and unload ask the first time in each run of the app (issue #10). */
internal object FilamentSession {
    var confirmed by mutableStateOf(false)
}

/** "PLA Basic" from the tag, else the name in Bambu Studio's list ("Generic PETG"), else the material. */
fun FilamentSlot.displayName(): String? = name ?: dev.skye.orcahandy.core.FilamentCatalog.byId(filamentId)?.name ?: type

/** "Heating the nozzle", for a load or unload's step. */
fun FilamentStep.words(): String = when (this) {
    FilamentStep.WORKING -> "Working on it"
    FilamentStep.HEATING -> "Heating the nozzle"
    FilamentStep.CUTTING -> "Cutting the filament"
    FilamentStep.PULLING_BACK -> "Pulling the old filament back"
    FilamentStep.PUSHING -> "Pushing the new filament"
    FilamentStep.PURGING -> "Purging the old colour"
    FilamentStep.CHECKING -> "Checking it came through"
    FilamentStep.COOLING -> "Cooling the filament"
}

/** What a filament action did, for the note after the printer took it. */
fun filamentSuccessText(command: FilamentCommand): String = when (command) {
    is FilamentCommand.Load -> "Loading ${FilamentIds.slotName(command.slot)}"
    is FilamentCommand.Unload -> "Unloading"
    is FilamentCommand.SetSlot -> "${FilamentIds.slotName(command.slot)} set to ${command.setting.type}"
    is FilamentCommand.ClearSlot -> "${FilamentIds.slotName(command.slot)} cleared"
    is FilamentCommand.ReadRfid -> "Reading ${FilamentIds.slotName(command.slot)}'s tag"
    is FilamentCommand.StartDrying -> "Drying at ${command.celsius}° for ${command.hours} h"
    is FilamentCommand.StopDrying -> "Drying stopped"
    is FilamentCommand.SetOption -> "AMS setting changed"
}

/**
 * The printer page's AMS card, right under the status card: a chip per AMS and one for
 * the external spool, the unit's readings, its spools A1 to A4 left to right like the real AMS, and
 * the load in progress. Tapping a spool opens its sheet; More opens the Filament page.
 */
@Composable
fun FilamentCard(ui: FilamentUi, actions: FilamentActions, onMore: () -> Unit, modifier: Modifier = Modifier) {
    val units = ui.filament.units
    // The unit shown: an AMS id, or EXTERNAL_MAIN for the external spool. The loaded one's unit first.
    var shown by rememberSaveable(ui.printerId) {
        mutableStateOf(ui.filament.loaded?.amsId?.takeIf { id -> units.any { it.id == id } } ?: units.firstOrNull()?.id ?: FilamentIds.EXTERNAL_MAIN)
    }
    val sheets = rememberFilamentSheets(ui, actions)
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            Modifier.fillMaxWidth().padding(start = 4.dp).semantics(mergeDescendants = true) { heading() },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Filament", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f))
            TextButton(onClick = onMore) {
                Text("More")
                Icon(OrcaIcons.ChevronRight, contentDescription = null, modifier = Modifier.size(18.dp))
            }
        }
        Card(
            shape = MaterialTheme.shapes.extraLarge,
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        ) {
            if (ui.likeScreen) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    // Several AMS: a chip each (the external spool is always in the drawing, as on the printer).
                    if (units.size > 1) {
                        UnitChips(ui, selected = shown, onSelect = { shown = it }, withExternal = false)
                    }
                    // Drawn as the printer's own screen draws it; a spool's menu beside it on a tap.
                    AmsSceneWithMenu(ui, units.firstOrNull { it.id == shown } ?: units.firstOrNull(), sheets)
                    ChangeAndUnload(ui, onUnload = sheets::unload)
                }
            } else {
                // The tiles, like Bambu Handy (the older look): a chip per AMS and one for the external spool.
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    if (units.isNotEmpty() || ui.filament.external.isNotEmpty()) {
                        UnitChips(ui, selected = shown, onSelect = { shown = it })
                    }
                    val unit = units.firstOrNull { it.id == shown }
                    if (unit != null) {
                        UnitHeader(unit, onDry = { sheets.drying(unit) })
                        SpoolRow(ui, unit.slots, onOpen = sheets::spool)
                    } else {
                        Text("External spool", style = MaterialTheme.typography.titleMedium)
                        SpoolRow(ui, ui.filament.external, onOpen = sheets::spool, columns = maxOf(4, ui.filament.external.size))
                    }
                    ChangeAndUnload(ui, onUnload = sheets::unload)
                }
            }
        }
    }
    sheets.Host()
}

/** One chip per AMS (a small drawing of it), then EXT; the shown one outlined. */
@Composable
internal fun UnitChips(ui: FilamentUi, selected: Int, onSelect: (Int) -> Unit, withExternal: Boolean = true) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ui.filament.units.forEach { unit ->
            Chip(selected = selected == unit.id, label = FilamentIds.unitName(unit.id), onClick = { onSelect(unit.id) }) {
                AmsThumbnail(unit.slots)
            }
        }
        if (withExternal && ui.filament.external.isNotEmpty()) {
            Chip(selected = ui.filament.units.none { it.id == selected }, label = "External spool", onClick = { onSelect(FilamentIds.EXTERNAL_MAIN) }) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(FilamentIcons.Spool, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text("EXT", style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
}

@Composable
private fun Chip(selected: Boolean, label: String, onClick: () -> Unit, content: @Composable () -> Unit) {
    val edge = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
    Box(
        Modifier
            .size(width = 60.dp, height = 48.dp)
            .clip(RoundedCornerShape(12.dp))
            .border(BorderStroke(if (selected) 2.dp else 1.dp, edge), RoundedCornerShape(12.dp))
            .clickable(role = Role.Tab, onClick = onClick)
            .semantics { contentDescription = label + if (selected) ", shown" else "" },
        contentAlignment = Alignment.Center,
    ) { content() }
}

/** "AMS A" and its readings: humidity, temperature, drying time left. Tapping the pill opens drying ([onDry] null: none here). */
@Composable
fun UnitHeader(unit: AmsUnit, onDry: (() -> Unit)?) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(FilamentIds.unitName(unit.id), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
        val readings = buildList {
            (unit.humidityPercent?.let { "$it %" } ?: unit.humidityLevel?.let { "$it of 5" })?.let { add(FilamentIcons.WaterDrop to it) }
            unit.temperatureCelsius?.let { add(FilamentIcons.Thermometer to "${Math.round(it)}°") }
            if (unit.isDrying) add(FilamentIcons.Sun to hoursAndMinutes(unit.dryingMinutesLeft ?: 0))
        }
        if (readings.isNotEmpty() || unit.dryingRange != null) {
            Surface(
                onClick = { onDry?.invoke() },
                enabled = unit.dryingRange != null && onDry != null,
                shape = RoundedCornerShape(50),
                color = MaterialTheme.colorScheme.surfaceContainerHighest,
            ) {
                Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    readings.forEachIndexed { index, (icon, text) ->
                        if (index > 0) Spacer(Modifier.width(10.dp))
                        Icon(
                            icon,
                            contentDescription = null,
                            tint = if (icon == FilamentIcons.WaterDrop) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(text, style = MaterialTheme.typography.labelLarge.numeric())
                    }
                    if (unit.dryingRange != null && !unit.isDrying && onDry != null) {
                        if (readings.isNotEmpty()) Spacer(Modifier.width(10.dp))
                        Icon(FilamentIcons.Sun, contentDescription = "Drying", tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(16.dp))
                    }
                }
            }
        }
    }
}

/**
 * Spools side by side, left to right as on the real AMS: the type and a remaining bar above each,
 * the drawing with its slot name, then "21 %" and the grams estimate under it. [picking] (the print
 * setup): a tap picks the spool, and the picked one ([chosen]) is lit, with a tick.
 */
@Composable
fun SpoolRow(ui: FilamentUi, slots: List<FilamentSlot>, onOpen: (SlotRef) -> Unit, columns: Int = 4, picking: Boolean = false, chosen: SlotRef? = null) {
    Row(Modifier.fillMaxWidth()) {
        slots.forEach { slot ->
            SpoolColumn(ui, slot, onOpen = { onOpen(slot.slot) }, modifier = Modifier.weight(1f), picking = picking, chosen = picking && slot.slot == chosen)
        }
        repeat((columns - slots.size).coerceAtLeast(0)) { Spacer(Modifier.weight(1f)) }
    }
}

@Composable
private fun SpoolColumn(ui: FilamentUi, slot: FilamentSlot, onOpen: () -> Unit, modifier: Modifier = Modifier, picking: Boolean = false, chosen: Boolean = false) {
    val color = spoolColor(slot.color)
    val loaded = ui.filament.loaded == slot.slot
    val loading = ui.filament.change?.target == slot.slot
    val name = ui.name(slot.slot)
    val grams = ui.amounts.grams(ui.printerId, slot)
    val described = buildString {
        append(name)
        append(", ")
        append(if (slot.present == false) "empty" else slot.displayName() ?: "not set")
        slot.remainPercent?.let { append(", $it % left") }
        if (loaded) append(", loaded")
    }
    Column(
        modifier
            .clip(RoundedCornerShape(16.dp))
            .then(if (chosen) Modifier.background(MaterialTheme.colorScheme.secondaryContainer) else Modifier)
            .clickable(role = if (picking) Role.RadioButton else Role.Button, onClick = onOpen)
            .semantics(mergeDescendants = true) {
                contentDescription = described
                if (picking) selected = chosen
            }
            .padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            if (slot.present == false) "Empty" else slot.type ?: "?",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(4.dp))
        RemainBar(slot.remainPercent, color)
        Spacer(Modifier.height(8.dp))
        Box(
            Modifier
                .clip(RoundedCornerShape(14.dp))
                .then(
                    if (loaded || loading) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(14.dp)) else Modifier,
                )
                .padding(4.dp),
        ) {
            // An empty AMS slot is drawn dashed; a spool the AMS can't name, and an unset external spool, grey.
            SpoolDrawing(
                color = color,
                present = slot.present != false,
                colors = slot.colors.mapNotNull(::spoolColor),
            ) {
                SpoolLabel(
                    name, color,
                    icon = when {
                        // Picking for a print, a tap picks it: no "details" eye, a tick on the picked one.
                        picking -> FilamentIcons.Check.takeIf { chosen }
                        !slot.isSet && slot.slot.isExternal -> OrcaIcons.Edit
                        else -> FilamentIcons.Eye
                    },
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            when {
                // The spool in use keeps its number too (it was "In use" alone).
                loaded -> "In use" + (slot.remainPercent?.let { " · $it %" } ?: "")
                loading -> "Loading…"
                else -> slot.remainPercent?.let { "$it %" } ?: " "
            },
            style = MaterialTheme.typography.labelMedium.numeric(),
            color = if (loaded || loading) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            grams?.let { "$it g" } ?: " ",
            style = MaterialTheme.typography.labelSmall.numeric(),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

/** A load or unload in progress, in the printer's own steps; otherwise what is in the nozzle and Unload. */
@Composable
fun ChangeAndUnload(ui: FilamentUi, onUnload: () -> Unit) {
    val change = ui.filament.change
    if (change != null) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            LoadingIndicator(Modifier.size(32.dp))
            Spacer(Modifier.width(10.dp))
            Column {
                Text(
                    if (change.loading) "Loading ${change.target?.let(ui::name).orEmpty()}".trim() else "Unloading",
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(change.step.words(), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        return
    }
    val from = ui.filament.unloadFrom ?: return
    val spool = ui.filament.slot(from)
    val problem = ui.unloadProblem()
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .size(12.dp)
                .clip(CircleShape)
                .then(spoolColor(spool?.color)?.let { Modifier.border(6.dp, it, CircleShape) } ?: Modifier.border(1.dp, MaterialTheme.colorScheme.outline, CircleShape)),
        )
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                "In the nozzle: ${ui.name(from)}" + spool?.displayName()?.let { ", $it" }.orEmpty(),
                style = MaterialTheme.typography.bodyMedium,
            )
            problem?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        FilledTonalButton(onClick = onUnload, enabled = problem == null) {
            Icon(FilamentIcons.Eject, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text("Unload")
        }
    }
}

/** "2 h 10 min", "45 min". */
fun hoursAndMinutes(minutes: Int): String {
    val h = minutes / 60
    val m = minutes % 60
    return when {
        h == 0 -> "$m min"
        m == 0 -> "$h h"
        else -> "$h h $m min"
    }
}
