package dev.skye.orcahandy.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import dev.skye.orcahandy.app.AppearanceSettings
import dev.skye.orcahandy.app.OrcaHandyApplication
import dev.skye.orcahandy.app.ThemeMode
import dev.skye.orcahandy.app.ui.theme.OrcaTheme
import dev.skye.orcahandy.core.stats.FilamentUse
import dev.skye.orcahandy.core.stats.PrintRecord
import dev.skye.orcahandy.core.stats.PrintResult
import dev.skye.orcahandy.core.stats.PrintSource
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A print opened from Your prints (the list says 74 g for each half): its grams to the tenth, each filament, layers and
 * timelapse.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = OrcaHandyApplication::class)
class PrintDetailsLookTest {
    private val today = System.currentTimeMillis().let { it - it % 86_400_000L } + 11 * 3_600_000L

    private val hexSpool = PrintRecord(
        id = "hex-2", source = PrintSource.THIS_PHONE, printerId = "p2s", printerName = "Workshop P2S", jobName = "Reusable_Hex_Spool",
        startedAtEpochMs = today + 33 * 60_000L, endedAtEpochMs = today + 33 * 60_000L + 167 * 60_000L, result = PrintResult.FINISHED,
        totalLayers = 204, weightGrams = 74.31,
        filaments = listOf(FilamentUse("PETG Basic", "#000000", 74.31, tray = 3)), timelapse = "content://video",
    )

    private val shuttle = PrintRecord(
        id = "shuttle", source = PrintSource.THIS_PHONE, printerId = "p2s", printerName = "Workshop P2S", jobName = "Space Shuttle Kit (plate 2)",
        startedAtEpochMs = today - 26 * 3_600_000L, endedAtEpochMs = today - 21 * 3_600_000L, result = PrintResult.FINISHED,
        totalLayers = 512, weightGrams = 143.62,
        filaments = listOf(
            FilamentUse("PLA Basic", "#FFFFFF", 88.4, tray = 0),
            FilamentUse("PLA Basic", "#0A2989", 31.07, tray = 1),
            FilamentUse("PLA Basic", "#C12E1F", 22.9, tray = 2),
            FilamentUse("PLA Basic", "#000000", 1.25, tray = 254),
        ),
    )

    @Test
    fun printDetails() {
        Look.at("print-details-hex", shapes = listOf(Look.Shape.PORT)) { Sheet(hexSpool) }
        Look.at("print-details-colours", shapes = listOf(Look.Shape.PORT)) { Sheet(shuttle) }
        Look.at("print-details-light", shapes = listOf(Look.Shape.PORT)) {
            OrcaTheme(AppearanceSettings(theme = ThemeMode.LIGHT, materialYou = false)) { Sheet(shuttle) }
        }
    }

    /** As the sheet shows it: at the bottom of the screen, its top corners rounded. */
    @Composable
    private fun Sheet(print: PrintRecord) {
        Box(Modifier.fillMaxSize()) {
            Surface(
                Modifier.fillMaxWidth().align(Alignment.BottomCenter),
                shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
            ) {
                Box(Modifier.padding(top = 28.dp)) { PrintDetails(print, "Workshop P2S") {} }
            }
        }
    }
}
