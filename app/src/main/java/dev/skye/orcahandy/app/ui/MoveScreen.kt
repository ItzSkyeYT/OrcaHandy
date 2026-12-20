@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package dev.skye.orcahandy.app.ui

import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.coroutineScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.MotionDurationScale
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.Animatable
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.skye.orcahandy.app.ui.theme.numeric
import dev.skye.orcahandy.core.Axis
import dev.skye.orcahandy.core.MotionLimits
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/*
 * The Move page (from Bambu Handy's XYZ page): the live
 * camera on top, then Handy's round pad for the toolhead (inner ring 1 mm,
 * outer ring 10 mm, Home in the middle), a Heatbed column and an Extruder
 * column. A long press on a 10 moves 50 mm. Everything is greyed while a print
 * runs; paused is fine.
 */

/** "Don't remind me again" on the Move page lasts until the app starts again: held by the process, not the screen. */
internal object MotionReminders {
    /** Home goes without asking "Home all axes?". */
    var homeAskOff by mutableStateOf(false)

    /** Moving an axis the printer hasn't homed goes without the warning. */
    var unhomedWarnOff by mutableStateOf(false)
}

/** What a tap asks for, held while a dialog asks first. */
private sealed interface MoveIntent {
    data class Step(val axis: Axis, val millimetres: Int) : MoveIntent

    data object Home : MoveIntent
}

/** One way on the pad: Y to the back at the top, as on a CoreXY printer seen from the front. */
private enum class PadDirection(val axis: Axis, val sign: Int, val label: String, val spoken: String, val startAngle: Float) {
    UP(Axis.Y, 1, "Y", "to the back", 225f),
    RIGHT(Axis.X, 1, "X", "right", -45f),
    DOWN(Axis.Y, -1, "−Y", "to the front", 45f),
    LEFT(Axis.X, -1, "−X", "left", 135f),
}

/** Where a finger is on the pad: Home ([direction] null), the inner 1 mm ring, or the outer 10 mm ring. */
private data class PadPart(val direction: PadDirection?, val outer: Boolean)

/** The pad's rings, as fractions of its radius. */
private const val HOME_RADIUS = 0.24f
private const val INNER_RADIUS = 0.6f

private const val LONG_MOVE_MM = 50

