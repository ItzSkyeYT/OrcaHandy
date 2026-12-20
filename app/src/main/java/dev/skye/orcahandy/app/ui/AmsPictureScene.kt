package dev.skye.orcahandy.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import dev.skye.orcahandy.core.AmsKind
import dev.skye.orcahandy.core.AmsLook
import dev.skye.orcahandy.core.AmsPicture
import dev.skye.orcahandy.core.AmsUnit
import dev.skye.orcahandy.core.FilamentIds
import dev.skye.orcahandy.core.FilamentSlot
import dev.skye.orcahandy.core.FilamentStatus
import dev.skye.orcahandy.core.LoadedLook
import dev.skye.orcahandy.core.SlotRef
import dev.skye.orcahandy.core.SpoolLook

/*
 * The AMS in 3D, with its transparent hood: our own
 * model of the AMS 2 Pro, rendered in Blender, coloured on the phone for whatever is in the slots (AmsPicture). This
 * file lays the app's own words over it: what each spool is and has left, the slots' names, the humidity, the tube
 * into the toolhead. Every position is in AmsScene's units (1360 x 990).
 */

/** Paints [AmsPicture] for the spools there are. */
interface AmsPainter {
    /** [look]'s picture when it is still kept, at once. */
    fun ready(look: AmsLook): ImageBitmap?

    /** [look]'s picture, made if need be; null when it can't be (then [AmsScene] draws its own). */
    suspend fun paint(look: AmsLook): ImageBitmap?
}

/** Null where there is no painter (iOS for now): [AmsScene] draws the AMS itself, as before. */
val LocalAmsPainter = staticCompositionLocalOf<AmsPainter?> { null }

/** The 3D picture is the four-slot AMS; an AMS HT, with its one spool, keeps the drawing. */
internal fun isPictured(unit: AmsUnit?): Boolean = unit == null || (unit.kind != AmsKind.AMS_HT && unit.slots.size != 1)

/** What the picture has to show. */
internal fun amsLook(filament: FilamentStatus, unit: AmsUnit?, chosen: SlotRef?, gramsOn: (FilamentSlot) -> Int? = { null }): AmsLook = AmsLook(
    slots = unit?.let { u -> List(4) { i -> u.slots.firstOrNull { it.slot.slotId == i }?.takeIf { it.present != false }?.look(chosen, gramsOn) } },
    external = filament.external.firstOrNull()?.look(chosen, gramsOn),
    loaded = filament.loaded?.let { ref -> LoadedLook(filament.slot(ref)?.look(null, gramsOn)?.colours?.firstOrNull() ?: AmsPicture.UNKNOWN, ref.isExternal) },
)

/**
 * Any colour the printer gives, Bambu's, a custom one or several at once. A roll it doesn't recognise ("?") has none, and
 * is drawn bare; one it does, but without a colour (clear), is grey.
 */
private fun FilamentSlot.look(chosen: SlotRef?, gramsOn: (FilamentSlot) -> Int?) = SpoolLook(
    colours = colors.takeIf { it.size > 1 }.orEmpty().mapNotNull(::spoolColor).ifEmpty { listOfNotNull(spoolColor(color)) }.map(::rgb)
        .ifEmpty { if (isSet) listOf(AmsPicture.UNKNOWN) else emptyList() },
    chosen = slot == chosen,
    level = if (isSet) AmsPicture.levelOf(gramsOn(this)) else null,
)

private fun rgb(colour: Color): Int {
    fun part(v: Float) = (v * 255f + 0.5f).toInt().coerceIn(0, 255)
    return (part(colour.red) shl 16) or (part(colour.green) shl 8) or part(colour.blue)
}

internal sealed interface AmsPainting {
    /** Being made for the first time (a moment). */
    data object Coming : AmsPainting
    data object None : AmsPainting
    class Ready(val image: ImageBitmap) : AmsPainting
}

/** [look]'s picture; while a new one is made, the one before it stays. */
@Composable
internal fun amsPainting(look: AmsLook?): AmsPainting {
    val painter = LocalAmsPainter.current
    if (painter == null || look == null) return AmsPainting.None
    var shown by remember(painter) { mutableStateOf<AmsPainting>(AmsPainting.Coming) }
    LaunchedEffect(painter, look) { shown = painter.paint(look)?.let(AmsPainting::Ready) ?: AmsPainting.None }
    return painter.ready(look)?.let(AmsPainting::Ready) ?: shown
}

/** How far right of the drawing's place the humidity pill sits: the real AMS is wider than it was drawn. */
private const val PILL_SHIFT = 51f

/** The feeders stand in front of the spools, so from a little to the right they show left of their column. */
private const val FEEDER_DX = -19f
private const val TOOL = 704f
private const val HEAD_TOP = 735f
private const val HEAD_HEIGHT = 248f

