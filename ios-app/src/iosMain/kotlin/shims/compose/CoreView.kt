// androidx.core.view's insets controller, as no-ops on iOS (see AndroidView.kt).
package androidx.core.view

import android.view.View
import android.view.Window

object WindowCompat {
    fun getInsetsController(@Suppress("UNUSED_PARAMETER") window: Window, @Suppress("UNUSED_PARAMETER") view: View): WindowInsetsControllerCompat = WindowInsetsControllerCompat()
    fun setDecorFitsSystemWindows(@Suppress("UNUSED_PARAMETER") window: Window, @Suppress("UNUSED_PARAMETER") fits: Boolean) = Unit
}

class WindowInsetsControllerCompat {
    var systemBarsBehavior: Int = 0
    var isAppearanceLightStatusBars: Boolean = false
    var isAppearanceLightNavigationBars: Boolean = false
    fun hide(@Suppress("UNUSED_PARAMETER") types: Int) = Unit
    fun show(@Suppress("UNUSED_PARAMETER") types: Int) = Unit

    companion object {
        const val BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE = 2
        const val BEHAVIOR_DEFAULT = 1
    }
}

object WindowInsetsCompat {
    object Type {
        fun systemBars(): Int = 7
        fun statusBars(): Int = 1
        fun navigationBars(): Int = 2
    }
}
