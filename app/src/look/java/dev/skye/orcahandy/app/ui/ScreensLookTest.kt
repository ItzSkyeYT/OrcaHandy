package dev.skye.orcahandy.app.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.background
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.ui.graphics.Color
import dev.skye.orcahandy.app.AppearanceSettings
import dev.skye.orcahandy.app.SetupState
import dev.skye.orcahandy.app.CameraSettings
import dev.skye.orcahandy.app.cloud.BambuCloud
import dev.skye.orcahandy.app.files.FileFacts
import dev.skye.orcahandy.app.files.FileItem
import dev.skye.orcahandy.app.files.FilePictures
import dev.skye.orcahandy.app.files.PrinterFileReader
import dev.skye.orcahandy.app.files.Timelapse
import dev.skye.orcahandy.app.slicer.SliceRecord
import dev.skye.orcahandy.app.slicer.SlicerModel
import dev.skye.orcahandy.app.stats.PrintStatsStore
import dev.skye.orcahandy.core.JobFile
import dev.skye.orcahandy.core.JobSource
import dev.skye.orcahandy.core.camera.CameraConfig
import dev.skye.orcahandy.core.camera.CameraKind
import dev.skye.orcahandy.core.camera.CustomCamera
import dev.skye.orcahandy.core.lan.LanPrinterForm
import dev.skye.orcahandy.core.slicer.scene.Mesh
import dev.skye.orcahandy.core.slicer.scene.StlWriter
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import kotlin.math.cos
import kotlin.math.sin

/** Every screen with made-up data, to look at by eye: see app/build.gradle.kts, "look". */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = dev.skye.orcahandy.app.OrcaHandyApplication::class)
class ScreensLookTest {
    private val host = SnackbarHostState()
    private val printers = listOf(MadeUp.printing, MadeUp.idle)

    @Test
    fun printersAndTheirPages() {
        Look.at("printers", AppTab.PRINTERS) {
            PrinterListScreen(
                ListScreenState(listOf(MadeUp.printing), "1 printing", true, MadeUp.account, null, false, false), host, {}, {}, {}, null, {}, {}, {}, {}, {}, {}, onCameraWall = {},
            )
        }
        Look.at("printers-two", AppTab.PRINTERS) {
            PrinterListScreen(ListScreenState(printers, "1 printing, 1 ready", true, MadeUp.account, null, false, true), host, {}, {}, {}, null, {}, {}, {}, {}, {}, {}, onCameraWall = {})
        }
        Look.at("printers-none", AppTab.PRINTERS) {
            PrinterListScreen(
                ListScreenState(emptyList(), "", false, BambuCloud.Account(BambuCloud.Phase.SIGNED_OUT), null, false, false), host, {}, {}, {}, null, {}, {}, {}, {}, {}, {}, onCameraWall = {},
            )
        }
        val page = DetailScreenState(
            MadeUp.printing, files = null, fileProblem = null, isBusy = false, isOnThisPhone = true, cameraUnavailable = "Tap to start the camera.", filament = MadeUp.filamentUi(),
        )
        Look.at("printer-printing") { PrinterDetailScreen(page, host, MadeUp.nothing()) }
        Look.at("printer-idle") { PrinterDetailScreen(page.copy(printer = MadeUp.idle), host, MadeUp.nothing()) }
        Look.at("printer-tiles") { PrinterDetailScreen(page.copy(filament = MadeUp.filamentUi(likeScreen = false)), host, MadeUp.nothing()) }
        // The steps before a print, and the air duct's mode switched by hand while idle.
        val preparing = MadeUp.printing.copy(
            statusLabel = "Preparing", stage = "Vibration compensation",
            job = MadeUp.printing.job?.copy(progress = null, percentText = null, remainingText = null),
            steps = listOf(
                dev.skye.orcahandy.core.PrintStep("Auto bed levelling", dev.skye.orcahandy.core.PrintStep.State.DONE),
                dev.skye.orcahandy.core.PrintStep("Heatbed preheating", dev.skye.orcahandy.core.PrintStep.State.DONE),
                dev.skye.orcahandy.core.PrintStep("Vibration compensation", dev.skye.orcahandy.core.PrintStep.State.NOW),
                dev.skye.orcahandy.core.PrintStep("Changing filament", dev.skye.orcahandy.core.PrintStep.State.NEXT),
                dev.skye.orcahandy.core.PrintStep("Calibrating extrusion flow", dev.skye.orcahandy.core.PrintStep.State.NEXT),
            ),
        )
        Look.at("printer-preparing") { PrinterDetailScreen(page.copy(printer = preparing), host, MadeUp.nothing()) }
        Look.at("printer-idle-mode") {
            PrinterDetailScreen(page.copy(printer = MadeUp.idle.copy(airductMode = "Cooling", airductChoices = listOf(0 to "Cooling", 1 to "Heating"))), host, MadeUp.nothing())
        }
        Look.at("move") { MoveScreen(MadeUp.idle, host, MadeUp.nothing(), camera = { m -> Box(m.background(Color(0xFF30343A))) }, onSetNozzle = {}, onBack = {}) }
        Look.at("filament-page", waitMs = 3000) { FilamentPage(MadeUp.filamentUi(), MadeUp.nothing(), onClose = {}) }
        Look.at("setup") { PrinterSetupScreen(SetupState(null, LanPrinterForm("", "", "", "")), {}, {}, {}, {}, {}) }
    }

