package dev.skye.orcahandy.app.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import dev.skye.orcahandy.app.AppearanceSettings
import dev.skye.orcahandy.app.OrcaHandyApplication
import dev.skye.orcahandy.app.ThemeMode
import dev.skye.orcahandy.app.slicer.SlicerEngine
import dev.skye.orcahandy.app.slicer.SlicerState
import dev.skye.orcahandy.app.ui.theme.OrcaTheme
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The Slicer's settings with some changed from the preset, in Orca's orange with the undo arrow, in the dark and the
 * light theme: made-up values, the list from Quality down, as in the settings sheet.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = OrcaHandyApplication::class)
class SlicerSettingsLookTest {
    private val preset = mapOf(
        "layer_height" to "0.2", "sparse_infill_density" to "15%", "sparse_infill_pattern" to "grid", "enable_support" to "0",
        "support_type" to "normal(auto)", "support_on_build_plate_only" to "0", "brim_type" to "auto_brim",
        "wall_loops" to "2", "top_shell_layers" to "5", "bottom_shell_layers" to "3",
    )
    private val changes = mapOf(
        "layer_height" to "0.28", "sparse_infill_density" to "40%", "enable_support" to "1", "support_type" to "tree(auto)",
        "wall_loops" to "5", "brim_type" to "no_brim",
    )

    @Test
    fun changedSettings() {
        Look.at("slicer-changed-dark", shapes = listOf(Look.Shape.PORT)) { ChangedList() }
        Look.at("slicer-changed-light", shapes = listOf(Look.Shape.PORT)) {
            OrcaTheme(AppearanceSettings(theme = ThemeMode.LIGHT, materialYou = false)) { ChangedList() }
        }
    }

    @Composable
    private fun ChangedList() {
        val state = SlicerState(
            engine = SlicerEngine.Mode.NATIVE_ARM64, processName = "0.20mm Standard @BBL P2S", defaults = preset, overrides = changes,
        )
        val src = plateSettings(state, { _, _ -> }, { })
        val actions = SlicerActions({}, {}, {}, {}, {}, {}, { _, _ -> }, {}, {}, {}, {}, {}, {}, {})
        // The sheet's own colour; the list starts at "Quality" (its 6th row: top, printer, filament, each with a header).
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surfaceContainerLow) {
            SlicerSettingsList(
                state, src, emptyList(), "Workshop P2S · Bambu Lab P2S, 0.4 mm nozzle", hasObjects = true, actions = actions,
                modifier = Modifier.fillMaxSize(), list = rememberLazyListState(5),
            )
        }
    }
}
