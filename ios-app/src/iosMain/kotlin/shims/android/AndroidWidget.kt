// android.widget.Toast on iOS: the message goes to the app's snackbar (IosApp shows UiMessages).
package android.widget

import android.content.Context

class Toast private constructor(private val text: CharSequence) {
    fun show() {
        dev.skye.orcahandy.ios.UiMessages.post(text.toString())
    }

    companion object {
        const val LENGTH_SHORT = 0
        const val LENGTH_LONG = 1
        fun makeText(@Suppress("UNUSED_PARAMETER") context: Context?, text: CharSequence, @Suppress("UNUSED_PARAMETER") duration: Int): Toast = Toast(text)
    }
}
