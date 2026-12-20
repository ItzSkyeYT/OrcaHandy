// Compose's Android-only platform locals, on iOS: LocalContext gives the app (OrcaHandyApplication, a Context),
// LocalConfiguration the screen size the iOS root measures, LocalView a stand-in. (OrcaHandy on iOS.)
package androidx.compose.ui.platform

import androidx.compose.runtime.staticCompositionLocalOf

val LocalContext = staticCompositionLocalOf<android.content.Context> { dev.skye.orcahandy.app.OrcaHandyApplication.instance }

val LocalView = staticCompositionLocalOf { android.view.View() }

class Configuration(val screenWidthDp: Int, val screenHeightDp: Int) {
    val orientation: Int get() = if (screenWidthDp > screenHeightDp) ORIENTATION_LANDSCAPE else ORIENTATION_PORTRAIT
    val smallestScreenWidthDp: Int get() = minOf(screenWidthDp, screenHeightDp)
    val fontScale: Float get() = 1f

    companion object {
        const val ORIENTATION_PORTRAIT = 1
        const val ORIENTATION_LANDSCAPE = 2
    }
}

val LocalConfiguration = staticCompositionLocalOf { Configuration(393, 852) }
