package dev.skye.orcahandy.app.ui

import kotlin.math.exp
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import kotlinx.coroutines.flow.drop
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/** The bottom bar's tabs (Printers · Spools · MakerWorld · Slicer · Files · Me). */
enum class AppTab(val label: String, val icon: ImageVector, val wire: String, /** On the side bar, where it's narrow. */ val railLabel: String = label) {
    PRINTERS("Printers", OrcaIcons.Printer, "printers"),
    SPOOLS("Spools", FilamentIcons.Spool, "spools"),
    MAKERWORLD("MakerWorld", OrcaIcons.MakerWorld, "makerworld", railLabel = "Maker World"),
    SLICER("Slicer", OrcaIcons.Layers, "slicer"),
    FILES("Files", OrcaIcons.Folder, "files"),
    ME("Me", OrcaIcons.Account, "me");

    companion object {
        fun fromWire(value: String?): AppTab? = entries.firstOrNull { it.wire == value }
    }
}

private val BarHeight = 60.dp
private val RailWidth = 60.dp
private val RailGap = 8.dp
private val BarGap = 6.dp
/** Around the open tab's pill, the same on every side. */
private val BarPadding = 8.dp

/** How much wider the open tab is than the others, for its name. */
// 2.5 since the sixth tab: "MakerWorld" fits, the closed tabs keep about 48 dp each on a test phone.
private const val OPEN_WEIGHT = 2.5f
/** On a narrower phone, or with larger text, it takes more so the name still fits (it said "MakerWo…"), up to this. */
private const val MOST_OPEN_WEIGHT = 3.6f
private const val SIDE_OPEN_WEIGHT = 1.3f

/** The open tab's weight in a bar [length] long with [tabs] tabs, for the longest name to fit in [need] (icon and all). */
internal fun openWeightFor(length: Float, need: Float, tabs: Int): Float =
    if (length <= need) MOST_OPEN_WEIGHT else (need * (tabs - 1) / (length - need)).coerceIn(OPEN_WEIGHT, MOST_OPEN_WEIGHT)

/** The floating bar's own height and gap, above the gesture bar. */
val TabBarHeight: Dp = BarHeight + BarGap

/**
 * On a tab's own page, the floating bar's room ([TabBarHeight]), else 0. The page runs to the bottom of
 * the screen behind the bar (no band of background around the pill) and keeps its last
 * row and its notes clear of it through [SafeContentInsets].
 */
val LocalTabBarSpace = androidx.compose.runtime.staticCompositionLocalOf { 0.dp }

/** The side bar's width with its gap, kept free at the start of a tab's page on a phone on its side; else 0. */
val LocalTabRailSpace = androidx.compose.runtime.staticCompositionLocalOf { 0.dp }
val TabRailWidth: Dp = RailWidth + RailGap * 2

/** Goes up by one each time the tab you're in is tapped again; null outside the tabs' own pages. */
internal val LocalTabAgain = androidx.compose.runtime.staticCompositionLocalOf<androidx.compose.runtime.IntState?> { null }

/** The tab you're in was tapped again (back to the tab's first page): what its page does for that. */
@Composable
internal fun OnTabAgain(home: suspend () -> Unit) {
    val again = LocalTabAgain.current ?: return
    val now by rememberUpdatedState(home)
    LaunchedEffect(again) { snapshotFlow { again.intValue }.drop(1).collectLatest { now() } }
}

/** Keeps a tab's page clear of the tabs, wherever they are: below it, or beside it on a phone on its side. */
@Composable
fun RoomForTabs(content: @Composable () -> Unit) {
    val side = rememberWindowShape().isPhoneOnItsSide
    androidx.compose.runtime.CompositionLocalProvider(
        LocalTabBarSpace provides if (side) 0.dp else TabBarHeight,
        LocalTabRailSpace provides if (side) TabRailWidth else 0.dp,
    ) { content() }
}

/**
 * [content] with the tabs over it: a floating bar at the bottom, or on a phone on its side a slim one at the start,
 * where there's width to spare (the bottom one took a quarter of the height and sat half on the slicer's panel).
 */
