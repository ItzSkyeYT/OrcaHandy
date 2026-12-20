@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class, ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package dev.skye.orcahandy.ios

import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.unit.Density
import dev.skye.orcahandy.core.monotonicNanos
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCAction
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.useContents
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.Dispatchers
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.ImageInfo
import platform.CoreGraphics.CGColorSpaceCreateDeviceRGB
import platform.CoreGraphics.CGDataProviderCreateWithCFData
import platform.CoreGraphics.CGImageAlphaInfo
import platform.CoreGraphics.CGImageCreate
import platform.CoreGraphics.CGRectMake
import platform.CoreGraphics.kCGBitmapByteOrderDefault
import platform.CoreGraphics.CGColorRenderingIntent
import platform.CoreFoundation.CFDataCreate
import platform.Foundation.NSRunLoop
import platform.Foundation.NSRunLoopCommonModes
import platform.Foundation.NSSelectorFromString
import platform.Foundation.NSTimer
import platform.UIKit.UIColor
import platform.UIKit.UIEvent
import platform.UIKit.UIKeyModifierAlternate
import platform.UIKit.UIKeyModifierCommand
import platform.UIKit.UIKeyModifierControl
import platform.UIKit.UIKeyModifierShift
import platform.UIKit.UIKeyboardHIDUsageKeyboardDeleteForward
import platform.UIKit.UIKeyboardHIDUsageKeyboardDeleteOrBackspace
import platform.UIKit.UIKeyboardHIDUsageKeyboardDownArrow
import platform.UIKit.UIKeyboardHIDUsageKeyboardEscape
import platform.UIKit.UIKeyboardHIDUsageKeyboardLeftArrow
import platform.UIKit.UIKeyboardHIDUsageKeyboardReturnOrEnter
import platform.UIKit.UIKeyboardHIDUsageKeyboardRightArrow
import platform.UIKit.UIKeyboardHIDUsageKeyboardTab
import platform.UIKit.UIKeyboardHIDUsageKeyboardUpArrow
import platform.UIKit.UIPress
import platform.UIKit.UIPressesEvent
import platform.UIKit.UIImage
import platform.UIKit.UIImageView
import platform.UIKit.UITouch
import platform.UIKit.UIViewController
import platform.UIKit.UIViewContentMode
import platform.darwin.NSObject
import platform.posix.uint8_tVar

/**
 * Compose on the CPU, for a simulator without Metal, as in a macOS VM (ComposeUIViewController needs it): the screens
 * are drawn by Compose's own scene (CpuScene, ImageComposeScene's twin) into a raster image, shown in a UIImageView, and touches are passed
 * back in as touch pointers. Slower than Metal, but the very same Compose UI, live. Only used when
 * MTLCreateSystemDefaultDevice() is null; a real iPhone takes ComposeUIViewController. (OrcaHandy on iOS.)
 */
class CpuComposeController(private val content: @Composable () -> Unit) : UIViewController(null, null) {
    private val imageView = UIImageView()
    private var scene: CpuScene? = null
    private var sceneWidth = 0
    private var sceneHeight = 0
    private var timer: NSTimer? = null
    private var lastShot = 0L
    private val ticker = Ticker { frame() }

    /** Pixels per point: 2 keeps text sharp enough while the CPU keeps up (the iPhone 16's screen is 3). */
    private val scale = 2.0

    /** Where the current touch started, for the back swipe from the left edge. */
    private var touchStart: Pair<Double, Double>? = null
    private var swipingBack = false

    override fun viewDidLoad() {
        super.viewDidLoad()
        view.backgroundColor = UIColor.blackColor
        imageView.contentMode = UIViewContentMode.UIViewContentModeScaleToFill
        imageView.userInteractionEnabled = false
        view.addSubview(imageView)
        view.multipleTouchEnabled = false
        timer = NSTimer.timerWithTimeInterval(1.0 / 30.0, ticker, NSSelectorFromString("tick"), null, true).also {
            NSRunLoop.mainRunLoop.addTimer(it, NSRunLoopCommonModes)
        }
    }

