@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package dev.skye.orcahandy.app.ui

import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.material3.Surface
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Spacer
import androidx.compose.material3.RadioButton
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonShapes
import androidx.compose.material3.rememberSliderState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.skye.orcahandy.app.ui.theme.numeric
import dev.skye.orcahandy.core.CloudPrintMode
import dev.skye.orcahandy.core.CommandLimits
import dev.skye.orcahandy.core.JobFile
import dev.skye.orcahandy.core.mayUploadToCloud
import kotlin.math.roundToInt

@Composable
fun StopPrintDialog(jobName: String?, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AppDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(OrcaIcons.Warning, contentDescription = null) },
        title = { Text("Stop this print?") },
        text = {
            Text(
                jobName?.let { "“$it” can’t be resumed after stopping." } ?: "A stopped print can’t be resumed.",
                modifier = Modifier.verticalScroll(rememberScrollState()),
            )
        },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
            ) { Text("Stop print") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Keep printing") } },
    )
}

/**
 * Turning the chamber light off during a print: the print itself carries
 * on, but the printer's AI checks watch it through the camera and see much less in the dark.
 */
@Composable
fun LightOffDialog(onConfirm: (dontAskAgain: Boolean) -> Unit, onDismiss: () -> Unit) {
    var dontAskAgain by rememberSaveable { mutableStateOf(false) }
    AppDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(OrcaIcons.Warning, contentDescription = null) },
        title = { Text("Turn the light off mid-print?") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    "The AI checks (spaghetti, first layer) can miss problems in the dark.",
                )
                Row(
                    Modifier
                        .fillMaxWidth()
                        .toggleable(value = dontAskAgain, role = Role.Checkbox, onValueChange = { dontAskAgain = it }),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = dontAskAgain, onCheckedChange = null)
                    Spacer(Modifier.width(12.dp))
                    Text("Don't ask again for this print", style = MaterialTheme.typography.bodyMedium)
                }
            }
        },
        confirmButton = { TextButton(onClick = { onConfirm(dontAskAgain) }) { Text("Turn it off") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Keep it on") } },
    )
}

enum class Heater(val title: String, val limits: IntRange, val presets: List<Int>) {
    NOZZLE("Nozzle", CommandLimits.NOZZLE_CELSIUS, listOf(0, 200, 220, 250)),
    BED("Bed", CommandLimits.BED_CELSIUS, listOf(0, 55, 60, 80)),
}

/** Connected-button shapes for item [index] of [count]: rounded outer ends, tight inner joins. */
@Composable
private fun connectedShapes(index: Int, count: Int): ToggleButtonShapes = when (index) {
    0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
    count - 1 -> ButtonGroupDefaults.connectedTrailingButtonShapes()
    else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
}

