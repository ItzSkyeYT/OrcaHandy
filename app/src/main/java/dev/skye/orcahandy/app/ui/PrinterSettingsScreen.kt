@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package dev.skye.orcahandy.app.ui

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.padding
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import dev.skye.orcahandy.core.log.LogWords
import dev.skye.orcahandy.core.log.OrcaLog
import kotlinx.coroutines.launch
import androidx.compose.ui.unit.dp

/** What the printer settings screen shows besides the printer itself. Never the access code. */
data class PrinterSettingsState(
    val printer: PrinterUi,
    /** The IP address, for a printer added by IP address. */
    val host: String?,
    val serial: String?,
)

/** Typed intents from the printer settings screen. */
class PrinterSettingsActions(
    val onBack: () -> Unit,
    val onRename: (String) -> Unit,
    /** Opens the add/edit form for a printer added by IP address (name, address, access code, serial). */
    val onEditConnection: () -> Unit,
    val onRemove: () -> Unit,
    val onConnectLocally: () -> Unit,
    val onHide: () -> Unit,
    /** The printer's own video of each print, on or off. */
    val onVideoRecording: (Boolean) -> Unit = {},
)

/**
 * One printer's settings. A printer added by IP address has its connection
 * details and can be removed from this phone; an account printer can be
 * renamed, connected over the local network, or hidden.
 *
 * [camerasSection] is where "Cameras for this printer" goes.
 */
