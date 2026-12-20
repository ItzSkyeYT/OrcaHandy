package dev.skye.orcahandy.app.ui

import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.runtime.setValue
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.node.requireDensity
import androidx.compose.ui.node.requireLayoutCoordinates
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.util.lerp
import kotlinx.coroutines.launch
import kotlin.math.max

/**
 * How OrcaHandy moves. One set of
 * springs for everything, so it all feels like one thing. Android's "Remove animations" switches them off by itself.
 */
internal object Springs {
    /** Into place, with the smallest of overshoots: what travels or grows. */
    fun <T> soft(): SpringSpec<T> = spring(dampingRatio = 0.8f, stiffness = 380f)

    /** The edge in front. */
    fun <T> quick(): SpringSpec<T> = spring(dampingRatio = 0.78f, stiffness = 1_300f)

    /** Away again, or a colour: no overshoot. */
    fun <T> calm(): SpringSpec<T> = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 700f)
}

/**
 * A switch whose knob stretches towards where it's going and then gathers itself, and gets its tick drawn in. The size,
 * colours and touch area of Material's. [onCheckedChange] null when the row around it is what's tapped.
 */
@Composable
fun AppSwitch(checked: Boolean, onCheckedChange: ((Boolean) -> Unit)?, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val scheme = MaterialTheme.colorScheme
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    // The knob's two ends, each on its own spring (dp from the left): the one in front gets there first.
    val left = remember { Animatable(if (checked) ON_LEFT else OFF_LEFT) }
    val right = remember { Animatable(if (checked) ON_RIGHT else OFF_RIGHT) }
    val on = remember { Animatable(if (checked) 1f else 0f) }
    val tick = remember { Animatable(if (checked) 1f else 0f) }
    LaunchedEffect(checked) {
        launch { on.animateTo(if (checked) 1f else 0f, Springs.calm()) }
        if (!checked) launch { tick.animateTo(0f, tween(60)) }
        // Right across first, then the end it came from follows.
        val front = if (checked) right else left
        val behind = if (checked) left else right
        front.animateTo(if (checked) ON_RIGHT else OFF_LEFT, tween(110, easing = LinearOutSlowInEasing))
        if (checked) launch { tick.animateTo(1f, tween(220, delayMillis = 50, easing = FastOutSlowInEasing)) }
        behind.animateTo(if (checked) ON_LEFT else OFF_RIGHT, spring(dampingRatio = 0.62f, stiffness = 800f))
    }
    val grown by animateFloatAsState(if (pressed && enabled) 1f else 0f, Springs.quick(), label = "switch pressed")
    val path = remember { Path() }
    val part = remember { Path() }
    val measure = remember { PathMeasure() }
    Box(
        modifier
            .then(if (onCheckedChange != null) Modifier.minimumInteractiveComponentSize() else Modifier)
            .then(
                if (onCheckedChange == null) Modifier
                else Modifier.toggleable(checked, interactionSource = source, indication = null, enabled = enabled, role = Role.Switch, onValueChange = onCheckedChange),
            )
            .size(52.dp, 32.dp)
            .drawBehind {
                val t = on.value.coerceIn(0f, 1f)
                val dim = if (enabled) 1f else 0.38f
                val round = CornerRadius(size.height / 2)
                drawRoundRect(lerp(scheme.surfaceContainerHighest, scheme.primary, t), cornerRadius = round, alpha = dim)
                val line = 2.dp.toPx()
                if (t < 1f) {
                    drawRoundRect(
                        scheme.outline, Offset(line / 2, line / 2), Size(size.width - line, size.height - line), CornerRadius((size.height - line) / 2),
                        style = Stroke(line), alpha = dim * (1 - t),
                    )
                }
                val extra = 2.dp.toPx() * grown
                val a = (left.value.dp.toPx() - extra).coerceAtLeast(3.dp.toPx())
                val b = (right.value.dp.toPx() + extra).coerceAtMost(size.width - 3.dp.toPx())
                val across = max(b - a, 12.dp.toPx())
                // Pulled long it gets a little thinner, like something soft.
                val resting = lerp(16f, 24f, t).dp.toPx() + extra * 2
                val tall = (resting - (across - resting).coerceAtLeast(0f) * 0.18f).coerceAtLeast(12.dp.toPx())
                drawRoundRect(
                    lerp(scheme.outline, scheme.onPrimary, t), Offset(a, (size.height - tall) / 2), Size(across, tall), CornerRadius(tall / 2), alpha = dim,
                )
                if (tick.value > 0f) {
                    val cx = (a + b) / 2
                    val cy = size.height / 2
                    val u = 1.dp.toPx()
                    path.rewind()
                    path.moveTo(cx - 4.6f * u, cy + 0.3f * u)
                    path.lineTo(cx - 1.4f * u, cy + 3.5f * u)
                    path.lineTo(cx + 4.8f * u, cy - 3.2f * u)
                    measure.setPath(path, false)
                    part.rewind()
                    measure.getSegment(0f, measure.length * tick.value, part, true)
                    drawPath(part, scheme.primary, style = Stroke(2f * u, cap = StrokeCap.Round, join = StrokeJoin.Round), alpha = dim)
                }
            },
    )
}

