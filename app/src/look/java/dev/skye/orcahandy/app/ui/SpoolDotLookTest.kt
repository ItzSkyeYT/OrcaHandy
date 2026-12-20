package dev.skye.orcahandy.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import dev.skye.orcahandy.app.AppearanceSettings
import dev.skye.orcahandy.app.OrcaHandyApplication
import dev.skye.orcahandy.app.ThemeMode
import dev.skye.orcahandy.app.ui.theme.OrcaTheme
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The object's toolbar with its spool dot numbered as in the spool list, to show which one from the list is selected
 * (black PLA in A1 and black PETG in A4 looked the same). The AMS: black, blue and red PLA, black PETG; then white and
 * yellow for the dark number.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = OrcaHandyApplication::class)
class SpoolDotLookTest {
    private val spools = listOf("#000000", "#0A2989", "#C12E1F", "#000000", "#FFFFFF", "#F4EE2A").mapIndexed { i, c -> c to i + 1 }

    /** More AMS units and the external spool: two digits (four AMS 2 Pro and the external spool make 17). */
    private val many = listOf("#000000" to 9, "#FFFFFF" to 12, "#C12E1F" to 17)

    @Test
    fun spoolDot() {
        Look.at("slicer-spool-dot", shapes = listOf(Look.Shape.PORT)) { Toolbars() }
        Look.at("slicer-spool-dot-light", shapes = listOf(Look.Shape.PORT)) {
            OrcaTheme(AppearanceSettings(theme = ThemeMode.LIGHT, materialYou = false)) { Toolbars() }
        }
        Look.at("slicer-spool-dot-many", shapes = listOf(Look.Shape.PORT)) { Toolbars(many) }
    }

    @Composable
    private fun Toolbars(dots: List<Pair<String, Int>> = spools) {
        // Over the plate's grey, one toolbar per spool picked.
        Box(Modifier.fillMaxSize().background(Color(0xFF54545A))) {
            Column(Modifier.align(Alignment.Center), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                dots.forEach { (colour, number) -> Toolbar(colour, number) }
            }
        }
    }

    @Composable
    private fun Toolbar(colour: String, number: Int) {
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.secondaryContainer, contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            shadowElevation = 3.dp,
        ) {
            Row(Modifier.padding(horizontal = 6.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                listOf(OrcaIcons.Move, OrcaIcons.Rotate, OrcaIcons.Scale, OrcaIcons.LayFlat, OrcaIcons.Orient).forEach { icon ->
                    Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) { Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp)) }
                }
                Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) { ColourDot(colour, size = 24, number = number) }
                Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) { Icon(OrcaIcons.Delete, contentDescription = null, modifier = Modifier.size(20.dp)) }
            }
        }
    }
}
