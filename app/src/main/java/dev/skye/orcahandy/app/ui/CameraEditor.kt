@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)

package dev.skye.orcahandy.app.ui

import dev.skye.orcahandy.core.log.OrcaLog
import dev.skye.orcahandy.core.log.logFailure
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.fadeOut
import androidx.compose.animation.fadeIn
import androidx.compose.animation.expandVertically
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.widthIn
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import kotlinx.coroutines.launch
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import dev.skye.orcahandy.core.camera.CameraKind
import dev.skye.orcahandy.core.camera.CameraProbe
import dev.skye.orcahandy.core.camera.CameraUrl
import dev.skye.orcahandy.core.camera.CustomCamera
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.runInterruptible

/** One place a camera can be shown with: a printer or a shared group. */
internal data class OwnerChoice(val owner: CameraOwner, val label: String)

private fun CameraKind.hint(): String = when (this) {
    CameraKind.RTSP -> "rtsp://192.0.2.10:554/stream1"
    CameraKind.MJPEG -> "http://192.0.2.10:8080/video"
    CameraKind.SNAPSHOT -> "http://192.0.2.10/snapshot.jpg"
    CameraKind.HLS -> "http://192.0.2.10:8888/cam/index.m3u8"
}

private fun CameraKind.about(): String = when (this) {
    CameraKind.RTSP -> "Most IP cameras, go2rtc and Frigate"
    CameraKind.MJPEG -> "JPEG pictures over HTTP. No clips."
    CameraKind.SNAPSHOT -> "One picture at a time. No clips."
    CameraKind.HLS -> "An .m3u8 playlist. No sound or clips."
}

/**
 * Add a camera, or change one, on a page of its own: the address first, then its name, its
 * sign-in and where it shows ("Show it with", which also moves a camera); its type and certificate
 * under Advanced. A camera paired from OrcaHandy Cam shows a plain summary instead of its RTSP
 * address and password. The password is only shown here, and hidden until asked.
 *
 * [owners]: where it may show; with more than one, the page asks. [askOwner]: no place is picked
 * yet, the owner must choose one (a scanned Cam with several printers).
 */
