package dev.skye.orcahandy.cam

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.FilledTonalButton
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.WindowInsets
import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.os.Build
import android.os.Bundle
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import dev.skye.orcahandy.camcore.CAM_RTSP_PATH
import dev.skye.orcahandy.camcore.CamPairing
import dev.skye.orcahandy.camcore.Pairing

/** Cam's screen: the preview, start and stop, pairing and the few settings, in OrcaHandy's look. */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val startNow = intent?.getBooleanExtra(EXTRA_START, false) == true
        setContent {
            CamTheme {
                // The whole screen (a grey band showed under the content on a test phone).
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { CamScreen(startNow) }
            }
        }
    }

    companion object {
        /** Opened from the after-restart notification: start the camera at once. */
        const val EXTRA_START = "start"
    }
}

@Composable
private fun CamScreen(startNow: Boolean) {
    val context = LocalContext.current
    val state by CamLink.state.collectAsStateWithLifecycle()
    val store = remember { CamSettingsStore(context) }
    var settings by remember { mutableStateOf(store.load()) }
    var showPairing by rememberSaveable { mutableStateOf(false) }
    // Until OrcaHandy has watched once, the screen walks through setting up; after that it stays out of the way.
    val prefs = remember { context.getSharedPreferences("cam", android.content.Context.MODE_PRIVATE) }
    var watchedOnce by remember { mutableStateOf(prefs.getBoolean(KEY_WATCHED, false)) }
    val watching = state.rtspViewers + state.mjpegViewers + state.remoteViewers
    LaunchedEffect(watching) {
        if (watching > 0 && !watchedOnce) {
            watchedOnce = true
            prefs.edit().putBoolean(KEY_WATCHED, true).apply()
        }
    }

    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    val askCamera = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) CamService.start(context)
    }
    val start = {
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            CamService.start(context)
        } else {
            askCamera.launch(Manifest.permission.CAMERA)
        }
    }
    LaunchedEffect(startNow) { if (startNow) start() }

    val on = CamLink.controls != null || state.running
    Column(
        Modifier
            // Clear of the status and navigation bars (the app draws edge to edge on Android 15 and newer).
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("OrcaHandy Cam", style = MaterialTheme.typography.headlineSmall)
                Text(settings.name, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            CamStatusPill(
                when {
                    state.problem != null -> "Problem"
                    !on -> "Stopped"
                    !state.running -> "Starting"
                    watching == 0 -> "Ready"
                    else -> "Live · $watching"
                },
                when {
                    state.problem != null -> PillTone.ERROR
                    on && state.running && watching > 0 -> PillTone.LIVE
                    on -> PillTone.READY
                    else -> PillTone.OFF
                },
            )
        }
        state.problem?.let { problem ->
            Surface(color = MaterialTheme.colorScheme.errorContainer, contentColor = MaterialTheme.colorScheme.onErrorContainer, shape = RoundedCornerShape(16.dp)) {
                Text(problem, modifier = Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium)
            }
        }
        // Cam stays as basic as possible; every control lives in OrcaHandy on the main phone.
        // The picture stays, to aim the phone at the printer.
        if (on) Preview()
        if (!watchedOnce) SetUpSteps(cameraOn = on && state.running, codeShown = showPairing)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (on) {
                FilledTonalButton(onClick = { CamService.stop(context) }, modifier = Modifier.weight(1f)) { Text("Stop") }
            } else {
                Button(onClick = start, modifier = Modifier.weight(1f)) { Text("Start the camera") }
            }
            OutlinedButton(onClick = { showPairing = !showPairing }, modifier = Modifier.weight(1f)) {
                Text(if (showPairing) "Hide the code" else "Pairing code", maxLines = 1)
            }
        }
        // The phone's own addresses, whether or not the camera runs (it said "not on a network" on Wi-Fi).
        if (showPairing) PairingCard(settings, state.addresses.ifEmpty { remember(state.running) { CamService.addresses() } })
        Text(
            "Controls are in OrcaHandy.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        CamSettingsCard(settings) { changed -> settings = changed.also(store::save) }
    }
}

private const val KEY_WATCHED = "watched_once"

private enum class PillTone { LIVE, READY, OFF, ERROR }

/** A rounded status label, as OrcaHandy's: live in the primary colour, a problem in red. */
@Composable
private fun CamStatusPill(label: String, tone: PillTone) {
    val scheme = MaterialTheme.colorScheme
    val (container, content) = when (tone) {
        PillTone.LIVE -> scheme.primaryContainer to scheme.onPrimaryContainer
        PillTone.READY -> scheme.secondaryContainer to scheme.onSecondaryContainer
        PillTone.OFF -> scheme.surfaceContainerHighest to scheme.onSurfaceVariant
        PillTone.ERROR -> scheme.errorContainer to scheme.onErrorContainer
    }
    Surface(shape = CircleShape, color = container, contentColor = content) {
        Text(label, modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp), style = MaterialTheme.typography.labelLarge)
    }
}