@Composable
fun TabsFrame(selected: AppTab, visible: Boolean, onSelect: (AppTab) -> Unit, over: @Composable () -> Unit = {}, content: @Composable () -> Unit) {
    val side = rememberWindowShape().isPhoneOnItsSide
    Box(Modifier.fillMaxSize()) {
        content()
        AnimatedVisibility(
            visible && !side, Modifier.align(Alignment.BottomCenter),
            enter = slideInVertically { it } + fadeIn(), exit = slideOutVertically { it } + fadeOut(),
        ) { FloatingTabBar(selected, onSelect) }
        AnimatedVisibility(
            visible && side, Modifier.align(Alignment.CenterStart),
            enter = slideInHorizontally { -it } + fadeIn(), exit = slideOutHorizontally { -it } + fadeOut(),
        ) { SideTabBar(selected, onSelect) }
        over()
    }
}

/** The room the floating bar takes at the bottom of the screen, gesture bar included. */
@Composable
fun tabBarSpace(): Dp = BarHeight + BarGap + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

/**
 * A floating pill bar, 16 dp from the sides, just above the gesture bar. The open tab is a pill in it with its icon
 * and name, the others are icons (the old bar's icons and names sat high in it). Shown on top-level screens only; a
 * printer's page keeps the whole screen.
 */
@Composable
fun FloatingTabBar(selected: AppTab, onSelect: (AppTab) -> Unit, modifier: Modifier = Modifier) {
    val bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val measurer = rememberTextMeasurer()
    val style = MaterialTheme.typography.labelLarge
    val density = LocalDensity.current
    BoxWithConstraints(modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = bottom + BarGap), contentAlignment = Alignment.Center) {
        val longest = remember(style, density) { AppTab.entries.maxOf { measurer.measure(it.label, style, maxLines = 1).size.width } }
        // The icon, the gap to the name, and the pill's round ends (TabItem), and a little for rounding.
        val open = with(density) { openWeightFor((minOf(maxWidth, 520.dp) - BarPadding * 2).toPx(), longest + 42.dp.toPx() + 2f, AppTab.entries.size) }
        TabStrip(
            selected, onSelect, open, down = false,
            Modifier
                .widthIn(max = 520.dp)
                .fillMaxWidth()
                .height(BarHeight)
                .systemGestureExclusion()
                .shadow(6.dp, CircleShape, clip = false)
                .background(MaterialTheme.colorScheme.surfaceContainer, CircleShape)
                .padding(BarPadding),
        )
    }
}

/** The bar on its side: icons from top to bottom, the open one a pill with its name under it. Clear of the camera hole. */
@Composable
fun SideTabBar(selected: AppTab, onSelect: (AppTab) -> Unit, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(RailWidth / 2)
    TabStrip(
        selected, onSelect, SIDE_OPEN_WEIGHT, down = true,
        modifier
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Start + WindowInsetsSides.Vertical))
            .padding(horizontal = RailGap)
            .width(RailWidth)
            .heightIn(max = 340.dp)
            .shadow(6.dp, shape, clip = false)
            .background(MaterialTheme.colorScheme.surfaceContainer, shape)
            .padding(6.dp),
    )
}

/**
 * Where the pill is and how wide each tab, in tabs: 1.4 is nearly half way from the second to the third. A tap sends the
 * pill to its tab; held, it's lifted and follows the finger, as on iOS.
 */
internal class TabSlide(start: Int, private val openWeight: Float) {
    private val count = AppTab.entries.size
    /** Where it is by itself: at a tab, or on its way to one. */
    private val rest = Animatable(start.toFloat())
    /** Where it is under the finger. */
    private var under by mutableFloatStateOf(start.toFloat())
    val at: Float get() = if (held) under else rest.value
    val lift = Animatable(0f)
    /** Tabs per second, for its stretch. */
    val speed: Float get() = if (held) pace else rest.velocity
    private var pace by mutableFloatStateOf(0f)
    /** What's left of its way to the finger, from where it was when that took it. */
    private var behind = Float.NaN
    /** An open tab's length in pixels: a name is laid out for that, whatever its tab's width on the way there. */
    var open = 0
    private val weights = List(count) { Animatable(if (it == start) openWeight else 1f) }
    var held by mutableStateOf(false)
        private set
    /** Where the finger wants the pill. */
    var finger by mutableFloatStateOf(start.toFloat())
        private set
    /** The tab it's over while held. */
    var over by mutableIntStateOf(start)
        private set

