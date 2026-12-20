package dev.skye.orcahandy.app.ui.slicer3d

import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.foundation.background
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import dev.skye.orcahandy.app.slicer.SlicerOpening
import dev.skye.orcahandy.app.slicer.gl.SceneSurfaceView
import dev.skye.orcahandy.app.slicer.view.SceneFrame
import dev.skye.orcahandy.app.slicer.view.Scene3DController

/**
 * The 3D plate: Orca's look and gestures. One finger orbits, two pan and pinch, a tap
 * selects, a selected object drags along the plate, long-press adds to the selection, double tap zooms
 * in a step and double-tap-and-hold zooms like Google Maps. Every zoom goes into the centre of the
 * view, never towards the fingers. Just the picture and its gestures: the Slicer tab puts
 * its few buttons around it (no view cube, buttons only when they're useful).
 */
@Composable
fun Scene3DView(
    controller: Scene3DController,
    frame: () -> SceneFrame,
    /** Changes whenever the frame would: the plate, the selection, the camera, the preview. */
    frameKey: Any,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current.density
    val context = androidx.compose.ui.platform.LocalContext.current
    val surface = remember { SceneSurfaceView(context) }
    // A GL surface is black until its first frame: the scene's own background covers it until then.
    var drawn by remember { mutableStateOf(false) }
    DisposableEffect(surface) {
        // Told while that frame is being drawn: the queue's turn comes once it has been handed to the screen.
        surface.renderer.onFirstFrame = { surface.queueEvent { surface.postDelayed({ drawn = true; controller.ready = true; SlicerOpening.shown("the 3D view") }, 32) } }
        controller.rerun = { surface.requestRender() }
        onDispose { surface.renderer.onFirstFrame = null; controller.rerun = {} }
    }
    val cover = sceneCover()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, e ->
            when (e) {
                Lifecycle.Event.ON_RESUME -> surface.onResume()
                Lifecycle.Event.ON_PAUSE -> surface.onPause()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    controller.density = density
    LaunchedEffect(frameKey, controller.camera, controller.tool, controller.activeHandle, controller.flights, controller.glide, controller.blank) { surface.show(frame()) }

    Box(
        modifier.onSizeChanged { controller.resized(it.width.toFloat(), it.height.toFloat()) }
            .onGloballyPositioned { it.positionInWindow().let { at -> controller.originX = at.x; controller.originY = at.y } },
    ) {
        AndroidView(factory = { surface }, modifier = Modifier.fillMaxSize())
        if (!drawn) Box(Modifier.fillMaxSize().background(cover))
        Box(Modifier.fillMaxSize().sceneGestures(controller))
    }
}

/** The scene's own background, for where there's no picture of it yet. */
@Composable
internal fun sceneCover(): Color = if (MaterialTheme.colorScheme.background.luminance() < 0.5f) Color(0xFF54545A) else Color(0xFFE7E7E7)

/**
 * The gestures, in one place so they don't fight: who gets a finger is decided when it starts moving.
 */
private fun Modifier.sceneGestures(controller: Scene3DController): Modifier = pointerInput(controller) {
    var lastTapAt = 0L
    var lastTapPos = Offset.Zero
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        val start = down.position
        val secondTap = down.uptimeMillis - lastTapAt < viewConfiguration.doubleTapTimeoutMillis &&
            (start - lastTapPos).getDistance() < 48.dp.toPx()
        val slop = viewConfiguration.touchSlop
        val grabbed = !secondTap && controller.grab(start.x, start.y)
        // 0 undecided, 1 orbit, 2 drag an object or handle, 3 two fingers, 4 Maps zoom
        var mode = 0
        var longPressed = false
        var last = start
        val longPressAt = down.uptimeMillis + viewConfiguration.longPressTimeoutMillis
        while (true) {
            val waitFor = if (mode == 0 && !longPressed && !secondTap) longPressAt - (currentEvent.changes.firstOrNull()?.uptimeMillis ?: down.uptimeMillis) else Long.MAX_VALUE
            val event = if (waitFor == Long.MAX_VALUE) awaitPointerEvent() else withTimeoutOrNull(waitFor.coerceAtLeast(1L)) { awaitPointerEvent() }
            if (event == null) {
                longPressed = true
                controller.endDrag()
                controller.longPress(start.x, start.y)
                continue
            }
            val pressed = event.changes.filter { it.pressed }
            if (pressed.isEmpty()) {
                if (mode == 2) controller.endDrag()
                if (mode == 0 && !longPressed) {
                    if (grabbed) controller.endDrag()
                    if (secondTap) {
                        controller.zoomStep()
                        lastTapAt = 0L
                    } else {
                        controller.tap(start.x, start.y)
                        lastTapAt = event.changes.first().uptimeMillis
                        lastTapPos = start
                    }
                }
                break
            }
            if (pressed.size >= 2) {
                if (mode == 2 || (mode == 0 && grabbed)) controller.endDrag()
                mode = 3
                val pan = event.calculatePan()
                val zoom = event.calculateZoom()
                controller.panZoom(pan.x, pan.y, zoom)
                event.changes.forEach { it.consume() }
                continue
            }
            val change = pressed[0]
            val pos = change.position
            if (mode == 0 && (pos - start).getDistance() > slop) {
                mode = when {
                    secondTap -> 4
                    grabbed && !longPressed -> 2
                    else -> 1
                }
                last = pos
            }
            when (mode) {
                1 -> controller.orbit(pos.x - last.x, pos.y - last.y)
                2 -> controller.dragTo(pos.x, pos.y)
                4 -> controller.mapsZoom(pos.y - last.y)
                else -> Unit
            }
            last = pos
            change.consume()
        }
    }
}

/** A small pill for the views' bottom edge (the plate strip, the legend). */
@Composable
fun ScenePill(text: String, modifier: Modifier = Modifier) {
    Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.secondaryContainer, contentColor = MaterialTheme.colorScheme.onSecondaryContainer, modifier = modifier) {
        Text(text, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp))
    }
}

