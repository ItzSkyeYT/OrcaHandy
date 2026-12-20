package dev.skye.orcahandy.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

// A file of its own: Your prints' details sheet uses the dot too, and the iPhone build takes StatsScreen.kt but
// not SlicerScreen.kt (ios-app/android-ui-files.txt), so the sheet broke the iPhone build.

/**
 * A spool's colour. [number], when given, is its place in the list of spools, in white or black as the colour needs
 * (so black PLA and black PETG don't look the same on the object's spool dot).
 */
@Composable
internal fun ColourDot(colour: String?, size: Int = 32, number: Int? = null) {
    val fill = colour?.let(::parseColour) ?: MaterialTheme.colorScheme.surfaceVariant
    Box(
        Modifier
            .size(size.dp)
            .background(fill, CircleShape)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        if (number != null) {
            // In the dot's own size, not the phone's text size: a big font setting would spill out of it.
            val digits = with(androidx.compose.ui.platform.LocalDensity.current) { (size * if (number < 10) 0.56f else 0.44f).dp.toSp() }
            Text(
                "$number",
                color = if (fill.luminance() < 0.5f) Color.White else Color(0xFF1B1B1F),
                fontSize = digits,
                lineHeight = digits,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
            )
        }
    }
}

/** "#F2754E", "F2754EFF" (the AMS's RRGGBBAA) to a colour. */
internal fun parseColour(text: String): Color? {
    val hex = text.removePrefix("#")
    val rgb = hex.take(6).toLongOrNull(16) ?: return null
    if (hex.length < 6) return null
    return Color(0xFF000000 or rgb)
}
