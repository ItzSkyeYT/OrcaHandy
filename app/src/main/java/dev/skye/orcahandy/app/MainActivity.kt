package dev.skye.orcahandy.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.skye.orcahandy.app.guest.G3Runner
import dev.skye.orcahandy.app.guest.G4Activity
import dev.skye.orcahandy.app.ui.OrcaHandyApp
import dev.skye.orcahandy.app.ui.theme.OrcaTheme
import dev.skye.orcahandy.core.sources.makerworld.MakerWorldLinks
import kotlinx.coroutines.flow.MutableStateFlow

class MainActivity : ComponentActivity() {
    /** Printer to open, from a notification tap; consumed once by the UI. */
    private val openPrinterRequest = MutableStateFlow<String?>(null)

    /** An OrcaHandy Cam pairing code scanned with the phone's camera (orcahandy-cam://pair?...); consumed once. */
    private val camPairingRequest = MutableStateFlow<String?>(null)

    /** A bottom tab to show ("slicer" from the slicing notification); consumed once. */
    private val openTabRequest = MutableStateFlow<String?>(null)

    /** A model opened with or shared to OrcaHandy, for the Slicer tab; consumed once. */
    private val openModelsRequest = MutableStateFlow<List<Uri>>(emptyList())

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null && isOtherTextShare(intent)) {
            // Text shared to OrcaHandy that holds no MakerWorld link: said so, and straight back to the app it came from.
            Toast.makeText(this, "Not a MakerWorld link", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        if (savedInstanceState == null) {
            openPrinterRequest.value = intent?.getStringExtra(EXTRA_PRINTER_ID)
            noteStartNext(intent)
            notePage(intent)
            noteMakerWorld(intent)
        }
        if (savedInstanceState == null) camPairingRequest.value = camPairingLink(intent)
        if (savedInstanceState == null) openTabRequest.value = intent?.getStringExtra(EXTRA_TAB)
        if (savedInstanceState == null) openModelsRequest.value = modelUris(intent)
        val preferences = AppPreferences(this)

        setContent {
            val appearance by (application as OrcaHandyApplication).container.settings.appearanceSettings
                .collectAsStateWithLifecycle()
            OrcaTheme(appearance) {
                val viewModel: PrintersViewModel = viewModel(factory = PrintersViewModel.Factory)
                val request by openPrinterRequest.collectAsStateWithLifecycle()
                val camPairing by camPairingRequest.collectAsStateWithLifecycle()
                val tab by openTabRequest.collectAsStateWithLifecycle()
                val models by openModelsRequest.collectAsStateWithLifecycle()
                OrcaHandyApp(
                    viewModel = viewModel,
                    preferences = preferences,
                    openPrinterRequest = request,
                    onOpenPrinterHandled = { openPrinterRequest.value = null },
                    camPairingLink = camPairing,
                    onCamPairingHandled = { camPairingRequest.value = null },
                    openTab = tab,
                    onOpenTabHandled = { openTabRequest.value = null },
                    openModels = models,
                    onOpenModelsHandled = { openModelsRequest.value = emptyList() },
                )
            }
        }
        if (savedInstanceState == null) runEmulatorGate(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra(EXTRA_PRINTER_ID)?.let { openPrinterRequest.value = it }
        noteStartNext(intent)
        notePage(intent)
        if (isOtherTextShare(intent)) {
            Toast.makeText(this, "Not a MakerWorld link", Toast.LENGTH_SHORT).show()
            moveTaskToBack(true)
            return
        }
        noteMakerWorld(intent)
        camPairingLink(intent)?.let { camPairingRequest.value = it }
        intent.getStringExtra(EXTRA_TAB)?.let { openTabRequest.value = it }
        modelUris(intent).takeIf { it.isNotEmpty() }?.let { openModelsRequest.value = it }
        runEmulatorGate(intent)
    }

    /** Emulator gates G3/G4; debug builds only, ignored otherwise. */
    private fun runEmulatorGate(intent: Intent?) {
        if (intent == null || !G3Runner.isDebuggable(this)) return
        if (intent.getStringExtra("orca.g3") == "run") G3Runner.launch(this, intent.getStringExtra("orca.g3.plugin"))
        if (intent.getStringExtra("orca.g4") == "run") startActivity(Intent(this, G4Activity::class.java))
    }

    /** 3D files opened with OrcaHandy (VIEW) or shared to it (SEND, one or several). */
    @Suppress("DEPRECATION") // getParcelableExtra(String): the typed one needs API 33
    private fun modelUris(intent: Intent?): List<Uri> = when (intent?.action) {
        Intent.ACTION_VIEW -> listOfNotNull(intent.data)
        Intent.ACTION_SEND -> listOfNotNull(intent.getParcelableExtra(Intent.EXTRA_STREAM) as? Uri)
        Intent.ACTION_SEND_MULTIPLE -> intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
        else -> emptyList()
    }.filter { it.scheme == "content" || it.scheme == "file" }

    /**
     * A makerworld.com link opened with OrcaHandy (VIEW) or shared to it as text (SEND): the
     * MakerWorld tab opens it, a model on our own screens, any other page on the website there.
     */
    private fun noteMakerWorld(intent: Intent?) {
        // The tab's website opens only https pages; the site sends http to https anyway.
        val link = makerWorldLink(intent)?.replaceFirst(Regex("^http://", RegexOption.IGNORE_CASE), "https://") ?: return
        dev.skye.orcahandy.app.ui.OpenRequests.makerWorldLink.value = link
        dev.skye.orcahandy.app.ui.OpenRequests.page.value = dev.skye.orcahandy.app.ui.OpenRequests.MAKERWORLD
    }

    private fun makerWorldLink(intent: Intent?): String? = when (intent?.action) {
        Intent.ACTION_VIEW -> intent.dataString?.takeIf(MakerWorldLinks::isMakerWorld)
        Intent.ACTION_SEND -> sharedText(intent)?.let(MakerWorldLinks::find)
        else -> null
    }

    private fun sharedText(intent: Intent): String? =
        intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()?.takeIf { intent.type?.startsWith("text/") == true }

    /**
     * Words shared to OrcaHandy (every text share offers it) that aren't a MakerWorld link. A shared file (a G-code is
     * text too) carries a stream and goes to the Slicer as before.
     */
    private fun isOtherTextShare(intent: Intent?): Boolean =
        intent?.action == Intent.ACTION_SEND && intent.type == "text/plain" && !intent.hasExtra(Intent.EXTRA_STREAM) &&
            makerWorldLink(intent) == null

    private fun camPairingLink(intent: Intent?): String? =
        intent?.data?.takeIf { it.scheme == "orcahandy-cam" }?.toString()

    /** A notification's own page ([EXTRA_OPEN]): the spools, the prints, the camera wall, a timelapse to play. */
    private fun notePage(intent: Intent?) {
        val page = intent?.getStringExtra(EXTRA_OPEN) ?: return
        intent.getStringExtra(EXTRA_VIDEO)?.let { dev.skye.orcahandy.app.ui.OpenRequests.video.value = it }
        dev.skye.orcahandy.app.ui.OpenRequests.page.value = page
    }

    /** The "Start next" button of a finished print's notification (issue #26): the queue asks about the plate. */
    private fun noteStartNext(intent: android.content.Intent?) {
        val printer = intent?.getStringExtra(EXTRA_PRINTER_ID) ?: return
        if (intent.getBooleanExtra(EXTRA_START_NEXT, false)) dev.skye.orcahandy.app.ui.QueueRequests.startNext.value = printer
        if (intent.getBooleanExtra(EXTRA_OPEN_CAMERA, false)) {
            dev.skye.orcahandy.app.ui.CameraRequests.camera.value = intent.getStringExtra(EXTRA_CAMERA_ID)
            dev.skye.orcahandy.app.ui.CameraRequests.open.value = printer
        }
    }
}

/** Which bottom tab to open, from a notification ("slicer"). */
const val EXTRA_TAB = "dev.skye.orcahandy.extra.TAB"