    override fun viewDidLayoutSubviews() {
        super.viewDidLayoutSubviews()
        val (left, top, right, bottom) = view.safeAreaInsets.useContents { listOf(left, top, right, bottom) }
        val (width, height) = view.bounds.useContents { size.width to size.height }
        val w = width - left - right
        val h = height - top - bottom
        imageView.setFrame(CGRectMake(left, top, w, h))
        val pw = (w * scale).toInt()
        val ph = (h * scale).toInt()
        if (pw <= 0 || ph <= 0 || (pw == sceneWidth && ph == sceneHeight && scene != null)) return
        scene?.close()
        sceneWidth = pw
        sceneHeight = ph
        scene = CpuScene(pw, ph, Density(scale.toFloat()), Dispatchers.Main, content)
        frame(force = true)
    }

    private fun frame(force: Boolean = false) {
        val scene = scene ?: return
        if (!force && !scene.hasInvalidations()) return
        val image = scene.render(monotonicNanos())
        val bitmap = Bitmap()
        bitmap.allocPixels(ImageInfo(sceneWidth, sceneHeight, ColorType.RGBA_8888, ColorAlphaType.PREMUL))
        if (!image.readPixels(bitmap, 0, 0)) return
        val bytes = bitmap.readPixels() ?: return
        imageView.image = uiImageOf(bytes, sceneWidth, sceneHeight)
        // Test runs (-reportTo): the screen as the app drew it, as a PNG, at most every 2 s.
        if (IosTesting.reportTo != null && monotonicNanos() - lastShot > 2_000_000_000L) {
            lastShot = monotonicNanos()
            image.encodeToData(org.jetbrains.skia.EncodedImageFormat.PNG)?.bytes?.let { IosTesting.upload("screen.png", it) }
        }
        // The margins (status bar, home indicator) take the screen's own background, read from its top-left pixel.
        view.backgroundColor = UIColor.colorWithRed(
            (bytes[0].toInt() and 0xFF) / 255.0,
            (bytes[1].toInt() and 0xFF) / 255.0,
            (bytes[2].toInt() and 0xFF) / 255.0,
            1.0,
        )
    }

    private fun uiImageOf(rgba: ByteArray, width: Int, height: Int): UIImage? {
        val data = rgba.usePinned { CFDataCreate(null, it.addressOf(0).reinterpret<uint8_tVar>(), rgba.size.toLong()) }
        val provider = CGDataProviderCreateWithCFData(data)
        val cg = CGImageCreate(
            width.toULong(), height.toULong(), 8u, 32u, (width * 4).toULong(), CGColorSpaceCreateDeviceRGB(),
            CGImageAlphaInfo.kCGImageAlphaPremultipliedLast.value or kCGBitmapByteOrderDefault,
            provider, null, false, CGColorRenderingIntent.kCGRenderingIntentDefault,
        ) ?: return null
        return UIImage.imageWithCGImage(cg)
    }

    // ---------------------------------------------------------------- keyboard

    // The simulator's hardware keyboard (and a real one on an iPhone): its presses go to Compose as key events,
    // which the focused text field types from, as on desktop.
    override fun canBecomeFirstResponder(): Boolean = true

    override fun viewDidAppear(animated: Boolean) {
        super.viewDidAppear(animated)
        becomeFirstResponder()
    }

    override fun pressesBegan(presses: Set<*>, withEvent: UIPressesEvent?) {
        if (!sendPresses(presses, KeyEventType.KeyDown)) super.pressesBegan(presses, withEvent)
    }

    override fun pressesEnded(presses: Set<*>, withEvent: UIPressesEvent?) {
        if (!sendPresses(presses, KeyEventType.KeyUp)) super.pressesEnded(presses, withEvent)
    }