/** First run: the three steps to pair, each ticked off as it happens. */
@Composable
private fun SetUpSteps(cameraOn: Boolean, codeShown: Boolean) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = RoundedCornerShape(24.dp)) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Set up", style = MaterialTheme.typography.titleMedium)
            SetUpStep(1, "Start the camera and point this phone at the printer.", done = cameraOn)
            SetUpStep(2, "On your main phone, in OrcaHandy: Add a camera, then Scan its code.", done = false)
            SetUpStep(3, "Here, tap Pairing code and hold it up to the main phone.", done = codeShown)
            Text(
                "Same Wi-Fi the first time. After that, it works away from home too.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun SetUpStep(number: Int, text: String, done: Boolean) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Surface(
            shape = CircleShape,
            color = if (done) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHighest,
            contentColor = if (done) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(28.dp),
        ) {
            Box(contentAlignment = Alignment.Center) { Text(if (done) "✓" else "$number", style = MaterialTheme.typography.labelLarge) }
        }
        Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
    }
}

/** The few settings Cam keeps, in a card. */
@Composable
private fun CamSettingsCard(settings: CamSettings, onChange: (CamSettings) -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = RoundedCornerShape(24.dp)) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text("Settings", style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(
                value = settings.name,
                onValueChange = { name -> onChange(settings.copy(name = name.replace("\n", "").take(40))) },
                singleLine = true,
                label = { Text("Name") },
                supportingText = { Text("Pair again after changing it.") },
                modifier = Modifier.fillMaxWidth(),
            )
            SettingSwitch(
                "No password on the home network",
                "For apps that can't pair, like OrcaSlicer. Applies on next start.",
                settings.openOnHomeNetwork,
            ) { open -> onChange(settings.copy(openOnHomeNetwork = open)) }
            SettingSwitch(
                "Reachable away from home",
                "Paired phones only, encrypted with the pairing code. Applies on next start.",
                settings.remote,
            ) { remote -> onChange(settings.copy(remote = remote)) }
            SettingSwitch(
                "Offer to start after a restart",
                "A notification to tap",
                settings.startOnBoot,
            ) { boot -> onChange(settings.copy(startOnBoot = boot)) }
        }
    }
}

@Composable
private fun SettingSwitch(title: String, summary: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

/** The camera's own picture, while the screen is open (the service draws into it), to aim the phone. */
@Composable
private fun Preview() {
    Box(
        Modifier
            .fillMaxWidth()
            .aspectRatio(16f / 9f)
            .clip(RoundedCornerShape(24.dp))
            .background(Color.Black),
    ) {
        AndroidView(
            modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f),
            factory = { context ->
                SurfaceView(context).apply {
                    // A size every camera can draw at; the view scales it.
                    holder.setFixedSize(1280, 720)
                    holder.addCallback(object : SurfaceHolder.Callback {
                        override fun surfaceCreated(holder: SurfaceHolder) = Unit
                        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                            CamLink.previewSurface = holder.surface
                        }
                        override fun surfaceDestroyed(holder: SurfaceHolder) {
                            CamLink.previewSurface = null
                        }
                    })
                }
            },
            onRelease = { CamLink.previewSurface = null },
        )
    }
}

/** The QR code OrcaHandy scans, and the addresses for apps that take a link. */
@Composable
private fun PairingCard(settings: CamSettings, addresses: List<String>) {
    if (addresses.isEmpty()) {
        Text("Not on a network yet: connect to Wi-Fi to pair.")
        return
    }
    val link = remember(settings, addresses) {
        // Everything a viewer needs, at home or away, in one QR code:
        // every address, the remote room's relays and the TURN relay.
        CamPairing.link(
            Pairing(
                name = settings.name,
                hosts = (addresses + CamService.ipv6Addresses()).distinct(),
                rtspPort = settings.rtspPort,
                httpPort = settings.httpPort,
                password = settings.password,
                id = settings.id,
                remote = settings.remote,
                relays = if (settings.remote) dev.skye.orcahandy.camcore.remote.NostrSignal.DEFAULT_RELAYS else emptyList(),
                turnUrl = settings.turnUrl,
                turnUser = settings.turnUser,
                turnPassword = settings.turnPassword,
            ),
        )
    }
    val qr = remember(link) { qrBitmap(link, 720) }
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = RoundedCornerShape(24.dp)) {
    Column(Modifier.padding(20.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("In OrcaHandy: Add a camera, then Scan its code.", style = MaterialTheme.typography.titleMedium)
        Box(Modifier.align(Alignment.CenterHorizontally).clip(RoundedCornerShape(16.dp)).background(Color.White).padding(12.dp)) {
            Image(qr.asImageBitmap(), contentDescription = "Pairing code", modifier = Modifier.size(260.dp))
        }
        Spacer(Modifier.height(4.dp))
        Text("For other apps:", style = MaterialTheme.typography.titleSmall)
        addresses.forEach { host ->
            Text("rtsp://$host:${settings.rtspPort}$CAM_RTSP_PATH", style = MaterialTheme.typography.bodySmall)
            Text("http://$host:${settings.httpPort}/", style = MaterialTheme.typography.bodySmall)
        }
        Text(
            "User name orcahandy. Anyone who sees the code can watch.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    }
}

private fun qrBitmap(text: String, size: Int): Bitmap {
    val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, mapOf(EncodeHintType.MARGIN to 1))
    val pixels = IntArray(size * size) { if (matrix[it % size, it / size]) AndroidColor.BLACK else AndroidColor.WHITE }
    return Bitmap.createBitmap(pixels, size, size, Bitmap.Config.RGB_565)
}