@Composable
fun PrinterSettingsScreen(
    state: PrinterSettingsState,
    snackbarHostState: SnackbarHostState,
    actions: PrinterSettingsActions,
    camerasSection: @Composable () -> Unit = {},
) {
    val printer = state.printer
    val local = printer.source == PrinterSource.LOCAL
    var renaming by rememberSaveable { mutableStateOf(false) }
    var confirmRemove by rememberSaveable { mutableStateOf(false) }
    var confirmHide by rememberSaveable { mutableStateOf(false) }

    var choosingAlerts by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    val settings = (context.applicationContext as dev.skye.orcahandy.app.OrcaHandyApplication).container.settings
    val headsUps by settings.headsUps.collectAsState()
    val alertMode = headsUps.modeFor(printer.id.value)
    val scope = rememberCoroutineScope()

    // Which printer, in the title ("Printer settings" didn't say).
    SettingsPage(title = printer.name, onBack = actions.onBack, snackbarHostState = snackbarHostState) {
        if (!local) {
            item(key = "local-tip") {
                Card(
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    shape = MaterialTheme.shapes.extraLarge,
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                ) {
                    Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Faster at home", style = MaterialTheme.typography.titleSmallEmphasized)
                        Text(
                            "Add the access code from the printer's screen.",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        FilledTonalButton(onClick = {
                            OrcaLog.i(LogWords.PRINTER, "printer settings: Connect at home tapped for ${printer.name}")
                            actions.onConnectLocally()
                        }) { Text("Connect at home") }
                    }
                }
            }
        }
        item(key = "main") {
            SettingsGroup(Modifier.padding(top = 8.dp)) {
                SettingsRow(OrcaIcons.Edit, "Name", printer.name, onClick = { renaming = true })
                // Issue #20: this printer's notifications.
                SettingsRow(OrcaIcons.Notifications, "Alerts", alertMode.title, onClick = { choosingAlerts = true }, key = "printer-alerts")
                if (local) {
                    SettingsLinkRow(OrcaIcons.Wifi, "Connection details", "Address, access code and serial number", onClick = actions.onEditConnection)
                }
                // This video can fill a printer's 8 GB drive mid-print. Shown once the printer has said.
                printer.videoRecording?.let { recording ->
                    SettingsSwitchRow(
                        OrcaIcons.Videocam,
                        "Video of each print",
                        "Saved on its drive. Takes a lot of space.",
                        checked = recording,
                        key = "printer-video-recording",
                    ) { on ->
                        OrcaLog.i(LogWords.PRINTER, "printer settings: video recording ${if (on) "on" else "off"} for ${printer.name}")
                        actions.onVideoRecording(on)
                    }
                }
            }
        }
        item(key = "cameras") { camerasSection() }
        item(key = "about") {
            SettingsGroup(Modifier.padding(top = 16.dp)) {
                OpeningRow(
                    OrcaIcons.Info,
                    "About this printer",
                    listOfNotNull(printer.model, printer.firmware?.let { "firmware $it" }).joinToString(", ").ifBlank { "Model not reported yet" },
                    inset = false,
                ) {
                    SettingsRow(printer.source.icon, "Reached over", if (local) "Local network" else "Bambu Cloud")
                    if (local) state.host?.let { SettingsRow(OrcaIcons.Wifi, "IP address", it) }
                    state.serial?.let { serial ->
                        SettingsRow(OrcaIcons.Info, "Serial number", "$serial · tap to copy", onClick = {
                            (context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)
                                ?.setPrimaryClip(ClipData.newPlainText("Serial number", serial))
                            scope.launch { snackbarHostState.showSnackbar("Serial number copied") }
                        })
                    }
                    if (local) SettingsRow(OrcaIcons.Key, "Access code", "Encrypted on this phone")
                }
            }
        }
        item(key = "danger") {
            SettingsGroup(Modifier.padding(top = 16.dp)) {
                if (local) {
                    SettingsRow(
                        OrcaIcons.Delete,
                        "Remove from this phone",
                        "Forgets its access code too",
                        onClick = { confirmRemove = true },
                        tint = MaterialTheme.colorScheme.error,
                    )
                } else {
                    SettingsRow(
                        OrcaIcons.VisibilityOff,
                        "Hide on this phone",
                        "Stays on your Bambu account",
                        onClick = { confirmHide = true },
                    )
                }
            }
        }
    }

    if (choosingAlerts) {
        AppDialog(
            onDismissRequest = { choosingAlerts = false },
            title = { Text("Alerts from ${printer.name}") },
            text = {
                Column {
                    dev.skye.orcahandy.core.PrinterAlertMode.entries.forEach { mode ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable {
                                    OrcaLog.i(LogWords.PRINTER, "printer settings: alerts for ${printer.name} set to ${mode.name}")
                                    settings.setPrinterAlerts(printer.id.value, mode)
                                    choosingAlerts = false
                                }
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            androidx.compose.material3.RadioButton(selected = mode == alertMode, onClick = null)
                            Column(Modifier.padding(start = 12.dp)) {
                                Text(mode.title, style = MaterialTheme.typography.bodyLarge)
                                Text(mode.summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            },
            confirmButton = { androidx.compose.material3.TextButton(onClick = { choosingAlerts = false }) { Text("Done") } },
        )
    }
    if (renaming) {
        RenamePrinterDialog(
            current = printer.name,
            note = if (local) "Only on this phone." else "Also changes it in Bambu Handy.",
            onConfirm = { name ->
                renaming = false
                OrcaLog.i(LogWords.PRINTER, "printer settings: rename ${printer.name} confirmed (${if (local) "this phone only" else "also at Bambu"})")
                actions.onRename(name)
            },
            onDismiss = { renaming = false },
        )
    }
    if (confirmRemove) {
        AppDialog(
            onDismissRequest = { confirmRemove = false },
            icon = { Icon(OrcaIcons.Delete, contentDescription = null) },
            title = { Text("Remove ${printer.name}?") },
            text = {
                Text(
                    "Forgets its access code. You can add it again.",
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmRemove = false
                        OrcaLog.i(LogWords.PRINTER, "printer settings: remove ${printer.name} confirmed")
                        actions.onRemove()
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) { Text("Remove") }
            },
            dismissButton = { TextButton(onClick = { confirmRemove = false }) { Text("Keep") } },
        )
    }
    if (confirmHide) {
        AppDialog(
            onDismissRequest = { confirmHide = false },
            icon = { Icon(OrcaIcons.VisibilityOff, contentDescription = null) },
            title = { Text("Hide ${printer.name}?") },
            text = {
                Text(
                    "Stays on your account. Undo in Settings › Printers.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmHide = false
                    OrcaLog.i(LogWords.PRINTER, "printer settings: hide ${printer.name} confirmed")
                    actions.onHide()
                }) { Text("Hide") }
            },
            dismissButton = { TextButton(onClick = { confirmHide = false }) { Text("Keep") } },
        )
    }
}

@Composable
private fun RenamePrinterDialog(current: String, note: String, onConfirm: (String) -> Unit, onDismiss: () -> Unit) {
    var name by rememberSaveable { mutableStateOf(current) }
    val valid = name.isNotBlank() && name.trim().toByteArray().size <= 64
    AppDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(OrcaIcons.Edit, contentDescription = null) },
        title = { Text("Rename printer") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(note, style = MaterialTheme.typography.bodyMedium)
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.replace("\n", "") },
                    singleLine = true,
                    isError = !valid,
                    label = { Text("Name") },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = { TextButton(onClick = { onConfirm(name.trim()) }, enabled = valid && name.trim() != current) { Text("Rename") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