/** A connected single-choice row of toggle buttons (the Expressive successor to segmented buttons). */
@Composable
private fun <T> ConnectedChoice(options: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit) {
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
    ) {
        options.forEachIndexed { index, option ->
            ToggleButton(
                checked = option == selected,
                onCheckedChange = { onSelect(option) },
                shapes = connectedShapes(index, options.size),
                contentPadding = PaddingValues(horizontal = 8.dp),
                modifier = Modifier.weight(1f),
            ) {
                Text(label(option), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** Picks a target inside the contract bounds; 0 turns the heater off. */
@Composable
fun TemperatureDialog(heater: Heater, currentTarget: Int?, onConfirm: (Int) -> Unit, onDismiss: () -> Unit) {
    val short = rememberWindowShape().isShort
    var celsius by rememberSaveable { mutableStateOf(((currentTarget ?: 0).coerceIn(heater.limits) / 5) * 5) }
    // (value, steps, range): no steps, so the track has no tick marks.
    val slider = rememberSliderState(celsius.toFloat(), 0, heater.limits.first.toFloat()..heater.limits.last.toFloat())
    AppDialog(
        onDismissRequest = onDismiss,
        wide = true,
        title = { Text("${heater.title} temperature") },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(if (short) 8.dp else 16.dp),
            ) {
                Text(
                    if (celsius == 0) "Off" else "$celsius °C",
                    style = (if (short) MaterialTheme.typography.headlineMediumEmphasized else MaterialTheme.typography.displaySmallEmphasized).numeric(),
                )
                // Continuous track (no tick marks), snapped to 5 °C as it moves.
                Slider(
                    state = slider,
                    onValueChange = { raw ->
                        celsius = ((raw / 5f).roundToInt() * 5).coerceIn(heater.limits)
                        slider.value = celsius.toFloat()
                    },
                )
                ConnectedChoice(
                    options = heater.presets,
                    selected = celsius,
                    label = { if (it == 0) "Off" else "$it°" },
                    onSelect = {
                        celsius = it
                        slider.value = it.toFloat()
                    },
                )
                Text(
                    "Allowed: ${heater.limits.first}–${heater.limits.last} °C. Your printer’s own limit may be lower.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = { TextButton(onClick = { onConfirm(celsius) }) { Text(if (celsius == 0) "Turn off" else "Set") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** One fan's speed in 10 % steps, like the slicers. */
@Composable
fun FanDialog(title: String, currentPercent: Int?, onConfirm: (Int) -> Unit, onDismiss: () -> Unit) {
    val short = rememberWindowShape().isShort
    var percent by rememberSaveable { mutableStateOf(((currentPercent ?: 0) / 10) * 10) }
    val slider = rememberSliderState(percent.toFloat(), 0, 0f..100f)
    AppDialog(
        onDismissRequest = onDismiss,
        wide = true,
        title = { Text(title) },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(if (short) 8.dp else 16.dp),
            ) {
                Text(
                    if (percent == 0) "Off" else "$percent %",
                    style = (if (short) MaterialTheme.typography.headlineMediumEmphasized else MaterialTheme.typography.displaySmallEmphasized).numeric(),
                )
                Slider(
                    state = slider,
                    onValueChange = { raw ->
                        percent = ((raw / 10f).roundToInt() * 10).coerceIn(0, 100)
                        slider.value = percent.toFloat()
                    },
                )
                ConnectedChoice(
                    options = listOf(0, 50, 100),
                    selected = percent,
                    label = { if (it == 0) "Off" else "$it %" },
                    onSelect = {
                        percent = it
                        slider.value = it.toFloat()
                    },
                )
            }
        },
        confirmButton = { TextButton(onClick = { onConfirm(percent) }) { Text(if (percent == 0) "Turn off" else "Set") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Bambu's four print-speed presets; one tap picks one. */
@Composable
fun SpeedDialog(currentLevel: Int?, onConfirm: (Int) -> Unit, onDismiss: () -> Unit) {
    val short = rememberWindowShape().isShort
    AppDialog(
        onDismissRequest = onDismiss,
        wide = true,
        icon = if (short) null else ({ Icon(OrcaIcons.Speed, contentDescription = null) }),
        title = { Text("Print speed") },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()).selectableGroup(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                // Two by two on a phone on its side, so all four fit.
                SPEED_OPTIONS.chunked(if (short) 2 else 1).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        row.forEach { option ->
                            SpeedRow(option, selected = currentLevel == option.level, onClick = { onConfirm(option.level) }, Modifier.weight(1f))
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

/** One print-speed preset, as the printer's own screen names them. */
data class SpeedOption(val level: Int, val name: String, val percent: Int, val note: String, val icon: ImageVector)

/** Fastest at the top. The percentages are Bambu's, relative to the sliced speed. */
val SPEED_OPTIONS = listOf(
    SpeedOption(4, "Ludicrous", 166, "Fastest, and loudest", OrcaIcons.Rocket),
    SpeedOption(3, "Sport", 124, "A good bit quicker", OrcaIcons.Bolt),
    SpeedOption(2, "Standard", 100, "As sliced", OrcaIcons.Speed),
    SpeedOption(1, "Silent", 50, "Slower and quieter", OrcaIcons.Moon),
)

/** The icon for a speed level, or the plain speed gauge when it is unknown. */
fun speedIcon(level: Int?): ImageVector = SPEED_OPTIONS.firstOrNull { it.level == level }?.icon ?: OrcaIcons.Speed

@Composable
private fun SpeedRow(option: SpeedOption, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = MaterialTheme.shapes.large,
        color = if (selected) colors.secondaryContainer else colors.surfaceContainerHigh,
        contentColor = if (selected) colors.onSecondaryContainer else colors.onSurface,
        modifier = modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.large)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick),
    ) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(if (selected) colors.primary else colors.surfaceContainerHighest),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    option.icon,
                    contentDescription = null,
                    tint = if (selected) colors.onPrimary else colors.onSurfaceVariant,
                    modifier = Modifier.size(22.dp),
                )
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(option.name, style = MaterialTheme.typography.titleMedium)
                Text(
                    "${option.percent} % · ${option.note}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (selected) colors.onSecondaryContainer else colors.onSurfaceVariant,
                )
            }
            if (selected) {
                Spacer(Modifier.width(8.dp))
                Icon(OrcaIcons.CheckCircle, contentDescription = "Current speed", tint = colors.primary)
            }
        }
    }
}

private data class ModeOption(val mode: CloudPrintMode, val label: String, val explanation: String)

private val MODE_OPTIONS = listOf(
    ModeOption(CloudPrintMode.LAN_ONLY, "Local", "Your network only, no cloud"),
    ModeOption(CloudPrintMode.LAN_FIRST, "Local first", "Your network, else Bambu Cloud"),
    ModeOption(CloudPrintMode.CLOUD_ONLY, "Cloud", "Uploaded to Bambu Cloud"),
)

/** Starting a print always shows where the model goes; cloud modes need explicit consent. */
@Composable
fun StartPrintDialog(
    file: JobFile,
    printerName: String,
    onConfirm: (CloudPrintMode, Boolean, Boolean) -> Unit,
    onDismiss: () -> Unit,
    /** False when the printer reports no AMS: then the spool at the back, unless the user says otherwise. */
    hasAms: Boolean = true,
) {
    var mode by rememberSaveable { mutableStateOf(CloudPrintMode.LAN_ONLY) }
    var useAms by rememberSaveable { mutableStateOf(hasAms) }
    var consent by rememberSaveable { mutableStateOf(false) }
    val needsConsent = mode.mayUploadToCloud
    val short = rememberWindowShape().isShort
    val scroll = rememberScrollState()
    // On a short landscape screen the consent row can land below the fold; bring it
    // into view as soon as a cloud mode makes it necessary, so the disabled Start
    // button is never a mystery.
    LaunchedEffect(needsConsent) {
        if (needsConsent) scroll.animateScrollTo(scroll.maxValue)
    }
    AppDialog(
        onDismissRequest = onDismiss,
        wide = true,
        icon = if (short) null else ({ Icon(OrcaIcons.Printer, contentDescription = null) }),
        title = { Text("Start print") },
        text = {
            Column(Modifier.verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Column {
                    Text(file.name.removeSuffix(".3mf").removeSuffix(".gcode"), style = MaterialTheme.typography.titleMediumEmphasized)
                    Text(
                        "On $printerName" + (file.sizeBytes?.let { "  ·  ${formatSize(it)}" } ?: ""),
                        style = MaterialTheme.typography.bodyMedium.numeric(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                ConnectedChoice(
                    options = MODE_OPTIONS.map { it.mode },
                    selected = mode,
                    label = { option -> MODE_OPTIONS.first { it.mode == option }.label },
                    onSelect = { mode = it },
                )
                Text(
                    MODE_OPTIONS.first { it.mode == mode }.explanation,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                // A file already on the printer: from the AMS (the printer matches the plate's filaments) or the spool at the back.
                if (file.source == dev.skye.orcahandy.core.JobSource.PRINTER_STORAGE) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .toggleable(value = useAms, role = Role.Switch, onValueChange = { useAms = it })
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Use the AMS", style = MaterialTheme.typography.bodyLarge)
                            Text(
                                (if (useAms) "The printer picks the slots." else "From the spool at the back.") +
                                    " Prints plate 1.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        AppSwitch(checked = useAms, onCheckedChange = null)
                    }
                }
                if (needsConsent) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .toggleable(value = consent, role = Role.Checkbox, onValueChange = { consent = it })
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = consent, onCheckedChange = null)
                        Text(
                            "I agree to upload this model to Bambu Cloud.",
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(start = 8.dp),
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(mode, needsConsent && consent, useAms) },
                enabled = !needsConsent || consent,
            ) { Text("Start print") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
