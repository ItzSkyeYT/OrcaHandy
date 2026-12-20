package dev.skye.orcahandy.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import dev.skye.orcahandy.core.AmsUnit
import dev.skye.orcahandy.core.FilamentIds
import dev.skye.orcahandy.core.FilamentSlot
import dev.skye.orcahandy.core.FilamentStatus
import dev.skye.orcahandy.core.SlotRef

/*
 * The AMS exactly as the P2S's own screen draws it. Every position and colour below was measured on
 * a straight-on photo of the printer's screen (2212 x 1659), straightened with a perspective fit
 * (the label bars and the feed lines' corners, square pixels) into these units: 1360 x 990, the label
 * bars 163.3 apart, A1's at x 210. A number here can be checked against that straightened photo.
 * Canvas units = these units x (width / 1360).
 */

private const val SCENE_W = 1360f
private const val SCENE_H = 990f
/** The drawing's width for each bit of its height. */
internal const val AMS_SCENE_SHAPE = SCENE_W / SCENE_H

/** Colours sampled from the photo (the mean over the screen's line pattern). */
private object P2sScreen {
    val background = Color(0xFF0B0B0B)
    /** The tub: its thin light outline, the grey lip under it, the dark band, the back wall's grey. */
    val tubEdge = Color(0xFFC6C4BD)
    val tubLip = Color(0xFF4A5258)
    val tubShadow = Color(0xFF101010)
    val tubBack = Color(0xFF4E5054)
    /** The frosted front: #2F2F2F at half over whatever is behind (A2's blue #062DA6 shows as #26376A). */
    val front = Color(0x802F2F2F)
    val frontSideLine = Color(0xFF626465)
    val frontLight = Color(0x38FFFFFF)
    val frontLine = Color(0xFF3A3B3C)
    /** A spool's right side disc: lit at the top, then grey; the last one flat (nothing beside it). */
    val lightDiscTop = Color(0xFF6E7276)
    val lightDiscUpper = Color(0xFF6B6F72)
    val lightDiscMid = Color(0xFF606468)
    val lightDisc = Color(0xFF4B4E53)
    val endDisc = Color(0xFF575B5C)
    /** A spool's left side disc: the back wall's grey at its top, darkening (that's why it looks smaller). */
    val darkDiscTop = Color(0xFF545659)
    val darkDiscUpper = Color(0xFF424548)
    val darkDisc = Color(0xFF323335)
    val hub = Color(0xFF303031)
    /** A chosen spool (a photo with A4 picked): both discs ringed in white, the right one light. */
    val chosenRing = Color(0xFFF4F4F4)
    val chosenLight = Color(0xFFC3C6C7)
    val chosenDark = Color(0xFF5C5E60)
    val ink = Color(0xFFE6E9EC)
    val dots = Color(0xFFCDD2D6)
    val barTrack = Color(0xFF787A7D)
    val barFill = Color(0xFFE3E6EA)
    val line = Color(0xFFA6A9AA)
    val lineDim = Color(0xFF5A5A5A)
    val hubSquare = Color(0xFF555759)
    val hubSquareEdge = Color(0xFF6A6B69)
    val pillFill = Color(0xFF0C0C0B)
    val pillEdge = Color(0xFF686868)
    val divider = Color(0xFF343432)
    val drop = Color(0xFF35B4D6)
    val drying = Color(0xFFFFB74D)
    /** The external spool: its filament when unknown, its discs. */
    val extBand = Color(0xFF8F9498)
    val extDark = Color(0xFF363A3C)
    val extLight = Color(0xFF5A5E60)
    /** Under the front, the tub is a dark grey, not black (the photo: #29 between the spools there). */
    val tubLow = Color(0xFF1E1E1E)
    /** The P2S toolhead as the printer's own screen draws it: light front, darker side. */
    val toolheadTop = Color(0xFFE4E5E6)
    val toolheadBottom = Color(0xFFC3C5C7)
    val toolheadEdge = Color(0xFFF2F3F4)
    val toolheadSideTop = Color(0xFF9C9FA2)
    val toolheadSideBottom = Color(0xFF7B7E81)
    val toolheadDark = Color(0xFF2A2B2D)
    val toolheadLower = Color(0xFF3A3B3E)
    val toolheadWindow = Color(0xFF1A1A1C)
    val toolheadRim = Color(0xFFA6A9AC)
    val gear = Color(0xFF75787B)
    val gearEdge = Color(0xFF4A4C4F)
    val heatsink = Color(0xFFB9BBBD)
    val nozzle = Color(0xFFA5A7A9)
    val unknownSpool = Color(0xFF5E5E5E)
}

/** Slot i's column (its label, bar, dotted line and feed line) is at [COL_X] + i x [PITCH]. */
private const val COL_X = 210f
private const val PITCH = 163.3f
private const val LABEL_Y = 51.5f
private const val LABEL_CAP = 35f

/**
 * One spool, relative to its column (all fitted to the photo, within 1.5 units): the left side disc, an
 * ellipse 100 x 350; the filament, flat on top and bottom, its left edge part of a taller ellipse; the
 * right side disc, 107 x 351, in front of the filament. The next spool's left disc is in front of this
 * one's right disc (drawn left to right).
 */
private const val DARK_DX = -56f
private const val DARK_RX = 50f
private const val DARK_CY = 391f
private const val DARK_RY = 175f
private const val BAND_TOP = 240f
private const val BAND_BOTTOM = 539.5f
private const val BAND_EDGE_DX = -31.6f
private const val BAND_EDGE_RX = 48.6f
private const val BAND_EDGE_CY = 387.5f
private const val BAND_EDGE_RY = 159f
/** Where the filament's own right edge runs, under the right disc (never seen). */
private const val BAND_RIGHT_SHIFT = 100f
private const val LIGHT_DX = 72f
private const val LIGHT_RX = 53.5f
private const val LIGHT_CY = 390.5f
private const val LIGHT_RY = 175.5f
private const val HUB_DX = 71.5f
private const val HUB_CY = 381f

private const val TUB_TOP = 161f
private const val TUB_LEFT = 77f
private const val FRONT_LEFT = 53f
private const val FRONT_RIGHT = 892f
private const val FRONT_TOP = 392.5f
private const val FRONT_BOTTOM = 632.5f
private const val BRACKET_Y = 607f
private const val BUS_Y = 696f
private const val HUB_DROP_X = 477.5f
private const val TOOL_X = 704f
/** The external spool: the same spool as in the AMS, its column (the spool) and its label. */
private const val EXT_COL = 1155.5f
private const val EXT_LABEL_X = 1170f
private const val EXT_DROP_X = 1160f
internal val PILL = Rect(794f, 230f, 912.5f, 585f)

