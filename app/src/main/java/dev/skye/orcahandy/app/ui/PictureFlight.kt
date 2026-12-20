package dev.skye.orcahandy.app.ui

import kotlinx.coroutines.launch
import kotlinx.coroutines.coroutineScope
import dev.skye.orcahandy.core.slicer.scene.PictureOutline
import dev.skye.orcahandy.core.slicer.scene.PictureFrame
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.background
import android.graphics.Bitmap
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import kotlinx.coroutines.delay
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * A file's picture on its way from its page into the slicer. It stays where it was while the page under it changes; then
 * the model itself, or its layers, take its place to the line ([dev.skye.orcahandy.app.slicer.view.CameraGlide]).
 */
internal object PictureFlight {
    /** The picture of the file whose page is open, for when it's opened in the slicer. */
    class Spot { var bitmap: Bitmap? = null; var box: Rect = Rect.Zero }
    var spot: Spot? = null

    /** [before]: the things on the plates when it left; the one that's new is what the picture was of. */
    class Leaving(val bitmap: Bitmap, val picture: Rect, val before: Set<Long>) {
        /** The 3D view has it now: the picture goes. */
        var handedOver by mutableStateOf(false)
        /** What's in the view isn't seen as in the picture: the picture goes before it's shown, not while. */
        var elsewhere = false
        /** What it's of is still being read, from a printer perhaps: the picture stays however long that takes. */
        var reading by mutableStateOf(false)
        /** How much of the picture is there, and of the plain ground under it that hides the 3D view until it has it. */
        val shown = Animatable(1f)
        val cover = Animatable(1f)

        /** Where in the window the middle of what's in the picture is, and its pixels to a pixel of the window. */
        val outline: PictureOutline? by lazy {
            val pixels = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            PictureOutline.of(pixels, bitmap.width, bitmap.height)
        }
        private val zoom get() = picture.width / bitmap.width
        val middle: Offset get() = outline?.let { picture.topLeft + Offset(it.left + it.right, it.top + it.bottom) * (zoom / 2) } ?: picture.center
        /** Pixels of the window to a mm of [frame], which the picture shows. */
        fun scale(frame: PictureFrame): Float = outline?.let { frame.scale(it.width * zoom, it.height * zoom) } ?: frame.scale(picture.width)
    }
    var leaving by mutableStateOf<Leaving?>(null)
        private set

    fun leave(before: Set<Long>) {
        val from = spot ?: return
        val bitmap = from.bitmap ?: return
        // As Fit draws it, inside the card's 6 dp.
        val scale = min(from.box.width / bitmap.width, from.box.height / bitmap.height)
        if (!(scale > 0f)) return
        val half = Offset(bitmap.width * scale / 2, bitmap.height * scale / 2)
        leaving = Leaving(bitmap, Rect(from.box.center - half, from.box.center + half), before)
    }

    fun done(which: Leaving?) { if (leaving === which) leaving = null }
}

/** Over the 3D view and under what floats on it: its plain ground, until what's under it is where the picture is. */
@Composable
internal fun PictureGround(colour: Color) {
    val flight = PictureFlight.leaving ?: return
    Box(Modifier.fillMaxSize().graphicsLayer { alpha = flight.cover.value }.background(colour))
}

/** Over every page: the picture, until it's handed over. */
@Composable
internal fun PictureInFlight() {
    val flight = PictureFlight.leaving ?: return
    LaunchedEffect(flight, flight.handedOver, flight.reading) {
        if (!flight.handedOver && flight.reading) return@LaunchedEffect
        // Nothing came of it: it doesn't stay in the way.
        if (!flight.handedOver) delay(9_000)
        if (flight.elsewhere) {
            flight.shown.animateTo(0f, tween(160))
            flight.cover.animateTo(0f, tween(240))
        } else coroutineScope {
            // First what the picture hasn't got comes up round it (supports, a brim), then it goes over into what it's of.
            launch { flight.cover.animateTo(0f, tween(180)) }
            launch { flight.shown.animateTo(0f, tween(240, delayMillis = 90)) }
        }
        PictureFlight.done(flight)
    }
    val density = LocalDensity.current
    Box(Modifier.fillMaxSize()) {
        val from = flight.picture
        Image(
            remember(flight) { flight.bitmap.asImageBitmap() }, contentDescription = null, contentScale = ContentScale.FillBounds,
            modifier = Modifier
                .offset { IntOffset(from.left.roundToInt(), from.top.roundToInt()) }
                .size(with(density) { from.width.toDp() }, with(density) { from.height.toDp() })
                .graphicsLayer {
                    alpha = flight.shown.value
                },
        )
    }
}
