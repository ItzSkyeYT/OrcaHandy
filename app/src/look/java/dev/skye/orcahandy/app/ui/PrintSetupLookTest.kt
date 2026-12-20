package dev.skye.orcahandy.app.ui

import android.view.MotionEvent
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import dev.skye.orcahandy.app.OrcaHandyApplication
import dev.skye.orcahandy.app.files.FilePictures
import dev.skye.orcahandy.core.JobFile
import dev.skye.orcahandy.core.JobSource
import dev.skye.orcahandy.core.lan.BambuLanTransport
import dev.skye.orcahandy.core.lan.PlateDetails
import dev.skye.orcahandy.core.lan.PlateFilament
import dev.skye.orcahandy.core.lan.PrintFileDetails
import dev.skye.orcahandy.core.slicer.scene.Mat4
import dev.skye.orcahandy.core.slicer.scene.MeshPicture
import dev.skye.orcahandy.core.slicer.scene.PicturePart
import dev.skye.orcahandy.core.slicer.scene.Shape
import kotlinx.coroutines.delay
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * The print setup in the app's own look: a three-colour plate on the 3D AMS and on the tiles (Settings › Appearance), a
 * slice still going to the printer, one that didn't get there, and a file whose colours can't be read.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = OrcaHandyApplication::class)
class PrintSetupLookTest {
    private val app get() = RuntimeEnvironment.getApplication() as OrcaHandyApplication

    /** On the printer already: what the printer page, its queue and Files open. */
    private val onPrinter = JobFile("/cache/Shuttle_kit.gcode.3mf", "Shuttle_kit.gcode.3mf", 6_600_000, JobSource.PRINTER_STORAGE)

    /** A slice on the phone, set up from the Slicer while it goes to the printer. */
    private val slice = JobFile("/none/Shuttle_kit.gcode.3mf", "Shuttle_kit.gcode.3mf", 6_600_000, JobSource.PHONE)

    private val red = 0xFFC12E1F.toInt()
    private val black = 0xFF161616.toInt()
    private val blue = 0xFF0A2989.toInt()

    /** Plate 1 in three colours (the AMS's A3, A1 and A2), plate 2 in one; their pictures drawn as the Files tab draws a slice's. */
    private val file by lazy {
        val three = listOf(
            PlateFilament(1, "PLA", "C12E1FFF", "GFA00", usedGrams = 41.2),
            PlateFilament(2, "PLA", "161616FF", "GFA00", usedGrams = 23.5),
            PlateFilament(3, "PLA", "0A2989FF", "GFA00", usedGrams = 9.8),
        )
        val plates = listOf(
            PlateDetails(1, null, 13_020, 74.5, three, "Metadata/plate_1.png"),
            PlateDetails(2, null, 4_380, 30.1, listOf(PlateFilament(2, "PLA", "161616FF", "GFA00", usedGrams = 30.1)), "Metadata/plate_2.png"),
        )
        BambuLanTransport.FileInfo(
            PrintFileDetails(plates, 3),
            mapOf(1 to picture(Shape.BLOCK to red, Shape.CYLINDER to black, Shape.BALL to blue), 2 to picture(Shape.CONE to black)),
        )
    }

    /** One plate, one of its two filaments a material none of the spools holds: no spool is picked for it. */
    private val onePlate by lazy {
        val two = listOf(PlateFilament(1, "PLA", "C12E1FFF", "GFA00", usedGrams = 18.4), PlateFilament(2, "PETG-CF", "161616FF", "GFG98", usedGrams = 52.0))
        BambuLanTransport.FileInfo(
            PrintFileDetails(listOf(PlateDetails(1, null, 9_960, 70.4, two, "Metadata/plate_1.png")), 2),
            mapOf(1 to picture(Shape.CYLINDER to red, Shape.BLOCK to black)),
        )
    }