    /** Passing over a tab opens it as far as it's on it. */
    private fun passing(i: Int) = 1f + (openWeight - 1f) * (1f - abs(at.coerceIn(0f, count - 1f) - i)).coerceIn(0f, 1f)

    fun weight(i: Int) = if (held) passing(i) else weights[i].value
    fun openness(i: Int) = ((weight(i) - 1f) / (openWeight - 1f)).coerceIn(0f, 1f)

    /** The tab [along] the bar, in closed tabs' lengths from its start. */
    fun tabAt(along: Float): Int {
        var end = 0f
        for (i in 0 until count) {
            end += weight(i)
            if (along < end) return i
        }
        return count - 1
    }

    /** One tab's length, closed. */
    fun one(length: Float) = length / (count - 1 + openWeight)

    suspend fun settle(tab: Int, speed: Float = rest.velocity) = coroutineScope {
        launch { rest.animateTo(tab.toFloat(), Springs.soft(), initialVelocity = speed) }
        weights.forEachIndexed { i, w -> launch { w.animateTo(if (i == tab) openWeight else 1f, Springs.soft()) } }
    }

    fun grab() {
        under = at
        finger = under
        over = under.roundToInt().coerceIn(0, count - 1)
        pace = 0f
        behind = Float.NaN
        held = true
    }

    /**
     * The pill goes where the finger is, at once: nothing chases it (a spring once did, and a spring
     * started anew with every touch never gets going: on a screen that reports 120 a second the pill stood still). True
     * when it has come to another tab. Past the last one it gives a little, and no more.
     */
    fun follow(to: Float): Boolean {
        val last = count - 1f
        finger = if (to < 0f) to * 0.12f else if (to > last) last + (to - last) * 0.12f else to
        if (behind.isNaN()) behind = under - finger
        under = reach()
        val now = finger.roundToInt().coerceIn(0, count - 1)
        return (now != over).also { over = now }
    }

    /** Never further out than the bar's ends or the finger. */
    private fun reach() = (finger + behind).coerceIn(minOf(0f, finger), maxOf(count - 1f, finger))

    /** While it's held, frame by frame: the pill makes up what it was behind, and its speed is measured. */
    suspend fun whileHeld() {
        var then = withFrameNanos { it }
        var was = finger
        while (true) withFrameNanos { now ->
            val dt = ((now - then) / 1e9f).coerceIn(0.001f, 0.05f)
            then = now
            if (!behind.isNaN() && behind != 0f) {
                behind *= exp(-dt / 0.035f)
                if (abs(behind) < 0.002f) behind = 0f
                under = reach()
            }
            pace += ((finger - was) / dt - pace) * (1f - exp(-dt / 0.04f))
            if (abs(pace) < 0.01f) pace = 0f
            was = finger
        }
    }

    /** Let go: it goes on from there by itself, as fast as it was going. */
    suspend fun letGo(): Float {
        val going = pace
        weights.forEachIndexed { i, w -> w.snapTo(passing(i)) }
        rest.snapTo(under)
        held = false
        return going
    }
}

