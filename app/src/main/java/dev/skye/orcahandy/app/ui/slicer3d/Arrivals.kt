package dev.skye.orcahandy.app.ui.slicer3d

import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.Modifier
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.Animatable
import dev.skye.orcahandy.app.slicer.view.CameraGlide
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import dev.skye.orcahandy.core.slicer.scene.PictureFrame
import dev.skye.orcahandy.app.slicer.view.CameraView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.MotionDurationScale
import dev.skye.orcahandy.app.files.FilePictures
import dev.skye.orcahandy.app.slicer.OpenedSlice
import dev.skye.orcahandy.app.slicer.PlateEditor
import dev.skye.orcahandy.app.slicer.view.Flights
import dev.skye.orcahandy.app.slicer.view.Scene3DController
import dev.skye.orcahandy.app.ui.PictureFlight
import dev.skye.orcahandy.core.slicer.scene.Flight
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Nothing just appears on the plate. A file opened from its picture stays where it is on the screen: the view looks at it as
 * the picture does, the plate comes up under it, and then all of it moves to the middle. Anything else that's new comes
 * down from a little above, with a tick in the hand.
 */
@Composable
internal fun Arrivals(controller: Scene3DController, plates: PlateEditor.State, opened: OpenedSlice?, asking: Boolean, colourOf: (Int) -> Int) {
    val leaving = PictureFlight.leaving
    val all = remember(plates.project) { plates.project.plates.flatMap { p -> p.objects.map { it.id } }.toSet() }
    var seen by remember { mutableStateOf(leaving?.before ?: all) }
    val scope = rememberCoroutineScope()
    // Only once its mesh is read: until then there's nothing to see of it anyway.
    val fresh = plates.plate.objects.filter { it.id !in seen && plates.meshOf(it) != null }.map { it.id }
    // Under a picture nothing shows until it's known where its model is: the plate would turn and jump behind it.
    controller.blank = leaving != null && !leaving.handedOver && !asking && controller.glide == null
    val reading = plates.loading || (opened != null && opened.preview == null && opened.problem == null)
    SideEffect { leaving?.reading = reading }
    controller.known = if (plates.plate.objects.any { it.id !in seen }) seen else null

    LaunchedEffect(fresh) {
        if (fresh.isEmpty()) return@LaunchedEffect
        // Android's own animation speed; 0 is "Remove animations".
        val slowed = currentCoroutineContext()[MotionDurationScale]?.scaleFactor ?: 1f
        if (withTimeoutOrNull(3_000) { snapshotFlow { controller.ready }.first { it } } == null || slowed == 0f) {
            leaving?.handedOver = true
            seen = seen + fresh
            return@LaunchedEffect
        }
        // Out of its picture when it's the one thing that came; several at once just come down.
        val picture = leaving?.takeIf { fresh.size == 1 }
        val flights = fresh.take(MOST).mapNotNull { id ->
            val flight = if (picture != null) controller.stillFlight(id) else controller.flightFromAbove(id)
            flight?.let { id to it }
        }
        val flying = Flights(
            flights.mapIndexed { i, (id, flight) -> id to Flights.One(flight, i * GAP, if (picture == null) null else FilePictures.MODEL_COLOUR) }.toMap(),
            slowed,
        )
        val shown = CompletableDeferred<Unit>()
        controller.flights = flying
        val glide = picture?.let { from ->
            val things = listOfNotNull(controller.placeOf(fresh[0]))
            controller.look(from, withContext(Dispatchers.Default) { from.outline?.match(things) }, slowed, ofLayers = false) { PictureFrame.of(things) }
        }
        if (glide != null) glide.onShown = { shown.complete(Unit) } else flying.onShown = { shown.complete(Unit) }
        // On its own from here: being no longer new ends this effect, not the flight.
        scope.launch {
            try {
                // The model is drawn where its picture is, and looks the same: then the picture can go, and off it flies.
                withTimeoutOrNull(if (leaving != null) 6_000 else 1_500) { shown.await() }
                if (leaving != null) { calm(); leaving.handedOver = true; delay(((if (leaving.elsewhere) 160 else 150) * slowed).toLong()) }
                flying.go()
                glide?.go()
                controller.rerun()
                for (i in if (picture == null) flights.indices else IntRange.EMPTY) {
                    while (flying.seconds < i * GAP + Flight.SECONDS * Flight.LANDS) delay(8)
                    controller.touchedDown()
                }
                while (flying.seconds < flying.length) delay(16)
            } finally {
                if (controller.flights === flying) controller.flights = null
                if (glide != null && controller.glide === glide) controller.glide = null
            }
        }
        seen = seen + fresh
    }

    // What's sliced already: its layers come up in its picture's place, to the line.
    LaunchedEffect(leaving, opened?.preview, opened?.problem, asking) {
        if (leaving == null) return@LaunchedEffect
        if (asking || opened?.problem != null) { leaving.handedOver = true; return@LaunchedEffect }
        val preview = opened?.preview ?: return@LaunchedEffect
        val slowed = currentCoroutineContext()[MotionDurationScale]?.scaleFactor ?: 1f
        val (match, any) = withContext(Dispatchers.Default) { leaving.outline?.match(preview).let { it to (it ?: PictureFrame.of(preview)) } }
        val ready = withTimeoutOrNull(6_000) { snapshotFlow { controller.ready }.first { it } } != null
        val glide = if (ready && slowed != 0f) controller.look(leaving, match, slowed, ofLayers = true) { any } else null
        if (glide == null) { leaving.handedOver = true; return@LaunchedEffect }
        val shown = CompletableDeferred<Unit>()
        glide.onShown = { shown.complete(Unit) }
        // On its own from here, as the flights are: the picture's going ends this effect.
        scope.launch {
            try {
                withTimeoutOrNull(20_000) { shown.await() }
                calm()
                leaving.handedOver = true
                // Off while the last of the grey goes over into the layers' colours: it starts so slowly that they're still one.
                delay((150 * slowed).toLong())
                glide.go()
                controller.rerun()
                while (!glide.arrived) delay(16)
            } finally {
                if (controller.glide === glide) controller.glide = null
            }
        }
    }
    // Back from a file to the plate: all of the plate again, not the spot the file was looked at.
    var wasOpened by remember { mutableStateOf(opened != null) }
    LaunchedEffect(opened != null) {
        if (wasOpened && opened == null && leaving == null) { controller.view(CameraView.ISO); controller.refit() }
        wasOpened = opened != null
    }
    DisposableEffect(Unit) { onDispose { PictureFlight.done(PictureFlight.leaving) } }
}

