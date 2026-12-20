package dev.skye.orcahandy.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.skye.orcahandy.core.FilamentSlot

/*
 * OrcaHandy's own drawing of spools, in the spirit of Bambu Handy's Filament card: a spool
 * seen from the side, its filament in the spool's colour.
 */

/** A spool's colour from RRGGBBAA; null when unset (no opacity) or not a colour. */
fun spoolColor(rgba: String?): Color? {
    val hex = rgba?.takeIf { it.length == 8 } ?: return null
    val value = hex.toLongOrNull(16) ?: return null
    val alpha = (value and 0xFF).toInt()
    if (alpha == 0) return null
    return Color(
        red = ((value ushr 24) and 0xFF).toInt(),
        green = ((value ushr 16) and 0xFF).toInt(),
        blue = ((value ushr 8) and 0xFF).toInt(),
        alpha = 255,
    )
}

/** RRGGBBAA for a picked colour, fully opaque. */
fun Color.toRgba(): String {
    fun part(v: Float) = Math.round(v * 255).coerceIn(0, 255).toString(16).padStart(2, '0')
    return (part(red) + part(green) + part(blue) + "FF").uppercase()
}

/** Text that reads on [background]. */
fun onSpool(background: Color): Color = if (background.luminance() > 0.45f) Color(0xFF141414) else Color.White

/**
 * One spool from the side: the back flange, the filament in its [color] (or several colours), the
 * front flange with its hub. [present] false draws an empty slot; null [color] an unknown filament.
 */
@Composable
fun SpoolDrawing(
    color: Color?,
    present: Boolean,
    modifier: Modifier = Modifier,
    colors: List<Color> = emptyList(),
    width: Dp = 64.dp,
    height: Dp = 84.dp,
    content: @Composable () -> Unit = {},
) {
    val flangeBack = MaterialTheme.colorScheme.surfaceContainerHighest
    val flangeFront = lerp(MaterialTheme.colorScheme.outline, MaterialTheme.colorScheme.surface, 0.35f)
    val hub = MaterialTheme.colorScheme.surfaceContainerLowest
    val outline = MaterialTheme.colorScheme.outline
    val unknown = MaterialTheme.colorScheme.surfaceVariant
    Box(modifier.size(width, height), contentAlignment = Alignment.CenterStart) {
        Canvas(Modifier.matchParentSize()) {
            val w = size.width
            val h = size.height
            val flangeW = w * 0.34f
            // Back flange, its rim showing at the left.
            drawOval(flangeBack, topLeft = Offset(w * 0.06f, 0f), size = Size(flangeW, h))
            val top = h * 0.12f
            val bottom = h * 0.88f
            val left = w * 0.06f + flangeW / 2
            val right = w * 0.70f
            if (present) {
                val fills = colors.ifEmpty { listOfNotNull(color) }.ifEmpty { listOf(unknown) }
                val bandW = (right - left) / fills.size
                fills.forEachIndexed { index, fill ->
                    val brush = Brush.verticalGradient(
                        listOf(lerp(fill, Color.White, 0.18f), fill, lerp(fill, Color.Black, 0.35f)),
                        startY = top,
                        endY = bottom,
                    )
                    drawRect(brush, topLeft = Offset(left + bandW * index, top), size = Size(bandW + 1f, bottom - top))
                }
                // A faint edge, so a black spool still shows on a dark page.
                drawRect(outline.copy(alpha = 0.45f), topLeft = Offset(left, top), size = Size(right - left, bottom - top), style = Stroke(width = 1.5f))
                // The filament's rounded end against the back flange.
                drawOval(
                    Brush.verticalGradient(listOf(lerp(fills.first(), Color.Black, 0.15f), lerp(fills.first(), Color.Black, 0.45f))),
                    topLeft = Offset(left - flangeW * 0.32f, top),
                    size = Size(flangeW * 0.64f, bottom - top),
                )
            } else {
                drawRoundRect(
                    outline,
                    topLeft = Offset(left, top),
                    size = Size(right - left, bottom - top),
                    cornerRadius = CornerRadius(6f, 6f),
                    style = Stroke(width = 2f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 6f))),
                )
            }
            // Front flange and its hub.
            drawOval(flangeFront, topLeft = Offset(right - flangeW / 2, 0f), size = Size(flangeW * 1.05f, h))
            drawOval(
                Brush.horizontalGradient(listOf(hub, flangeFront)),
                topLeft = Offset(right - flangeW * 0.08f, h * 0.38f),
                size = Size(flangeW * 0.36f, h * 0.24f),
            )
        }
        Box(Modifier.padding(start = width * 0.22f).fillMaxHeight(), contentAlignment = Alignment.Center) { content() }
    }
}

