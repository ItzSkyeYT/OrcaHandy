@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package dev.skye.orcahandy.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.skye.orcahandy.app.slicer.AmsChoice
import dev.skye.orcahandy.app.slicer.FilamentChoice
import dev.skye.orcahandy.app.slicer.SliceJob
import dev.skye.orcahandy.app.slicer.SliceRecord
import dev.skye.orcahandy.app.slicer.SlicerModel
import dev.skye.orcahandy.app.slicer.SlicerState
import dev.skye.orcahandy.app.slicer.autoSupportType
import dev.skye.orcahandy.core.slicer.SlicerProfiles
import kotlinx.coroutines.delay
import java.util.Locale
import kotlin.math.roundToInt

data class SlicerActions(
    val onOpenModel: () -> Unit,
    val onSelectRecent: (SlicerModel) -> Unit,
    val onCloseModel: () -> Unit,
    val onProcess: (String) -> Unit,
    val onFilament: (FilamentChoice) -> Unit,
    val onBed: (String) -> Unit,
    val onSet: (String, String) -> Unit,
    val onReset: () -> Unit,
    val onSlice: () -> Unit,
    val onSliceAll: () -> Unit,
    val onCancel: () -> Unit,
    val onSave: (SliceRecord) -> Unit,
    val onShare: (SliceRecord) -> Unit,
    val onDismissResult: () -> Unit,
    /** The print setup for a fresh slice, as Files' "Set up a print…"; null: none. */
    val onPrint: ((SliceRecord) -> Unit)? = null,
)

/**
 * Where a setting is read and written: the whole plate (the presets and their changes) or one object
 * (Orca's object settings), whose own values sit on top of the plate's.
 */
class SettingSource(
    val label: String?,
    val value: (String) -> String,
    val isChanged: (String) -> Boolean,
    val set: (String, String) -> Unit,
    /** The value a changed setting goes back to: its preset's for the plate, the plate's for one object. */
    val original: (String) -> String? = { null },
    /** Puts one changed setting back to [original] (Orca's orange undo arrow). */
    val reset: (String) -> Unit = {},
    /** The setting is as the file's designer changed it: "by the designer" under it. */
    val byDesigner: (String) -> Boolean = { false },
)

fun plateSettings(state: SlicerState, onSet: (String, String) -> Unit, onReset: (String) -> Unit = {}) =
    SettingSource(null, state::value, { it in state.overrides }, onSet, { state.defaults[it] }, onReset, state::byDesigner)

/**
 * The Slicer tab's settings, in its sheet (portrait) or side panel (landscape): printer and plate,
 * filament, the Simple view's groups, recent models. [src] says whether it edits the plate or one object.
 */
