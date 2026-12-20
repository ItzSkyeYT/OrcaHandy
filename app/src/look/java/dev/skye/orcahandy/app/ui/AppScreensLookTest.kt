package dev.skye.orcahandy.app.ui

import androidx.compose.material3.SnackbarHostState
import dev.skye.orcahandy.app.OrcaHandyApplication
import dev.skye.orcahandy.app.slicer.SliceRecord
import dev.skye.orcahandy.app.ui.slicer3d.SlicerTab
import dev.skye.orcahandy.core.JobFile
import dev.skye.orcahandy.core.JobSource
import dev.skye.orcahandy.core.lan.BambuLanTransport
import dev.skye.orcahandy.core.lan.PlateDetails
import dev.skye.orcahandy.core.lan.PlateFilament
import dev.skye.orcahandy.core.lan.PrintFileDetails
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The screens that ask the app itself for something (its spools, its slicer): drawn inside the real one. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = OrcaHandyApplication::class)
class AppScreensLookTest {
    private val app get() = RuntimeEnvironment.getApplication() as OrcaHandyApplication

    @Test
    fun spoolsAndSettings() {
        Look.at("spools", AppTab.SPOOLS) { SpoolsPage(MadeUp.spools, { "Workshop P2S" }, onBack = null, nowMs = Look.NOW) }
        Look.at("spools-none", AppTab.SPOOLS) { SpoolsPage(emptyList(), { "" }, onBack = null, nowMs = Look.NOW) }
        Look.at("printer-settings") {
            PrinterSettingsScreen(
                PrinterSettingsState(MadeUp.printing, "192.168.1.20", "01P00A000000000"), SnackbarHostState(), PrinterSettingsActions({}, {}, {}, {}, {}, {}),
            ) { PrinterCamerasSection("p2s", "Workshop P2S", ScreensLookTest.cameras, {}) }
        }
    }

    @Test
    fun startPrint() {
        val file = JobFile("/cache/a.gcode.3mf", "Maze_Puzzle_Box.gcode.3mf", 6_600_000, JobSource.PRINTER_STORAGE)
        val wanted = listOf(PlateFilament(1, "PLA", "C12E1FFF", "GFA00", usedGrams = 79.3), PlateFilament(2, "PLA", "161616FF", "GFA00", usedGrams = 12.0))
        fun plate(n: Int) = PlateDetails(n, "Plate $n", 13_000, 91.3, wanted, "")
        Look.at("start-print-none") { StartPrintScreen("p2s", "Workshop P2S", file, MadeUp.filament, {}, {}) }
        for (n in 1..2) Look.at("start-print-$n", waitMs = 900) {
            StartPrintScreen("p2s", "Workshop P2S", file, MadeUp.filament, {}, {}, given = BambuLanTransport.FileInfo(PrintFileDetails((1..n).map(::plate), 2), emptyMap()))
        }
    }

    @Test
    fun slicer() {
        val slicer = app.container.slicer
        fun look(name: String) = Look.at(name, AppTab.SLICER, waitMs = 1500) {
            SlicerTab(slicer, emptyList(), "Workshop P2S, P2S", {}, {}, {}, null, {}, {}, {}, {})
        }
        look("slicer-empty")
        slicer.openModel("Stanford_Bunny.stl", from = "ring") { it.writeBytes(ScreensLookTest.ring()) }
        repeat(40) { if (slicer.plates.state.value.plate.objects.isEmpty()) { Thread.sleep(100); org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle() } }
        look("slicer-model")
        slicer.plates.selectAll()
        look("slicer-selected")
        slicer.openSlice(
            SliceRecord("s", "3DBenchy", "/none", "", 3960, 10.9, 3610.0, 240, "0.20mm Standard @BBL P2S", "Bambu PETG Basic @BBL P2S", "#C12E1F", "Textured PEI Plate", Look.NOW),
        )
        look("slicer-opened")
    }
}
