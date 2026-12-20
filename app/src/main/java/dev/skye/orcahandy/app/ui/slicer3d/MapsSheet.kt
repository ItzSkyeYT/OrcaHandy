package dev.skye.orcahandy.app.ui.slicer3d

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import dev.skye.orcahandy.app.ui.LocalTabBarSpace
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/** Where the sheet rests (like Google Maps, peeking, half open or fully open). */
enum class SheetStop { PEEK, HALF, FULL }

/**
 * The Maps-style sheet's position: [offset] is its top edge, in pixels from the top of the screen. It
 * rests at one of three stops; between them only while a finger or a fling moves it.
 */
@Stable
class MapsSheetState(initial: SheetStop) {
    var stop by mutableStateOf(initial)
        private set
    var offset by mutableFloatStateOf(Float.NaN)
        private set
    internal var peekY = 0f
    internal var halfY = 0f
    internal var fullY = 0f
    private var moving: Job? = null

    fun yOf(s: SheetStop): Float = when (s) {
        SheetStop.PEEK -> peekY
        SheetStop.HALF -> halfY
        SheetStop.FULL -> fullY
    }

    internal fun place(peek: Float, half: Float, full: Float) {
        peekY = peek
        halfY = half.coerceIn(full, peek)
        fullY = full
        if (offset.isNaN() || moving?.isActive != true) offset = yOf(stop)
    }

    /** Moves by [dy] pixels (a finger); returns what it really moved. */
    fun dragBy(dy: Float): Float {
        moving?.cancel()
        val before = offset
        offset = (offset + dy).coerceIn(fullY, peekY)
        return offset - before
    }

    val resting: Boolean get() = abs(offset - yOf(stop)) < 1f

    /** Lets go: a quick flick goes one stop that way, otherwise to the nearest stop. */
    fun settle(scope: CoroutineScope, velocity: Float) {
        val stops = SheetStop.entries.sortedBy { yOf(it) } // FULL (top) first
        val target = when {
            velocity < -FLICK -> stops.lastOrNull { yOf(it) < offset - 1f } ?: stops.first()
            velocity > FLICK -> stops.firstOrNull { yOf(it) > offset + 1f } ?: stops.last()
            else -> stops.minBy { abs(yOf(it) - offset) }
        }
        animateTo(scope, target, velocity)
    }

    fun animateTo(scope: CoroutineScope, target: SheetStop, velocity: Float = 0f) {
        stop = target
        moving?.cancel()
        moving = scope.launch {
            animate(offset, yOf(target), velocity, spring(dampingRatio = 0.86f, stiffness = Spring.StiffnessMediumLow)) { v, _ -> offset = v }
        }
    }

    private companion object {
        const val FLICK = 1200f
    }
}

@Composable
fun rememberMapsSheetState(initial: SheetStop = SheetStop.PEEK): MapsSheetState = remember { MapsSheetState(initial) }

/**
 * A bottom sheet like Google Maps': [content] scrolls in it, half open as well as fully
 * open. [footer] (the Slice bar) stays docked at the bottom of the screen, just above the tab bar, and the
 * sheet slides up above it (the result bar doesn't travel with the drawer). Drag the handle or the footer,
 * or the list once it is at its top, to move the sheet; flick to go a stop at a time; tap the handle to cycle.
 */
@Composable
fun MapsSheet(
    state: MapsSheetState,
    modifier: Modifier = Modifier,
    footer: @Composable () -> Unit,
    content: @Composable (NestedScrollConnection) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val navBottom = WindowInsets.navigationBars.getBottom(density)
    val statusTop = WindowInsets.statusBars.getTop(density)
    var headerPx by remember { mutableFloatStateOf(0f) }
    var footerPx by remember { mutableFloatStateOf(0f) }
    var containerPx by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(headerPx, footerPx, containerPx, statusTop) {
        if (containerPx <= 0f || headerPx <= 0f || footerPx <= 0f) return@LaunchedEffect
        // Peeking: just the handle shows above the docked footer (which covers the gesture bar too).
        val peek = containerPx - headerPx - footerPx
        val full = statusTop + with(density) { 8.dp.toPx() }
        state.place(peek = peek, half = containerPx * 0.48f, full = full)
    }
    val connection = remember(state) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                // Pushing up between peek and half opens the sheet first; at half and above the list scrolls.
                if (available.y < 0f && source == NestedScrollSource.UserInput && state.offset > state.halfY + 1f) {
                    return Offset(0f, state.dragBy(available.y))
                }
                return Offset.Zero
            }

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                // The list is at its top and the finger keeps pulling down: the sheet comes down.
                if (available.y > 0f && source == NestedScrollSource.UserInput) return Offset(0f, state.dragBy(available.y))
                return Offset.Zero
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                if (state.resting) return Velocity.Zero
                state.settle(scope, available.y)
                return available
            }

            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                if (!state.resting) state.settle(scope, available.y)
                return Velocity.Zero
            }
        }
    }
    val drag = rememberDraggableState { dy -> state.dragBy(dy) }
    Box(
        modifier
            .onSizeChanged { containerPx = it.height.toFloat() }
            .layout { measurable, constraints ->
                // The sheet's own height follows its top, so its list scrolls to the end even half open.
                // Before its stops are known it is measured full size, out of sight, so its header has a height.
                val unplaced = state.offset.isNaN()
                val top = if (unplaced) constraints.maxHeight else state.offset.roundToInt().coerceIn(0, constraints.maxHeight)
                val h = if (unplaced) constraints.maxHeight else constraints.maxHeight - top
                val placeable = measurable.measure(constraints.copy(minHeight = h, maxHeight = h))
                layout(constraints.maxWidth, constraints.maxHeight) { placeable.place(0, top) }
            },
    ) {
        Surface(
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            shadowElevation = 8.dp,
        ) {
            Column {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .onSizeChanged { headerPx = it.height.toFloat() }
                        .draggable(drag, Orientation.Vertical, onDragStopped = { v -> state.settle(scope, v) })
                        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                            val next = when (state.stop) {
                                SheetStop.PEEK -> SheetStop.HALF
                                SheetStop.HALF -> SheetStop.FULL
                                SheetStop.FULL -> SheetStop.PEEK
                            }
                            state.animateTo(scope, next)
                        }
                        .padding(top = 10.dp, bottom = 10.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        Modifier
                            .size(width = 36.dp, height = 4.dp)
                            .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f), RoundedCornerShape(2.dp)),
                    )
                }
                // The list ends above the docked footer.
                Box(Modifier.padding(bottom = with(density) { footerPx.toDp() })) { content(connection) }
            }
        }
    }
    // Docked at the bottom of the screen, over the sheet; dragging it moves the sheet as the handle does.
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = Modifier
                .fillMaxWidth()
                .onSizeChanged { footerPx = it.height.toFloat() }
                .draggable(drag, Orientation.Vertical, onDragStopped = { v -> state.settle(scope, v) }),
        ) {
            // Above the gesture bar and the floating tab bar.
            Box(Modifier.windowInsetsPadding(WindowInsets.navigationBars).padding(bottom = LocalTabBarSpace.current)) { footer() }
        }
    }
}