@Composable
internal fun CameraEditorDialog(
    initial: CustomCamera?,
    owner: CameraOwner,
    onSave: (CustomCamera) -> Unit,
    onDismiss: () -> Unit,
    /** A new camera filled in from OrcaHandy Cam's pairing code. */
    prefill: CamPrefill? = null,
    owners: List<OwnerChoice> = emptyList(),
    askOwner: Boolean = false,
) {
    var name by rememberSaveable { mutableStateOf(initial?.name ?: prefill?.name.orEmpty()) }
    var kind by rememberSaveable { mutableStateOf(initial?.kind ?: CameraKind.RTSP) }
    // Not saveable: an address can hold user:password, and saved state is not encrypted.
    var address by remember { mutableStateOf(initial?.url ?: prefill?.address.orEmpty()) }
    var user by rememberSaveable { mutableStateOf(initial?.username ?: prefill?.username.orEmpty()) }
    var password by remember { mutableStateOf(initial?.password ?: prefill?.password.orEmpty()) }
    // Not saveable either: the pairing code holds the Cam's password.
    var pairingLink by remember { mutableStateOf(initial?.pairing ?: prefill?.link.orEmpty()) }
    var showPassword by remember { mutableStateOf(false) }
    var trust by rememberSaveable { mutableStateOf(initial?.trustSelfSigned ?: false) }
    var motionAlerts by rememberSaveable { mutableStateOf(initial?.motionAlerts ?: false) }
    var motionSensitivity by rememberSaveable { mutableStateOf(initial?.motionSensitivity ?: "normal") }
    // Its times as text, so they outlive a turn of the phone; empty: always.
    var motionTimes by rememberSaveable { mutableStateOf(initial?.motionSchedule?.key.orEmpty()) }
    // Null until switched: the default (on for a Cam linked to a printer) then follows where it goes.
    var useForTimelapses by rememberSaveable { mutableStateOf(initial?.useForTimelapses) }
    var tried by remember { mutableStateOf(false) }
    // A new camera starts on Auto; an existing one keeps its saved type until Auto is tapped.
    var auto by rememberSaveable { mutableStateOf(initial == null && prefill == null) }
    var advanced by rememberSaveable { mutableStateOf(false) }
    var chosen by remember {
        mutableStateOf(if (askOwner) null else initial?.let { CameraOwner(it.groupId, it.printerId) } ?: owner)
    }
    var detected by remember { mutableStateOf<CameraProbe.Result?>(null) }
    var checking by remember { mutableStateOf(false) }
    // A Cam keeps its plumbing out of sight: Cam's link set it, and Advanced still shows it.
    val isCam = prefill != null || initial?.isOrcaHandyCam == true

    val guess = CameraProbe.guessFromAddress(address)
    val guessed = if (auto && guess != null) CameraProbe.probe(address) else null
    val result = if (auto) guessed ?: detected else null
    val effectiveKind = if (auto) result?.kind else kind
    // The editor's address check needs some kind to read the scheme against; http covers an undetected address.
    val parseKind = effectiveKind ?: CameraKind.MJPEG
    val secure = address.trim().lowercase().let { it.startsWith("rtsps") || it.startsWith("https") }
    val checkable = auto && guess == null && address.isNotBlank() && CameraUrl.parse(address, CameraKind.MJPEG) is CameraUrl.Result.Ok

    // Detect once the inputs have stopped changing; a running check is cancelled by the next change.
    LaunchedEffect(auto, address, user, password, trust) {
        detected = null
        checking = false
        if (!checkable) return@LaunchedEffect
        checking = true
        delay(800)
        val job = currentCoroutineContext()[Job]
        detected = try {
            runInterruptible(Dispatchers.IO) {
                CameraProbe.probe(address, user, password, trust && secure, isCancelled = { job?.isActive == false })
            }
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (error: Exception) {
            OrcaLog.failed("OrcaCamera", "checking a camera's address", error)
            CameraProbe.Result(null, address, false, "Could not check that address.")
        }
        checking = false
    }

    // Work it out by itself. When the typed address is a camera's web page and the stream turned
    // up on another path, switch the address to that stream (it is then checked again, and shown).
    LaunchedEffect(result) {
        val found = result
        if (auto && found != null && found.foundElsewhere && found.kind != null) address = found.address
    }

    val parsed = CameraUrl.parse(address, parseKind)
    val addressProblem = (parsed as? CameraUrl.Result.Problem)?.message
    val nameProblem = if (name.isBlank()) "Give the camera a name." else null
    val typeProblem = if (auto && result?.foundPath != null) {
        "The stream is elsewhere. Tap \"Use ${result.foundPath}\"."
    } else if (auto && effectiveKind == null) {
        if (checking) "Still checking. Wait, or pick the type." else "Pick the type."
    } else {
        null
    }
    val ownerProblem = if (chosen == null) "Choose where it shows." else null

    fun save() {
        tried = true
        val ok = (parsed as? CameraUrl.Result.Ok)?.url ?: run {
            // The problem is in a field under Advanced for a Cam: open it so it shows.
            if (isCam) advanced = true
            return
        }
        val place = chosen ?: return
        if (nameProblem != null || typeProblem != null) return
        // A user name and password typed into the address move into their own fields.
        val typedUser = user.ifEmpty { ok.username.orEmpty() }
        val typedPassword = if (user.isNotEmpty()) password else ok.password ?: password
        onSave(
            CustomCamera(
                id = initial?.id ?: UUID.randomUUID().toString(),
                name = name.trim(),
                kind = effectiveKind ?: kind,
                url = ok.withoutUserInfo(),
                username = typedUser,
                password = typedPassword,
                trustSelfSigned = trust && secure,
                groupId = place.groupId,
                printerId = place.printerId,
                // Kept only while it still describes this camera (same password).
                pairing = pairingLink.takeIf { link -> dev.skye.orcahandy.camcore.CamPairing.parse(link)?.password == typedPassword }.orEmpty(),
                motionAlerts = motionAlerts && isCam,
                motionSensitivity = motionSensitivity,
                motionSchedule = dev.skye.orcahandy.core.camera.AlertSchedule.fromKey(motionTimes),
                useForTimelapses = useForTimelapses,
            ),
        )
    }

    PageDialog(onDismiss) {
        Scaffold(
            modifier = Modifier.fillMaxSize().imePadding(),
            contentWindowInsets = SafeContentInsets,
            topBar = {
                TopAppBar(
                    title = { Text(if (initial == null) "Add a camera" else "Edit camera", style = MaterialTheme.typography.titleLargeEmphasized) },
                    navigationIcon = { Named("Cancel") { IconButton(onClick = onDismiss) { Icon(OrcaIcons.Close, contentDescription = "Cancel") } } },
                    actions = { Button(onClick = ::save, modifier = Modifier.padding(end = 8.dp)) { Text("Save") } },
                    windowInsets = SafeBarInsets, expandedHeight = barHeight(),
                )
            },
        ) { padding ->
            Column(
                Modifier
                    .padding(padding.withoutBottom())
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(padding.insideEdges(maxOf(20.dp, centeredSidePadding(rememberWindowShape().width, maxContentWidth = 720.dp)), top = 8.dp, bottom = 24.dp)),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (isCam) {
                    CamSummary(address)
                } else {
                    OutlinedTextField(
                        value = address,
                        onValueChange = { typed ->
                            val text = typed.replace("\n", "").replace(" ", "")
                            // OrcaHandy Cam's pairing link: it says everything, so fill everything in.
                            val cam = camPrefill(text)
                            if (cam != null) {
                                if (name.isBlank()) name = cam.name.take(40)
                                auto = false
                                kind = CameraKind.RTSP
                                address = cam.address
                                user = cam.username
                                password = cam.password
                                pairingLink = cam.link
                            } else {
                                address = text
                            }
                        },
                        singleLine = true,
                        label = { Text("Address") },
                        placeholder = { Text((effectiveKind ?: CameraKind.RTSP).hint()) },
                        isError = tried && addressProblem != null,
                        supportingText = {
                            Text(
                                when {
                                    tried && addressProblem != null -> addressProblem
                                    else -> "Stream or page address, or a Cam link"
                                },
                            )
                        },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    // Issue #40: cameras on this network that answer ONVIF's discovery probe fill the address in.
                    OnvifFinder { found ->
                        address = found.rtspAddress
                        if (name.isBlank()) name = (found.name ?: found.model ?: "").take(40)
                        auto = true
                    }
                    if (auto) {
                        val line = when {
                            checking -> "Checking…"
                            result != null -> result.note
                            else -> null
                        }
                        if (line != null || (tried && typeProblem != null)) {
                            Text(
                                line ?: typeProblem.orEmpty(),
                                style = MaterialTheme.typography.bodySmall,
                                color = if (tried && typeProblem != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        val path = result?.foundPath
                        if (result != null && path != null) {
                            TextButton(onClick = { address = result.address }) { Text("Use $path") }
                        }
                    }
                }
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.replace("\n", "").take(40) },
                    singleLine = true,
                    label = { Text("Name") },
                    isError = tried && nameProblem != null,
                    supportingText = if (tried && nameProblem != null) ({ Text(nameProblem) }) else null,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (!isCam) {
                    SignInFields(user, { user = it }, password, { password = it }, showPassword) { showPassword = !showPassword }
                }
                if (isCam) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Motion alerts", style = MaterialTheme.typography.bodyLarge)
                            Text(
                                "A picture when something moves near the idle printer. Needs Cam's \"Reachable away from home\".",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        AppSwitch(checked = motionAlerts, onCheckedChange = { motionAlerts = it })
                    }
                    // Paired by an older version, a Cam's whole pairing code wasn't kept: alerts and its own timelapse
                    // need it (the relays it listens on). Scanning its code again keeps everything else.
                    if (initial != null && prefill == null && initial.pairing.isEmpty()) {
                        Text(
                            "Old pairing. Scan its pairing code again for alerts and timelapses.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    if (motionAlerts) {
                        Text("Sensitivity", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                        ChoicePills(dev.skye.orcahandy.core.camera.MOTION_SENSITIVITIES, motionSensitivity, { level -> level.replaceFirstChar { it.uppercase() } }) { motionSensitivity = it }
                        Text(
                            when (motionSensitivity) {
                                "low" -> "Bigger, lasting movement only"
                                "high" -> "Small movement too"
                                else -> "Someone walking up to the printer."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text("When", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                        AlertTimes(dev.skye.orcahandy.core.camera.AlertSchedule.fromKey(motionTimes)) { motionTimes = it?.key.orEmpty() }
                    }
                }
                // A camera facing the print bed makes a timelapse of each print too; one is picked after.
                val forPrinter = chosen?.printerId != null
                if (forPrinter && (effectiveKind ?: kind) != CameraKind.HLS) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Use for timelapses", style = MaterialTheme.typography.bodyLarge)
                            Text(
                                "You pick which to keep after each print.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        AppSwitch(checked = useForTimelapses ?: isCam, onCheckedChange = { useForTimelapses = it })
                    }
                }
                if (owners.size > 1) {
                    Text("Show it with", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    ChoicePills(owners.map { it.label }, owners.indexOfFirst { it.owner == chosen }, { chosen = owners[it].owner })
                    if (tried && ownerProblem != null) {
                        Text(ownerProblem, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                }
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable { advanced = !advanced }
                        .padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Advanced", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f))
                    val turn by animateFloatAsState(if (advanced) 180f else 0f, Springs.quick(), label = "arrow")
                    Icon(OrcaIcons.ArrowDown, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.graphicsLayer { rotationZ = turn })
                }
                AnimatedVisibility(advanced, enter = expandVertically(Springs.soft()) + fadeIn(Springs.calm()), exit = shrinkVertically(Springs.calm()) + fadeOut(Springs.calm())) {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (isCam) {
                            OutlinedTextField(
                                value = address,
                                onValueChange = { address = it.replace("\n", "").replace(" ", "") },
                                singleLine = true,
                                label = { Text("Address") },
                                isError = tried && addressProblem != null,
                                supportingText = if (tried && addressProblem != null) ({ Text(addressProblem) }) else null,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
                                modifier = Modifier.fillMaxWidth(),
                            )
                            SignInFields(user, { user = it }, password, { password = it }, showPassword) { showPassword = !showPassword }
                        }
                        Text("Type", style = MaterialTheme.typography.labelLarge)
                        // "Auto", then each kind.
                        ChoicePills(listOf("Auto") + CameraKind.entries.map { it.label }, if (auto) 0 else CameraKind.entries.indexOf(kind) + 1, { i ->
                            auto = i == 0
                            if (i > 0) kind = CameraKind.entries[i - 1]
                        })
                        effectiveKind?.let {
                            Text(it.about(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (secure) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text("Accept the camera's own certificate", style = MaterialTheme.typography.bodyLarge)
                                    Text(
                                        "Only for a camera you trust on your network.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                AppSwitch(checked = trust, onCheckedChange = { trust = it })
                            }
                        }
                    }
                }
                Spacer(Modifier.size(24.dp))
            }
        }
    }
}

@Composable
private fun SignInFields(
    user: String,
    onUser: (String) -> Unit,
    password: String,
    onPassword: (String) -> Unit,
    showPassword: Boolean,
    onTogglePassword: () -> Unit,
) {
    val userField: @Composable (Modifier) -> Unit = { modifier ->
        OutlinedTextField(
            value = user,
            onValueChange = { onUser(it.replace("\n", "")) },
            singleLine = true,
            label = { Text("User name (optional)") },
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
            modifier = modifier,
        )
    }
    val passwordField: @Composable (Modifier) -> Unit = { modifier ->
        OutlinedTextField(
            value = password,
            onValueChange = { onPassword(it.replace("\n", "")) },
            singleLine = true,
            label = { Text("Password (optional)") },
            visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
            trailingIcon = {
                Named(if (showPassword) "Hide the password" else "Show the password") { IconButton(onClick = onTogglePassword) {
                    Icon(
                        if (showPassword) OrcaIcons.VisibilityOff else OrcaIcons.Visibility,
                        contentDescription = if (showPassword) "Hide the password" else "Show the password",
                    )
                } }
            },
            supportingText = { Text("Encrypted on this phone") },
            modifier = modifier,
        )
    }
    if (rememberWindowShape().isPhoneOnItsSide) {
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            userField(Modifier.weight(1f))
            passwordField(Modifier.weight(1f))
        }
    } else {
        userField(Modifier.fillMaxWidth())
        passwordField(Modifier.fillMaxWidth())
    }
}

/** What a paired Cam is, without its plumbing. */
@Composable
private fun CamSummary(address: String) {
    val host = (CameraUrl.parse(address, CameraKind.RTSP) as? CameraUrl.Result.Ok)?.url?.displayHost().orEmpty()
    Card(
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(OrcaIcons.Videocam, contentDescription = null, tint = MaterialTheme.colorScheme.onPrimaryContainer)
            Spacer(Modifier.width(16.dp))
            Column {
                Text("Paired with OrcaHandy Cam", style = MaterialTheme.typography.titleSmallEmphasized, color = MaterialTheme.colorScheme.onPrimaryContainer)
                Text(
                    listOfNotNull(host.takeIf { it.isNotEmpty() }, "controls on its page").joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
        }
    }
}

/**
 * "Add a camera": OrcaHandy Cam first (our own features first), then any other camera.
 * [onCamLink] gets a Cam pairing link from the clipboard; [onOther] opens the form.
 */
@Composable
internal fun AddCameraChoiceDialog(onCamLink: (CamPrefill) -> Unit, onOther: () -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var note by remember { mutableStateOf<String?>(null) }
    var steps by remember { mutableStateOf(false) }
    var scanning by remember { mutableStateOf(false) }
    val side = rememberWindowShape().isPhoneOnItsSide
    // One row per choice: the Cam's three buttons wrapped into an uneven stack.
    val cam: @Composable () -> Unit = {
        ChoiceHeader("OrcaHandy Cam: a spare phone")
        AddCameraChoice(OrcaIcons.QrScan, "Scan its code", "Under Pairing code in Cam") { scanning = true }
        AddCameraChoice(OrcaIcons.Paste, "Paste its link", "Copied from Cam") {
            val clip = (context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)
                ?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()
            val found = clip?.let(::camPrefill)
            if (found != null) onCamLink(found) else note = "No Cam link copied. Copy it in Cam first."
        }
        note?.let {
            Text(
                it,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(start = 52.dp, end = 8.dp, bottom = 4.dp),
            )
        }
        AddCameraChoice(OrcaIcons.Help, "How to set up a Cam", "Install Cam on the spare phone, then pair it") { steps = true }
    }
    val other: @Composable () -> Unit = {
        ChoiceHeader("Another camera", top = if (side) 0.dp else 12.dp)
        AddCameraChoice(OrcaIcons.Videocam, "By its address", "An IP camera, go2rtc, Frigate or a webcam", onClick = onOther)
    }
    AppDialog(
        onDismissRequest = onDismiss,
        wide = side,
        icon = if (side) null else ({ Icon(OrcaIcons.Videocam, contentDescription = null) }),
        title = { Text("Add a camera") },
        text = {
            if (side) {
                Row(Modifier.verticalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                    Column(Modifier.weight(1.35f)) { cam() }
                    Column(Modifier.weight(1f)) { other() }
                }
            } else {
                Column(Modifier.verticalScroll(rememberScrollState())) { cam(); other() }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
    if (steps) SetUpCamDialog(onDismiss = { steps = false })
    if (scanning) {
        CamCodeScanner(
            onFound = { cam ->
                scanning = false
                onCamLink(cam)
            },
            onDismiss = { scanning = false },
        )
    }
}

@Composable
private fun ChoiceHeader(text: String, top: androidx.compose.ui.unit.Dp = 0.dp) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = top, bottom = 4.dp),
    )
}

/** One way to add a camera: an icon, what it is, a line under it; the whole row is the button. */
@Composable
private fun AddCameraChoice(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, detail: String, onClick: () -> Unit) {
    val side = rememberWindowShape().isPhoneOnItsSide
    Row(
        Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .clickable(onClick = onClick)
            .padding(vertical = if (side) 6.dp else 10.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(24.dp))
        Spacer(Modifier.width(if (side) 14.dp else 20.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/**
 * Where a camera may show: the printers, then the shared groups. Groups stay hidden until
 * they are useful, so they are offered only with two printers or more, or once one exists.
 */
internal fun ownerChoices(printers: List<CameraPrinter>, groups: List<dev.skye.orcahandy.core.camera.CameraGroup>): List<OwnerChoice> =
    printers.map { OwnerChoice(CameraOwner(printerId = it.id), it.name) } +
        if (printers.size >= 2 || groups.isNotEmpty()) groups.map { OwnerChoice(CameraOwner(groupId = it.id), it.name) } else emptyList()

/** "Add a camera" from start to end: OrcaHandy Cam or another camera, then the form. */
@Composable
internal fun AddCameraFlow(
    owner: CameraOwner,
    owners: List<OwnerChoice>,
    onSave: (CustomCamera) -> Unit,
    onDismiss: () -> Unit,
    askOwner: Boolean = false,
) {
    var form by remember { mutableStateOf(false) }
    var prefill by remember { mutableStateOf<CamPrefill?>(null) }
    if (!form) {
        AddCameraChoiceDialog(
            onCamLink = {
                prefill = it
                form = true
            },
            onOther = { form = true },
            onDismiss = onDismiss,
        )
    } else {
        CameraEditorDialog(
            initial = null,
            owner = owner,
            onSave = onSave,
            onDismiss = onDismiss,
            prefill = prefill,
            owners = owners,
            askOwner = askOwner,
        )
    }
}


/** "Find cameras on this network": an ONVIF probe (3 s, under a multicast lock), then the cameras to pick from. */
@Composable
private fun OnvifFinder(onPick: (dev.skye.orcahandy.core.camera.OnvifDiscovery.Found) -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var searching by remember { mutableStateOf(false) }
    var results by remember { mutableStateOf<List<dev.skye.orcahandy.core.camera.OnvifDiscovery.Found>?>(null) }
    TextButton(
        enabled = !searching,
        onClick = {
            searching = true
            scope.launch {
                results = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    val wifi = context.applicationContext.getSystemService(android.net.wifi.WifiManager::class.java)
                    val lock = wifi?.createMulticastLock("orcahandy-onvif")?.apply { setReferenceCounted(false); runCatching { acquire() }.logFailure("OrcaCamera", "locking multicast for the camera search") }
                    try {
                        runCatching { dev.skye.orcahandy.core.camera.OnvifDiscovery.probe() }.logFailure("OrcaCamera", "searching the network for cameras").getOrDefault(emptyList())
                    } finally {
                        runCatching { lock?.release() }
                    }
                }
                searching = false
            }
        },
    ) { Text(if (searching) "Looking for cameras…" else "Find cameras on this network") }
    results?.let { list ->
        AppDialog(
            onDismissRequest = { results = null },
            title = { Text(if (list.isEmpty()) "No cameras answered" else "Cameras on this network") },
            text = {
                if (list.isEmpty()) {
                    Text("Type its address instead.")
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        list.forEach { found ->
                            TextButton(onClick = {
                                results = null
                                onPick(found)
                            }) {
                                Text(listOfNotNull(found.name ?: found.model, found.host).joinToString(" · "))
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { results = null }) { Text("Close") } },
        )
    }
}