/**
 * One AMS unit ([unit]; null shows only the external spool) and the external spool, drawn like the
 * printer's screen. [chosen] comes forward with white rims; [onTap] gets the tapped spool and where it is
 * (for a menu); [onHumidity] the humidity pill.
 */
/**
 * A printer's own toolhead picture for [AmsScene], by printer id, or null for the drawn one. Android gives the
 * P2S OrcaSlicer's render of its toolhead; iOS has none yet.
 */
val LocalToolheadPicture = androidx.compose.runtime.staticCompositionLocalOf<(String?) -> ImageBitmap?> { { null } }

@Composable
fun AmsScene(
    filament: FilamentStatus,
    unit: AmsUnit?,
    modifier: Modifier = Modifier,
    /** Whose AMS: picks the toolhead's picture ([LocalToolheadPicture]). */
    printerId: String? = null,
    chosen: SlotRef? = null,
    @Suppress("UNUSED_PARAMETER") showToolhead: Boolean = true,
    onTap: ((SlotRef, Rect) -> Unit)? = null,
    /** The humidity pill tapped (drying lives there on the printer). */
    onHumidity: (() -> Unit)? = null,
    /** The grams of filament on a roll, for how full the 3D picture shows it; null when nobody knows (drawn full). */
    gramsOn: (FilamentSlot) -> Int? = { null },
) {
    val measurer = rememberTextMeasurer()
    val toolheadPicture = LocalToolheadPicture.current(printerId)
    // Where each spool was drawn, for taps (written while drawing, read on a tap).
    val targets = remember { ArrayList<Pair<Rect, SlotRef>>() }
    val pill = remember { arrayOf(Rect.Zero) }
    val external = filament.external.firstOrNull()
    // The 3D picture where there is one (AmsPictureScene); the drawing below for an AMS HT, and on iOS.
    val look = if (isPictured(unit)) amsLook(filament, unit, chosen, gramsOn) else null
    val painting = amsPainting(look)
    val description = buildString {
        unit?.let { u -> append(FilamentIds.unitName(u.id)).append(": ").append(u.slots.joinToString { slotWords(it) }).append(". ") }
        external?.let { append("External spool: ").append(slotWords(it)).append('.') }
    }
    Canvas(
        modifier
            .fillMaxWidth()
            .aspectRatio(SCENE_W / SCENE_H)
            .semantics { contentDescription = description }
            .then(
                if (onTap == null && onHumidity == null) Modifier else Modifier.pointerInput(onTap, onHumidity) {
                    detectTapGestures { at ->
                        if (onHumidity != null && pill[0].contains(at)) return@detectTapGestures onHumidity()
                        targets.firstOrNull { it.first.contains(at) }?.let { (rect, ref) -> onTap?.invoke(ref, rect) }
                    }
                },
            ),
    ) {
        targets.clear()
        val k = size.width / SCENE_W
        drawRoundRect(P2sScreen.background, cornerRadius = CornerRadius(28 * k, 28 * k))
        if (painting != AmsPainting.None && look != null) {
            scale(k, k, pivot = Offset.Zero) {
                pill[0] = amsPictureScene(measurer, (painting as? AmsPainting.Ready)?.image, look, filament, unit, toolheadPicture, k, targets)
            }
            return@Canvas
        }
        scale(k, k, pivot = Offset.Zero) {
            val loaded = filament.loaded
            // The tubes from the hub and the external spool along the bus to the toolhead, drawn together below.
            val busRuns = ArrayList<TubeRun>()
            if (unit != null) {
                val slots = unit.slots.sortedBy { it.slot.slotId }
                // An AMS HT's one spool sits where A2/A3 would.
                val firstColumn = if (slots.size == 1) 1.5f else 0f
                val columns = slots.indices.map { firstColumn + it }
                tub()
                // Left to right: each spool's left disc goes in front of the one before's right disc.
                slots.forEachIndexed { i, slot ->
                    spool(slot, COL_X + PITCH * columns[i], chosen = false, last = i == slots.lastIndex, hidden = slot.slot == chosen)
                }
                front()
                // The tubes inside the AMS (each spool's down to the bar, the bar to the hub), drawn together below.
                var loadedX: Float? = null
                val amsRuns = ArrayList<TubeRun>()
                slots.forEachIndexed { i, slot ->
                    val x = COL_X + PITCH * columns[i]
                    // The material and what's left, with the dotted line down.
                    label(measurer, slot.type?.takeIf { it.isNotBlank() && slot.present != false } ?: "?", x)
                    remainBar(slot.remainPercent?.takeIf { slot.present != false }, x)
                    dotted(x, 123f, 233f, dash = 7.5f, period = 14.65f)
                    // The slot's name and its eye on the front; the loaded one's name in its colour.
                    val nameColour = slotInk(filament, slot)
                    if (loaded == slot.slot) loadedX = x
                    slotName(measurer, FilamentIds.slotName(slot.slot), nameX(x, columns[i]), nameColour)
                    eye(eyeX(x, columns[i]), 489.4f, nameColour)
                    amsRuns += TubeRun(Offset(x, 545f), Offset(x, BRACKET_Y), if (loaded == slot.slot) loadedColour(filament) else null)
                    targets += Rect((x - PITCH / 2 + 8f) * k, 0f, (x + PITCH / 2 + 8f) * k, FRONT_BOTTOM * k) to slot.slot
                }
                if (slots.isNotEmpty()) {
                    val first = COL_X + PITCH * columns.first()
                    val lastX = COL_X + PITCH * columns.last()
                    amsRuns += spans(first, lastX, loadedX?.let { it to HUB_DROP_X }, BRACKET_Y, loadedColour(filament))
                }
                tubes(amsRuns)
                slots.forEachIndexed { i, slot ->
                    if (slot.slot != chosen) return@forEachIndexed
                    val x = COL_X + PITCH * columns[i]
                    spool(slot, x, chosen = true, last = i == slots.lastIndex, hidden = false)
                    val ink = spoolColor(slot.color)?.let(::onSpool) ?: P2sScreen.ink
                    slotName(measurer, FilamentIds.slotName(slot.slot), nameX(x, columns[i]), ink)
                    eye(eyeX(x, columns[i]), 489.4f, ink)
                }
                humidityPill(measurer, unit)
                pill[0] = Rect(PILL.left * k, PILL.top * k, PILL.right * k, PILL.bottom * k)
                // The hub square, astride the front's bottom edge, and the way down.
                drawRect(P2sScreen.hubSquare, Offset(442.5f, 585f), Size(70f, 45f))
                drawRect(P2sScreen.hubSquareEdge, Offset(442.5f, 585f), Size(70f, 45f), style = Stroke(width = 2f))
                val anyAmsLoaded = loaded != null && !loaded.isExternal
                busRuns += TubeRun(Offset(HUB_DROP_X, 630f), Offset(HUB_DROP_X, BUS_Y), if (anyAmsLoaded) loadedColour(filament) else null)
            }
            if (external != null) {
                extSpool(measurer, external, chosen = external.slot == chosen)
                targets += Rect((EXT_COL - 120f) * k, 0f, (EXT_COL + 140f) * k, 640f * k) to external.slot
            }
            // The bus to the toolhead: from the AMS hub across to the external spool, the toolhead hanging from it.
            val left = if (unit != null) HUB_DROP_X else TOOL_X
            val right = if (external != null) EXT_DROP_X else TOOL_X
            val source = when {
                loaded == null -> null
                external != null && loaded == external.slot -> EXT_DROP_X
                unit != null -> HUB_DROP_X
                else -> null
            }
            busRuns += spans(left, right, source?.let { it to TOOL_X }, BUS_Y, loadedColour(filament))
            if (external != null) {
                val extLoaded = loaded == external.slot
                busRuns += TubeRun(Offset(EXT_DROP_X, 631f), Offset(EXT_DROP_X, BUS_Y), if (extLoaded) loadedColour(filament) else null)
            }
            busRuns += TubeRun(
                Offset(TOOL_X, BUS_Y), Offset(TOOL_X, if (toolheadPicture != null) PICTURE_TOP + 4f else 762f),
                if (loaded != null) loadedColour(filament) else null,
            )
            tubes(busRuns)
            if (toolheadPicture != null) toolheadPicture(toolheadPicture) else toolhead(if (loaded != null) loadedColour(filament) else null)
        }
    }
}