    private fun picture(vararg parts: Pair<Shape, Int>): ByteArray {
        val placed = parts.mapIndexed { i, (shape, colour) ->
            PicturePart(shape.mesh(30f), Mat4.translation((i - (parts.size - 1) / 2f) * 40f, 0f, 0f), colour)
        }
        val bitmap = FilePictures.bitmapOf(MeshPicture.render(placed, 256), 256)
        return java.io.ByteArrayOutputStream().also { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    private fun amsLikeScreen(on: Boolean) = app.container.settings.updateAppearance { it.copy(amsLikeScreen = on) }

    @Composable
    private fun Setup(on: JobFile, send: PrintSend? = null, given: BambuLanTransport.FileInfo? = file) =
        StartPrintScreen("p2s", "Workshop P2S", on, MadeUp.filament, {}, {}, given = given, send = send)

    @Test
    fun printSetup() {
        amsLikeScreen(true)
        Look.at("print-setup-ams3d", waitMs = 3000) { Setup(onPrinter) }
        amsLikeScreen(false)
        Look.at("print-setup-tiles", waitMs = 1200) { Setup(onPrinter) }
        amsLikeScreen(true)
        Look.at("print-setup-sending", waitMs = 3000) { Setup(slice, PrintSend.Sending(0.45f)) }
        Look.at("print-setup-failed", waitMs = 3000) { Setup(slice, PrintSend.Failed) }
        // Nothing can read it here (no printer on this network): Start waits until the AMS is off.
        Look.at("print-setup-unreadable", waitMs = 1200) { Setup(onPrinter, given = null) }
        // Away from home: the phone's own file, which Start uploads through Bambu Cloud.
        Look.at("print-setup-cloud", waitMs = 3000) { Setup(slice, PrintSend.Ready(slice)) }
        amsLikeScreen(false)
        Look.at("print-setup-one-plate", waitMs = 1200) { Setup(onPrinter, given = onePlate) }
        // In this test, not one of its own: a second test of the class draws its pop-up windows black.
        choicesStayWhenTheFileArrives()
        choicesStayThroughANewActivity()
        spoolsReportedAfterTheFile()
        amsLikeScreen(true)
    }

    /**
     * The printer's spools come after the file: on the tiles, an AMS without an external spool must show
     * (not an empty "External spool"), and Studio's match must fill the filaments then (not "Pick a spool" everywhere).
     */
    private fun spoolsReportedAfterTheFile() {
        amsLikeScreen(false)
        val amsOnly = MadeUp.filament.copy(external = emptyList())
        Look.at("print-setup-late-spools", waitMs = 3000) {
            var filament by remember { mutableStateOf<dev.skye.orcahandy.core.FilamentStatus?>(null) }
            LaunchedEffect(Unit) {
                delay(1200)
                filament = amsOnly
            }
            StartPrintScreen("p2s", "Workshop P2S", onPrinter, filament, {}, {}, given = file)
        }
        amsLikeScreen(true)
    }

    /**
     * Picks kept when Android makes the screen anew: plate 2 and A4 are tapped while the file goes, then the
     * activity is made again (as for a changed system font or language, or the app closed in the background; turning the
     * phone doesn't, the app handles that itself) and the file arrives meanwhile. The new screen must still have plate 2 and
     * A4, its red note, and Start on.
     */
    private fun choicesStayThroughANewActivity() {
        amsLikeScreen(false)
        // Outside the screen, as PrintSetups keeps it for the app's run.
        val send = kotlinx.coroutines.flow.MutableStateFlow<PrintSend>(PrintSend.Sending(0.3f))
        acrossANewActivity("print-setup-recreated", Look.Shape.LAND, content = {
            val now by send.collectAsState()
            Setup(slice, now)
        }, before = {
            tap(1495f, 345f) // plate 2
            frames(600)
            tap(783f, 560f) // A4's tile
        }, after = { send.value = PrintSend.Ready(onPrinter) })
        amsLikeScreen(true)
    }

    /**
     * As [Look.at], but with the activity made anew between [before] and [after] (Robolectric's recreate: the state saved,
     * a new activity given it), [content] set again in the new one.
     */
    @OptIn(com.github.takahirom.roborazzi.ExperimentalRoborazziApi::class)
    private fun acrossANewActivity(name: String, shape: Look.Shape, content: @Composable () -> Unit, before: () -> Unit, after: () -> Unit) {
        val file = "build/look/$name-${shape.name.lowercase()}.png"
        runCatching {
            RuntimeEnvironment.setQualifiers(shape.qualifiers)
            insets = androidx.core.view.WindowInsetsCompat.Builder().also(shape.insets).build()
            val controller = org.robolectric.Robolectric.buildActivity(androidx.activity.ComponentActivity::class.java)
            controller.get().setTheme(android.R.style.Theme_Material_NoActionBar)
            controller.setup()
            try {
                show(controller.get(), content)
                frames(1500)
                before()
                frames(600)
                val old = controller.get()
                controller.recreate()
                show(controller.get(), content)
                after()
                frames(2500)
                // The picture must be the new activity's setup alone: the old one gone, one setup window, the new activity's.
                fun android.content.Context.activity(): android.app.Activity? =
                    this as? android.app.Activity ?: (this as? android.content.ContextWrapper)?.baseContext?.activity()
                val setups = android.view.inspector.WindowInspector.getGlobalWindowViews()
                    .filter { it.isShown && (it.layoutParams as? android.view.WindowManager.LayoutParams)?.type == android.view.WindowManager.LayoutParams.TYPE_APPLICATION }
                println("LOOK $name: old activity destroyed ${old.isDestroyed}, new one ${old !== controller.get()}, setup windows ${setups.map { it.context.activity() === controller.get() }}")
                check(old.isDestroyed && old !== controller.get() && setups.size == 1 && setups[0].context.activity() === controller.get()) { "not the new activity's setup alone" }
                com.github.takahirom.roborazzi.captureScreenRoboImage(file)
            } finally {
                runCatching { controller.pause().stop().destroy() }
            }
        }.onSuccess { println("LOOK ok $file") }.onFailure { println("LOOK failed $file: $it") }
    }

    private var insets: androidx.core.view.WindowInsetsCompat? = null

    /** [content] in [activity], themed and provided for as [Look] does. */
    private fun show(activity: androidx.activity.ComponentActivity, content: @Composable () -> Unit) {
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(activity.window, false)
        activity.setContent {
            dev.skye.orcahandy.app.ui.theme.OrcaTheme(dev.skye.orcahandy.app.AppearanceSettings(theme = dev.skye.orcahandy.app.ThemeMode.DARK, materialYou = false, pureBlack = true)) {
                androidx.compose.runtime.CompositionLocalProvider(
                    LocalAppSnackbarHost provides androidx.compose.material3.SnackbarHostState(),
                    LocalNow provides androidx.compose.runtime.mutableLongStateOf(Look.NOW),
                    LocalAmsPainter provides dev.skye.orcahandy.app.AmsPictures(activity),
                ) {
                    androidx.compose.material3.Surface(
                        androidx.compose.ui.Modifier.fillMaxSize(), color = androidx.compose.material3.MaterialTheme.colorScheme.background,
                    ) { content() }
                }
            }
        }
    }

    /** Frames for [ms] of the test's own clock, the window insets given to every window as they come. */
    private fun frames(ms: Long) {
        val looper = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
        val until = System.currentTimeMillis() + ms
        do {
            insets?.let { set -> android.view.inspector.WindowInspector.getGlobalWindowViews().forEach { androidx.core.view.ViewCompat.dispatchApplyWindowInsets(it, set) } }
            looper.idleFor(java.time.Duration.ofMillis(100))
            Thread.sleep(20)
        } while (System.currentTimeMillis() < until)
    }

    /**
     * Choices made while the file is still going stay when it arrives. On a phone on its side with the tiles,
     * where all of it shows at once: plate 2 is tapped, then A4 for its filament (PETG, so its red note shows) while it
     * sends; then the file is on the printer. The picture must still have plate 2 and A4, with Start on.
     */
    private fun choicesStayWhenTheFileArrives() {
        amsLikeScreen(false)
        Look.at("print-setup-arrived", shapes = listOf(Look.Shape.LAND), waitMs = 4000) {
            var send by remember { mutableStateOf<PrintSend>(PrintSend.Sending(0.3f)) }
            LaunchedEffect(Unit) {
                delay(1200)
                tap(1495f, 345f) // plate 2 (pixels on the phone's shape on its side, as drawn here)
                delay(400)
                tap(783f, 560f) // A4's tile, for plate 2's one filament
                delay(400)
                send = PrintSend.Ready(onPrinter)
            }
            Setup(slice, send)
        }
        amsLikeScreen(true)
    }

    /** A finger down and up at ([x], [y]) on the setup's own window (a dialog's, over the activity's). */
    private fun tap(x: Float, y: Float) {
        runCatching {
            fun type(view: android.view.View) = (view.layoutParams as? android.view.WindowManager.LayoutParams)?.type
            val root = android.view.inspector.WindowInspector.getGlobalWindowViews()
                .last { it.isShown && type(it) == android.view.WindowManager.LayoutParams.TYPE_APPLICATION }
            val at = android.os.SystemClock.uptimeMillis()
            listOf(MotionEvent.ACTION_DOWN to at, MotionEvent.ACTION_UP to at + 60).forEach { (action, time) ->
                val event = MotionEvent.obtain(at, time, action, x, y, 0)
                root.dispatchTouchEvent(event)
                event.recycle()
            }
        }.onFailure { println("TAP failed at $x,$y: $it") }
    }
}
