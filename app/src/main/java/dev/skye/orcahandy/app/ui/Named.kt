package dev.skye.orcahandy.app.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import kotlinx.coroutines.delay

/**
 * A button that's only a picture says its [name] over the finger while it's held. A held
 * button does nothing when it's let go: asking what it is never presses it.
 */
@Composable
fun Named(name: String, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    var held by remember { mutableStateOf(false) }
    val haptics = LocalHapticFeedback.current
    Box(
        modifier.pointerInput(Unit) {
            awaitEachGesture {
                val touch = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                val let = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                    while (true) {
                        val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == touch.id }
                        if (change == null || !change.pressed || (change.position - touch.position).getDistance() > viewConfiguration.touchSlop) return@withTimeoutOrNull true
                    }
                    @Suppress("UNREACHABLE_CODE") true
                }
                if (let != null) return@awaitEachGesture
                held = true
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                try {
                    while (true) {
                        val changes = awaitPointerEvent(PointerEventPass.Initial).changes
                        changes.forEach { it.consume() }
                        if (changes.none { it.pressed }) break
                    }
                } finally {
                    held = false
                }
            }
        },
        propagateMinConstraints = true,
    ) {
        content()
        NameTag(name, held)
    }
}

@Composable
private fun NameTag(name: String, held: Boolean) {
    val shown = remember { Animatable(0f) }
    var here by remember { mutableStateOf(false) }
    LaunchedEffect(held) {
        if (held) {
            here = true
            shown.animateTo(1f, Springs.quick())
        } else if (here) {
            // Long enough to read it once the finger is out of the way.
            delay(650)
            shown.animateTo(0f, Springs.calm())
            here = false
        }
    }
    if (!here) return
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val bars = WindowInsets.safeDrawing
    val window = LocalWindowInfo.current.containerSize
    val place = remember(density) { with(density) { TagPlace(gap = 10.dp.roundToPx(), edge = 8.dp.roundToPx()) } }
    place.screen = IntRect(bars.getLeft(density, direction), bars.getTop(density), window.width - bars.getRight(density, direction), window.height - bars.getBottom(density))
    Popup(place, properties = untouchablePopup()) {
        Box(
            Modifier
                .clearAndSetSemantics { }
                .graphicsLayer {
                    val t = shown.value
                    alpha = (t * 1.6f).coerceIn(0f, 1f)
                    val k = 0.7f + 0.3f * t
                    scaleX = k
                    scaleY = k
                    transformOrigin = TransformOrigin(place.from, if (place.over) 1f else 0f)
                }
                .background(MaterialTheme.colorScheme.inverseSurface, RoundedCornerShape(14.dp))
                .widthIn(max = 240.dp)
                .padding(horizontal = 14.dp, vertical = 9.dp),
        ) { Text(name, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.inverseOnSurface) }
    }
}

/** Over the button, clear of the finger; under it at the top of the screen. */
private class TagPlace(private val gap: Int, private val edge: Int) : PopupPositionProvider {
    var screen = IntRect.Zero
    var over by mutableStateOf(true)
        private set
    /** Where the button's middle is along the tag, 0 to 1. */
    var from by mutableStateOf(0.5f)
        private set

    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset {
        val x = (anchorBounds.center.x - popupContentSize.width / 2).coerceIn(screen.left + edge, maxOf(screen.left + edge, screen.right - popupContentSize.width - edge))
        over = anchorBounds.top - gap - popupContentSize.height >= screen.top
        from = if (popupContentSize.width == 0) 0.5f else ((anchorBounds.center.x - x).toFloat() / popupContentSize.width).coerceIn(0f, 1f)
        return IntOffset(x, if (over) anchorBounds.top - gap - popupContentSize.height else anchorBounds.bottom + gap)
    }
}
