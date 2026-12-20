package dev.skye.orcahandy.app.ui

import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.window.PopupProperties
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat

/** A pop-up's window covers the screen; the taps beside its card are its own to see to. */
internal fun popupProperties() = DialogProperties(dismissOnClickOutside = false, usePlatformDefaultWidth = false, decorFitsSystemWindows = false)

/** Whether a pop-up that's closed may stay a moment to go back to where it came from: while it does, taps go through it. */
internal const val PopupsGoBack = true

/** For what's only looked at (a button's name, a menu on its way out): every tap goes to what's under it. */
internal fun untouchablePopup() = PopupProperties(
    flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
        WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
)

/** No dimming or fading of Android's own: the pop-up does both. On its way out it lets the page behind have the taps. */
@Composable
internal fun PlainWindow(leaving: Boolean) {
    val view = LocalView.current
    val window = (view.parent as? DialogWindowProvider)?.window ?: return
    DisposableEffect(window) {
        window.setDimAmount(0f)
        window.setWindowAnimations(0)
        // White: the page behind is dimmed, whatever its colour.
        WindowCompat.getInsetsController(window, view).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
        onDispose { }
    }
    DisposableEffect(window, leaving) {
        if (leaving) window.addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
        onDispose { }
    }
}

/**
 * The clock and the battery dark on a [light] page, white on a dark one, in this very window: OrcaHandy's theme needn't
 * be the phone's (before, they were white on white with the phone dark and the app light).
 */
@Composable
internal fun WindowBars(light: Boolean) {
    val view = LocalView.current
    // Turned, or the phone's own theme changed: Android's edge-to-edge has just put its own colours back.
    val changed = LocalConfiguration.current
    LaunchedEffect(view, light, changed) {
        val window = (view.parent as? DialogWindowProvider)?.window ?: view.context.findActivity()?.window ?: return@LaunchedEffect
        WindowCompat.getInsetsController(window, view).apply {
            isAppearanceLightStatusBars = light
            isAppearanceLightNavigationBars = light
        }
    }
}

private fun android.content.Context.findActivity(): android.app.Activity? =
    generateSequence(this) { (it as? android.content.ContextWrapper)?.baseContext }.firstNotNullOfOrNull { it as? android.app.Activity }
