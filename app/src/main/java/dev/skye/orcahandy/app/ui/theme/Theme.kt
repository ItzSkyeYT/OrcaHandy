package dev.skye.orcahandy.app.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.ui.platform.LocalContext
import dev.skye.orcahandy.app.AppearanceSettings
import dev.skye.orcahandy.app.ThemeMode
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import dev.skye.orcahandy.app.ui.StatusTone

private val LightColors = lightColorScheme(
    primary = Color(0xFF00658F),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFC7E7FF),
    onPrimaryContainer = Color(0xFF001E2E),
    secondary = Color(0xFF4F616E),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFD2E5F5),
    onSecondaryContainer = Color(0xFF0B1D29),
    tertiary = Color(0xFF00696E),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFF9CF0F5),
    onTertiaryContainer = Color(0xFF002022),
    background = Color(0xFFF6FAFE),
    onBackground = Color(0xFF171C1F),
    surface = Color(0xFFF6FAFE),
    onSurface = Color(0xFF171C1F),
    surfaceVariant = Color(0xFFDDE3EA),
    onSurfaceVariant = Color(0xFF41484D),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF0F4F8),
    surfaceContainer = Color(0xFFEAEEF2),
    surfaceContainerHigh = Color(0xFFE4E8EC),
    surfaceContainerHighest = Color(0xFFDFE3E7),
    outline = Color(0xFF71787E),
    outlineVariant = Color(0xFFC1C7CE),
    error = Color(0xFFBA1A1A),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF84CFFF),
    onPrimary = Color(0xFF00344C),
    primaryContainer = Color(0xFF004C6C),
    onPrimaryContainer = Color(0xFFC7E7FF),
    secondary = Color(0xFFB6C9D8),
    onSecondary = Color(0xFF21323E),
    secondaryContainer = Color(0xFF374955),
    onSecondaryContainer = Color(0xFFD2E5F5),
    tertiary = Color(0xFF80D4D9),
    onTertiary = Color(0xFF00373A),
    tertiaryContainer = Color(0xFF004F53),
    onTertiaryContainer = Color(0xFF9CF0F5),
    background = Color(0xFF0F1417),
    onBackground = Color(0xFFDFE3E7),
    surface = Color(0xFF0F1417),
    onSurface = Color(0xFFDFE3E7),
    surfaceVariant = Color(0xFF41484D),
    onSurfaceVariant = Color(0xFFC1C7CE),
    surfaceContainerLowest = Color(0xFF0A0F12),
    surfaceContainerLow = Color(0xFF171C1F),
    surfaceContainer = Color(0xFF1B2023),
    surfaceContainerHigh = Color(0xFF252B2E),
    surfaceContainerHighest = Color(0xFF303539),
    outline = Color(0xFF8B9198),
    outlineVariant = Color(0xFF41484D),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
)

/** The same colours on a true black background, with the surfaces stepping up from it. */
private fun ColorScheme.pureBlack() = copy(
    background = Color.Black,
    surface = Color.Black,
    surfaceDim = Color.Black,
    surfaceContainerLowest = Color.Black,
    surfaceContainerLow = Color(0xFF0C0F11),
    surfaceContainer = Color(0xFF121518),
    surfaceContainerHigh = Color(0xFF1A1D20),
    surfaceContainerHighest = Color(0xFF232629),
)

/** Container/content pair for one [StatusTone]. */
@Immutable
data class ToneColors(val container: Color, val content: Color, val accent: Color)

@Immutable
data class StatusPalette(
    val active: ToneColors,
    val paused: ToneColors,
    val success: ToneColors,
    val error: ToneColors,
    val idle: ToneColors,
    val offline: ToneColors,
    /** Heaters warming up: orange. */
    val heating: ToneColors,
    /** Heaters cooling down: blue. */
    val cooling: ToneColors,
) {
    fun of(tone: StatusTone): ToneColors = when (tone) {
        StatusTone.ACTIVE -> active
        StatusTone.PAUSED -> paused
        StatusTone.SUCCESS -> success
        StatusTone.ERROR -> error
        StatusTone.IDLE -> idle
        StatusTone.OFFLINE -> offline
    }
}

private val LightStatus = StatusPalette(
    active = ToneColors(LightColors.primaryContainer, LightColors.onPrimaryContainer, LightColors.primary),
    paused = ToneColors(Color(0xFFFFDDB3), Color(0xFF2A1800), Color(0xFF855400)),
    success = ToneColors(Color(0xFFB7F1C4), Color(0xFF00210D), Color(0xFF1B6C3A)),
    error = ToneColors(LightColors.errorContainer, LightColors.onErrorContainer, LightColors.error),
    idle = ToneColors(LightColors.secondaryContainer, LightColors.onSecondaryContainer, LightColors.secondary),
    offline = ToneColors(LightColors.surfaceContainerHighest, LightColors.onSurfaceVariant, LightColors.outline),
    heating = ToneColors(Color(0xFFFFDBC8), Color(0xFF341100), Color(0xFFB3500F)),
    cooling = ToneColors(Color(0xFFD5E3FF), Color(0xFF001B3C), Color(0xFF1F5FA6)),
)

private val DarkStatus = StatusPalette(
    active = ToneColors(DarkColors.primaryContainer, DarkColors.onPrimaryContainer, DarkColors.primary),
    paused = ToneColors(Color(0xFF633F00), Color(0xFFFFDDB3), Color(0xFFFFB955)),
    success = ToneColors(Color(0xFF0D5228), Color(0xFFB7F1C4), Color(0xFF8CD5A0)),
    error = ToneColors(DarkColors.errorContainer, DarkColors.onErrorContainer, DarkColors.error),
    idle = ToneColors(DarkColors.secondaryContainer, DarkColors.onSecondaryContainer, DarkColors.secondary),
    offline = ToneColors(DarkColors.surfaceContainerHighest, DarkColors.onSurfaceVariant, DarkColors.outline),
    heating = ToneColors(Color(0xFF7A3000), Color(0xFFFFDBC8), Color(0xFFFFB68C)),
    cooling = ToneColors(Color(0xFF00468A), Color(0xFFD5E3FF), Color(0xFFA7C8FF)),
)

val LocalStatusPalette = staticCompositionLocalOf { LightStatus }

/** Tabular figures so progress and times do not jitter as digits change. */
const val NUMERIC_FEATURES = "tnum"

/** Applies tabular figures to any style. */
fun TextStyle.numeric(): TextStyle = copy(fontFeatureSettings = NUMERIC_FEATURES)

/**
 * Material 3 Expressive: the brand colours above, expressive spring motion,
 * and the default expressive type scale (which adds the *Emphasized styles).
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun OrcaTheme(appearance: AppearanceSettings = AppearanceSettings(), content: @Composable () -> Unit) {
    val darkTheme = when (appearance.theme) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    val context = LocalContext.current
    val base = when {
        appearance.materialYou && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        darkTheme -> DarkColors
        else -> LightColors
    }
    val colors = if (darkTheme && appearance.pureBlack) base.pureBlack() else base
    CompositionLocalProvider(LocalStatusPalette provides if (darkTheme) DarkStatus else LightStatus) {
        MaterialExpressiveTheme(
            colorScheme = colors,
            motionScheme = MotionScheme.expressive(),
            typography = Typography(),
            content = {
                // Material takes plain black for text on any colour that isn't exactly one of the theme's, a see-through one for
                // instance: black on dark grey (as in the slicer's list of objects).
                CompositionLocalProvider(LocalContentColor provides colors.onSurface) { dev.skye.orcahandy.app.ui.PopupsHost(content) }
            },
        )
    }
}
