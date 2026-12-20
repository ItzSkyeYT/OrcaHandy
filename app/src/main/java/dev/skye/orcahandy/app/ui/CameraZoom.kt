package dev.skye.orcahandy.app.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * The zoom of a camera picture: [scale] about the picture's middle (1 = the whole picture fits)
 * and [offset], the picture's shift in pixels. Gestures change it at once; buttons and the lens
 * switch glide it with [animateTo]: a smoothstep ease, the
 * zoom eased in equal ratios (log space) and the middle of the view moving in a straight line,
 * so what is in the middle stays steady as it grows. Main thread only.
 */
@Stable
class CameraZoom internal constructor(private val scope: CoroutineScope) {
    var scale by mutableFloatStateOf(1f)
    var offset by mutableStateOf(Offset.Zero)

    /** The picture's own box (fitted, before zoom) and the area it is seen through (the screen in fullscreen). */
    var picture by mutableStateOf(IntSize.Zero)
    var viewport by mutableStateOf(IntSize.Zero)

    /** The most it may zoom in; a lens of the IP camera sets its own. */
    var maxScale by mutableFloatStateOf(DEFAULT_MAX_ZOOM)

    /** The live picture's opacity: 0 hides it under a held frame while a lens switch is under way. */
    var liveAlpha by mutableFloatStateOf(1f)

    /** A frozen frame shown over the live picture (the old lens's last frame during a switch), or null. */
    var held by mutableStateOf<HeldPicture?>(null)

    private var animation: Job? = null

    /** Stops a glide (a finger takes over). */
    fun stop() {
        animation?.cancel()
        animation = null
    }

    /** Back to the whole picture, at once. */
    fun reset() {
        stop()
        scale = 1f
        offset = Offset.Zero
    }

    /** Keeps the zoomed picture over the screen: it moves only as far as its scaled size passes the viewport. */
    fun clamp(offset: Offset, scale: Float): Offset = clampOffset(offset, scale, picture, viewport)

    /** Zooms by [factor] about [point] (viewport pixels; null is the middle of the screen), gliding over [ms]. */
    fun zoomBy(factor: Float, point: Offset? = null, ms: Int = BUTTON_GLIDE_MS) {
        val next = (scale * factor).coerceIn(1f, maxScale)
        val change = next / scale
        val centre = Offset(viewport.width / 2f, viewport.height / 2f)
        val at = point ?: centre
        animateTo(next, clamp((at - centre) * (1f - change) + offset * change, next), ms)
    }

    /** The whole picture, gliding. */
    fun fit(ms: Int = FIT_GLIDE_MS) = animateTo(1f, Offset.Zero, ms)

    /** Glides to [toScale] and [toOffset] over [ms]; returns the job, finished when it arrives (or is stopped). */
    fun animateTo(toScale: Float, toOffset: Offset, ms: Int): Job {
        stop()
        val fromScale = scale
        val from = middle(offset, fromScale)
        val to = middle(toOffset, toScale)
        val job = scope.launch {
            val start = withFrameNanos { it }
            while (true) {
                val now = withFrameNanos { it }
                val k = ((now - start) / 1_000_000f / ms).coerceIn(0f, 1f)
                val e = k * k * (3f - 2f * k)
                val s = exp(ln(fromScale) + (ln(toScale) - ln(fromScale)) * e)
                val m = from + (to - from) * e
                scale = s
                offset = offsetFor(m, s)
                if (k >= 1f) break
            }
        }
        animation = job
        return job
    }

    /** The point of the picture in the middle of the screen, as fractions of the picture (0.5, 0.5 is its middle). */
    private fun middle(offset: Offset, scale: Float): Offset {
        val w = picture.width.toFloat().coerceAtLeast(1f)
        val h = picture.height.toFloat().coerceAtLeast(1f)
        return Offset(0.5f - offset.x / (w * scale), 0.5f - offset.y / (h * scale))
    }

    private fun offsetFor(middle: Offset, scale: Float): Offset =
        Offset(picture.width * scale * (0.5f - middle.x), picture.height * scale * (0.5f - middle.y))

    companion object {
        const val DEFAULT_MAX_ZOOM = 5f

        /** The glides' timings: + and - glide in 0.2 s, back to the whole picture in 0.35 s. */
        const val BUTTON_GLIDE_MS = 200
        const val FIT_GLIDE_MS = 350
    }
}

/**
 * A frozen frame laid over the live picture. [place] gives its scale and offset for the live
 * picture's current zoom, so it moves with the view (it stays zoomable, as on the page).
 */
class HeldPicture(
    val bitmap: ImageBitmap,
    val place: (scale: Float, offset: Offset) -> Pair<Float, Offset>,
) {
    var alpha by mutableFloatStateOf(1f)
}

@androidx.compose.runtime.Composable
fun rememberCameraZoom(): CameraZoom {
    val scope = rememberCoroutineScope()
    return remember { CameraZoom(scope) }
}

/**
 * Keeps a zoomed picture from being dragged off the screen: it may move only as far as its scaled
 * size passes the viewport (the picture's own box inline, the whole screen in fullscreen).
 */
internal fun clampOffset(offset: Offset, scale: Float, picture: IntSize, viewport: IntSize): Offset {
    val seen = if (viewport == IntSize.Zero) picture else viewport
    val maxX = ((scale * picture.width - seen.width) / 2f).coerceAtLeast(0f)
    val maxY = ((scale * picture.height - seen.height) / 2f).coerceAtLeast(0f)
    // A place that isn't one is the middle: the picture is never sent off the screen.
    fun within(v: Float, most: Float) = if (v.isNaN()) 0f else v.coerceIn(-most, most)
    return Offset(within(offset.x, maxX), within(offset.y, maxY))
}

/**
 * A focus ring where the picture was tapped: a 64 dp yellow circle that
 * shrinks in from 1.5x, holds, and fades, 1.2 s in all, each step easing out. A new [key] starts
 * it again at [at] (pixels in the box it is drawn in).
 */
@Composable
fun FocusRing(at: Offset?, key: Int) {
    if (at == null) return
    val time = remember { Animatable(0f) }
    LaunchedEffect(key) {
        time.snapTo(0f)
        time.animateTo(RING_MS.toFloat(), tween(RING_MS, easing = LinearEasing))
    }
    val half = with(LocalDensity.current) { (RING_SIZE / 2).toPx() }
    Box(
        Modifier
            .offset { IntOffset((at.x - half).roundToInt(), (at.y - half).roundToInt()) }
            .size(RING_SIZE)
            .graphicsLayer {
                val t = time.value / RING_MS
                // The page's keyframes: 0 % scale 1.5, 20 % scale 1, 70 % still shown, 100 % gone.
                val grow = (t / 0.2f).coerceIn(0f, 1f)
                val s = 1.5f - 0.5f * EASE_OUT.transform(grow)
                scaleX = s
                scaleY = s
                val fade = ((t - 0.7f) / 0.3f).coerceIn(0f, 1f)
                alpha = if (t >= 1f) 0f else 1f - EASE_OUT.transform(fade)
            }
            .border(2.dp, RING_COLOUR, CircleShape),
    )
}

private const val RING_MS = 1_200
private val RING_SIZE = 64.dp
private val RING_COLOUR = Color(0xFFFFD54A)

/** CSS's ease-out, which the page's ring uses for each of its steps. */
private val EASE_OUT = CubicBezierEasing(0f, 0f, 0.58f, 1f)
