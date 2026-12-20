@file:OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)

package dev.skye.orcahandy.ios

import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.platform.PlatformContext
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.text.input.BackspaceCommand
import androidx.compose.ui.text.input.CommitTextCommand
import androidx.compose.ui.text.input.DeleteSurroundingTextCommand
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.awaitCancellation
import org.jetbrains.skia.Color
import org.jetbrains.skia.Image
import org.jetbrains.skia.Surface

/**
 * Compose's ImageComposeScene, built the same way (a CanvasLayersComposeScene drawing into a raster surface), plus
 * what ImageComposeScene leaves out: a text input session. ImageComposeScene's platform context ignores the focused
 * text field's request, so typed letters (key events) reached no field on iOS, where text comes from the input
 * method rather than from key events. Here the request is kept, and [type] commits text to it, as UIKit's
 * insertText would. (OrcaHandy on iOS: seen in the log as "1 press(es) KeyDown, used=false".)
 */
internal class CpuScene(
    width: Int,
    height: Int,
    density: Density,
    coroutineContext: CoroutineContext,
    content: @Composable () -> Unit,
) {
    private val surface = Surface.makeRasterN32Premul(width, height)
    private val size = IntSize(width, height)

    /** The focused text field's session, or null when none is focused. */
    private var input: PlatformTextInputMethodRequest? = null

    private val window = object : WindowInfo {
        override val isWindowFocused: Boolean get() = true
        override val containerSize: IntSize get() = size
        override val containerDpSize: DpSize get() = DpSize((width / density.density).dp, (height / density.density).dp)
    }

    private val platformContext = object : PlatformContext by PlatformContext.Empty() {
        override val windowInfo: WindowInfo get() = window

        override suspend fun startInputMethod(request: PlatformTextInputMethodRequest): Nothing {
            input = request
            try {
                awaitCancellation()
            } finally {
                if (input === request) input = null
            }
        }
    }

    private val scene = CanvasLayersComposeScene(
        density = density,
        layoutDirection = LayoutDirection.Ltr,
        size = size,
        coroutineContext = coroutineContext,
        platformContext = platformContext,
    ).also { it.setContent(content = content) }

    val hasTextInput: Boolean get() = input != null

    fun hasInvalidations(): Boolean = scene.hasInvalidations()

    fun render(nanoTime: Long): Image {
        surface.canvas.clear(Color.TRANSPARENT)
        scene.render(surface.canvas.asComposeCanvas(), nanoTime)
        return surface.makeImageSnapshot()
    }

    fun sendPointerEvent(eventType: PointerEventType, position: Offset, type: PointerType) {
        scene.sendPointerEvent(eventType, position, type = type)
    }

    fun sendKeyEvent(event: KeyEvent): Boolean = scene.sendKeyEvent(event)

    /** Typed text into the focused field; false when no field takes text. */
    fun type(text: String): Boolean {
        val request = input ?: return false
        request.onEditCommand(listOf(CommitTextCommand(text, 1)))
        return true
    }

    /** Backspace (or forward delete) in the focused field, when its key event wasn't used. */
    fun delete(forward: Boolean): Boolean {
        val request = input ?: return false
        request.onEditCommand(listOf(if (forward) DeleteSurroundingTextCommand(0, 1) else BackspaceCommand()))
        return true
    }

    /** Return in a field: its keyboard action (Done, Next, Go), as the iOS keyboard's return key does. */
    fun imeAction(): Boolean {
        val request = input ?: return false
        val action = request.imeOptions.imeAction
        request.onImeAction?.invoke(if (action == ImeAction.Default) ImeAction.Done else action) ?: return false
        return true
    }

    fun close() = scene.close()
}