/**
 * A spool's colour as the printer's screen shows it (on the photo): Bambu Blue, 0A2989 on the tag, shows
 * as 0B30AB; the red spool in A3 as B63312. Saturation pushed up, brightness squeezed towards 0.76, the hue kept;
 * black stays (nearly) black.
 */
internal fun onScreen(colour: Color): Color {
    val hsv = FloatArray(3)
    android.graphics.Color.RGBToHSV((colour.red * 255).toInt(), (colour.green * 255).toInt(), (colour.blue * 255).toInt(), hsv)
    hsv[1] = (hsv[1] + 0.75f * hsv[1] * (1f - hsv[1])).coerceIn(0f, 1f)
    hsv[2] = (0.76f * (1f - Math.exp(-hsv[2] / 0.25).toFloat()) / 0.9817f).coerceIn(0.02f, 1f)
    return Color(android.graphics.Color.HSVToColor(hsv))
}

/** The app's words on the scene; and what the drawn toolhead shows running through it, null when nothing is loaded. */
internal val inkColour: Color get() = P2sScreen.ink

internal fun loadedInk(filament: FilamentStatus): Color? = if (filament.loaded != null) loadedColour(filament) else null

/** A slot's name: the loaded one's in its filament's colour, when that can be read on the dark. */
internal fun slotInk(filament: FilamentStatus, slot: FilamentSlot): Color =
    if (filament.loaded == slot.slot) spoolColor(slot.color)?.let { lerp(it, Color.White, 0.3f) }?.takeIf { it.luminance() > 0.35f } ?: P2sScreen.ink else P2sScreen.ink

private fun loadedColour(filament: FilamentStatus): Color =
    filament.loaded?.let { filament.slot(it) }?.let { spoolColor(it.color) }?.let { lerp(it, Color.White, 0.15f) } ?: P2sScreen.line

private fun slotWords(slot: FilamentSlot): String {
    val name = FilamentIds.slotName(slot.slot)
    if (slot.present == false) return "$name empty"
    return listOfNotNull(name, slot.name?.takeIf { it.isNotBlank() } ?: slot.type?.takeIf { it.isNotBlank() }, slot.remainPercent?.let { "$it %" }).joinToString(" ")
}

private fun humidityText(unit: AmsUnit): String = unit.humidityPercent?.let { "$it%" } ?: unit.humidityLevel?.let { "$it/5" } ?: "–"

/** The x of an upright ellipse's left (side -1) or right (+1) edge at height y. */
private fun edgeX(cx: Float, cy: Float, rx: Float, ry: Float, y: Float, side: Int): Float {
    val t = ((y - cy) / ry).coerceIn(-1f, 1f)
    return cx + side * rx * kotlin.math.sqrt(1f - t * t)
}

/**
 * The tub: a thin light outline (a big rounded corner on the left, a smaller one on the right running into
 * the humidity pill), the grey lip under it, a dark band, then the back wall's grey, which goes dark lower
 * down (it only shows left of A1 there).
 */
private fun DrawScope.tub() {
    // Both corners fitted to the photo's outline (within 1.6 units).
    val right = 850.5f
    val outline = Path().apply {
        moveTo(76f, FRONT_TOP)
        cubicTo(78.8f, 303.8f, 99.6f, 148.9f, 168f, TUB_TOP)
        lineTo(785f, TUB_TOP)
        cubicTo(805.4f, 156.9f, 833.3f, 168.3f, right, PILL.top + 1f)
    }
    val inside = Path().apply {
        addPath(outline)
        lineTo(right, FRONT_BOTTOM)
        lineTo(76f, FRONT_BOTTOM)
        close()
    }
    val h = FRONT_BOTTOM - TUB_TOP
    fun at(y: Float) = (y - TUB_TOP) / h
    drawPath(
        inside,
        Brush.verticalGradient(
            0f to P2sScreen.tubLip,
            at(166f) to P2sScreen.tubLip,
            at(173f) to P2sScreen.tubShadow,
            at(189f) to P2sScreen.tubShadow,
            at(198f) to P2sScreen.tubBack,
            at(250f) to P2sScreen.tubBack,
            at(290f) to Color(0xFF0D0D0D),
            at(FRONT_TOP) to Color(0xFF0D0D0D),
            at(FRONT_TOP + 8f) to P2sScreen.tubLow,
            1f to Color(0xFF232323),
            startY = TUB_TOP,
            endY = FRONT_BOTTOM,
        ),
    )
    drawPath(outline, P2sScreen.tubEdge, style = Stroke(width = 2.5f))
}

