// Material You's wallpaper colours exist on Android 12+ only; on iOS the theme's own scheme is used.
package androidx.compose.material3

import android.content.Context

fun dynamicLightColorScheme(@Suppress("UNUSED_PARAMETER") context: Context): ColorScheme = lightColorScheme()

fun dynamicDarkColorScheme(@Suppress("UNUSED_PARAMETER") context: Context): ColorScheme = darkColorScheme()
