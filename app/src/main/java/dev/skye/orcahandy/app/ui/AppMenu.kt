package dev.skye.orcahandy.app.ui

import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import kotlinx.coroutines.launch

/**
 * A menu its button grows into, and that goes back into the button. Used as Material's DropdownMenu:
 * in a Box with the button, with DropdownMenuItems in it. [beside]: for a thing that's to stay in sight, next to it.
 */
@Composable
fun AppMenu(expanded: Boolean, onDismissRequest: () -> Unit, modifier: Modifier = Modifier, beside: Boolean = false, content: @Composable () -> Unit) {
    val dismiss by rememberUpdatedState(onDismissRequest)
    val grown = remember { Animatable(0f) }
    val clock = remember { Animatable(0f) }
    var here by remember { mutableStateOf(false) }
    LaunchedEffect(expanded) {
        if (expanded) {
            here = true
            launch { clock.snapTo(0f); clock.animateTo(1f, tween(CASCADE_MS, easing = LinearEasing)) }
            grown.animateTo(1f, Springs.soft())
        } else if (here) {
            grown.animateTo(0f, Springs.calm())
            here = false
        }
    }
    if (!expanded && !here) return
    val density = LocalDensity.current
    val place = remember(density, beside) { with(density) { MenuPlace(edge = 8.dp.roundToPx(), room = ROOM.dp.roundToPx(), beside = beside) } }
    // The screen without its bars and camera hole, in the page's own measure: a popup is told another one on a phone on its side.
    val window = LocalWindowInfo.current.containerSize
    val bars = WindowInsets.safeDrawing
    val direction = LocalLayoutDirection.current
    place.screen = IntRect(
        bars.getLeft(density, direction), bars.getTop(density),
        window.width - bars.getRight(density, direction), window.height - bars.getBottom(density),
    )
    // On its way out it's a picture of itself: what it was about may be gone from the caller's state.
    val picture = rememberGraphicsLayer()
    var full by remember { mutableStateOf(IntSize.Zero) }
    Popup(place, onDismissRequest, if (expanded) PopupProperties(focusable = true, clippingEnabled = false) else untouchablePopup()) {
        val colour = MaterialTheme.colorScheme.surfaceContainerHigh
        Box(
            Modifier
                // For the shadow: a popup's window ends where its content does. A tap there is one beside the menu.
                .pointerInput(Unit) { detectTapGestures { dismiss() } }
                .padding(ROOM.dp)
                .graphicsLayer {
                    val t = grown.value
                    val whole = Rect(0f, 0f, size.width, size.height)
                    val button = place.button.let { b -> if (b.width > 1f) b else Rect(b.center, 14.dp.toPx()) }
                    val now = mix(button, whole, t)
                    shape = PlacedShape(now, lerp(minOf(button.width, button.height) / 2, 20.dp.toPx(), t.coerceIn(0f, 1f)))
                    clip = true
                    shadowElevation = 6.dp.toPx() * t.coerceIn(0f, 1f)
                    // As the button it's see-through: the real one is under it.
                    alpha = (t * 7f).coerceIn(0f, 1f)
                }
                .background(colour),
        ) {
            if (!expanded) Spacer(
                Modifier
                    .requiredSize(with(density) { full.width.toDp() }, with(density) { full.height.toDp() })
                    .graphicsLayer { alpha = ((grown.value - 0.55f) / 0.35f).coerceIn(0f, 1f) }
                    .drawBehind { drawLayer(picture) },
            ) else CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
                Cascade(
                    { clock.value }, shift = Offset(if (place.fromRight) 14f else -14f, 0f),
                    modifier = modifier
                        // What a line opens grows out of the menu's button: the menu is on its way back into it.
                        .pointerInput(place) {
                            awaitPointerEventScope {
                                while (true) {
                                    awaitPointerEvent(PointerEventPass.Initial)
                                    LastTap.note(TapPlace(place.anchor, minOf(place.anchor.width, place.anchor.height) / 2 / density.density))
                                }
                            }
                        }
                        .onSizeChanged { full = it }
                        .drawWithContent {
                            picture.record { this@drawWithContent.drawContent() }
                            drawContent()
                        }
                        .padding(vertical = 8.dp)
                        .widthIn(min = 112.dp, max = 280.dp)
                        .heightIn(max = with(density) { place.screen.height.toDp() } - 32.dp)
                        .verticalScroll(rememberScrollState()),
                ) { content() }
            }
        }
    }
}

private const val ROOM = 16

/** Over its button, the corner nearest the screen's edge on the button's own. */
private class MenuPlace(private val edge: Int, private val room: Int, private val beside: Boolean) : PopupPositionProvider {
    /** The button, seen from the menu's corner. */
    var button by mutableStateOf(Rect.Zero)
        private set
    var fromRight by mutableStateOf(false)
        private set
    /** The button in its window. */
    var anchor = Rect.Zero
        private set
    var screen = IntRect.Zero

    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset {
        val width = popupContentSize.width - room * 2
        val height = popupContentSize.height - room * 2
        anchor = Rect(anchorBounds.left.toFloat(), anchorBounds.top.toFloat(), anchorBounds.right.toFloat(), anchorBounds.bottom.toFloat())
        fun across(x: Int) = x.coerceIn(screen.left + edge, maxOf(screen.left + edge, screen.right - width - edge))
        fun down(y: Int) = y.coerceIn(screen.top + edge, maxOf(screen.top + edge, screen.bottom - height - edge))
        if (beside) {
            // To its right where that fits, else to its left; as high as it is.
            fromRight = anchorBounds.right + edge + width > screen.right - edge
            val x = across(if (fromRight) anchorBounds.left - edge - width else anchorBounds.right + edge)
            val y = down(anchorBounds.top)
            button = Rect(Offset(if (fromRight) width.toFloat() else 0f, (anchorBounds.center.y - y).toFloat().coerceIn(0f, height.toFloat())), 1.5f * edge)
            return IntOffset(x - room, y - room)
        }
        fromRight = anchorBounds.center.x > windowSize.width / 2
        val x = across(if (fromRight) anchorBounds.right - width else anchorBounds.left)
        // Down from the button's top; up from its foot low on the screen (over the tabs) or where that has no room.
        val low = anchorBounds.center.y > screen.top + screen.height * 3 / 4 || anchorBounds.top + height > screen.bottom - edge
        val y = down(if (low) anchorBounds.bottom - height else anchorBounds.top)
        button = Rect(
            (anchorBounds.left - x).toFloat(), (anchorBounds.top - y).toFloat(), (anchorBounds.right - x).toFloat(), (anchorBounds.bottom - y).toFloat(),
        )
        return IntOffset(x - room, y - room)
    }
}