/**
 * One spool at column x, as on the printer's screen: the left side disc (fading into the back wall at its top),
 * the filament, the right side disc in front of it (lit at the top; flat on the last, which shows its hub).
 * [chosen]: a touch bigger, both discs ringed in white, the right one light, nothing fading.
 */
private fun DrawScope.spool(slot: FilamentSlot, x: Float, chosen: Boolean, last: Boolean, hidden: Boolean) {
    if (hidden) return
    val grow = if (chosen) 1.06f else 1f
    scale(grow, grow, pivot = Offset(x + 8f, LIGHT_CY)) {
        val ring = Stroke(width = 5f)
        // The left side disc.
        val darkTopLeft = Offset(x + DARK_DX - DARK_RX, DARK_CY - DARK_RY)
        val darkSize = Size(2 * DARK_RX, 2 * DARK_RY)
        if (chosen) {
            drawOval(P2sScreen.chosenDark, darkTopLeft, darkSize)
            drawOval(P2sScreen.chosenRing, darkTopLeft, darkSize, style = ring)
        } else {
            drawOval(
                Brush.verticalGradient(
                    0f to P2sScreen.darkDiscTop,
                    0.07f to P2sScreen.darkDiscTop,
                    0.13f to P2sScreen.darkDiscUpper,
                    0.19f to P2sScreen.darkDisc,
                    1f to P2sScreen.darkDisc,
                    startY = darkTopLeft.y,
                    endY = darkTopLeft.y + darkSize.height,
                ),
                darkTopLeft,
                darkSize,
            )
        }
        // The filament: flat top and bottom, its left edge along an ellipse; its right edge under the right disc.
        val band = Path().apply {
            val steps = 24
            for (s in 0..steps) {
                val y = BAND_TOP + (BAND_BOTTOM - BAND_TOP) * s / steps
                val px = edgeX(x + BAND_EDGE_DX, BAND_EDGE_CY, BAND_EDGE_RX, BAND_EDGE_RY, y, -1)
                if (s == 0) moveTo(px, y) else lineTo(px, y)
            }
            for (s in steps downTo 0) {
                val y = BAND_TOP + (BAND_BOTTOM - BAND_TOP) * s / steps
                lineTo(edgeX(x + BAND_EDGE_DX + BAND_RIGHT_SHIFT, BAND_EDGE_CY, BAND_EDGE_RX, BAND_EDGE_RY, y, -1), y)
            }
            close()
        }
        val fill = if (slot.present == false) null else spoolColor(slot.color)?.let(::onScreen) ?: P2sScreen.unknownSpool
        if (fill != null) {
            drawPath(band, fill)
        } else {
            drawPath(band, P2sScreen.lineDim, style = Stroke(width = 3f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 8f))))
        }
        // The right side disc, in front of the filament.
        val lightTopLeft = Offset(x + LIGHT_DX - LIGHT_RX, LIGHT_CY - LIGHT_RY)
        val lightSize = Size(2 * LIGHT_RX, 2 * LIGHT_RY)
        when {
            chosen -> {
                drawOval(P2sScreen.chosenLight, lightTopLeft, lightSize)
                drawOval(P2sScreen.chosenRing, lightTopLeft, lightSize, style = ring)
            }
            last -> drawOval(P2sScreen.endDisc, lightTopLeft, lightSize)
            else -> drawOval(
                Brush.verticalGradient(
                    0f to P2sScreen.lightDiscTop,
                    0.07f to P2sScreen.lightDiscUpper,
                    0.12f to P2sScreen.lightDiscMid,
                    0.19f to P2sScreen.lightDisc,
                    1f to P2sScreen.lightDisc,
                    startY = lightTopLeft.y,
                    endY = lightTopLeft.y + lightSize.height,
                ),
                lightTopLeft,
                lightSize,
            )
        }
        if (last || chosen) {
            drawOval(P2sScreen.hub, Offset(x + HUB_DX - 13.5f, HUB_CY - 33f), Size(27f, 66f))
        }
    }
}

/**
 * The frosted front over the spools' lower half: half-strength dark grey, a light strip down its left side,
 * a thin line apart from it further left, its top edge.
 */
private fun DrawScope.front() {
    drawRect(P2sScreen.front, Offset(FRONT_LEFT, FRONT_TOP), Size(FRONT_RIGHT - FRONT_LEFT, FRONT_BOTTOM - FRONT_TOP))
    drawRect(
        Brush.horizontalGradient(listOf(Color.Transparent, P2sScreen.frontLight, P2sScreen.frontLight, Color.Transparent), startX = FRONT_LEFT + 2f, endX = FRONT_LEFT + 22f),
        Offset(FRONT_LEFT, FRONT_TOP),
        Size(24f, FRONT_BOTTOM - FRONT_TOP),
    )
    drawLine(P2sScreen.frontSideLine, Offset(39f, FRONT_TOP - 2f), Offset(39f, FRONT_BOTTOM), strokeWidth = 2.5f)
    drawLine(P2sScreen.frontLine, Offset(FRONT_LEFT, FRONT_TOP), Offset(PILL.left, FRONT_TOP), strokeWidth = 2f)
    drawLine(P2sScreen.frontLine, Offset(FRONT_LEFT, FRONT_BOTTOM), Offset(FRONT_RIGHT, FRONT_BOTTOM), strokeWidth = 2f)
    drawLine(P2sScreen.frontLine, Offset(FRONT_RIGHT, PILL.bottom - 10f), Offset(FRONT_RIGHT, FRONT_BOTTOM), strokeWidth = 2.5f)
}

/** Where a slot's name and eye go: on the photo they step 162.4 and 161.2 apart, not the spools' 163.3. */
private fun nameX(x: Float, column: Float) = x - 27.06f - 0.92f * column
private fun eyeX(x: Float, column: Float) = x - 23.65f - 2.15f * column

/** The material above a spool ("PLA"), white. */
internal fun DrawScope.label(measurer: TextMeasurer, text: String, x: Float) = text(measurer, text, x + 2.6f, 52.2f, LABEL_CAP, P2sScreen.ink)

private fun DrawScope.slotName(measurer: TextMeasurer, text: String, x: Float, colour: Color) = text(measurer, text, x, 438.1f, 35.2f, colour)

/** What's left: a pill, white for what's left over a grey track. */
internal fun DrawScope.remainBar(percent: Int?, x: Float) {
    val w = 115f
    val h = 21.6f
    val left = x + 1f - w / 2
    drawRoundRect(P2sScreen.barTrack, Offset(left, 87.1f), Size(w, h), CornerRadius(h / 2, h / 2))
    if (percent != null && percent > 0) {
        val filled = (w * percent.coerceIn(0, 100) / 100f).coerceAtLeast(h)
        drawRoundRect(P2sScreen.barFill, Offset(left, 87.1f), Size(filled, h), CornerRadius(h / 2, h / 2))
    }
}

