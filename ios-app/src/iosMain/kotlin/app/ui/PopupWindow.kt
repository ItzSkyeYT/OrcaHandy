// The iPhone's half of AppDialog.kt: a layer over the whole screen with no dimming or fading of Compose's own.
package dev.skye.orcahandy.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.PopupProperties

internal fun popupProperties() = DialogProperties(
    dismissOnClickOutside = false, usePlatformDefaultWidth = false, usePlatformInsets = false, useSoftwareKeyboardInset = false,
    scrimColor = Color.Transparent,
)

/** An iPhone's pop-up holds the whole screen's taps until it's gone: it goes at once. */
internal const val PopupsGoBack = false

internal fun untouchablePopup() = PopupProperties(focusable = false, dismissOnBackPress = false, dismissOnClickOutside = false, clippingEnabled = false)

@Composable
internal fun PlainWindow(@Suppress("UNUSED_PARAMETER") leaving: Boolean) = Unit

/** iOS colours the clock by itself, from what's under it. */
@Composable
internal fun WindowBars(@Suppress("UNUSED_PARAMETER") light: Boolean) = Unit