private const val OFF_LEFT = 8f
private const val OFF_RIGHT = 24f
private const val ON_LEFT = 24f
private const val ON_RIGHT = 48f

/**
 * One of several, as pills: the blue slides over to the one that's tapped, and the one it's on is rounder. [selected] is
 * a place in [options], or -1. They go on to the next line where there's no room, or with [scrolls] stay on one.
 * [onPicture]: over a camera's picture, dark behind each.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ChoicePills(options: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier, scrolls: Boolean = false, onPicture: Boolean = false) {
    val places = remember { mutableStateMapOf<Int, Rect>() }
    val puck = remember { Animatable(Rect.Zero, Rect.VectorConverter) }
    val there by animateFloatAsState(if (selected in options.indices) 1f else 0f, Springs.calm(), label = "pill there")
    val target = places[selected].takeIf { selected in options.indices }
    val was = remember { intArrayOf(-1) }
    LaunchedEffect(selected, target) {
        if (selected !in options.indices) was[0] = -1
        target ?: return@LaunchedEffect
        // The first one, and a row laid out anew, are just there: only a tap makes it travel.
        if (was[0] < 0 || was[0] == selected && !puck.isRunning) puck.snapTo(target) else puck.animateTo(target, Springs.soft())
        was[0] = selected
    }
    val colour = MaterialTheme.colorScheme.secondaryContainer
    // Room above and below as Material's chips keep it.
    val slide = Modifier.padding(vertical = 6.dp).drawBehind {
        if (onPicture) places.forEach { (i, at) -> if (i < options.size) drawRoundRect(Color.Black, at.topLeft, at.size, CornerRadius(at.height / 2), alpha = 0.55f) }
        // Before it has ever moved it's simply there, from the very first frame.
        val r = if (puck.value.width > 0f) puck.value else places[selected].takeIf { selected in options.indices } ?: Rect.Zero
        if (r.width > 0f) drawRoundRect(colour, r.topLeft, r.size, CornerRadius(r.height / 2), alpha = there)
    }
    val pills: @Composable () -> Unit = {
        options.forEachIndexed { i, text -> Pill(text, i == selected, onPicture, Modifier.onPlaced { places[i] = Rect(it.positionInParent(), it.size.toSize()) }) { onSelect(i) } }
    }
    if (scrolls) {
        Row(modifier.horizontalScroll(rememberScrollState()).then(slide).selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) { pills() }
    } else {
        FlowRow(modifier.then(slide).selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) { pills() }
    }
}

/** For options that are more than their words. */
@Composable
fun <T> ChoicePills(options: List<T>, selected: T?, label: (T) -> String, modifier: Modifier = Modifier, scrolls: Boolean = false, onSelect: (T) -> Unit) =
    ChoicePills(options.map(label), options.indexOf(selected), { onSelect(options[it]) }, modifier, scrolls)