/** The dashed line from a label down to its spool: [dash] long every [period] (the photo: 7.5 / 14.65 in the AMS). */
internal fun DrawScope.dotted(x: Float, from: Float, to: Float, dash: Float, period: Float) {
    if (to <= from) return
    val w = 3.5f
    drawLine(
        P2sScreen.dots, Offset(x, from + w / 2), Offset(x, to - w / 2), strokeWidth = w, cap = StrokeCap.Round,
        pathEffect = PathEffect.dashPathEffect(floatArrayOf(dash - w, period - dash + w)),
    )
}

/** The printer's lettering is narrower than Roboto: Roboto Condensed, medium. */
private val PrinterFont = androidx.compose.ui.text.font.FontFamily(
    android.graphics.Typeface.create(android.graphics.Typeface.create("sans-serif-condensed", android.graphics.Typeface.NORMAL), 500, false),
)

/** Where each text's ink sits in its layout (drawing happens on the main thread only). */
private val inkCentres = HashMap<String, Offset>()

/** The humidity's digits are wider than the labels' letters: Roboto, medium. */
private val DigitFont = androidx.compose.ui.text.font.FontFamily(
    android.graphics.Typeface.create(android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.NORMAL), 500, false),
)

/**
 * Text whose ink is centred on (x, y), as the photo was measured: [size] its cap height in scene units.
 */
internal fun DrawScope.text(
    measurer: TextMeasurer,
    text: String,
    x: Float,
    y: Float,
    size: Float,
    colour: Color,
    family: androidx.compose.ui.text.font.FontFamily = PrinterFont,
) {
    // The scene is drawn scaled; the text is measured at the photo's own size and scaled with it.
    val layout = measurer.measure(
        text,
        TextStyle(color = colour, fontSize = (size * 1.42f / density / fontScale).sp, fontFamily = family, letterSpacing = 0.01.em),
    )
    // The ink's centre, once per text and size: its glyph path is costly and the scene redraws often.
    val centre = inkCentres.getOrPut("$text|$size|${family.hashCode()}|$density|$fontScale") {
        val ink = layout.getPathForRange(0, text.length).getBounds()
        if (ink.isEmpty) Offset(layout.size.width / 2f, layout.size.height / 2f) else ink.center
    }
    drawText(layout, topLeft = Offset(x - centre.x, y - centre.y))
}

/** The printer's eye, 47 x 39: a blunt almond outline, and the iris ring around the dark pupil. */
internal fun DrawScope.eye(x: Float, y: Float, colour: Color) {
    val w = 22f
    val almond = Path().apply {
        moveTo(x - w, y)
        cubicTo(x - 13f, y - 23f, x + 13f, y - 23f, x + w, y)
        cubicTo(x + 13f, y + 23f, x - 13f, y + 23f, x - w, y)
        close()
    }
    drawPath(almond, colour, style = Stroke(width = 3.5f, join = androidx.compose.ui.graphics.StrokeJoin.Round))
    drawCircle(colour, radius = 8.75f, center = Offset(x, y), style = Stroke(width = 4.5f))
}

/** The humidity pill: the drop (outlined, filled from below by how humid it is), the percentage, the sun. */
internal fun DrawScope.humidityPill(measurer: TextMeasurer, unit: AmsUnit) {
    val r = PILL.width / 2
    drawRoundRect(P2sScreen.pillFill, PILL.topLeft, PILL.size, CornerRadius(r, r))
    drawRoundRect(P2sScreen.pillEdge, PILL.topLeft, PILL.size, CornerRadius(r, r), style = Stroke(width = 2.5f))
    // The drop: a point at the top, round at the bottom.
    val cx = 852.75f
    val cy = 307.25f
    val dr = 34.5f
    val top = 252f
    val drop = Path().apply {
        moveTo(cx, top)
        cubicTo(cx + 9f, top + 13f, cx + dr, cy - 24f, cx + dr, cy)
        cubicTo(cx + dr, cy + dr * 0.56f, cx + dr * 0.56f, cy + dr, cx, cy + dr)
        cubicTo(cx - dr * 0.56f, cy + dr, cx - dr, cy + dr * 0.56f, cx - dr, cy)
        cubicTo(cx - dr, cy - 24f, cx - 9f, top + 13f, cx, top)
        close()
    }
    val level = (unit.humidityPercent?.let { it / 100f } ?: unit.humidityLevel?.let { (6 - it) / 5f } ?: 0.45f).coerceIn(0.1f, 0.95f)
    val bottom = cy + dr
    clipPath(drop) {
        drawRect(P2sScreen.drop, Offset(cx - dr, bottom - (bottom - top) * level), Size(2 * dr, (bottom - top) * level))
    }
    drawPath(drop, P2sScreen.ink, style = Stroke(width = 3.5f))
    text(measurer, humidityText(unit), 852.25f, 390.25f, 40.7f, P2sScreen.ink, DigitFont)
    drawLine(P2sScreen.divider, Offset(799f, 440f), Offset(902.5f, 440f), strokeWidth = 2.5f)
    // The sun: a ring and eight short rays (amber while drying).
    val sun = if (unit.isDrying) P2sScreen.drying else P2sScreen.ink
    val sc = Offset(851.25f, 513f)
    drawCircle(sun, radius = 12.5f, center = sc, style = Stroke(width = 4.5f))
    for (ray in 0 until 8) {
        val a = Math.toRadians(ray * 45.0)
        val dx = Math.cos(a).toFloat()
        val dy = Math.sin(a).toFloat()
        drawLine(sun, Offset(sc.x + dx * 22f, sc.y + dy * 22f), Offset(sc.x + dx * 31.5f, sc.y + dy * 31.5f), strokeWidth = 4.5f, cap = StrokeCap.Round)
    }
}

/**
 * The external spool, measured on its own: the AMS spool's filament and right disc, a wider left disc
 * (112 x 348), the filament 3 units lower on top; its discs plain (left dark, right grey), the hub an oval.
 */
