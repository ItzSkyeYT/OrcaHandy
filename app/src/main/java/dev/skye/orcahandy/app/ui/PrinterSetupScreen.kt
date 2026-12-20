@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package dev.skye.orcahandy.app.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.skye.orcahandy.app.SetupPhase
import dev.skye.orcahandy.app.SetupState
import dev.skye.orcahandy.app.ui.theme.LocalStatusPalette
import dev.skye.orcahandy.core.PrinterState
import dev.skye.orcahandy.core.lan.LanPrinterForm
import dev.skye.orcahandy.core.lan.LanPrinterProbe
import dev.skye.orcahandy.core.lan.PrinterTls
import dev.skye.orcahandy.core.log.LogWords
import dev.skye.orcahandy.core.log.OrcaLog

/** Add a printer on the local network, or change one: like OrcaSlicer's LAN mode (IP, serial, access code). */
@Composable
fun PrinterSetupScreen(
    state: SetupState,
    onFormChange: (LanPrinterForm) -> Unit,
    onConnect: () -> Unit,
    onSave: () -> Unit,
    onTrustNewCertificate: () -> Unit,
    onBack: () -> Unit,
    /** Serials already added, marked in the list of printers found. */
    knownSerials: Set<String> = emptySet(),
) {
    val window = rememberWindowShape()
    // Adding: listen for printers on this network, so a tap fills in all but the access code.
    val adding = state.editingId == null
    val found = rememberFoundPrinters(enabled = adding)
    val pick: (dev.skye.orcahandy.core.lan.FoundPrinter) -> Unit = { printer ->
        onFormChange(state.form.copy(name = printer.name ?: state.form.name, host = printer.host, serial = printer.serial))
    }
    // No imePadding() below: SafeContentInsets (safeDrawing) already includes the keyboard, so
    // the Scaffold's padding grows with it. Adding imePadding() counted the keyboard twice and
    // squeezed the form into a sliver above it.
    Scaffold(
        contentWindowInsets = SafeContentInsets,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        if (state.editingId == null) "Add printer" else "Printer settings",
                        style = MaterialTheme.typography.titleLargeEmphasized,
                    )
                },
                navigationIcon = { Named("Back") { IconButton(onClick = onBack) { Icon(OrcaIcons.ArrowBack, contentDescription = "Back") } } },
                windowInsets = SafeBarInsets, expandedHeight = barHeight(),
            )
        },
    ) { padding ->
        val side = centeredSidePadding(window.width, maxContentWidth = 1100.dp)
        if (window.isWide) {
            Row(
                Modifier
                    .padding(padding.withoutBottom())
                    .fillMaxSize()
                    .padding(horizontal = side),
                horizontalArrangement = Arrangement.spacedBy(24.dp),
            ) {
                Column(
                    Modifier
                        .weight(0.55f)
                        .fillMaxHeight()
                        .verticalScroll(rememberScrollState())
                        .padding(padding.insideEdges(side = 0.dp, top = 0.dp, bottom = 24.dp)),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (adding) FoundPrintersCard(found, knownSerials, pick)
                    SetupFields(state, onFormChange, onConnect)
                }
                // Same order as portrait, split after the fields: on a landscape phone the
                // fields fill the left pane, so the actions go on the right, under the result.
                Column(
                    Modifier
                        .weight(0.45f)
                        .fillMaxHeight()
                        .verticalScroll(rememberScrollState())
                        .padding(padding.insideEdges(side = 0.dp, top = 0.dp, bottom = 24.dp)),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    // Together: an empty result would leave a gap above the button.
                    Column {
                        SetupResult(state, onTrustNewCertificate)
                        if (state.phase != SetupPhase.Editing) Spacer(Modifier.height(12.dp))
                        SetupActions(state, onConnect, onSave)
                    }
                    SetupHelp()
                }
            }
        } else {
            Column(
                Modifier
                    .padding(padding.withoutBottom())
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(padding.insideEdges(side, top = 0.dp, bottom = 32.dp)),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    "Your phone must be on the printer’s Wi-Fi.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (adding) FoundPrintersCard(found, knownSerials, pick)
                SetupFields(state, onFormChange, onConnect)
                SetupResult(state, onTrustNewCertificate)
                SetupActions(state, onConnect, onSave)
                SetupHelp()
            }
        }
    }
}

