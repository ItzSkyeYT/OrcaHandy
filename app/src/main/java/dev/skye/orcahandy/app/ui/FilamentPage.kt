@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package dev.skye.orcahandy.app.ui

import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.skye.orcahandy.core.AmsOption
import dev.skye.orcahandy.core.AmsUnit
import dev.skye.orcahandy.core.FilamentCommand
import dev.skye.orcahandy.core.FilamentIds
import dev.skye.orcahandy.core.PrinterId

/**
 * The AMS card's "More" (after Handy's Filament page): every AMS with its
 * readings, spools and drying, the external spool, and the AMS settings. It covers the printer page
 * and back closes it.
 */
@Composable
fun FilamentPage(ui: FilamentUi, actions: FilamentActions, onClose: () -> Unit) {
    PageDialog(onClose) {
        val sheets = rememberFilamentSheets(ui, actions)
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Scaffold(
                contentWindowInsets = WindowInsets.safeDrawing,
                topBar = {
                    TopAppBar(
                        expandedHeight = barHeight(),
                        windowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
                        navigationIcon = { Named("Back") { IconButton(onClick = onClose) { Icon(OrcaIcons.ArrowBack, contentDescription = "Back") } } },
                        title = {
                            Column {
                                Text("Filament", style = MaterialTheme.typography.titleLargeEmphasized)
                                Text(ui.printerName, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        },
                    )
                },
            ) { padding ->
                val shape = rememberWindowShape()
                val side = shape.hasTwoColumns
                // The whole drawing in view at once: its width follows the height there is (the title, the card's header and edges off).
                val drawing = if (side) Modifier.widthIn(max = (shape.height - 190.dp) * AMS_SCENE_SHAPE) else Modifier
                val units: LazyListScope.() -> Unit = {
                    if (ui.filament.units.isNotEmpty()) {
                        // One AMS on a phone on its side: its own card says as much, and its drawing needs the height.
                        if (!side || ui.filament.units.size > 1) item(key = "ams-title") { Heading(FilamentIcons.Spool, "AMS (${ui.filament.units.size})") }
                        items(ui.filament.units, key = { "ams-${it.id}" }) { unit ->
                            PageCard {
                                UnitHeader(unit, onDry = { sheets.drying(unit) })
                                // As the printer's own screen draws it, the external spool beside it,
                                // or a tile per spool like Bambu Handy (Settings, Appearance).
                                if (ui.likeScreen) AmsSceneWithMenu(ui, unit, sheets, drawing) else SpoolRow(ui, unit.slots, onOpen = sheets::spool)
                                if (unit.dryingRange != null && !side) DryingRow(ui, unit, onOpen = { sheets.drying(unit) })
                            }
                        }
                    }
                }
                val nozzle: LazyListScope.() -> Unit = {
                    if (ui.filament.change != null || ui.filament.unloadFrom != null) {
                        item(key = "nozzle") {
                            PageCard { ChangeAndUnload(ui, onUnload = sheets::unload) }
                        }
                    }
                }
                val rest: LazyListScope.() -> Unit = {
                    // With an AMS drawn like the screen, the external spool is in its drawing; else on its own.
                    if (ui.filament.external.isNotEmpty() && (ui.filament.units.isEmpty() || !ui.likeScreen)) {
                        item(key = "ext-title") { Heading(FilamentIcons.Spool, "External spool") }
                        item(key = "ext") {
                            PageCard {
                                if (ui.likeScreen) AmsSceneWithMenu(ui, null, sheets) else SpoolRow(ui, ui.filament.external, onOpen = sheets::spool)
                                Text(
                                    "The holder at the back. Tap to set it.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                    if (ui.filament.options.isNotEmpty()) {
                        item(key = "settings-title") { Heading(OrcaIcons.Settings, "AMS settings") }
                        item(key = "settings") { Settings(ui, actions) }
                    }
                }
                // On its side, the AMS in one column and what can be done with it in the other.
                val beside = ui.filament.units.isNotEmpty()
                if (side) {
                    Row(Modifier.padding(padding.withoutBottom()).fillMaxSize().padding(horizontal = centeredSidePadding(shape.width, maxContentWidth = 1100.dp)), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        PageColumn(Modifier.weight(1f), padding) { if (beside) units() else { nozzle(); rest() } }
                        if (beside) PageColumn(Modifier.weight(1f), padding) {
                            nozzle()
                            items(ui.filament.units.filter { it.dryingRange != null }, key = { "dry-${it.id}" }) { unit -> PageCard { DryingRow(ui, unit, line = false, onOpen = { sheets.drying(unit) }) } }
                            rest()
                        }
                    }
                } else {
                    PageColumn(Modifier.padding(padding.withoutBottom()).padding(horizontal = centeredSidePadding(shape.width)), padding) { nozzle(); units(); rest() }
                }
            }
        }
        sheets.Host()
    }
}

@Composable
private fun PageColumn(modifier: Modifier, edges: PaddingValues, content: LazyListScope.() -> Unit) = LazyColumn(
    modifier = modifier.fillMaxSize(),
    contentPadding = edges.insideEdges(side = 0.dp, top = 4.dp, bottom = 32.dp),
    verticalArrangement = Arrangement.spacedBy(12.dp),
    content = content,
)

@Composable
private fun Heading(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String) {
    Row(
        Modifier.fillMaxWidth().padding(start = 4.dp, top = 8.dp).semantics(mergeDescendants = true) { heading() },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(10.dp))
        Text(text, style = MaterialTheme.typography.titleMediumEmphasized)
    }
}

@Composable
private fun PageCard(content: @Composable () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp), horizontalAlignment = Alignment.CenterHorizontally) { content() }
    }
}