private fun DrawScope.extSpool(measurer: TextMeasurer, slot: FilamentSlot, chosen: Boolean) {
    text(measurer, slot.type?.takeIf { it.isNotBlank() } ?: "?", EXT_LABEL_X + 0.5f, 53f, LABEL_CAP, P2sScreen.ink)
    dotted(EXT_LABEL_X, 120f, 244f, dash = 10.5f, period = 22.5f)
    val x = EXT_COL
    scale(if (chosen) 1.06f else 1f, if (chosen) 1.06f else 1f, pivot = Offset(x + 8f, LIGHT_CY)) {
        val ring = Stroke(width = 5f)
        val darkTopLeft = Offset(1105f - 56.2f, 391.6f - 173.8f)
        val darkSize = Size(2 * 56.2f, 2 * 173.8f)
        drawOval(if (chosen) P2sScreen.chosenDark else P2sScreen.extDark, darkTopLeft, darkSize)
        if (chosen) drawOval(P2sScreen.chosenRing, darkTopLeft, darkSize, style = ring)
        val top = 243.4f
        val band = Path().apply {
            val steps = 24
            for (s in 0..steps) {
                val y = top + (BAND_BOTTOM - top) * s / steps
                val px = edgeX(x + BAND_EDGE_DX, BAND_EDGE_CY, BAND_EDGE_RX, BAND_EDGE_RY, y, -1)
                if (s == 0) moveTo(px, y) else lineTo(px, y)
            }
            for (s in steps downTo 0) {
                val y = top + (BAND_BOTTOM - top) * s / steps
                lineTo(edgeX(x + BAND_EDGE_DX + BAND_RIGHT_SHIFT, BAND_EDGE_CY, BAND_EDGE_RX, BAND_EDGE_RY, y, -1), y)
            }
            close()
        }
        drawPath(band, spoolColor(slot.color)?.let(::onScreen) ?: P2sScreen.extBand)
        val lightTopLeft = Offset(x + LIGHT_DX - 54.3f, 390.25f - 174.75f)
        val lightSize = Size(2 * 54.3f, 2 * 174.75f)
        drawOval(if (chosen) P2sScreen.chosenLight else P2sScreen.extLight, lightTopLeft, lightSize)
        if (chosen) drawOval(P2sScreen.chosenRing, lightTopLeft, lightSize, style = ring)
        drawOval(P2sScreen.hub, Offset(1224.85f - 14f, HUB_CY - 32f), Size(28f, 64f))
    }
    text(measurer, "Ext", 1135f, 606.9f, 35f, P2sScreen.ink)
    editMark(1179f, 589.5f)
}

/** The printer's edit mark beside "Ext", 38 x 36: an outlined pencil leaning right, a line under its tip. */
internal fun DrawScope.editMark(left: Float, top: Float) {
    val stroke = Stroke(width = 3f, join = androidx.compose.ui.graphics.StrokeJoin.Round)
    rotate(45f, pivot = Offset(left + 17f, top + 17f)) {
        val pencil = Path().apply {
            // Upright before turning: the tip at the bottom, the flat end at the top.
            moveTo(left + 12.5f, top - 4f)
            lineTo(left + 21.5f, top - 4f)
            lineTo(left + 21.5f, top + 30f)
            lineTo(left + 17f, top + 38f)
            lineTo(left + 12.5f, top + 30f)
            close()
        }
        drawPath(pencil, P2sScreen.ink, style = stroke)
    }
    drawLine(P2sScreen.ink, Offset(left + 18f, top + 34f), Offset(left + 38f, top + 34f), strokeWidth = 3f, cap = StrokeCap.Round)
}

/** The toolhead's picture: its top, a little under the bus, and its height, to just above the scene's bottom. */
private const val PICTURE_TOP = 735f
private const val PICTURE_HEIGHT = 248f

/** One straight stretch of PTFE tube, with filament of [colour] in it, or empty (null). */
private class TubeRun(val from: Offset, val to: Offset, val colour: Color?)

/**
 * A straight tube from [a] to [b] at height [y], the stretch between [loaded]'s two ends filled with [colour] and
 * the rest empty, as separate runs (so no stretch is drawn twice).
 */
private fun spans(a: Float, b: Float, loaded: Pair<Float, Float>?, y: Float, colour: Color): List<TubeRun> {
    val lo = minOf(a, b)
    val hi = maxOf(a, b)
    if (loaded == null || hi - lo < 0.5f) return listOf(TubeRun(Offset(lo, y), Offset(hi, y), null))
    val from = minOf(loaded.first, loaded.second).coerceIn(lo, hi)
    val to = maxOf(loaded.first, loaded.second).coerceIn(lo, hi)
    return buildList {
        if (from - lo > 0.5f) add(TubeRun(Offset(lo, y), Offset(from, y), null))
        if (to - from > 0.5f) add(TubeRun(Offset(from, y), Offset(to, y), colour))
        if (hi - to > 0.5f) add(TubeRun(Offset(to, y), Offset(hi, y), null))
    }
}

private const val TUBE_WIDTH = 14f

/** An empty tube: pale, milky PTFE, mostly see-through. */
private val EMPTY_TUBE = Color(0xFFD7DCE1)
private const val EMPTY_TUBE_ALPHA = 0.38f

/** A loaded tube: the filament seen through the milky wall. */
private fun loadedTube(filament: Color): Color = lerp(filament, Color.White, 0.28f)

/**
 * How a round tube of [base] looks across, from its lit side to the other: a cylinder lit from the upper left and
 * the front, so diffuse light plus a glossy highlight.
 */
private fun tubeStops(base: Color, alpha: Float): Array<Pair<Float, Color>> {
    val lx = -0.55f
    val lz = 0.835f
    val hz = lz + 1f
    val hl = kotlin.math.sqrt(lx * lx + hz * hz)
    return Array(13) { i ->
        val f = i / 12f
        val t = -1f + 2f * f
        val nz = kotlin.math.sqrt(kotlin.math.max(0f, 1f - t * t))
        val diffuse = kotlin.math.max(0f, t * lx + nz * lz)
        val spec = kotlin.math.max(0f, (t * lx + nz * hz) / hl).let { it * it * it * it }.let { it * it * it * it * it * it * it }
        val k = 0.30f + 0.70f * diffuse
        f to Color(
            red = (base.red * k + 0.55f * spec).coerceAtMost(1f),
            green = (base.green * k + 0.55f * spec).coerceAtMost(1f),
            blue = (base.blue * k + 0.55f * spec).coerceAtMost(1f),
            alpha = alpha,
        )
    }
}

/**
 * PTFE tubes drawn round: each straight stretch shaded across like a lit cylinder ([tubeStops]); a loaded one in its
 * filament's colour seen through the milky wall, an empty one pale and see-through. A tube meeting another's side stops
 * at its wall (a tee); two stretches turning a corner end at the corner, where a round elbow (a lit ball) joins them; straight
 * pieces end to end just touch. Empty ones first, loaded ones over them.
 */