@Composable
fun SlicerSettingsList(
    state: SlicerState,
    src: SettingSource,
    ams: List<AmsChoice>,
    printerLabel: String,
    hasObjects: Boolean,
    actions: SlicerActions,
    modifier: Modifier = Modifier,
    top: @Composable () -> Unit = {},
    extra: LazyListScope.() -> Unit = {},
    /** Where the list is scrolled to; the look tests start it further down. */
    list: LazyListState = rememberLazyListState(),
) {
    var dialog by rememberSaveable { mutableStateOf<String?>(null) }
    LazyColumn(
        modifier = modifier,
        state = list,
        // No top padding: the top slot's spacing gives the first header the same 4 dp as before.
        contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        // Every row has a key, so a row that comes or goes above the view doesn't move what you're
        // looking at. What comes and goes at the top (the slice's result, which any changed setting
        // drops) shares one slot that is always there (so turning on supports doesn't scroll the view).
        item(key = "top") {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (state.engine == null) {
                    Banner(
                        BannerKind.ERROR, OrcaIcons.Warning, "No slicing engine in this build",
                        "Needs a build with the slicer bundle.",
                    )
                }
                state.problem?.let { problem -> Banner(BannerKind.ERROR, OrcaIcons.Warning, "The slicer couldn't start", problem) }
                top()
                if (!hasObjects) EmptySlicer(actions.onOpenModel)
            }
        }
        if (src.label == null) {
            item(key = "printer-header") { SettingsHeader("Printer") }
            item(key = "printer") {
                SettingsGroup {
                    SettingsRow(OrcaIcons.Printer, printerLabel)
                    SettingsRow(OrcaIcons.HeatedBed, "Build plate", state.bedType, onClick = { dialog = "bed" })
                }
            }
            item(key = "filament-header") { SettingsHeader("Filament") }
            item(key = "filament") { FilamentRow(state, onClick = { dialog = "filament" }) }
            // Everything the designer changed, also what the Simple view doesn't show, while it's still theirs.
            val designer = state.designer.filterKeys(state::byDesigner)
            if (designer.isNotEmpty()) {
                item(key = "designer-header") { SettingsHeader("The designer's settings") }
                item(key = "designer") { DesignerSummary(designer, SlicerProfiles.shortName(state.processName)) }
            }
        }
        extra()
        item(key = "quality-header") { SettingsHeader(src.label?.let { "Quality for $it" } ?: "Quality") }
        item(key = "quality") { QualitySettings(state, src, showPreset = src.label == null, onDialog = { dialog = it }) }
        item(key = "strength-header") { SettingsHeader("Strength") }
        item(key = "strength") { StrengthSettings(src, onDialog = { dialog = it }) }
        item(key = "support-header") { SettingsHeader("Support and adhesion") }
        item(key = "support") { SupportSettings(src, onDialog = { dialog = it }) }
        if (src.label == null) {
            // OrcaSlicer's print_sequence (printing one object at a time); a plate's, not an object's.
            item(key = "order-header") { SettingsHeader("Print order") }
            item(key = "order") { OrderSettings(src) }
        }
        if (src.label == null) {
            if (state.overrides.isNotEmpty()) {
                item(key = "reset") {
                    TextButton(onClick = actions.onReset, modifier = Modifier.padding(horizontal = 8.dp)) {
                        Text("Back to the preset's values (${state.overrides.size} changed)")
                    }
                }
            }
            // No "Recent models" list here any more; the
            // models are still kept (the plate's objects point at their files).
        }
    }
    val machine = state.machine
    when (dialog) {
        "bed" -> ChoiceDialog(
            title = "Build plate",
            choices = BED_TYPES.map { it to it },
            selected = state.bedType,
            onSelect = { actions.onBed(it); dialog = null },
            onDismiss = { dialog = null },
        )
        "process" -> if (machine != null) ChoiceDialog(
            title = "Quality preset",
            choices = machine.processes.map { it.name to SlicerProfiles.shortName(it.name) },
            selected = state.processName,
            onSelect = { actions.onProcess(it); dialog = null },
            onDismiss = { dialog = null },
        )
        "layer" -> ChoiceDialog(
            title = "Layer height",
            choices = LAYER_HEIGHTS.map { it to "$it mm" },
            selected = src.value("layer_height").toDoubleOrNull()?.let { v -> LAYER_HEIGHTS.minByOrNull { kotlin.math.abs(it.toDouble() - v) } } ?: "0.2",
            onSelect = { src.set("layer_height", it); dialog = null },
            onDismiss = { dialog = null },
        )
        "pattern" -> ChoiceDialog(
            title = "Infill pattern",
            choices = INFILL_PATTERNS,
            selected = src.value("sparse_infill_pattern"),
            onSelect = { src.set("sparse_infill_pattern", it); dialog = null },
            onDismiss = { dialog = null },
            firstShown = 8,
            moreLabel = "More patterns",
            picture = { InfillPicture(it) },
        )
        "support_type" -> ChoiceDialog(
            title = "Support type",
            choices = SUPPORT_TYPES,
            selected = autoSupportType(src.value("support_type")),
            onSelect = { src.set("support_type", it); dialog = null },
            onDismiss = { dialog = null },
        )
        "brim" -> ChoiceDialog(
            title = "Brim",
            choices = BRIM_TYPES,
            selected = src.value("brim_type"),
            onSelect = { src.set("brim_type", it); dialog = null },
            onDismiss = { dialog = null },
        )
        "filament" -> if (machine != null) FilamentDialog(
            state = state,
            ams = ams,
            onPick = { actions.onFilament(it); dialog = null },
            onDismiss = { dialog = null },
        )
    }
}