@Composable
private fun Pill(text: String, selected: Boolean, onPicture: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val round by animateFloatAsState(if (selected) 18f else 10f, Springs.soft(), label = "pill shape")
    val edge by animateFloatAsState(if (selected) 0f else 1f, Springs.calm(), label = "pill edge")
    val ink by animateColorAsState(if (selected) scheme.onSecondaryContainer else if (onPicture) Color.White else scheme.onSurfaceVariant, Springs.calm(), label = "pill ink")
    Box(
        modifier
            .height(36.dp)
            .clip(RoundedCornerShape(round.dp))
            .selectable(selected, role = Role.RadioButton, onClick = onClick)
            .drawBehind {
                val line = 1.dp.toPx()
                if (edge > 0f && !onPicture) drawRoundRect(
                    scheme.outlineVariant, Offset(line / 2, line / 2), Size(size.width - line, size.height - line), CornerRadius(round.coerceAtLeast(0f).dp.toPx() - line / 2),
                    style = Stroke(line), alpha = edge.coerceIn(0f, 1f),
                )
            }
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, style = MaterialTheme.typography.labelLarge, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis) }
}

/** The rectangle in a layer of [size] that something has grown to at [t]: from [start] (in that layer, null for a little under its place) to all of it. */
internal fun androidx.compose.ui.graphics.GraphicsLayerScope.growFrom(start: Rect?, radius: Float, t: Float) {
    val whole = Rect(0f, 0f, size.width, size.height)
    val from = start ?: Rect(whole.left + size.width * 0.06f, whole.top + size.height * 0.12f, whole.right - size.width * 0.06f, whole.bottom)
    val now = mix(from, whole, t)
    // Round like a card until it's nearly there: then it's the screen.
    val round = lerp(radius, 28f, (t * 3f).coerceIn(0f, 1f)) * (1f - ((t - 0.8f) / 0.2f).coerceIn(0f, 1f))
    shape = PlacedShape(now, minOf(round.dp.toPx(), now.width / 2, now.height / 2))
    clip = true
    alpha = (t * 7f).coerceIn(0f, 1f)
}

/**
 * [page] over [under]: it grows out of the tile that was tapped and goes back into it, while what's under it steps back a
 * little. What's under stays as it was, scrolled where it was; [under] is told when it's covered.
 */
@Composable
internal fun GrowingPage(open: Boolean, under: @Composable (covered: Boolean) -> Unit, page: @Composable () -> Unit) {
    val grown = remember { Animatable(if (open) 1f else 0f) }
    var there by remember { androidx.compose.runtime.mutableStateOf(open) }
    val from = remember { arrayOfNulls<TapPlace>(1) }
    var corner by remember { androidx.compose.runtime.mutableStateOf(Offset.Zero) }
    LaunchedEffect(open) {
        if (open) {
            if (!there) from[0] = LastTap.take()
            there = true
            grown.animateTo(1f, Springs.soft())
        } else if (there) {
            grown.animateTo(0f, Springs.calm())
            there = false
        }
    }
    val covered = open || there
    Box(Modifier.onPlaced { corner = it.boundsInWindow().topLeft }) {
        Box(
            Modifier
                .graphicsLayer {
                    val back = 1f - 0.06f * grown.value.coerceIn(0f, 1f)
                    scaleX = back
                    scaleY = back
                }
                // Wholly covered it needn't be drawn, and nobody's to be read it.
                .drawWithContent { if (grown.value < 1f || grown.isRunning) drawContent() }
                .then(if (covered) Modifier.clearAndSetSemantics { } else Modifier),
        ) { under(covered) }
        if (covered) {
            Box(Modifier.matchParentSize().drawBehind { drawRect(Color.Black, alpha = 0.45f * grown.value.coerceIn(0f, 1f)) })
            Box(
                Modifier.matchParentSize().graphicsLayer {
                    if (grown.value != 1f || grown.isRunning) growFrom(from[0]?.now()?.place?.translate(-corner.x, -corner.y), from[0]?.radius ?: 28f, grown.value)
                },
            ) { page() }
        }
    }
}