/**
 * Sets the view to what [leaving]'s picture shows, [match]. When the picture isn't of what's in the view, or from where it can't
 * be told, [any] of it is shown as big as it fits, once the picture is gone.
 */
private fun Scene3DController.look(leaving: PictureFlight.Leaving, match: PictureFrame?, slowed: Float, ofLayers: Boolean, any: () -> PictureFrame?): CameraGlide? {
    val frame = match ?: any() ?: return null
    leaving.elsewhere = match == null
    return if (match != null) lookAsPictured(frame, leaving.middle.x, leaving.middle.y, leaving.scale(frame), slowed, ofLayers)
    else lookAsPictured(frame, leaving.picture.center.x, leaving.picture.center.y, frame.scale(leaving.picture.width), slowed, ofLayers)
}

/** Fades in instead of being there all at once; [after] ms, so what's soon over isn't shown at all. */
@Composable
internal fun Modifier.comesUp(after: Int = 0): Modifier {
    val there = remember { Animatable(0f) }
    LaunchedEffect(Unit) { there.animateTo(1f, tween(220, delayMillis = after)) }
    return graphicsLayer { alpha = there.value }
}

/** Until the screen is drawn without a hitch again: what just came has been laid out, and nothing moves while that goes on. */
private suspend fun calm() {
    var last = 0L
    var good = 0
    withTimeoutOrNull(400) {
        while (good < 3) withFrameNanos { now ->
            good = if (last != 0L && now - last < 25_000_000) good + 1 else 0
            last = now
        }
    }
}

/** This many come down one by one; with more the rest is simply there. */
private const val MOST = 12
/** Seconds from one to the next. */
private const val GAP = 0.07f