@Composable
private fun EmptySlicer(onOpen: () -> Unit) {
    Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerLow) {
            Column(
                Modifier.fillMaxWidth().padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(OrcaIcons.Layers, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(48.dp))
                Text("Slice a model on your phone", style = MaterialTheme.typography.titleLarge)
                Text(
                    "OrcaSlicer's engine, offline. Open an STL, OBJ or 3MF.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Button(onClick = onOpen) { Text("Open a model") }
            }
        }
    }
}

@Composable
private fun FilamentRow(state: SlicerState, onClick: () -> Unit) {
    val choice = state.filament
    SettingsGroup {
        ListItem(
            headlineContent = { Text(choice?.let { SlicerProfiles.shortName(it.preset) } ?: "Pick a filament") },
            supportingContent = {
                Text(
                    when {
                        choice?.slot != null -> "From the AMS, slot ${choice.slot}"
                        choice != null -> "Picked from the presets"
                        else -> ""
                    },
                )
            },
            leadingContent = { ColourDot(choice?.colour) },
            trailingContent = { Icon(OrcaIcons.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.outline) },
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            modifier = Modifier.clickable(onClick = onClick),
        )
    }
}

@Composable
private fun FilamentDialog(state: SlicerState, ams: List<AmsChoice>, onPick: (FilamentChoice) -> Unit, onDismiss: () -> Unit) {
    val machine = state.machine ?: return
    AppDialog(
        onDismissRequest = onDismiss,
        title = { Text("Filament") },
        text = {
            LazyColumn(Modifier.heightIn(max = 480.dp)) {
                if (ams.isNotEmpty()) {
                    item { Text("In ${ams.first().printerName}'s AMS", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary) }
                    items(ams) { slot ->
                        PickRow(
                            title = "${slot.slot} · ${slot.label}",
                            summary = SlicerProfiles.shortName(slot.preset) + if (slot.loaded) " · loaded now" else "",
                            colour = slot.colour,
                            selected = state.filament?.slot == slot.slot,
                            onClick = { onPick(FilamentChoice(slot.preset, slot.colour, slot.slot)) },
                        )
                    }
                    item { HorizontalDivider(Modifier.padding(vertical = 8.dp)) }
                }
                item { Text("All filaments for the P2S", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary) }
                items(machine.filaments) { preset ->
                    PickRow(
                        title = SlicerProfiles.shortName(preset.name),
                        summary = listOf(preset.vendor, preset.type).filter { it.isNotEmpty() }.joinToString(" · "),
                        colour = preset.colour.takeIf { it.isNotEmpty() },
                        selected = state.filament?.slot == null && state.filament?.preset == preset.name,
                        onClick = { onPick(FilamentChoice(preset.name, preset.colour.takeIf { it.isNotEmpty() }, null)) },
                    )
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun PickRow(title: String, summary: String, colour: String?, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent, MaterialTheme.shapes.medium)
            .padding(vertical = 8.dp, horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ColourDot(colour, size = 24)
        Column(Modifier.padding(start = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (summary.isNotEmpty()) Text(summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun QualitySettings(state: SlicerState, src: SettingSource, showPreset: Boolean, onDialog: (String) -> Unit) {
    SettingsGroup {
        if (showPreset) SettingsRow(OrcaIcons.Tune, "Quality preset", SlicerProfiles.shortName(state.processName), onClick = { onDialog("process") })
        SettingRow(OrcaIcons.Layers, "Layer height", "layer_height", src, show = { "$it mm" }, onClick = { onDialog("layer") })
    }
}

@Composable
private fun StrengthSettings(src: SettingSource, onDialog: (String) -> Unit) {
    SettingsGroup {
        val density = src.value("sparse_infill_density").removeSuffix("%").toFloatOrNull() ?: 15f
        var slider by remember(density) { mutableFloatStateOf(density) }
        ListItem(
            headlineContent = { SettingTitle("Infill density: ${slider.roundToInt()}%", "sparse_infill_density", src) },
            supportingContent = {
                Column {
                    Slider(
                        value = slider,
                        onValueChange = { slider = (it / 5f).roundToInt() * 5f },
                        onValueChangeFinished = { src.set("sparse_infill_density", "${slider.roundToInt()}%") },
                        valueRange = 0f..100f,
                        steps = 19,
                    )
                    ByDesigner("sparse_infill_density", src)
                }
            },
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        )
        SettingRow(
            OrcaIcons.GridView, "Infill pattern", "sparse_infill_pattern", src,
            show = { v -> INFILL_PATTERNS.firstOrNull { it.first == v }?.second ?: v },
            onClick = { onDialog("pattern") },
        )
        Stepper("Walls", "wall_loops", src, 1..20)
        Stepper("Top shell layers", "top_shell_layers", src, 0..30)
        Stepper("Bottom shell layers", "bottom_shell_layers", src, 0..30)
    }
}

@Composable
private fun SupportSettings(src: SettingSource, onDialog: (String) -> Unit) {
    SettingsGroup {
        val supports = src.value("enable_support") == "1"
        SwitchSettingRow(OrcaIcons.ArrowUpToBar, "Supports", "enable_support", src, show = ::onOff, summary = true) {
            src.set("enable_support", if (it) "1" else "0")
        }
        if (supports) {
            SettingRow(
                OrcaIcons.Tune, "Support type", "support_type", src,
                show = { v -> SUPPORT_TYPES.firstOrNull { it.first == autoSupportType(v) }?.second ?: v },
                onClick = { onDialog("support_type") },
            )
            SwitchSettingRow(OrcaIcons.HeatedBed, "On the build plate only", "support_on_build_plate_only", src, show = ::onOff, summary = false) {
                src.set("support_on_build_plate_only", if (it) "1" else "0")
            }
        }
        SettingRow(
            OrcaIcons.ViewTiles, "Brim", "brim_type", src,
            show = { v -> BRIM_TYPES.firstOrNull { it.first == v }?.second ?: v },
            onClick = { onDialog("brim") },
        )
    }
}

private fun onOff(v: String) = if (v == "1") "On" else "Off"

/**
 * OrcaSlicer's print sequence as a switch: "by object" prints each object whole before the next (Arrange then keeps them
 * the print head's reach apart), "by layer" all of them together. Orca's orange and undo arrow once it differs from the
 * preset, like the other settings.
 */
@Composable
private fun OrderSettings(src: SettingSource) {
    val key = "print_sequence"
    val byObject = src.value(key) == "by object"
    val show = { v: String -> if (v == "by object") "On" else "Off" }
    SettingsGroup {
        ListItem(
            headlineContent = { SettingTitle("One object at a time", key, src, show) },
            supportingContent = {
                Column {
                    Text(
                        if (byObject) "Each finished before the next."
                        else "Off: all print together, layer by layer.",
                        color = if (src.isChanged(key)) changedColour() else Color.Unspecified,
                    )
                    ByDesigner(key, src)
                }
            },
            leadingContent = { RowIcon(OrcaIcons.Cube, MaterialTheme.colorScheme.primary) },
            trailingContent = { AppSwitch(checked = byObject, onCheckedChange = null) },
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            modifier = Modifier.toggleable(value = byObject, role = Role.Switch) { on -> src.set(key, if (on) "by object" else "by layer") },
        )
    }
}

/** What a MakerWorld file's designer changed from [preset], in a few words each (§5.2 step 4). */
@Composable
private fun DesignerSummary(changes: Map<String, String>, preset: String) {
    SettingsGroup {
        ListItem(
            headlineContent = { Text(if (changes.size == 1) "1 change from $preset" else "${changes.size} changes from $preset") },
            supportingContent = { Text(changes.entries.joinToString(" · ") { (k, v) -> designerWords(k, v) }, color = changedColour()) },
            leadingContent = { RowIcon(OrcaIcons.MakerWorld, MaterialTheme.colorScheme.primary) },
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        )
    }
}

/** "Walls 5", "Ironing type topmost", "Brim mouse ears": the Simple view's own words where it has the setting. */
internal fun designerWords(key: String, value: String): String {
    val name = DESIGNER_NAMES[key] ?: key.replace('_', ' ').replaceFirstChar { it.uppercaseChar() }
    val choices = when (key) {
        "brim_type" -> BRIM_TYPES
        "support_type" -> SUPPORT_TYPES
        "sparse_infill_pattern" -> INFILL_PATTERNS
        else -> emptyList()
    }
    val shown = when {
        choices.any { it.first == value } -> choices.first { it.first == value }.second.lowercase()
        key == "layer_height" -> "$value mm"
        value == "1" && (key.startsWith("enable_") || key in SWITCHES) -> "on"
        value == "0" && (key.startsWith("enable_") || key in SWITCHES) -> "off"
        else -> value.replace('_', ' ')
    }
    return "$name $shown"
}

private val DESIGNER_NAMES = mapOf(
    "layer_height" to "Layer height", "sparse_infill_density" to "Infill", "sparse_infill_pattern" to "Infill pattern",
    "enable_support" to "Supports", "support_type" to "Support type", "support_on_build_plate_only" to "Supports on the plate only",
    "brim_type" to "Brim", "wall_loops" to "Walls", "top_shell_layers" to "Top shell layers", "bottom_shell_layers" to "Bottom shell layers",
)

/** On-or-off settings that don't start with "enable_". */
private val SWITCHES = setOf("support_on_build_plate_only", "thick_bridges", "thick_internal_bridges", "spiral_mode", "detect_thin_wall", "ironing_angle_fixed")

/** "by the designer" under a setting the file's designer changed; Orca's orange already says it's changed. */
@Composable
private fun ByDesigner(key: String, src: SettingSource) {
    if (src.byDesigner(key)) Text("by the designer", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/**
 * OrcaSlicer's colour for a setting that differs from its preset (`m_color_label_modified`, GUI_App.cpp).
 * On a light page, a deeper shade of the same orange: Orca's own is under 3:1 on white, too faint to read as text.
 */
private val OrcaOrange = Color(0xFFF1754E)
private val OrcaOrangeOnLight = Color(0xFFA8431D)

@Composable
private fun changedColour(): Color = if (MaterialTheme.colorScheme.surface.luminance() > 0.5f) OrcaOrangeOnLight else OrcaOrange

/** One of the Slicer's settings: its name and value ([show] words it), both in Orca's orange once changed from the preset. */
@Composable
private fun SettingRow(icon: ImageVector, title: String, key: String, src: SettingSource, show: (String) -> String, onClick: () -> Unit) {
    val changed = src.isChanged(key)
    ListItem(
        headlineContent = { SettingTitle(title, key, src, show) },
        supportingContent = {
            Column {
                Text(show(src.value(key)), color = if (changed) changedColour() else Color.Unspecified)
                ByDesigner(key, src)
            }
        },
        leadingContent = { RowIcon(icon, MaterialTheme.colorScheme.primary) },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier.popsFrom(20f).clickable(onClick = onClick),
    )
}

/** A setting with a switch, the whole row toggling it; [summary]: its On or Off written under the name too. */
@Composable
private fun SwitchSettingRow(
    icon: ImageVector, title: String, key: String, src: SettingSource, show: (String) -> String, summary: Boolean, onChange: (Boolean) -> Unit,
) {
    val checked = src.value(key) == "1"
    val changed = src.isChanged(key)
    ListItem(
        headlineContent = { SettingTitle(title, key, src, show) },
        supportingContent = if (summary || src.byDesigner(key)) ({
            Column {
                if (summary) Text(show(src.value(key)), color = if (changed) changedColour() else Color.Unspecified)
                ByDesigner(key, src)
            }
        }) else null,
        leadingContent = { RowIcon(icon, MaterialTheme.colorScheme.primary) },
        trailingContent = { AppSwitch(checked = checked, onCheckedChange = null) },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier.toggleable(value = checked, role = Role.Switch, onValueChange = onChange),
    )
}

/**
 * A setting's name. Changed (Orca's look): in orange, with the undo arrow beside it that puts the preset's value back
 * (the plate's, for one object); a long press on the arrow says what that value is.
 */
@Composable
private fun SettingTitle(title: String, key: String, src: SettingSource, show: (String) -> String = { it }) {
    if (!src.isChanged(key)) {
        Text(title)
        return
    }
    val orange = changedColour()
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(title, color = orange, modifier = Modifier.weight(1f, fill = false))
        val whose = if (src.label == null) "preset's" else "plate's"
        val back = src.original(key)?.takeIf { it.isNotEmpty() }?.let(show)
        val words = "Back to the $whose value" + (back?.let { ", $it" } ?: "")
        TooltipBox(
            positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
            tooltip = { PlainTooltip { Text(back?.let { "The $whose value: $it" } ?: words) } },
            state = rememberTooltipState(),
        ) {
            // 24 dp so a changed row is no taller than before (nothing below it moves); the touch area is still 48 dp.
            Box(
                Modifier.padding(start = 6.dp).size(24.dp).clip(CircleShape)
                    .clickable(role = Role.Button) { src.reset(key) },
                contentAlignment = Alignment.Center,
            ) { Icon(OrcaIcons.Undo, contentDescription = words, tint = orange, modifier = Modifier.size(18.dp)) }
        }
    }
}

@Composable
private fun Stepper(title: String, key: String, src: SettingSource, range: IntRange) {
    val value = src.value(key).toIntOrNull() ?: range.first
    ListItem(
        headlineContent = { SettingTitle(title, key, src) },
        supportingContent = if (src.byDesigner(key)) ({ ByDesigner(key, src) }) else null,
        trailingContent = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { src.set(key, (value - 1).coerceIn(range).toString()) }, enabled = value > range.first) {
                    Text("−", style = MaterialTheme.typography.titleLarge)
                }
                Text(
                    "$value", style = MaterialTheme.typography.titleMedium, modifier = Modifier.width(32.dp), fontWeight = FontWeight.SemiBold,
                    color = if (src.isChanged(key)) changedColour() else Color.Unspecified,
                )
                TextButton(onClick = { src.set(key, (value + 1).coerceIn(range).toString()) }, enabled = value < range.last) {
                    Text("+", style = MaterialTheme.typography.titleLarge)
                }
            }
        },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
    )
}

/**
 * The Slice button, Orca's way: the main part slices, the arrow beside it picks Slice
 * plate or Slice all. With one or two plates it starts as Slice plate; with three or more, Slice all.
 */
@Composable
fun SliceButton(state: SlicerState, plateCount: Int, plateNumber: Int, hasObjects: Boolean, actions: SlicerActions, modifier: Modifier = Modifier) {
    var choice by rememberSaveable(plateCount > 2) { mutableStateOf(if (plateCount > 2) "all" else "plate") }
    var menu by remember { mutableStateOf(false) }
    val enabled = state.engine != null && state.machine != null && hasObjects
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        val several = plateCount > 1
        Button(
            onClick = { if (choice == "all") actions.onSliceAll() else actions.onSlice() },
            enabled = enabled,
            shape = if (several) RoundedCornerShape(topStart = 28.dp, bottomStart = 28.dp, topEnd = 6.dp, bottomEnd = 6.dp) else RoundedCornerShape(28.dp),
            modifier = Modifier.weight(1f).heightIn(min = 52.dp),
        ) { Text(if (choice == "all") "Slice all ($plateCount)" else if (several) "Slice plate $plateNumber" else "Slice", style = MaterialTheme.typography.titleMedium, maxLines = 1) }
        // The choice between this plate and all of them only matters with two or more.
        if (several) Box {
            Button(
                onClick = { menu = true },
                enabled = enabled && plateCount > 1,
                shape = RoundedCornerShape(topStart = 6.dp, bottomStart = 6.dp, topEnd = 28.dp, bottomEnd = 28.dp),
                contentPadding = PaddingValues(horizontal = 12.dp),
                modifier = Modifier.heightIn(min = 52.dp),
            ) { Icon(OrcaIcons.ArrowDown, contentDescription = "Slice options", modifier = Modifier.size(20.dp)) }
            AppMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text("Slice plate $plateNumber") }, onClick = { menu = false; choice = "plate"; actions.onSlice() })
                DropdownMenuItem(text = { Text("Slice all ($plateCount plates)") }, onClick = { menu = false; choice = "all"; actions.onSliceAll() })
            }
        }
    }
}

@Composable
fun SliceArea(state: SlicerState, plateCount: Int, plateNumber: Int, hasObjects: Boolean, actions: SlicerActions) {
    when (val job = state.job) {
        SliceJob.Idle -> SliceButton(state, plateCount, plateNumber, hasObjects, actions, Modifier.fillMaxWidth())
        is SliceJob.Running -> {
            var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
            LaunchedEffect(job.startedAt) {
                while (true) {
                    now = System.currentTimeMillis()
                    delay(500)
                }
            }
            Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerLow) {
                Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            (if (job.plateCount > 1) "Plate ${job.plate + 1} (${job.plateNumber} of ${job.plateCount}): " else "Slicing… ") + "${job.percent}%",
                            style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f),
                        )
                        Text(formatDuration(((now - job.startedAt) / 1000).coerceAtLeast(0)), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    LinearProgressIndicator(progress = { job.percent / 100f }, modifier = Modifier.fillMaxWidth())
                    Text(job.text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    OutlinedButton(onClick = actions.onCancel) { Text("Stop") }
                }
            }
        }
        is SliceJob.Failed -> Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.errorContainer) {
            Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Slicing didn't work", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onErrorContainer)
                Text(job.error, color = MaterialTheme.colorScheme.onErrorContainer)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = actions.onSlice) { Text("Try again") }
                    TextButton(onClick = actions.onDismissResult) { Text("Close") }
                }
            }
        }
        is SliceJob.Done -> SliceResultCard(job.record, job.seconds, actions)
    }
}

