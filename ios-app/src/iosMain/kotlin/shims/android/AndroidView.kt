// android.view stand-ins: the fullscreen camera asks its dialog's window to hide the system bars; iOS has none
// to hide from a dialog, so these do nothing. (OrcaHandy on iOS.)
package android.view

class View {
    val parent: Any? get() = null
    var keepScreenOn: Boolean = false
}

class Window