@Composable
private fun TabStrip(selected: AppTab, onSelect: (AppTab) -> Unit, openWeight: Float, down: Boolean, modifier: Modifier) {
    val slide = remember(openWeight) { TabSlide(selected.ordinal, openWeight) }
    LaunchedEffect(selected) { slide.settle(selected.ordinal) }
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val nowSelected by rememberUpdatedState(selected)
    val nowSelect by rememberUpdatedState(onSelect)
    val scheme = MaterialTheme.colorScheme
    Layout(
        content = {
            AppTab.entries.forEachIndexed { i, tab ->
                TabItem(tab, tab == selected, lit = if (slide.held) slide.over == i else tab == selected, slide, down) { onSelect(tab) }
            }
        },
        modifier = modifier
            .pointerInput(down) {
                fun along(p: Offset) = if (down) p.y else p.x
                awaitEachGesture {
                    // Before the tabs see it: held, the finger is the pill's, and the tab under it isn't tapped.
                    val touch = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    val one = slide.one((if (down) size.height else size.width).toFloat())
                    val pill = slide.at * one
                    val onPill = along(touch.position) in pill..(pill + openWeight * one)
                    var up = false
                    val began = withTimeoutOrNull(if (onPill) 180L else viewConfiguration.longPressTimeoutMillis) {
                        while (true) {
                            val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == touch.id } ?: return@withTimeoutOrNull false
                            if (!change.pressed) { up = true; return@withTimeoutOrNull false }
                            val moved = change.position - touch.position
                            // Straight into a slide from the pill, as on iOS; from another tab only once it's held.
                            if (abs(along(moved)) > viewConfiguration.touchSlop) return@withTimeoutOrNull onPill
                            if (moved.getDistance() > viewConfiguration.touchSlop) return@withTimeoutOrNull false
                        }
                        @Suppress("UNREACHABLE_CODE") false
                    } ?: true
                    if (up || !began) return@awaitEachGesture

                    slide.grab()
                    haptics.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
                    // Where on the pill the finger is; held on another tab, the pill comes to that one.
                    val grip = along(touch.position) - if (onPill) pill else slide.tabAt(along(touch.position) / one) * one
                    val lifting = scope.launch { slide.lift.animateTo(1f, Springs.quick()) }
                    val following = scope.launch { slide.whileHeld() }
                    var travelled = false
                    fun go(p: Offset) {
                        if (slide.follow((along(p) - grip) / one)) {
                            travelled = true
                            haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                        }
                    }
                    if (!onPill) go(touch.position)
                    var taken = false
                    while (true) {
                        val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == touch.id } ?: break
                        // Already spoken for: the system took the touch away (a screenshot with three fingers, say). Nothing's picked.
                        if (change.isConsumed) { taken = true; break }
                        change.consume()
                        if (!change.pressed) break
                        go(change.position)
                    }
                    val tab = if (taken) nowSelected.ordinal else slide.over
                    following.cancel()
                    lifting.cancel()
                    scope.launch {
                        val going = slide.letGo()
                        launch { slide.lift.animateTo(0f, Springs.soft()) }
                        slide.settle(tab, going)
                    }
                    // Held and let go where it was: nothing, unless it was only a slow tap.
                    if (!taken && (tab != nowSelected.ordinal || !travelled && currentEvent.changes.all { it.uptimeMillis - touch.uptimeMillis < 400 })) nowSelect(AppTab.entries[tab])
                }
            }
            .drawBehind {
                val one = slide.one(if (down) size.height else size.width)
                val lift = slide.lift.value.coerceIn(0f, 1.2f)
                // Lifted it's bigger than its bar, clear as glass at the rim, and long in the way it's going.
                val pull = (slide.speed * one * 0.022f * lift.coerceAtMost(1f)).coerceIn(-16.dp.toPx(), 16.dp.toPx())
                val thin = abs(pull) * 0.16f
                val out = 5.dp.toPx() * lift
                val over = 10.dp.toPx() * lift - thin
                val from = slide.at * one - out + minOf(pull, 0f)
                val to = (slide.at + openWeight) * one + out + maxOf(pull, 0f)
                val place = if (down) Offset(-over, from) else Offset(from, -over)
                val extent = if (down) Size(size.width + over * 2, to - from) else Size(to - from, size.height + over * 2)
                val round = CornerRadius(if (down) minOf(22.dp.toPx() + over, extent.minDimension / 2) else extent.minDimension / 2)
                val glass = lift.coerceIn(0f, 1f)
                if (glass > 0f) drawRoundRect(Color.Black, place + Offset(0f, 2.dp.toPx()), extent, round, alpha = 0.22f * glass, style = Stroke(3.dp.toPx()))
                drawRoundRect(lerp(scheme.secondaryContainer, scheme.onSecondaryContainer, 0.14f * glass), place, extent, round, alpha = 1f - 0.12f * glass)
                if (glass > 0f) {
                    val line = 1.2f.dp.toPx()
                    drawRoundRect(
                        Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.55f * glass), Color.White.copy(alpha = 0.10f * glass), Color.White.copy(alpha = 0.28f * glass)), place.y, place.y + extent.height),
                        place + Offset(line / 2, line / 2), Size(extent.width - line, extent.height - line), round, style = Stroke(line),
                    )
                }
            }
            .selectableGroup(),
    ) { tabs, constraints ->
        val length = if (down) constraints.maxHeight else constraints.maxWidth
        val one = slide.one(length.toFloat())
        slide.open = (one * openWeight).toInt()
        var from = 0f
        val placed = tabs.mapIndexed { i, tab ->
            val to = from + slide.weight(i) * one
            val start = from.roundToInt()
            val size = (to.roundToInt() - start).coerceAtLeast(0)
            from = to
            start to tab.measure(if (down) Constraints.fixed(constraints.maxWidth, size) else Constraints.fixed(size, constraints.maxHeight))
        }
        layout(constraints.maxWidth, constraints.maxHeight) {
            placed.forEach { (start, tab) -> if (down) tab.place(0, start) else tab.place(start, 0) }
        }
    }
}

