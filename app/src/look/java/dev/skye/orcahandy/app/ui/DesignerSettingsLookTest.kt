package dev.skye.orcahandy.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.skye.orcahandy.app.AppearanceSettings
import dev.skye.orcahandy.app.OrcaHandyApplication
import dev.skye.orcahandy.app.ThemeMode
import dev.skye.orcahandy.app.slicer.SlicerEngine
import dev.skye.orcahandy.app.slicer.SlicerState
import dev.skye.orcahandy.app.ui.makerworld.TakeOffer
import dev.skye.orcahandy.app.ui.makerworld.TakeSheetContent
import dev.skye.orcahandy.app.ui.theme.OrcaTheme
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A MakerWorld profile in the Slicer with its designer's settings: "by the designer" under the
 * ones the designer changed, not under the owner's own change (the walls here), and what the designer changed at the top;
 * then the take sheet for a profile made for another printer, with its line over Set up a print… (§5.3). Made-up values,
 * the carabiner's changes.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = OrcaHandyApplication::class)
class DesignerSettingsLookTest {
    private val preset = mapOf(
        "layer_height" to "0.2", "sparse_infill_density" to "15%", "sparse_infill_pattern" to "grid", "enable_support" to "0",
        "support_type" to "normal(auto)", "support_on_build_plate_only" to "0", "brim_type" to "no_brim",
        "wall_loops" to "2", "top_shell_layers" to "5", "bottom_shell_layers" to "3",
    )
    private val designer = mapOf(
        "bottom_shell_layers" to "6", "brim_type" to "outer_only", "ironing_type" to "topmost", "seam_position" to "random",
        "sparse_infill_density" to "40%", "wall_loops" to "5",
    )

    @Test
    fun theDesignersSettings() {
        Look.at("designer-settings-dark", shapes = listOf(Look.Shape.PORT)) { DesignerList(5) }
        Look.at("designer-settings-top", shapes = listOf(Look.Shape.PORT)) { DesignerList(2) }
        Look.at("designer-settings-light", shapes = listOf(Look.Shape.PORT)) {
            OrcaTheme(AppearanceSettings(theme = ThemeMode.LIGHT, materialYou = false)) { DesignerList(5) }
        }
    }

    @Composable
    private fun DesignerList(from: Int) {
        // The owner put the walls at 4 after opening it: changed, but theirs.
        val state = SlicerState(
            engine = SlicerEngine.Mode.NATIVE_ARM64, processName = "0.20mm Standard @BBL P2S", defaults = preset,
            overrides = designer + ("wall_loops" to "4"), designer = designer,
        )
        val src = plateSettings(state, { _, _ -> }, { })
        val actions = SlicerActions({}, {}, {}, {}, {}, {}, { _, _ -> }, {}, {}, {}, {}, {}, {}, {})
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surfaceContainerLow) {
            SlicerSettingsList(
                state, src, emptyList(), "Workshop P2S · Bambu Lab P2S, 0.4 mm nozzle", hasObjects = true, actions = actions,
                modifier = Modifier.fillMaxSize(), list = rememberLazyListState(from),
            )
        }
    }

    @Test
    fun anotherPrintersProfile() {
        val offer = TakeOffer(
            title = "Laying Whippet", designer = "BedSlinger", licence = "Standard Digital File License",
            profile = "0.08mm layer, 2 walls, 15% infill", picture = null,
            facts = listOf("Made for an X1 Carbon", "5 h 40 min", "61 g"), madeForYours = false, coming = null,
            printNote = "Made for an X1 Carbon. Printer-specific settings are left out.",
        )
        Look.at("designer-take-other-printer", shapes = listOf(Look.Shape.PORT)) { Sheet { TakeSheetContent(offer, {}, {}, {}) } }
        Look.at("designer-take-yours", shapes = listOf(Look.Shape.PORT)) {
            Sheet { TakeSheetContent(offer.copy(facts = listOf("Made for your P2S", "5 h 40 min", "61 g"), madeForYours = true, printNote = null), {}, {}, {}) }
        }
    }

    @Composable
    private fun Sheet(content: @Composable () -> Unit) {
        Box(Modifier.fillMaxSize()) {
            Surface(
                shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth(),
            ) {
                Column(Modifier.navigationBarsPadding().padding(top = 24.dp)) { content() }
            }
        }
    }
}