/** The eye on the grey roller under a feeder, and the word in an empty slot's place. */
private val OnRoller = Color(0xFF222325)
private val EmptyInk = Color(0xFF8C9094)

/**
 * The scene over [picture] (null while the first one is made), in scene units. [targets] gets where each spool can be
 * tapped, in pixels ([k] of them to a unit), and the result is the humidity pill's place.
 */
internal fun DrawScope.amsPictureScene(
    measurer: TextMeasurer,
    picture: ImageBitmap?,
    look: AmsLook,
    filament: FilamentStatus,
    unit: AmsUnit?,
    toolhead: ImageBitmap?,
    k: Float,
    targets: MutableList<Pair<Rect, SlotRef>>,
): Rect {
    if (picture != null) {
        drawImage(
            picture,
            dstOffset = IntOffset(AmsPicture.LEFT, AmsPicture.TOP),
            dstSize = IntSize(AmsPicture.WIDTH, AmsPicture.HEIGHT),
            filterQuality = FilterQuality.High,
        )
    }
    var pill = Rect.Zero
    if (unit != null) {
        for (slot in unit.slots.filter { it.slot.slotId in 0..3 }) {
            val x = AmsPicture.COLUMN + AmsPicture.PITCH * slot.slot.slotId
            if (slot.present == false) {
                text(measurer, "Empty", x + 2.6f, 97f, 27f, EmptyInk)
            } else {
                label(measurer, slot.type?.takeIf { it.isNotBlank() } ?: "?", x)
                remainBar(slot.remainPercent, x)
                dotsDown(x, look.slots?.getOrNull(slot.slot.slotId))
            }
            text(measurer, FilamentIds.slotName(slot.slot), x + FEEDER_DX, 471f, 30f, slotInk(filament, slot))
            eye(x + FEEDER_DX, 551f, OnRoller)
            targets += Rect((x - AmsPicture.PITCH / 2) * k, 0f, (x + AmsPicture.PITCH / 2) * k, 632.5f * k) to slot.slot
        }
        translate(PILL_SHIFT, 0f) { humidityPill(measurer, unit) }
        pill = Rect((PILL.left + PILL_SHIFT) * k, PILL.top * k, (PILL.right + PILL_SHIFT) * k, PILL.bottom * k)
    }
    filament.external.firstOrNull()?.let { external ->
        val x = AmsPicture.EXTERNAL_COLUMN
        label(measurer, external.type?.takeIf { it.isNotBlank() } ?: "?", x)
        dotsDown(x, look.external)
        text(measurer, "Ext", 1209f, 656f, 35f, inkColour)
        editMark(1251f, 638.5f)
        targets += Rect((x - 120f) * k, 0f, (x + 160f) * k, 690f * k) to external.slot
    }
    if (toolhead == null) {
        toolhead(loadedInk(filament))
    } else {
        toolheadWithTube(toolhead, picture)
    }
    return pill
}

/** The dotted line from a spool's words down to its filament, wherever that starts. */
private fun DrawScope.dotsDown(x: Float, spool: SpoolLook?) =
    dotted(x, 123f, (spool?.let(AmsPicture::topOf) ?: 236f) - 3f, dash = 7.5f, period = 14.65f)

/**
 * The P2S's toolhead picture, its nozzle under the tube, and the tube going into the slot in its top: in front of the
 * slot's back rim, down between the ribs, gone behind its front lip. Measured on the picture (199 x 300): the tip is at
 * x 75.5, the slot from row 9 to row 20.
 */
private fun DrawScope.toolheadWithTube(head: ImageBitmap, picture: ImageBitmap?) {
    val width = HEAD_HEIGHT * head.width / head.height
    translate(TOOL - width * 75.5f / 199f, HEAD_TOP) {
        drawImage(head, dstSize = IntSize(width.toInt(), HEAD_HEIGHT.toInt()), filterQuality = FilterQuality.High)
    }
    if (picture == null) return
    val left = 697
    val top = 722
    val size = IntSize(14, 30)
    drawImage(
        picture,
        srcOffset = IntOffset(left - AmsPicture.LEFT, top - AmsPicture.TOP),
        srcSize = size,
        dstOffset = IntOffset(left, top),
        dstSize = size,
        filterQuality = FilterQuality.High,
    )
    val slotTop = HEAD_TOP + HEAD_HEIGHT * 9f / 300f
    val lip = (top + size.height).toFloat()
    drawRect(
        Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.72f)), startY = slotTop, endY = lip),
        Offset(left.toFloat(), slotTop),
        Size(size.width.toFloat(), lip - slotTop),
    )
}