@Composable
private fun SetupFields(state: SetupState, onFormChange: (LanPrinterForm) -> Unit, onConnect: () -> Unit) {
    val form = state.form
    val problems = state.problems
    var showCode by rememberSaveable { mutableStateOf(false) }
    val enabled = state.phase !is SetupPhase.Connecting
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        OutlinedTextField(
            value = form.name,
            onValueChange = { onFormChange(form.copy(name = it)) },
            label = { Text("Name (optional)") },
            placeholder = { Text("Workshop") },
            leadingIcon = { Icon(OrcaIcons.Printer, contentDescription = null) },
            singleLine = true,
            enabled = enabled,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Next),
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = form.host,
            onValueChange = { onFormChange(form.copy(host = it)) },
            label = { Text("IP address") },
            placeholder = { Text("192.168.1.40") },
            leadingIcon = { Icon(OrcaIcons.Wifi, contentDescription = null) },
            isError = problems.host != null,
            supportingText = problems.host?.let { message -> @Composable { Text(message) } },
            singleLine = true,
            enabled = enabled,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next, autoCorrectEnabled = false),
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = form.serial,
            onValueChange = { onFormChange(form.copy(serial = it)) },
            label = { Text("Serial number") },
            placeholder = { Text("15 letters and digits") },
            leadingIcon = { Icon(OrcaIcons.Info, contentDescription = null) },
            isError = problems.serial != null,
            supportingText = problems.serial?.let { message -> @Composable { Text(message) } },
            singleLine = true,
            enabled = enabled,
            textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.Characters,
                keyboardType = KeyboardType.Ascii,
                imeAction = ImeAction.Next,
                autoCorrectEnabled = false,
            ),
            modifier = Modifier.fillMaxWidth(),
        )
        // A secure field: the code can't be copied out, and its text lives in a TextFieldState
        // that is mirrored into the view model (the screen's single source of truth).
        // Plain remember on purpose: rememberTextFieldState would also write the code into the
        // activity's saved-state bundle. The view model keeps it across rotation.
        val codeState = remember { TextFieldState(form.accessCode) }
        val latestForm by rememberUpdatedState(form)
        LaunchedEffect(codeState) {
            snapshotFlow { codeState.text.toString() }.collect { code ->
                if (code != latestForm.accessCode) onFormChange(latestForm.copy(accessCode = code))
            }
        }
        OutlinedSecureTextField(
            state = codeState,
            label = { Text("Access code") },
            leadingIcon = { Icon(OrcaIcons.Key, contentDescription = null) },
            trailingIcon = {
                Named(if (showCode) "Hide access code" else "Show access code") { IconButton(onClick = { showCode = !showCode }) {
                    Icon(
                        if (showCode) OrcaIcons.VisibilityOff else OrcaIcons.Visibility,
                        contentDescription = if (showCode) "Hide access code" else "Show access code",
                    )
                } }
            },
            isError = problems.accessCode != null,
            supportingText = problems.accessCode?.let { message -> @Composable { Text(message) } },
            enabled = enabled,
            textObfuscationMode = if (showCode) TextObfuscationMode.Visible else TextObfuscationMode.RevealLastTyped,
            textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done, autoCorrectEnabled = false),
            // Done hides the keyboard (the default action) and connects, so the result is in view.
            onKeyboardAction = { hideKeyboard ->
                hideKeyboard()
                onConnect()
            },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun SetupActions(state: SetupState, onConnect: () -> Unit, onSave: () -> Unit) {
    when (state.phase) {
        is SetupPhase.Found -> Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = { OrcaLog.i(LogWords.PRINTER, "setup: Check again tapped"); onConnect() }, shapes = ButtonDefaults.shapes(), modifier = Modifier.weight(1f).height(56.dp)) {
                Text("Check again")
            }
            Button(onClick = { OrcaLog.i(LogWords.PRINTER, "setup: Save printer tapped"); onSave() }, shapes = ButtonDefaults.shapes(), modifier = Modifier.weight(1f).height(56.dp)) {
                Text("Save printer", style = MaterialTheme.typography.titleMediumEmphasized)
            }
        }
        else -> Button(
            onClick = { OrcaLog.i(LogWords.PRINTER, "setup: Connect tapped"); onConnect() },
            enabled = state.phase !is SetupPhase.Connecting,
            shapes = ButtonDefaults.shapes(),
            modifier = Modifier.fillMaxWidth().height(56.dp),
        ) {
            Text("Connect", style = MaterialTheme.typography.titleMediumEmphasized)
        }
    }
}