/** What is left, as a thin bar in the spool's colour (Handy's bar above the spool). */
@Composable
fun RemainBar(percent: Int?, color: Color?, modifier: Modifier = Modifier) {
    val track = MaterialTheme.colorScheme.surfaceContainerHighest
    val edge = MaterialTheme.colorScheme.outline
    // The filled part keeps the filament's colour, ringed in the text colour: a black or dark blue spool on
    // the dark track was nearly invisible.
    val ring = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f)
    Box(
        modifier
            .width(48.dp)
            .height(8.dp)
            .clip(RoundedCornerShape(50))
            .background(track)
            .border(1.dp, edge.copy(alpha = 0.6f), RoundedCornerShape(50)),
    ) {
        if (percent != null && color != null && percent > 0) {
            Box(
                Modifier
                    .fillMaxWidth(percent.coerceIn(0, 100) / 100f)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(50))
                    .background(color)
                    .border(1.5.dp, ring, RoundedCornerShape(50)),
            )
        }
    }
}

/** A small AMS seen from the front, its spools as coloured bars, for the unit chips. */
@Composable
fun AmsThumbnail(slots: List<FilamentSlot>, modifier: Modifier = Modifier) {
    val body = MaterialTheme.colorScheme.surfaceContainerHighest
    val lid = MaterialTheme.colorScheme.outlineVariant
    Column(modifier.size(width = 44.dp, height = 32.dp).clip(RoundedCornerShape(6.dp)).background(body)) {
        Box(Modifier.fillMaxWidth().height(9.dp).background(lid))
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 5.dp, vertical = 3.dp),
            horizontalArrangement = androidx.compose.foundation.layout.Arrangement.SpaceEvenly,
        ) {
            slots.forEach { slot ->
                val fill = spoolColor(slot.color)?.takeIf { slot.present != false }
                Box(
                    Modifier
                        .width(6.dp)
                        .height(14.dp)
                        .clip(RoundedCornerShape(50))
                        .background(fill ?: Color.Transparent)
                        .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = if (fill == null) 0.7f else 0.2f), RoundedCornerShape(50)),
                )
            }
        }
    }
}

/** The slot name and the "details" eye (or another [icon], or none), drawn on a spool. */
@Composable
fun SpoolLabel(name: String, color: Color?, icon: ImageVector? = FilamentIcons.Eye) {
    val ink = color?.let(::onSpool) ?: MaterialTheme.colorScheme.onSurface
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(name, color = ink, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
        if (icon != null) {
            Spacer(Modifier.height(2.dp))
            Icon(icon, contentDescription = null, tint = ink, modifier = Modifier.size(18.dp))
        }
    }
}