    @Test
    fun cameras() {
        Look.at("wall") { CameraWallScreen(cameras, listOf(WallPrinter("p2s", "Workshop P2S", null, "Off now")), {}, {}, {}, onOpenPrinter = {}) }
        Look.at("wall-empty") { CameraWallScreen(CameraConfig(), emptyList(), {}, {}, {}, onOpenPrinter = {}) }
        Look.at("camera-sources") { CameraSourcesScreen(cameras, listOf(CameraPrinter("p2s", "Workshop P2S")), {}, {}) }
        val seen: @androidx.compose.runtime.Composable (dev.skye.orcahandy.core.camera.CustomCamera) -> Unit = { androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Brush.linearGradient(listOf(androidx.compose.ui.graphics.Color(0xFF46606B), androidx.compose.ui.graphics.Color(0xFFB98B4E), androidx.compose.ui.graphics.Color(0xFF2C6B45))))) }
        val cam = cameras.cameras.first().copy(pairing = "x")
        Look.at("motion-alerts", waitMs = 2500) {
            MotionAlertsPage(
                listOf(
                    cam.copy(motionAlerts = true, motionSchedule = dev.skye.orcahandy.core.camera.AlertSchedule(listOf(dev.skye.orcahandy.core.camera.AlertSchedule.Time((1..7).toSet(), 18 * 60, 8 * 60)))),
                    cam.copy(id = "two", name = "Back door", motionAlerts = false),
                ),
                dev.skye.orcahandy.core.QuietHours(22, 7), { _, _, _ -> }, { _, _ -> }, {}, {}, {}, {}, seen,
            )
        }
        Look.at("camera-editor") {
            CameraEditorDialog(initial = cameras.cameras[0], owner = CameraOwner(printerId = "p2s"), askOwner = false, owners = emptyList(), prefill = null, onSave = {}, onDismiss = {})
        }
    }

    private fun model(n: Int, name: String): SlicerModel {
        val file = File(RuntimeEnvironment.getApplication().cacheDir, "m$n/$name.stl").also { it.parentFile!!.mkdirs(); it.writeBytes(StlWriter.write(torus(30f + n * 3, 6f + n))) }
        return SlicerModel("m$n", name, file.path, file.length(), Look.NOW - n * 86_400_000L)
    }

    private val filePrinters = listOf(FilesPrinter("p2s", "Workshop P2S", online = true, listed = true, problem = null, canPrint = true))

    private fun files(): List<FileItem> {
        val names = listOf("Maze_Puzzle_Box_-_Honeycomb_design", "Laying_Whippet_Statue", "tray_half_print_2x", "Hex_Shelf_Modular", "fit-coupon", "stand-light-v2", "Fillet_(Radius)_Gauge")
        return listOf("Stanford_Bunny", "3DBenchy", "Knurled_Knob").mapIndexed { i, n -> FileItem.Model(model(i, n)) } +
            (0..5).map { i ->
                FileItem.Slice(
                    SliceRecord(
                        "s$i", "3DBenchy", model(i, "slice$i").path, "", 3960L + i * 600, 10.9 + i, 3610.0, 240, "0.20mm Standard @BBL P2S", "Bambu PETG Basic @BBL P2S", "#C12E1F",
                        "Textured PEI Plate", Look.NOW - i * 40_000_000L,
                    ),
                )
            } +
            listOf("Printer camera", "Side Cam", "Laying_Whippet_Statue").mapIndexed { i, n -> FileItem.Video(Timelapse("content://media/$i", "Maze_Puzzle_Box · $n", Look.NOW - i * 9_000_000L, 22_700_000, 21_800)) } +
            names.mapIndexed { i, n ->
                FileItem.OnPrinter("p2s", "Workshop P2S", JobFile("/cache/$n.gcode.3mf", "$n.gcode.3mf", 6_600_000L - i * 800_000, JobSource.PRINTER_STORAGE), FileFacts(13_000L - i * 1500, listOf(FileFacts.Filament("PLA", 79.3 - i * 9, "161616FF"))))
            }
    }

    private val nothingToFetch = PrinterFileReader({ _, _, _ -> emptyMap() }, { _, _, _, _ -> 0 }, { _, _, _ -> 0 }, File("build/look/none"))

    private val fileActions = FilesActions({ _, _ -> }, {}, {}, { _, _ -> }, { _, _ -> }, {}, { true }, {}, {}, {}, {}, { _, _ -> }, {})

    @Test
    fun filesAndSpools() {
        val items = files()
        val pictures = FilePictures(RuntimeEnvironment.getApplication(), nothingToFetch)
        // Made beforehand, so the cards have them.
        kotlinx.coroutines.runBlocking { pictures.fill(items.filter { it is FileItem.Model || it is FileItem.Slice }) }
        val choices = listOf(FilesChoice("g", "Maze Puzzle Box - Honeycomb design", listOf("content://media/0", "content://media/1")))
        Look.at("files", AppTab.FILES, waitMs = 2500) { FilesScreen(items, filePrinters, choices, emptyList(), pictures, fileActions) }
        // The pages inside are opened the way a tap does, by what the screen saves of itself.
        for ((name, page, file) in listOf(
            Triple("files-models", "kind:MODEL", null), Triple("files-slices", "kind:SLICE", null), Triple("files-timelapses", "kind:TIMELAPSE", null), Triple("files-printer", "printer:p2s", null),
            Triple("files-search", "search", null), Triple("file-model", "kind:MODEL", items.first { it is FileItem.Model }.key), Triple("file-slice", "kind:SLICE", items.first { it is FileItem.Slice }.key),
            Triple("file-video", "kind:TIMELAPSE", items.first { it is FileItem.Video }.key), Triple("file-on-printer", "printer:p2s", items.first { it is FileItem.OnPrinter }.key),
        )) Look.at(name, AppTab.FILES, waitMs = 1800) { FilesScreen(items, filePrinters, choices, emptyList(), pictures, fileActions, startPage = page, startFile = file) }
    }

    @Test
    fun settingsHelpAndAccount() {
        val state = SettingsState(
            AppearanceSettings(), CameraSettings(), true, MadeUp.account, listOf(MadeUp.printing), emptyList(), cameraCount = 2,
            stats = StatsInput(MadeUp.prints, emptyList(), PrintStatsStore.CloudHistory.LOADED, MadeUp.account, listOf(MadeUp.printing)), spools = MadeUp.spools, cams = cameras.cameras.take(1),
        )
        val actions = SettingsActions({}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {})
        Look.at("me", AppTab.ME) { SettingsScreen(state, null, actions) }
        for (section in SettingsSection.entries) Look.at("settings-${section.name.lowercase()}") { SettingsScreen(state, section, actions) }
        Look.at("help") { HelpScreen("1.1", MadeUp.account, {}, {}, {}) }
        val page = SignInPageHooks({}, {})
        Look.at("account") { AccountScreen(AccountScreenState(MadeUp.account, true, listOf(MadeUp.printing)), page, {}, {}, {}, {}, {}) }
        Look.at("account-out") { AccountScreen(AccountScreenState(BambuCloud.Account(BambuCloud.Phase.SIGNED_OUT), false), page, {}, {}, {}, {}, {}) }
    }

    @Test
    fun timelapses() {
        // Four since 18 Dec: the printer's own video ("Printer camera, Bambu's") comes beside the others. These pages draw
        // all black here: their videos are views this drawing can't show (the layout is in the code).
        val videos = listOf("Printer camera", "Side Cam", "Side Cam, wide", "Printer camera, Bambu's").mapIndexed { i, n -> dev.skye.orcahandy.app.media.TimelapseChoices.Video("content://media/$i", n) }
        for (n in 2..4) Look.at("timelapse-choice-$n") {
            TimelapseChoicePage(
                dev.skye.orcahandy.app.media.TimelapseChoices.Group("g", "p2s", "Workshop P2S", "Maze Puzzle Box - Honeycomb design", "k", Look.NOW, videos.take(n), attached = null), {}, {}, {},
            )
        }
        Look.at("timelapse-player") { TimelapsePlayer("content://media/1", {}, {}) }
    }

    @Test
    fun dialogs() {
        Look.at("dialog-stop") { StopPrintDialog("Maze_Puzzle_Box", {}, {}) }
        Look.at("dialog-nozzle") { TemperatureDialog(Heater.NOZZLE, 220, {}, {}) }
        Look.at("dialog-fan") { FanDialog("Part fan", 70, {}, {}) }
        Look.at("dialog-speed") { SpeedDialog(2, {}, {}) }
        Look.at("dialog-colour") { CustomColorDialog("C12E1FFF", {}, {}) }
        Look.at("dialog-add-printer") { AddPrinterDialog(MadeUp.account, {}, {}, {}) }
        Look.at("dialog-add-camera") { AddCameraChoiceDialog({}, {}, {}) }
        Look.at("dialog-add-shape") { dev.skye.orcahandy.app.ui.slicer3d.AddShapeDialog({}, {}) }
        Look.at("bar") { TabsFrame(AppTab.SLICER, true, {}) { Text("") } }
    }

    companion object {
        val cameras = CameraConfig(
            cameras = listOf(
                CustomCamera("cam", "Side Cam", CameraKind.RTSP, "rtsp://192.168.1.30:8554/", printerId = "p2s", pairing = "orcahandy-cam://pair?x", motionAlerts = true),
                CustomCamera("door", "Workshop door", CameraKind.SNAPSHOT, "http://192.168.1.31/shot.jpg"),
            ),
        )

        private fun torus(big: Float, small: Float, n: Int = 40, m: Int = 20): Mesh {
            val out = ArrayList<Float>()
            fun p(i: Int, j: Int): List<Float> {
                val u = 2 * Math.PI * i / n; val v = 2 * Math.PI * j / m; val r = big + small * cos(v)
                return listOf((r * cos(u)).toFloat(), (r * sin(u)).toFloat(), (small * sin(v) + small).toFloat())
            }
            for (i in 0 until n) for (j in 0 until m) listOf(p(i, j), p(i + 1, j), p(i + 1, j + 1), p(i, j), p(i + 1, j + 1), p(i, j + 1)).forEach(out::addAll)
            return Mesh(out.toFloatArray())
        }

        fun ring(): ByteArray = StlWriter.write(torus(30f, 8f))
    }
}