private fun DrawScope.tubes(runs: List<TubeRun>) {
    val w = TUBE_WIDTH
    fun direction(r: TubeRun): Offset = (r.to - r.from).let { it / it.getDistance().coerceAtLeast(0.001f) }
    fun on(p: Offset, r: TubeRun): Boolean {
        val d = r.to - r.from
        val lengthSq = d.x * d.x + d.y * d.y
        if (lengthSq < 0.01f) return false
        val t = ((p.x - r.from.x) * d.x + (p.y - r.from.y) * d.y) / lengthSq
        if (t < -0.01f || t > 1.01f) return false
        return (p - (r.from + d * t)).getDistance() < 0.5f
    }
    fun endOf(p: Offset, r: TubeRun) = (p - r.from).getDistance() < 0.5f || (p - r.to).getDistance() < 0.5f
    fun parallel(a: TubeRun, b: TubeRun) = direction(a).let { u -> direction(b).let { v -> kotlin.math.abs(u.x * v.y - u.y * v.x) < 0.01f } }
    fun others(r: TubeRun, p: Offset) = runs.filter { it !== r && on(p, it) }
    /** Another tube goes on through [p] (passes it, or two pieces of it meet there end to end): [r] meets its side. */
    fun tee(r: TubeRun, p: Offset): Boolean {
        val o = others(r, p).filterNot { parallel(it, r) }
        return o.any { !endOf(p, it) } || o.indices.any { i -> (i + 1 until o.size).any { j -> parallel(o[i], o[j]) } }
    }
    fun corner(r: TubeRun, p: Offset): Boolean = others(r, p).let { o -> o.isNotEmpty() && o.none { parallel(it, r) } } && !tee(r, p)
    /** How far [r]'s end at [p] moves inwards: half a tube where it meets another's side, none elsewhere. */
    fun cut(r: TubeRun, p: Offset): Float =
        if (others(r, p).none { parallel(it, r) } && tee(r, p)) w / 2f else 0f
    val elbows = ArrayList<Pair<Offset, TubeRun>>()
    for (r in runs.sortedBy { it.colour != null }) {
        val dir = direction(r)
        var n = Offset(-dir.y, dir.x)
        if (n.y < 0f || (n.y == 0f && n.x < 0f)) n = -n
        val a = r.from + dir * cut(r, r.from)
        val b = r.to - dir * cut(r, r.to)
        if ((b - a).getDistance() < 0.5f) continue
        val base = r.colour?.let(::loadedTube) ?: EMPTY_TUBE
        val alpha = if (r.colour != null) 1f else EMPTY_TUBE_ALPHA
        drawLine(
            Brush.linearGradient(*tubeStops(base, alpha), start = a - n * (w / 2f), end = a + n * (w / 2f)),
            a, b, strokeWidth = w, cap = StrokeCap.Butt,
        )
        // A corner this stretch turns: an elbow there (once, in the colour of what's loaded through it).
        for (p in listOf(r.from, r.to)) {
            if (corner(r, p) && elbows.none { (q, _) -> (q - p).getDistance() < 0.5f }) {
                elbows += p to (others(r, p).firstOrNull { it.colour != null }?.takeIf { r.colour == null } ?: r)
            }
        }
    }
    for ((p, r) in elbows) {
        val base = r.colour?.let(::loadedTube) ?: EMPTY_TUBE
        val alpha = if (r.colour != null) 1f else EMPTY_TUBE_ALPHA
        drawCircle(
            Brush.radialGradient(
                listOf(lerp(base, Color.White, 0.6f), base, Color(base.red * 0.3f, base.green * 0.3f, base.blue * 0.3f)),
                center = p + Offset(-w * 0.18f, -w * 0.18f),
                radius = w * 0.62f,
            ),
            radius = w / 2f, center = p, alpha = alpha,
        )
    }
}

/**
 * A printer's own toolhead picture under the bus ([PICTURE_TOP], [PICTURE_HEIGHT]), the filament line meeting it
 * over the nozzle's side (40% across, on the P2S's render).
 */
private fun DrawScope.toolheadPicture(image: ImageBitmap) {
    val h = PICTURE_HEIGHT
    val w = h * image.width / image.height
    val left = TOOL_X - 0.4f * w
    drawImage(
        image,
        dstOffset = androidx.compose.ui.unit.IntOffset(left.toInt(), PICTURE_TOP.toInt()),
        dstSize = androidx.compose.ui.unit.IntSize(w.toInt(), h.toInt()),
        filterQuality = androidx.compose.ui.graphics.FilterQuality.High,
    )
}

/**
 * The toolhead under it all, drawn after the printer's own screen (a photo of the P2S's Nozzle & Extruder
 * page): the PTFE tube coming down into a light body seen a little from the
 * left (its darker right side showing, vents dotted low on it), a row of vent slots along the top, the big
 * round window with the two extruder gears and [filament] running between them, a dark lower band with a
 * notch, and the heatsink and nozzle hanging under it.
 */
