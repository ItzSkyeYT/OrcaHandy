package dev.skye.orcahandy.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.skye.orcahandy.app.AppearanceSettings
import dev.skye.orcahandy.app.OrcaHandyApplication
import dev.skye.orcahandy.app.ThemeMode
import dev.skye.orcahandy.app.ui.makerworld.FreshStartCard
import dev.skye.orcahandy.app.ui.theme.OrcaTheme
import dev.skye.orcahandy.core.sources.makerworld.MwCategory
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * For you's fresh start: MakerWorld's categories to tap the first time, while the engine knows
 * nothing. Made-up category names in MakerWorld's style.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = OrcaHandyApplication::class)
class FreshStartLookTest {
    private val categories = listOf(
        "Toys & Games", "Household", "Hobby & DIY", "Tools", "Gadgets", "Art", "Fashion", "Education", "Miniatures",
        "Props & Cosplay", "Sports & Outdoor", "3D Printer", "Office", "Garden",
    ).mapIndexed { i, name -> MwCategory(100 + i, name, null, emptyList()) }

    @Test
    fun freshStart() {
        Look.at("mw-fresh-start", shapes = listOf(Look.Shape.PORT)) { Screen(emptySet()) }
        Look.at("mw-fresh-start-picked", shapes = listOf(Look.Shape.PORT)) { Screen(setOf(100, 103, 104)) }
        Look.at("mw-fresh-start-light", shapes = listOf(Look.Shape.PORT)) {
            OrcaTheme(AppearanceSettings(theme = ThemeMode.LIGHT, materialYou = false)) { Screen(setOf(100, 103, 104)) }
        }
    }

    @Composable
    private fun Screen(chosen: Set<Int>) {
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
            FreshStartCard(categories, chosen, {}, {}, {}, Modifier.align(Alignment.TopCenter).padding(12.dp))
        }
    }
}