    private fun sendPresses(presses: Set<*>, type: KeyEventType): Boolean {
        val scene = scene ?: return false
        var used = false
        for (press in presses) {
            val key = (press as? UIPress)?.key ?: continue
            val flags = key.modifierFlags
            val composeKey = when (key.keyCode) {
                UIKeyboardHIDUsageKeyboardDeleteOrBackspace -> Key.Backspace
                UIKeyboardHIDUsageKeyboardReturnOrEnter -> Key.Enter
                UIKeyboardHIDUsageKeyboardTab -> Key.Tab
                UIKeyboardHIDUsageKeyboardLeftArrow -> Key.DirectionLeft
                UIKeyboardHIDUsageKeyboardRightArrow -> Key.DirectionRight
                UIKeyboardHIDUsageKeyboardUpArrow -> Key.DirectionUp
                UIKeyboardHIDUsageKeyboardDownArrow -> Key.DirectionDown
                UIKeyboardHIDUsageKeyboardEscape -> Key.Escape
                UIKeyboardHIDUsageKeyboardDeleteForward -> Key.Delete
                else -> Key.Unknown
            }
            val text = key.characters
            val codePoint = if (composeKey == Key.Unknown && text.length == 1) text[0].code else 0
            if (composeKey == Key.Unknown && codePoint == 0) continue
            val shortcut = flags and (UIKeyModifierControl or UIKeyModifierCommand) != 0L
            var took = scene.sendKeyEvent(
                KeyEvent(
                    key = composeKey,
                    type = type,
                    codePoint = codePoint,
                    isCtrlPressed = flags and UIKeyModifierControl != 0L,
                    isMetaPressed = flags and UIKeyModifierCommand != 0L,
                    isAltPressed = flags and UIKeyModifierAlternate != 0L,
                    isShiftPressed = flags and UIKeyModifierShift != 0L,
                ),
            )
            // What the field didn't take as a key goes in as typed text, as UIKit's insertText would bring it.
            if (!took && type == KeyEventType.KeyDown && !shortcut) {
                took = when (composeKey) {
                    Key.Unknown -> scene.type(text)
                    Key.Backspace -> scene.delete(forward = false)
                    Key.Delete -> scene.delete(forward = true)
                    Key.Enter -> scene.imeAction()
                    else -> false
                }
            }
            used = took || used
        }
        if (IosTesting.reportTo != null) android.util.Log.i("Keys", "${presses.size} press(es) $type, used=$used, text input ${scene.hasTextInput}")
        frame()
        return used
    }

    // ---------------------------------------------------------------- touches

    private fun point(touches: Set<*>): Pair<Double, Double>? {
        val touch = touches.firstOrNull() as? UITouch ?: return null
        return touch.locationInView(imageView).useContents { x to y }
    }

    private fun send(type: PointerEventType, at: Pair<Double, Double>) {
        scene?.sendPointerEvent(type, Offset((at.first * scale).toFloat(), (at.second * scale).toFloat()), type = PointerType.Touch)
        frame()
    }

    override fun touchesBegan(touches: Set<*>, withEvent: UIEvent?) {
        val at = point(touches) ?: return
        touchStart = at
        swipingBack = at.first < EDGE
        if (!swipingBack) send(PointerEventType.Press, at)
    }

    override fun touchesMoved(touches: Set<*>, withEvent: UIEvent?) {
        val at = point(touches) ?: return
        if (!swipingBack) send(PointerEventType.Move, at)
    }

    override fun touchesEnded(touches: Set<*>, withEvent: UIEvent?) {
        val at = point(touches) ?: return
        val start = touchStart
        if (swipingBack && start != null) {
            // From the left edge, rightwards: back, as iOS users expect; otherwise it was a tap near the edge.
            if (at.first - start.first > BACK_DISTANCE) {
                BackStack.back()
                frame(force = true)
            } else {
                send(PointerEventType.Press, start)
                send(PointerEventType.Release, at)
            }
        } else {
            send(PointerEventType.Release, at)
        }
        touchStart = null
        swipingBack = false
    }

    override fun touchesCancelled(touches: Set<*>, withEvent: UIEvent?) {
        val at = point(touches) ?: touchStart ?: return
        if (!swipingBack) send(PointerEventType.Release, at)
        touchStart = null
        swipingBack = false
    }

    private class Ticker(private val onTick: () -> Unit) : NSObject() {
        @ObjCAction
        fun tick() = onTick()
    }
}

/** A touch starting this close to the left edge (points) and moving this far right is the back swipe. */
private const val EDGE = 16.0
private const val BACK_DISTANCE = 60.0