/** A rounded rectangle anywhere, for what grows out of one place into another. */
internal class PlacedShape(private val rect: Rect, private val radius: Float) : androidx.compose.ui.graphics.Shape {
    override fun createOutline(size: Size, layoutDirection: androidx.compose.ui.unit.LayoutDirection, density: androidx.compose.ui.unit.Density) =
        androidx.compose.ui.graphics.Outline.Rounded(androidx.compose.ui.geometry.RoundRect(rect, CornerRadius(radius.coerceAtLeast(0f))))
}

internal fun mix(a: Rect, b: Rect, t: Float) = Rect(lerp(a.left, b.left, t), lerp(a.top, b.top, t), lerp(a.right, b.right, t), lerp(a.bottom, b.bottom, t))

/** Lines that come in one after the other: each a little later than the one before, from [shift]. [clock] runs 0 to 1 over [CASCADE_MS]. */
@Composable
internal fun Cascade(clock: () -> Float, modifier: Modifier = Modifier, shift: Offset = Offset(0f, 10f), gap: Int = 0, content: @Composable () -> Unit) {
    androidx.compose.ui.layout.Layout(content, modifier) { measurables, constraints ->
        val width = if (constraints.hasFixedWidth) constraints.maxWidth
        else measurables.maxOfOrNull { it.maxIntrinsicWidth(constraints.maxHeight) }?.coerceIn(constraints.minWidth, constraints.maxWidth) ?: constraints.minWidth
        val lines = measurables.map { it.measure(androidx.compose.ui.unit.Constraints(minWidth = width, maxWidth = width)) }
        val space = gap.dp.roundToPx()
        layout(width, (lines.sumOf { it.height } + space * (lines.size - 1).coerceAtLeast(0)).coerceAtLeast(constraints.minHeight)) {
            var y = 0
            lines.forEachIndexed { i, line ->
                line.placeWithLayer(0, y) {
                    val t = FastOutSlowInEasing.transform(((clock() * CASCADE_MS - 40 - i * 32) / 200f).coerceIn(0f, 1f))
                    alpha = t
                    translationX = shift.x.dp.toPx() * (1 - t)
                    translationY = shift.y.dp.toPx() * (1 - t)
                }
                y += line.height + space
            }
        }
    }
}

internal const val CASCADE_MS = 560

/**
 * A page that has just come up: its cards follow each other in.
 * Only those there from the start: what's scrolled to later is simply there. [plays] false when it's only come back to.
 */
internal class Arrival(private val plays: Boolean, /** Where the cards come from: 1 the right, -1 the left, 0 from below. */ val side: Int = 0) {
    private val since = kotlin.time.TimeSource.Monotonic.markNow()
    val fresh: Boolean get() = plays && since.elapsedNow().inWholeMilliseconds < 700
}

/** The arrival of the page this is on; one that's only come back to has its cards where they were. */
internal val LocalArrival = androidx.compose.runtime.compositionLocalOf { Arrival(false) }

@Composable
internal fun rememberArrival(plays: Boolean = true, side: Int = 0): Arrival = remember { Arrival(plays, side) }

/** The [place]th card of a page that comes up: slides in and settles, a moment after the one before it. */
internal fun Modifier.arrives(arrival: Arrival, place: Int): Modifier =
    this then ArrivesElement(arrival, place, if (arrival.side == 0) Offset(0f, 72f) else Offset(arrival.side * 190f, 0f))

private data class ArrivesElement(val arrival: Arrival, val place: Int, val from: Offset) : androidx.compose.ui.node.ModifierNodeElement<ArrivesNode>() {
    override fun create() = ArrivesNode(arrival, place, from)
    override fun update(node: ArrivesNode) { node.from = from }
}

private class ArrivesNode(val arrival: Arrival, val place: Int, var from: Offset) : Modifier.Node(), androidx.compose.ui.node.LayoutModifierNode {
    private var at = Animatable(1f)

