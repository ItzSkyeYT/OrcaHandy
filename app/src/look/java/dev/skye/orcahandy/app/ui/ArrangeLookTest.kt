package dev.skye.orcahandy.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import dev.skye.orcahandy.app.AppearanceSettings
import dev.skye.orcahandy.app.OrcaHandyApplication
import dev.skye.orcahandy.app.ThemeMode
import dev.skye.orcahandy.app.slicer.SlicerEngine
import dev.skye.orcahandy.app.slicer.SlicerState
import dev.skye.orcahandy.app.ui.slicer3d.ArrangeNote
import dev.skye.orcahandy.app.ui.slicer3d.ArrangeOptionsBody
import dev.skye.orcahandy.app.ui.slicer3d.TowerWarning
import dev.skye.orcahandy.app.ui.theme.OrcaTheme
import dev.skye.orcahandy.core.slicer.scene.ArrangeSettings
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Arrange's options (Orca's arrange menu: spacing, turning, with printing one object at a time beside them) by layer and
 * by object, the word over the plate after an arrange and on a tapped purge tower, and "One object at a time" in the
 * settings list. Made-up values: a P2S whose print head needs 72 mm round each object.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = OrcaHandyApplication::class)
class ArrangeLookTest {
    /**
     * The app's pop-up grows in from the tap with an animation the PC drawing doesn't run (it stays see-through), so the
     * card is drawn here as it ends up, round the dialog's own contents ([ArrangeOptionsBody]), over the plate's grey.
     */
    @Test
    fun arrangeOptions() {
        Look.at("slicer-arrange-by-layer", shapes = listOf(Look.Shape.PORT)) { Card(false, ArrangeSettings(), gap = 2f, reach = null) }
        Look.at("slicer-arrange-by-object", shapes = listOf(Look.Shape.PORT)) { Card(true, ArrangeSettings(distance = 40f, rotate = true), gap = 72f, reach = 72f) }
        Look.at("slicer-arrange-light", shapes = listOf(Look.Shape.PORT)) {
            OrcaTheme(AppearanceSettings(theme = ThemeMode.LIGHT, materialYou = false)) { Card(false, ArrangeSettings(distance = 12f), gap = 12f, reach = null) }
        }
    }

    @Composable
    private fun Card(byObject: Boolean, settings: ArrangeSettings, gap: Float, reach: Float?) {
        Box(Modifier.fillMaxSize().background(Color(0xFF54545A))) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.6f)))
            Surface(
                shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier.align(Alignment.Center).padding(horizontal = 24.dp).widthIn(min = 280.dp, max = 400.dp),
            ) {
                Column(Modifier.padding(24.dp)) {
                    Text("Arrange", style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onSurface)
                    Box(Modifier.padding(top = 16.dp).heightIn(max = 520.dp)) {
                        CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurfaceVariant) {
                            ArrangeOptionsBody(byObject, settings, settings.distance, {}, gap, reach, {}, {})
                        }
                    }
                    Row(Modifier.fillMaxWidth().padding(top = 24.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                        TextButton(onClick = {}) { Text("Close") }
                        Button(onClick = {}) { Text("Arrange") }
                    }
                }
            }
        }
    }

    @Test
    fun wordsOverThePlate() {
        Look.at("slicer-arrange-words", shapes = listOf(Look.Shape.PORT)) {
            // The 3D view's grey (Orca's dark scene colour) behind them.
            Box(Modifier.fillMaxSize().background(Color(0xFF54545A)), contentAlignment = Alignment.TopCenter) {
                Column(Modifier.padding(top = 140.dp, start = 16.dp, end = 16.dp), verticalArrangement = Arrangement.spacedBy(24.dp)) {
                    ArrangeNote("Arranged 2 mm apart", onOptions = {})
                    ArrangeNote("One at a time, 72 mm apart · 1 to a new plate", onOptions = {})
                    ArrangeNote("Purge tower · 26 × 26 mm", onOptions = null)
                    TowerWarning(listOf("Wing"))
                    TowerWarning(listOf("Wing", "Nose", "Booster"))
                }
            }
        }
    }

    @Test
    fun oneObjectAtATimeInTheSettings() {
        Look.at("slicer-order-on", shapes = listOf(Look.Shape.PORT)) { OrderList(mapOf("print_sequence" to "by object")) }
        Look.at("slicer-order-off", shapes = listOf(Look.Shape.PORT)) { OrderList(emptyMap()) }
    }

    @Composable
    private fun OrderList(changes: Map<String, String>) {
        val preset = mapOf(
            "layer_height" to "0.2", "sparse_infill_density" to "15%", "sparse_infill_pattern" to "grid", "enable_support" to "0",
            "support_type" to "tree(auto)", "support_on_build_plate_only" to "0", "brim_type" to "no_brim",
            "wall_loops" to "2", "top_shell_layers" to "5", "bottom_shell_layers" to "3", "print_sequence" to "by layer",
        )
        val state = SlicerState(engine = SlicerEngine.Mode.NATIVE_ARM64, processName = "0.20mm Standard @BBL P2S", defaults = preset, overrides = changes)
        val src = plateSettings(state, { _, _ -> }, { })
        val actions = SlicerActions({}, {}, {}, {}, {}, {}, { _, _ -> }, {}, {}, {}, {}, {}, {}, {})
        // From "Support and adhesion" down (its 10th row), so "Print order" shows under it.
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surfaceContainerLow) {
            SlicerSettingsList(
                state, src, emptyList(), "Workshop P2S · Bambu Lab P2S, 0.4 mm nozzle", hasObjects = true, actions = actions,
                modifier = Modifier.fillMaxSize(), list = rememberLazyListState(9),
            )
        }
    }
}