@Composable
fun SliceResultCard(record: SliceRecord, seconds: Double?, actions: SlicerActions) {
    Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.primaryContainer) {
        Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                "Sliced" + (seconds?.let { " in ${if (it < 60) "%.1f s".format(it) else formatDuration(it.toLong())}" } ?: ""),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                BigFact(formatDuration(record.printSeconds), "print")
                BigFact("%.1f g".format(record.weightGrams), "filament")
                BigFact("${record.layers}", "layers")
            }
            Text(
                "${SlicerProfiles.shortName(record.process)} · ${SlicerProfiles.shortName(record.filament)} · ${record.bedType} · " +
                    "%.2f m".format(record.filamentMm / 1000),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
            record.warnings.forEach { warning ->
                Text("• $warning", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onPrimaryContainer)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { actions.onSave(record) }) {
                    Icon(OrcaIcons.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(if (record.savedAs != null) "Saved" else "Save")
                }
                FilledTonalButton(onClick = { actions.onShare(record) }) {
                    Icon(OrcaIcons.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Share")
                }
            }
            record.savedAs?.let {
                Text("In your folder as $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onPrimaryContainer)
            }
        }
    }
}

@Composable
private fun BigFact(value: String, label: String) {
    Column {
        Text(value, style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onPrimaryContainer)
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
    }
}