/** Icons for the filament screens; Material Icons path data (Apache License 2.0), like OrcaIcons. */
object FilamentIcons {
    val Eye = icon(
        "M12,4.5C7,4.5 2.73,7.61 1,12c1.73,4.39 6,7.5 11,7.5s9.27,-3.11 11,-7.5c-1.73,-4.39 -6,-7.5 -11,-7.5z" +
            "M12,17c-2.76,0 -5,-2.24 -5,-5s2.24,-5 5,-5 5,2.24 5,5 -2.24,5 -5,5zM12,9c-1.66,0 -3,1.34 -3,3s1.34,3 3,3 3,-1.34 3,-3 -1.34,-3 -3,-3z",
    )
    val WaterDrop = icon("M12,2c-5.33,4.55 -8,8.48 -8,11.8c0,4.98 3.8,8.2 8,8.2s8,-3.22 8,-8.2C20,10.48 17.33,6.55 12,2z")
    val Sun = icon(
        "M6.76,4.84l-1.8,-1.79 -1.41,1.41 1.79,1.79 1.42,-1.41zM4,10.5H1v2h3v-2zM13,0.55h-2V3.5h2V0.55zM20.45,4.46l-1.41,-1.41 " +
            "-1.79,1.79 1.41,1.41 1.79,-1.79zM17.24,18.16l1.79,1.8 1.41,-1.41 -1.8,-1.79 -1.4,1.4zM20,10.5v2h3v-2h-3zM12,5.5c-3.31,0 " +
            "-6,2.69 -6,6s2.69,6 6,6 6,-2.69 6,-6 -2.69,-6 -6,-6zM11,22.45h2V19.5h-2v2.95zM3.55,18.54l1.41,1.41 1.79,-1.8 -1.41,-1.41 -1.79,1.8z",
    )
    val Thermometer = icon(
        "M15,13V5c0,-1.66 -1.34,-3 -3,-3S9,3.34 9,5v8c-1.21,0.91 -2,2.37 -2,4 0,2.76 2.24,5 5,5s5,-2.24 5,-5c0,-1.63 -0.79,-3.09 " +
            "-2,-4zM11,5c0,-0.55 0.45,-1 1,-1s1,0.45 1,1h-1v1h1v2h-1v1h1v2h-2V5z",
    )
    val Eject = icon("M5,17h14v2H5zM12,5L5.33,15h13.34z")
    val Download = icon("M19,9h-4V3H9v6H5l7,7 7,-7zM5,18v2h14v-2H5z")
    val Nfc = icon(
        "M20,2L4,2c-1.1,0 -2,0.9 -2,2v16c0,1.1 0.9,2 2,2h16c1.1,0 2,-0.9 2,-2L22,4c0,-1.1 -0.9,-2 -2,-2zM20,20L4,20L4,4h16v16z" +
            "M18,6h-5c-1.1,0 -2,0.9 -2,2v2.28c-0.6,0.35 -1,0.98 -1,1.72 0,1.1 0.9,2 2,2s2,-0.9 2,-2c0,-0.74 -0.4,-1.38 -1,-1.72L13,8h3v8L8,16L8,8h2L10,6L6,6v12h12L18,6z",
    )
    val Spool = icon(
        "M12,2C6.48,2 2,6.48 2,12s4.48,10 10,10 10,-4.48 10,-10S17.52,2 12,2zM12,20c-4.41,0 -8,-3.59 -8,-8s3.59,-8 8,-8 8,3.59 8,8 " +
            "-3.59,8 -8,8zM12,8c-2.21,0 -4,1.79 -4,4s1.79,4 4,4 4,-1.79 4,-4 -1.79,-4 -4,-4zM12,14c-1.1,0 -2,-0.9 -2,-2s0.9,-2 2,-2 2,0.9 2,2 -0.9,2 -2,2z",
    )
    val Check = icon("M9,16.17L4.83,12l-1.42,1.41L9,19 21,7l-1.41,-1.41z")

    private fun icon(pathData: String): ImageVector =
        ImageVector.Builder(defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
            .addPath(pathData = addPathNodes(pathData), fill = SolidColor(Color.Black)).build()
}

/** Bambu Studio's colour palette for an AMS slot (AMSMaterialsSetting's default colours), RRGGBBAA. */
val BAMBU_PALETTE: List<String> = listOf(
    "FFFFFF", "FFF144", "DCF478", "0ACC38", "057748", "0D6284", "0EE2A0", "76D9F4",
    "46A8F9", "2850E0", "443089", "A03CF7", "F330F9", "D4B1DD", "F95D73", "F72323",
    "7C4B00", "F98C36", "FCECD6", "D3C5A3", "AF7933", "898989", "BCBCBC", "161616",
).map { it + "FF" }