/** A tab: its icon, and its name as far as it's open, beside it or under it ([down]). */
@Composable
private fun TabItem(tab: AppTab, open: Boolean, lit: Boolean, slide: TabSlide, down: Boolean, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val colour by animateColorAsState(if (lit) scheme.onSecondaryContainer else scheme.onSurfaceVariant, Springs.calm(), label = "tab ink")
    val i = tab.ordinal
    Layout(
        content = {
            // Closed, its name is only said, to whoever has the screen read to them.
            Icon(tab.icon, contentDescription = null, tint = colour, modifier = Modifier.size(24.dp))
            Text(
                if (down) tab.railLabel else tab.label, color = colour,
                style = if (down) MaterialTheme.typography.labelSmall else MaterialTheme.typography.labelLarge,
                textAlign = TextAlign.Center, maxLines = if (down) 2 else 1, softWrap = down, overflow = TextOverflow.Ellipsis,
            )
        },
        modifier = Modifier
            .clip(if (down) RoundedCornerShape(22.dp) else CircleShape)
            // The open one is the pill's: pressed, that lifts instead of going dark.
            .selectable(open, remember { MutableInteractionSource() }, if (open) null else ripple(), role = Role.Tab, onClick = onClick)
            // Its name is there to be read out, also while it's too closed to show it.
            .clearAndSetSemantics { contentDescription = tab.label }
            // Under the lifted pill it's a little bigger, as under a lens.
            .graphicsLayer {
                val k = 1f + 0.12f * slide.lift.value * slide.openness(i)
                scaleX = k
                scaleY = k
            },
    ) { (icon, name), constraints ->
        val t = slide.openness(i)
        val mark = icon.measure(Constraints())
        val gap = if (down) 0 else 8.dp.roundToPx()
        // As wide as it may be with the tab all open: it doesn't change on the way there.
        val room = if (down) constraints.maxWidth else slide.open - mark.width - gap - 10.dp.roundToPx()
        val label = name.measure(Constraints(maxWidth = room.coerceAtLeast(0)))
        layout(constraints.maxWidth, constraints.maxHeight) {
            if (down) {
                val all = mark.height + label.height * t
                val y = (constraints.maxHeight - all) / 2
                mark.place((constraints.maxWidth - mark.width) / 2, y.roundToInt())
                label.placeWithLayer((constraints.maxWidth - label.width) / 2, (y + mark.height).roundToInt()) { alpha = t * t }
            } else {
                val all = mark.width + (gap + label.width) * t
                val x = (constraints.maxWidth - all) / 2
                mark.place(x.roundToInt(), (constraints.maxHeight - mark.height) / 2)
                label.placeWithLayer((x + mark.width + gap).roundToInt(), (constraints.maxHeight - label.height) / 2) { alpha = t * t }
            }
        }
    }
}