@Composable
private fun SetupResult(state: SetupState, onTrustNewCertificate: () -> Unit) {
    AnimatedContent(targetState = state.phase, contentKey = { it::class }, label = "setup-result") { phase ->
        when (phase) {
            SetupPhase.Editing -> Spacer(Modifier.height(0.dp))
            SetupPhase.Connecting -> Card(
                shape = MaterialTheme.shapes.extraLarge,
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
                    LoadingIndicator(Modifier.size(48.dp))
                    Spacer(Modifier.width(16.dp))
                    Column {
                        Text("Connecting to the printer…", style = MaterialTheme.typography.titleMediumEmphasized)
                        Text(
                            "Checking the address, serial number, and access code.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            is SetupPhase.Found -> FoundCard(phase.result)
            is SetupPhase.Failed -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Banner(kind = BannerKind.ERROR, icon = OrcaIcons.Warning, title = "Couldn’t connect", body = phase.message)
                if (phase.identityChanged) {
                    Text(
                        "A repair or reset can change it. Trust it only if it’s your printer.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    TextButton(onClick = { OrcaLog.w(LogWords.PRINTER, "setup: the user chose to trust the printer's new certificate"); onTrustNewCertificate() }) { Text("Trust its new certificate") }
                }
            }
        }
    }
}

@Composable
private fun FoundCard(result: LanPrinterProbe.Result) {
    val success = LocalStatusPalette.current.success
    Card(
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = success.container, contentColor = success.content),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(OrcaIcons.CheckCircle, contentDescription = null, tint = success.accent)
                Spacer(Modifier.width(12.dp))
                Text("Found ${result.model ?: "your printer"}", style = MaterialTheme.typography.titleMediumEmphasized)
            }
            FoundLine(OrcaIcons.Printer, "Status: ${stateLabel(result.state)}" + (result.firmware?.let { " · firmware $it" } ?: ""))
            FoundLine(
                OrcaIcons.Lock,
                when (result.developerMode) {
                    true -> "Developer Mode on: controls work."
                    false -> "Developer Mode off: status only."
                    null -> "Controls checked on first use."
                },
            )
            FoundLine(
                OrcaIcons.Key,
                "Certificate ${PrinterTls.displayFingerprint(result.certificateSha256).take(29)}…  " +
                    "Saved.",
            )
        }
    }
}

@Composable
private fun FoundLine(icon: ImageVector, text: String) {
    Row(verticalAlignment = Alignment.Top) {
        Icon(icon, contentDescription = null, modifier = Modifier.padding(top = 2.dp).size(18.dp))
        Spacer(Modifier.width(10.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}

private fun stateLabel(state: PrinterState): String = when (state) {
    PrinterState.IDLE -> "idle"
    PrinterState.PREPARING -> "preparing"
    PrinterState.PRINTING -> "printing"
    PrinterState.PAUSED -> "paused"
    PrinterState.FINISHED -> "finished"
    PrinterState.FAILED -> "failed"
    PrinterState.UNKNOWN -> "unknown"
}

@Composable
private fun SetupHelp() {
    Card(
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Where to find these", style = MaterialTheme.typography.titleMediumEmphasized)
            HelpLine("IP address and access code: the printer’s network settings.")
            HelpLine("Serial number: device info, or the sticker on its back.")
            HelpLine("Live status works in cloud mode.")
            HelpLine(
                "Controls need LAN Only Mode, then Developer Mode. LAN Only cuts off Bambu Cloud and Handy.",
            )
            HelpLine("The access code is stored encrypted, on this phone only.")
        }
    }
}

@Composable
private fun HelpLine(text: String) {
    Row {
        Text("•", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(10.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