    override fun onAttach() {
        if (!arrival.fresh) return
        at = Animatable(0f)
        coroutineScope.launch {
            // "Remove animations": no waiting either.
            kotlinx.coroutines.delay((place.coerceAtMost(9) * 50 * (coroutineContext[androidx.compose.ui.MotionDurationScale]?.scaleFactor ?: 1f)).toLong())
            at.animateTo(1f, spring(dampingRatio = 0.76f, stiffness = 240f))
        }
    }

    override fun androidx.compose.ui.layout.MeasureScope.measure(measurable: androidx.compose.ui.layout.Measurable, constraints: androidx.compose.ui.unit.Constraints): androidx.compose.ui.layout.MeasureResult {
        val card = measurable.measure(constraints)
        return layout(card.width, card.height) {
            card.placeWithLayer(0, 0) {
                val t = at.value
                alpha = (t * 2f).coerceIn(0f, 1f)
                translationX = from.x.dp.toPx() * (1 - t)
                translationY = from.y.dp.toPx() * (1 - t)
                val size = 0.94f + 0.06f * t
                scaleX = size
                scaleY = size
            }
        }
    }
}

/** What was touched last, in its window: where a pop-up grows from. */
internal class TapPlace(val place: Rect, /** In dp. */ val radius: Float, /** The pop-up it's in, if any. */ private val inside: TapOwner? = null) {
    val owner get() = inside

    /** Where it is now: once the pop-up it was in has gone, that's where that one went. */
    fun now(): TapPlace? = if (inside?.leaving == true) inside.from?.now() else this
}

internal interface TapOwner {
    val from: TapPlace?
    val leaving: Boolean
}

internal object LastTap {
    var last: TapPlace? = null
        private set
    private var at = kotlin.time.TimeSource.Monotonic.markNow()

    fun note(tap: TapPlace) { last = tap; at = kotlin.time.TimeSource.Monotonic.markNow() }

    /** The finger is still at it, or lifting off. */
    fun stillThere() { at = kotlin.time.TimeSource.Monotonic.markNow() }

    /** Null when the last one was a while ago: what opens now wasn't tapped for. */
    fun take(): TapPlace? = last.takeIf { at.elapsedNow().inWholeMilliseconds < 700 }
}

/** On each window's root: a pop-up opened by a tap in it grows from the finger, or from what's marked [popsFrom]. */
internal fun Modifier.notesTaps(owner: TapOwner? = null): Modifier = this then TapElement(null, owner)

/** A tile or a row whose pop-up grows out of all of it, with its corners' [radius] in dp. */
internal fun Modifier.popsFrom(radius: Float = 28f): Modifier = this then TapElement(radius, null)

private data class TapElement(val radius: Float?, val owner: TapOwner?) : androidx.compose.ui.node.ModifierNodeElement<TapNode>() {
    override fun create() = TapNode(radius, owner)
    override fun update(node: TapNode) { node.radius = radius; node.owner = owner }
}

private class TapNode(var radius: Float?, var owner: TapOwner?) : Modifier.Node(), androidx.compose.ui.node.PointerInputModifierNode {
    // The first pass goes from the outside in: the tile has the last word.
    override fun onPointerEvent(pointerEvent: androidx.compose.ui.input.pointer.PointerEvent, pass: androidx.compose.ui.input.pointer.PointerEventPass, bounds: androidx.compose.ui.unit.IntSize) {
        if (pass != androidx.compose.ui.input.pointer.PointerEventPass.Initial) return
        LastTap.stillThere()
        val down = pointerEvent.changes.firstOrNull { it.changedToDownIgnoreConsumed() } ?: return
        val here = requireLayoutCoordinates()
        val round = radius
        LastTap.note(
            if (round != null) TapPlace(here.boundsInWindow(), round, LastTap.last?.owner)
            else TapPlace(Rect(here.localToWindow(down.position), with(requireDensity()) { 28.dp.toPx() }), 28f, owner),
        )
    }

    override fun onCancelPointerInput() = Unit
}