/** Drying: what it is doing, and the button that starts or stops it. */
@Composable
private fun DryingRow(ui: FilamentUi, unit: AmsUnit, line: Boolean = true, onOpen: () -> Unit) {
    if (line) HorizontalDivider()
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(FilamentIcons.Sun, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text("Drying", style = MaterialTheme.typography.titleSmall)
            Text(
                if (unit.isDrying) {
                    listOfNotNull(unit.dryingCelsius?.let { "At $it °C" }, unit.dryingMinutesLeft?.let { "${hoursAndMinutes(it)} left" }).joinToString(", ")
                } else {
                    unit.dryingRange?.let { "Off. ${FilamentIds.unitName(unit.id)} dries at ${it.first} to ${it.last} °C." }.orEmpty()
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        FilledTonalButton(onClick = onOpen, enabled = ui.canControl) { Text(if (unit.isDrying) "Stop" else "Dry") }
    }
}

/** The AMS settings, switched like the printer's other settings: shown at once, sent in the background. */
@Composable
private fun Settings(ui: FilamentUi, actions: FilamentActions) {
    val printer = PrinterId(ui.printerId)
    PageCard {
        val rows = listOf(
            AmsOption.READ_ON_INSERT to ("Read the tag when a spool goes in" to "Colour and type of Bambu spools"),
            AmsOption.READ_ON_STARTUP to ("Read every tag when the printer starts" to "Slower start"),
            AmsOption.ESTIMATE_REMAIN to ("Estimate what's left" to "Percentage left on Bambu spools"),
            AmsOption.AUTO_REFILL to ("Auto-refill" to "Switches to a matching spool when one runs out"),
        )
        rows.filter { (option, _) -> option in ui.filament.options }.forEachIndexed { index, (option, words) ->
            if (index > 0) HorizontalDivider()
            val on = ui.filament.options[option] == true
            Row(
                Modifier
                    .fillMaxWidth()
                    .toggleable(value = on, enabled = ui.canControl, role = Role.Switch) {
                        actions.send(FilamentCommand.SetOption(printer, option, it, others = ui.filament.options - option))
                    }
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(words.first, style = MaterialTheme.typography.bodyLarge)
                    Text(words.second, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Spacer(Modifier.width(12.dp))
                AppSwitch(checked = on, onCheckedChange = null, enabled = ui.canControl)
            }
        }
        if (!ui.canControl) {
            Text("${ui.printerName} isn't taking commands right now.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