/** OrcaSlicer's plate names (PrintConfig.cpp, s_keys_map_BedType), as the engine takes them. */
private val BED_TYPES = listOf("Textured PEI Plate", "Cool Plate", "Supertack Plate", "Engineering Plate", "High Temp Plate", "Textured Cool Plate")

private val LAYER_HEIGHTS = listOf("0.08", "0.1", "0.12", "0.16", "0.2", "0.24", "0.28")

/** OrcaSlicer's infill patterns, as its settings name them (PrintConfig.cpp, sparse_infill_pattern). */
private val INFILL_PATTERNS = listOf(
    // The usual ones first: the dialog shows these, the rest behind "More patterns".
    "grid" to "Grid", "gyroid" to "Gyroid", "cubic" to "Cubic", "adaptivecubic" to "Adaptive cubic", "lightning" to "Lightning",
    "honeycomb" to "Honeycomb", "rectilinear" to "Rectilinear", "triangles" to "Triangles",
    "crosshatch" to "Cross hatch", "tri-hexagon" to "Tri-hexagon", "alignedrectilinear" to "Aligned rectilinear", "zigzag" to "Zig zag",
    "line" to "Line", "concentric" to "Concentric", "3dhoneycomb" to "3D honeycomb", "quartercubic" to "Quarter cubic",
    "supportcubic" to "Support cubic", "tpmsd" to "TPMS-D", "hilbertcurve" to "Hilbert curve", "archimedeanchords" to "Archimedean chords",
    "octagramspiral" to "Octagram spiral",
)

private val SUPPORT_TYPES = listOf(
    // No manual types: they support only painted spots, and the phone can't paint.
    "tree(auto)" to "Tree (auto)", "normal(auto)" to "Normal (auto)",
)

private val BRIM_TYPES = listOf(
    "auto_brim" to "Auto", "no_brim" to "None", "outer_only" to "Outer brim only", "inner_only" to "Inner brim only",
    "outer_and_inner" to "Outer and inner", "brim_ears" to "Mouse ears",
)