internal fun DrawScope.toolhead(filament: Color?) {
    val left = TOOL_X - 58f
    val right = TOOL_X + 58f
    val side = right + 20f
    val top = 760f
    val bottom = 905f
    val lower = 884f
    val window = Offset(TOOL_X, 836f)

    // The PTFE tube from the bus is drawn with the feed lines ([feed]).

    // The right side, then the front over its edge.
    val sideFace = Path().apply {
        moveTo(right - 4f, top + 3f)
        lineTo(side - 7f, top + 7f)
        quadraticTo(side, top + 8f, side, top + 16f)
        lineTo(side, bottom - 7f)
        lineTo(right - 4f, bottom)
        close()
    }
    drawPath(sideFace, Brush.verticalGradient(listOf(P2sScreen.toolheadSideTop, P2sScreen.toolheadSideBottom), startY = top, endY = bottom))
    drawRect(P2sScreen.toolheadDark, Offset(right, lower), Size(side - right, bottom - 7f - lower), alpha = 0.7f)
    for (row in 0 until 5) for (col in 0 until 2) {
        drawCircle(P2sScreen.gearEdge, radius = 1.6f, center = Offset(right + 7f + col * 7f, 846f + row * 7f))
    }
    drawRoundRect(
        Brush.verticalGradient(listOf(P2sScreen.toolheadTop, P2sScreen.toolheadBottom), startY = top, endY = bottom),
        Offset(left, top), Size(right - left, bottom - top), CornerRadius(9f, 9f),
    )
    drawRoundRect(P2sScreen.toolheadEdge, Offset(left + 4f, top), Size(right - left - 8f, 5f), CornerRadius(3f, 3f))
    // The vent slots along the top.
    val slot = 14f
    val gap = 5f
    val slotsLeft = TOOL_X - (5 * slot + 4 * gap) / 2f
    for (i in 0 until 5) drawRoundRect(P2sScreen.toolheadDark, Offset(slotsLeft + i * (slot + gap), top + 8f), Size(slot, 7f), CornerRadius(2f, 2f))

    // The window: its rim, the dark inside, the filament, the two gears gripping it, the hot end's top below.
    drawCircle(P2sScreen.toolheadRim, radius = 37f, center = window)
    drawCircle(P2sScreen.toolheadWindow, radius = 34f, center = window)
    drawRect(P2sScreen.toolheadLower, Offset(TOOL_X - 6f, window.y + 10f), Size(12f, 20f))
    if (filament != null) drawLine(filament, Offset(TOOL_X, window.y - 34f), Offset(TOOL_X, window.y + 12f), strokeWidth = 3f)
    for (dx in listOf(-10f, 10f)) {
        val c = Offset(TOOL_X + dx, window.y - 10f)
        drawCircle(P2sScreen.gear, radius = 9f, center = c)
        drawCircle(P2sScreen.gearEdge, radius = 9f, center = c, style = Stroke(width = 2f))
        drawCircle(P2sScreen.toolheadDark, radius = 3.5f, center = c)
    }

    // The dark lower band, square at its top, rounded at the bottom; the notch the nozzle comes out of.
    drawRoundRect(P2sScreen.toolheadLower, Offset(left, lower), Size(right - left, bottom - lower), CornerRadius(9f, 9f))
    drawRect(P2sScreen.toolheadLower, Offset(left, lower), Size(right - left, 10f))
    drawRect(P2sScreen.toolheadWindow, Offset(TOOL_X - 8f, bottom - 8f), Size(16f, 8f))

    // The heatsink with its fins, then the nozzle.
    drawRect(P2sScreen.heatsink, Offset(TOOL_X - 7f, bottom), Size(14f, 16f))
    for (y in listOf(4f, 8f, 12f)) drawLine(P2sScreen.toolheadSideBottom, Offset(TOOL_X - 7f, bottom + y), Offset(TOOL_X + 7f, bottom + y), strokeWidth = 1.2f)
    val tip = Path().apply {
        moveTo(TOOL_X - 5f, bottom + 16f)
        lineTo(TOOL_X + 5f, bottom + 16f)
        lineTo(TOOL_X + 2f, bottom + 26f)
        lineTo(TOOL_X - 2f, bottom + 26f)
        close()
    }
    drawPath(tip, P2sScreen.nozzle)
    drawRect(P2sScreen.toolheadDark, Offset(TOOL_X - 1f, bottom + 26f), Size(2f, 3f))
}

/**
 * [AmsScene] on the printer page and the AMS page: tapping a spool brings it forward with the printer's
 * own little menu beside it (Edit, Load or Unload, Re-read; More opens the full sheet). The humidity
 * pill opens drying.
 */
@Composable
fun AmsSceneWithMenu(ui: FilamentUi, unit: AmsUnit?, sheets: FilamentSheets, modifier: Modifier = Modifier) {
    var menuFor by androidx.compose.runtime.saveable.rememberSaveable(stateSaver = SlotRefSaver) { androidx.compose.runtime.mutableStateOf<SlotRef?>(null) }
    var anchor by remember { androidx.compose.runtime.mutableStateOf(Rect.Zero) }
    androidx.compose.foundation.layout.Box(modifier) {
        AmsScene(
            filament = ui.filament,
            unit = unit,
            printerId = ui.printerId,
            chosen = menuFor,
            onTap = { ref, at ->
                menuFor = ref
                anchor = at
            },
            onHumidity = unit?.let { { sheets.drying(it) } },
            gramsOn = { ui.amounts.gramsOn(ui.printerId, it) },
        )
        androidx.compose.foundation.layout.Box(
            Modifier.offset { androidx.compose.ui.unit.IntOffset(anchor.left.toInt(), anchor.top.toInt()) }
                .size(with(androidx.compose.ui.platform.LocalDensity.current) { androidx.compose.ui.unit.DpSize(anchor.width.toDp(), anchor.height.toDp()) }),
        ) {
            // The app's own menu (the printer's grey one would not match the rest of the app): the same
            // actions, names and icons as the spool sheet; one that can't be used now is greyed with why under it.
            AppMenu(expanded = menuFor != null, onDismissRequest = { menuFor = null }, beside = true) {
                val ref = menuFor ?: return@AppMenu
                val slot = ui.filament.slot(ref)
                fun close() {
                    menuFor = null
                }
                if (slot != null && !slot.rfid) {
                    SpoolMenuItem(if (slot.isSet) "Edit" else "Set filament", OrcaIcons.Edit, sheets.editProblem(ref)) { close(); sheets.edit(ref) }
                }
                if (ui.filament.loaded == ref) {
                    SpoolMenuItem("Unload", FilamentIcons.Eject, ui.unloadProblem()) { close(); sheets.unload() }
                } else if (slot?.present != false) {
                    SpoolMenuItem("Load", FilamentIcons.Download, sheets.loadProblem(ref)) { close(); sheets.load(ref) }
                }
                if (FilamentIds.isAms(ref.amsId) && slot?.present != false) {
                    SpoolMenuItem("Read tag again", FilamentIcons.Nfc, sheets.rereadProblem(ref)) { close(); sheets.reread(ref) }
                }
                SpoolMenuItem("Spool details", OrcaIcons.Info, null) { close(); sheets.spool(ref) }
            }
        }
    }
}

/** One row of the spool menu, as the app's other menus; greyed with the reason under it when [problem] says why not. */
@Composable
private fun SpoolMenuItem(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector, problem: String?, onClick: () -> Unit) {
    androidx.compose.material3.DropdownMenuItem(
        text = {
            androidx.compose.foundation.layout.Column {
                androidx.compose.material3.Text(label)
                problem?.let {
                    androidx.compose.material3.Text(
                        it,
                        style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                        color = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        leadingIcon = { androidx.compose.material3.Icon(icon, contentDescription = null) },
        enabled = problem == null,
        onClick = onClick,
    )
}

/** Keeps the spool whose menu is open across a turn of the phone. */
private val SlotRefSaver = androidx.compose.runtime.saveable.Saver<SlotRef?, List<Int>>(
    save = { ref -> ref?.let { listOf(it.amsId, it.slotId) } ?: emptyList() },
    restore = { saved -> if (saved.size == 2) SlotRef(saved[0], saved[1]) else null },
)