@Composable
fun MoveScreen(
    printer: PrinterUi,
    snackbarHostState: SnackbarHostState,
    actions: DetailActions,
    /** The printer's live camera, with its light button and pinch zoom. */
    camera: @Composable (Modifier) -> Unit,
    /** Opens the nozzle temperature dialog. */
    onSetNozzle: () -> Unit,
    onBack: () -> Unit,
) {
    BackHandler(onBack = onBack)
    val haptics = LocalHapticFeedback.current
    val window = rememberWindowShape()
    // It unfolds once, when it's opened: not again when the phone is turned.
    var unfolded by rememberSaveable { mutableStateOf(false) }
    val unfold = remember { Unfolding(unfolded) }
    LaunchedEffect(unfold) {
        if (unfolded) return@LaunchedEffect
        unfolded = true
        unfold.run { haptics.performHapticFeedback(HapticFeedbackType.SegmentTick) }
    }
    var asking by remember { mutableStateOf<MoveIntent?>(null) }
    val arrival = rememberArrival()

    fun send(intent: MoveIntent) {
        val queued = when (intent) {
            is MoveIntent.Step -> actions.move(intent.axis, intent.millimetres)
            MoveIntent.Home -> actions.home()
        }
        // Too many waiting, or the printer went away: a light buzz instead of the move.
        if (!queued) haptics.performHapticFeedback(HapticFeedbackType.Reject)
    }

    fun request(intent: MoveIntent) {
        val long = intent is MoveIntent.Step && kotlin.math.abs(intent.millimetres) == LONG_MOVE_MM
        haptics.performHapticFeedback(if (long) HapticFeedbackType.LongPress else HapticFeedbackType.SegmentTick)
        when {
            intent is MoveIntent.Home && !MotionReminders.homeAskOff -> asking = intent
            intent is MoveIntent.Step && printer.homedAxes?.contains(intent.axis) == false && !MotionReminders.unhomedWarnOff ->
                asking = intent
            else -> send(intent)
        }
    }

    val nozzleHot = (printer.nozzle?.currentCelsius ?: 0.0) >= MotionLimits.EXTRUDE_MIN_NOZZLE_CELSIUS
    fun extrude(millimetres: Int) {
        haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
        // Cold: the buttons look off, and a tap offers to heat the nozzle instead.
        if (!nozzleHot) return onSetNozzle()
        if (!actions.extrude(millimetres)) haptics.performHapticFeedback(HapticFeedbackType.Reject)
    }

    Scaffold(
        contentWindowInsets = SafeContentInsets,
        topBar = {
            TopAppBar(
                navigationIcon = { Named("Back") { IconButton(onClick = onBack) { Icon(OrcaIcons.ArrowBack, contentDescription = "Back") } } },
                title = {
                    Column {
                        Text("Move", maxLines = 1, style = MaterialTheme.typography.titleLargeEmphasized)
                        Text(
                            printer.name,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                actions = { StatusPill(printer.statusLabel, printer.tone, Modifier.padding(end = 12.dp)) },
                windowInsets = SafeBarInsets, expandedHeight = barHeight(),
            )
        },
        snackbarHost = { QuietSnackbarHost(snackbarHostState) },
    ) { padding ->
        val controls: @Composable ColumnScope.() -> Unit = {
            MoveControls(
                printer = printer,
                nozzleHot = nozzleHot,
                onStep = { axis, millimetres -> request(MoveIntent.Step(axis, millimetres)) },
                onHome = { request(MoveIntent.Home) },
                onExtrude = ::extrude,
                onSetNozzle = onSetNozzle,
                unfold = unfold,
            )
        }
        if (window.isWide) {
            // Landscape and tablets: a big picture on the left, the controls on the right.
            val side = centeredSidePadding(window.width, maxContentWidth = 1200.dp)
            Row(
                Modifier
                    .padding(padding.withoutBottom())
                    .fillMaxSize()
                    .padding(horizontal = side),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Box(Modifier.weight(0.55f).fillMaxHeight().padding(top = 4.dp, bottom = 24.dp)) {
                    camera(Modifier.fillMaxWidth())
                }
                Column(
                    Modifier
                        .weight(0.45f)
                        .fillMaxHeight()
                        .verticalScroll(rememberScrollState())
                        .padding(padding.insideEdges(side = 0.dp, top = 4.dp, bottom = 24.dp)),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                    content = controls,
                )
            }
        } else {
            // The camera stays put (its pinch zoom never fights a scroll); the controls scroll under it if needed.
            val side = centeredSidePadding(window.width)
            Column(
                Modifier
                    .padding(padding.withoutBottom())
                    .fillMaxSize()
                    .padding(horizontal = side),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Box(Modifier.padding(top = 4.dp).arrives(arrival, 0)) { camera(Modifier.fillMaxWidth()) }
                Column(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(padding.insideEdges(side = 0.dp, top = 0.dp, bottom = 32.dp)),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                    content = controls,
                )
            }
        }
    }

    when (val intent = asking) {
        MoveIntent.Home -> RemindingDialog(
            title = "Home all axes?",
            body = "Keep hands out of the printer.",
            confirmLabel = "Home",
            onConfirm = { dontRemind ->
                asking = null
                if (dontRemind) MotionReminders.homeAskOff = true
                send(MoveIntent.Home)
            },
            onDismiss = { asking = null },
        )
        is MoveIntent.Step -> RemindingDialog(
            title = "Home first?",
            body = "${printer.name} hasn't homed since it was switched on.",
            confirmLabel = "Home now",
            otherLabel = "Move anyway",
            onConfirm = { dontRemind ->
                asking = null
                if (dontRemind) MotionReminders.unhomedWarnOff = true
                send(MoveIntent.Home)
            },
            onOther = { dontRemind ->
                asking = null
                if (dontRemind) MotionReminders.unhomedWarnOff = true
                send(intent)
            },
            onDismiss = { asking = null },
        )
        null -> Unit
    }
}

/** The note when nothing may move, then the pad, the bed column and the extruder column side by side. */
@Composable
private fun MoveControls(
    printer: PrinterUi,
    nozzleHot: Boolean,
    onStep: (Axis, Int) -> Unit,
    onHome: () -> Unit,
    onExtrude: (Int) -> Unit,
    onSetNozzle: () -> Unit,
    unfold: Unfolding,
) {
    val enabled = printer.canMove
    if (!enabled) {
        Banner(
            kind = BannerKind.INFO,
            icon = OrcaIcons.Lock,
            title = "Moving is off right now",
            body = printer.moveNote ?: "${printer.name} can't move things right now.",
        )
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val column = 68.dp
        val gap = 12.dp
        val pad = (maxWidth - column * 2 - gap * 2).coerceIn(160.dp, 300.dp)
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(gap, Alignment.CenterHorizontally),
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                ColumnLabel("Toolhead")
                TravelPad(enabled = enabled, onStep = onStep, onHome = onHome, unfold = unfold, modifier = Modifier.size(pad))
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                // On bed-slingers (A1) Z moves the head; elsewhere (a P2S) it moves the bed.
                ColumnLabel(if (printer.bedSlinger) "Head Z" else "Heatbed")
                BedColumn(enabled = enabled, onStep = onStep, modifier = Modifier.width(column).height(pad).opens(0.5f) { unfold.bed.value })
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                ColumnLabel("Extruder")
                ExtruderColumn(
                    printer = printer,
                    enabled = enabled,
                    hot = nozzleHot,
                    onExtrude = onExtrude,
                    onSetNozzle = onSetNozzle,
                    modifier = Modifier.width(column).height(pad).opens(0f) { unfold.extruder.value },
                )
            }
        }
    }
    Column(Modifier.padding(horizontal = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Hint("Hold the outer ring, or a 10 on the bed, to move 50 mm.")
        if (enabled && !nozzleHot) {
            Hint("Extruding needs the nozzle at ${MotionLimits.EXTRUDE_MIN_NOZZLE_CELSIUS} °C. Tap it to heat.")
        }
    }
}

@Composable
private fun ColumnLabel(text: String) {
    Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
}

@Composable
private fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/**
 * Handy's round pad: four quarters (Y at the top, X on the right), each an
 * inner 1 mm and an outer 10 mm ring, Home in the middle. A long press on the
 * outer ring moves 50 mm. TalkBack gets every move as an action.
 */
@Composable
private fun TravelPad(enabled: Boolean, onStep: (Axis, Int) -> Unit, onHome: () -> Unit, unfold: Unfolding, modifier: Modifier = Modifier) {
    val step by rememberUpdatedState(onStep)
    val home by rememberUpdatedState(onHome)
    var pressed by remember { mutableStateOf<PadPart?>(null) }
    val scheme = MaterialTheme.colorScheme
    val measurer = rememberTextMeasurer()
    val axisStyle = MaterialTheme.typography.titleMedium.copy(color = scheme.onSurface)
    val ringStyle = MaterialTheme.typography.labelSmall.copy(color = scheme.onSurfaceVariant)

    fun fire(part: PadPart, long: Boolean) {
        val direction = part.direction ?: return home()
        val millimetres = when {
            !part.outer -> 1
            long -> LONG_MOVE_MM
            else -> 10
        }
        step(direction.axis, direction.sign * millimetres)
    }

    Box(
        modifier
            .aspectRatio(1f)
            .alpha(if (enabled) 1f else 0.38f)
            .semantics {
                contentDescription = "Toolhead pad"
                if (enabled) {
                    customActions = buildList {
                        PadDirection.entries.forEach { direction ->
                            listOf(1, 10, LONG_MOVE_MM).forEach { mm ->
                                add(CustomAccessibilityAction("Move the head ${direction.spoken} $mm mm") { step(direction.axis, direction.sign * mm); true })
                            }
                        }
                        add(CustomAccessibilityAction("Home all axes") { home(); true })
                    }
                }
            }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                detectTapGestures(
                    onPress = { at ->
                        pressed = padPartAt(at, size)
                        tryAwaitRelease()
                        pressed = null
                    },
                    onTap = { at -> padPartAt(at, size)?.let { fire(it, long = false) } },
                    onLongPress = { at -> padPartAt(at, size)?.let { fire(it, long = true) } },
                )
            }
            .drawBehind {
                // Home first, then the rings open out of it one after the other, turning into place.
                val open = unfold.outer.value
                rotate(-50f * (1f - open)) { drawPad(
                    home = unfold.home.value,
                    middle = unfold.inner.value,
                    edge = open,
                    pressed = pressed,
                    outer = scheme.surfaceContainerHigh,
                    inner = scheme.surfaceContainerHighest,
                    centre = scheme.secondaryContainer,
                    highlight = scheme.primaryContainer,
                    separator = scheme.surface,
                ) }
                val words = ((open - 0.55f) / 0.4f).coerceIn(0f, 1f)
                if (words == 0f) return@drawBehind
                val radius = size.minDimension / 2f * open
                val middle = Offset(size.width / 2f, size.height / 2f)
                // The axis names on the outer ring, like Handy's.
                PadDirection.entries.forEach { direction ->
                    val angle = Math.toRadians((direction.startAngle + 45f).toDouble())
                    val at = radius * (INNER_RADIUS + 1f) / 2f
                    drawLabel(measurer, direction.label, axisStyle.copy(color = axisStyle.color.copy(alpha = words)), middle + Offset((cos(angle) * at).toFloat(), (sin(angle) * at).toFloat()))
                }
                // The ring sizes along the diagonals: + between Y and X, − between −Y and −X.
                val diagonal = Math.toRadians(-45.0)
                listOf(
                    "+10" to (INNER_RADIUS + 1f) / 2f,
                    "+1" to (HOME_RADIUS + INNER_RADIUS) / 2f,
                ).forEach { (text, fraction) ->
                    val at = radius * fraction
                    val offset = Offset((cos(diagonal) * at).toFloat(), (sin(diagonal) * at).toFloat())
                    val style = ringStyle.copy(color = ringStyle.color.copy(alpha = words))
                    drawLabel(measurer, text, style, middle + offset)
                    drawLabel(measurer, text.replace('+', '−'), style, middle - offset)
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            OrcaIcons.Home,
            contentDescription = null,
            tint = if (pressed?.direction == null && pressed != null) scheme.onPrimaryContainer else scheme.onSecondaryContainer,
            modifier = Modifier.size(28.dp).graphicsLayer { unfold.home.value.let { scaleX = it; scaleY = it } },
        )
    }
}

/** The Move page opening: the pad's parts, then the two columns beside it, each 0 to 1 on a spring of its own. */
private class Unfolding(done: Boolean) {
    private val from = if (done) 1f else 0f
    val home = Animatable(from)
    val inner = Animatable(from)
    val outer = Animatable(from)
    val bed = Animatable(from)
    val extruder = Animatable(from)

    /** [landed] when the pad is open. */
    suspend fun run(landed: () -> Unit) = coroutineScope {
        val slowed = coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
        suspend fun part(what: Animatable<Float, AnimationVector1D>, after: Int, bounce: Float, speed: Float) = launch {
            delay((after * slowed).toLong())
            what.animateTo(1f, spring(dampingRatio = bounce, stiffness = speed))
        }
        part(home, 110, 0.5f, 520f)
        part(inner, 170, 0.6f, 420f)
        part(outer, 230, 0.62f, 340f)
        part(bed, 330, 0.62f, 360f)
        part(extruder, 400, 0.62f, 360f)
        launch {
            delay((430 * slowed).toLong())
            landed()
        }
    }
}

/** A column that opens up from a line: [middle] 0.5 both ways at once, 0 downwards. */
private fun Modifier.opens(middle: Float, open: () -> Float) = graphicsLayer {
    val t = open()
    transformOrigin = TransformOrigin(0.5f, middle)
    scaleY = 0.15f + 0.85f * t
    scaleX = 0.6f + 0.4f * t
    alpha = (t * 2.5f).coerceIn(0f, 1f)
}

/** Which part of a pad of [size] (pixels) [at] falls on, or null outside it. */
private fun padPartAt(at: Offset, size: IntSize): PadPart? {
    val radius = minOf(size.width, size.height) / 2f
    val dx = at.x - size.width / 2f
    val dy = at.y - size.height / 2f
    val distance = hypot(dx, dy)
    if (distance > radius) return null
    if (distance < radius * HOME_RADIUS) return PadPart(direction = null, outer = false)
    val degrees = Math.toDegrees(atan2(dy, dx).toDouble())
    val direction = when {
        degrees >= -135 && degrees < -45 -> PadDirection.UP
        degrees >= -45 && degrees < 45 -> PadDirection.RIGHT
        degrees >= 45 && degrees < 135 -> PadDirection.DOWN
        else -> PadDirection.LEFT
    }
    return PadPart(direction, outer = distance >= radius * INNER_RADIUS)
}

private fun DrawScope.drawPad(home: Float, middle: Float, edge: Float, pressed: PadPart?, outer: Color, inner: Color, centre: Color, highlight: Color, separator: Color) {
    val radius = size.minDimension / 2f * edge
    val ring = size.minDimension / 2f * INNER_RADIUS * middle
    val core = size.minDimension / 2f * HOME_RADIUS * home
    val middle = Offset(size.width / 2f, size.height / 2f)
    fun slice(direction: PadDirection, fraction: Float, color: Color) {
        val r = if (fraction == INNER_RADIUS) ring else radius
        drawArc(color, direction.startAngle, 90f, useCenter = true, topLeft = middle - Offset(r, r), size = Size(r * 2, r * 2))
    }
    drawCircle(outer, radius, middle)
    pressed?.direction?.takeIf { pressed.outer }?.let { slice(it, 1f, highlight) }
    drawCircle(inner, ring, middle)
    pressed?.direction?.takeIf { !pressed.outer }?.let { slice(it, INNER_RADIUS, highlight) }
    // The quarters' edges, as gaps in the page's own colour.
    val reach = maxOf(radius, ring) * 0.7072f
    val stroke = 3.dp.toPx()
    drawLine(separator, middle + Offset(-reach, -reach), middle + Offset(reach, reach), stroke)
    drawLine(separator, middle + Offset(-reach, reach), middle + Offset(reach, -reach), stroke)
    if (core > 0f) drawCircle(separator, core + stroke, middle)
    drawCircle(if (pressed != null && pressed.direction == null) highlight else centre, core, middle)
}

private fun DrawScope.drawLabel(
    measurer: androidx.compose.ui.text.TextMeasurer,
    text: String,
    style: TextStyle,
    centre: Offset,
) {
    val layout = measurer.measure(text, style)
    drawText(layout, topLeft = centre - Offset(layout.size.width / 2f, layout.size.height / 2f))
}

/** Handy's Heatbed column: ↑10 and ↑1, a gap, ↓1 and ↓10. The arrow is the way the bed goes; a long press on a 10 moves 50. */
@Composable
private fun BedColumn(enabled: Boolean, onStep: (Axis, Int) -> Unit, modifier: Modifier = Modifier) {
    // Z+ takes the bed away from the nozzle (down) on a CoreXY printer, so "up" is negative.
    Column(modifier.alpha(if (enabled) 1f else 0.38f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.weight(1f).clip(RoundedCornerShape(20.dp)), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            StepButton(OrcaIcons.ArrowUpToBar, "10", "Bed up 10 mm", strong = true, enabled = enabled,
                onClick = { onStep(Axis.Z, -10) }, onLongClick = { onStep(Axis.Z, -LONG_MOVE_MM) })
            StepButton(OrcaIcons.ArrowUpToBar, "1", "Bed up 1 mm", strong = false, enabled = enabled,
                onClick = { onStep(Axis.Z, -1) })
        }
        Column(Modifier.weight(1f).clip(RoundedCornerShape(20.dp)), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            StepButton(OrcaIcons.ArrowDownToBar, "1", "Bed down 1 mm", strong = false, enabled = enabled,
                onClick = { onStep(Axis.Z, 1) })
            StepButton(OrcaIcons.ArrowDownToBar, "10", "Bed down 10 mm", strong = true, enabled = enabled,
                onClick = { onStep(Axis.Z, 10) }, onLongClick = { onStep(Axis.Z, LONG_MOVE_MM) })
        }
    }
}

/**
 * The nozzle's temperature (tap to set it), then pull and push, 10 mm each.
 * With the nozzle under 170 °C the buttons look off and a tap offers the heat.
 */
@Composable
private fun ExtruderColumn(
    printer: PrinterUi,
    enabled: Boolean,
    hot: Boolean,
    onExtrude: (Int) -> Unit,
    onSetNozzle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val nozzle = printer.nozzle
        Surface(
            onClick = onSetNozzle,
            enabled = printer.canSetTemperature,
            shape = RoundedCornerShape(20.dp),
            color = if (nozzle?.isHeating == true) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier
                .fillMaxWidth()
                .semantics { contentDescription = "Nozzle ${nozzle?.current ?: "unknown"}, ${nozzle?.target ?: ""}. Tap to set." },
        ) {
            Column(Modifier.padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(OrcaIcons.Nozzle, contentDescription = null, modifier = Modifier.size(16.dp))
                Text(
                    nozzle?.currentCelsius?.let { "${it.toInt()}°" } ?: "–",
                    style = MaterialTheme.typography.titleMedium.numeric(),
                    maxLines = 1,
                )
                Text(
                    when (val target = nozzle?.targetCelsius) {
                        null -> " "
                        0 -> "off"
                        else -> "→ $target°"
                    },
                    style = MaterialTheme.typography.labelSmall.numeric(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        }
        val ready = enabled && hot
        Column(
            Modifier
                .weight(1f)
                .clip(RoundedCornerShape(20.dp))
                .alpha(if (ready) 1f else 0.38f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            // Cold but otherwise allowed: still tappable, to offer the heat.
            StepButton(OrcaIcons.ArrowUp, "Pull", "Pull 10 mm of filament", strong = true, enabled = enabled,
                onClick = { onExtrude(-MotionLimits.EXTRUDE_MM) })
            StepButton(OrcaIcons.ArrowDown, "Push", "Push 10 mm of filament", strong = true, enabled = enabled,
                onClick = { onExtrude(MotionLimits.EXTRUDE_MM) })
        }
    }
}

/** One button of a column: an icon over a short label, the whole block tappable. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ColumnScope.StepButton(
    icon: ImageVector,
    label: String,
    description: String,
    strong: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
) {
    val scheme = MaterialTheme.colorScheme
    Box(
        Modifier
            .weight(1f)
            .fillMaxWidth()
            .background(if (strong) scheme.surfaceContainerHigh else scheme.surfaceContainerHighest)
            .combinedClickable(
                enabled = enabled,
                role = Role.Button,
                onClickLabel = description,
                onLongClickLabel = onLongClick?.let { "$description, 50 mm" },
                onLongClick = onLongClick,
                onClick = onClick,
            )
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.height(2.dp))
            Text(label, style = MaterialTheme.typography.labelLarge.numeric(), maxLines = 1)
        }
    }
}

/** A question with "Don't remind me again" (until the app starts again) and up to two answers. */
@Composable
private fun RemindingDialog(
    title: String,
    body: String,
    confirmLabel: String,
    onConfirm: (dontRemind: Boolean) -> Unit,
    onDismiss: () -> Unit,
    otherLabel: String? = null,
    onOther: ((dontRemind: Boolean) -> Unit)? = null,
) {
    var dontRemind by remember { mutableStateOf(false) }
    AppDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(OrcaIcons.Home, contentDescription = null) },
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(body)
                Row(
                    Modifier
                        .fillMaxWidth()
                        .toggleable(value = dontRemind, role = Role.Checkbox, onValueChange = { dontRemind = it }),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = dontRemind, onCheckedChange = null)
                    Spacer(Modifier.width(12.dp))
                    Text("Don't remind me again", style = MaterialTheme.typography.bodyMedium)
                }
            }
        },
        confirmButton = { TextButton(onClick = { onConfirm(dontRemind) }) { Text(confirmLabel) } },
        dismissButton = {
            Row {
                if (otherLabel != null && onOther != null) {
                    TextButton(onClick = { onOther(dontRemind) }) { Text(otherLabel) }
                }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        },
    )
}
