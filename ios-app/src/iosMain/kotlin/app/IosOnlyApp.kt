// iOS versions of small Android-only app pieces the shared screens name: motion alerts (CamAlertService.kt).
package dev.skye.orcahandy.app


/** The Cam's motion alerts run in an Android service; none on iOS. */
object CamAlertService {
    fun summary(): String = "not on iOS"
}

/** Prints noticed with the app closed need Android's battery exemption and alarms; none on iOS (the switch hides). */
object PrintWatchProbe {
    const val available = false
    fun isExempt(context: android.content.Context): Boolean = false
    fun schedule(context: android.content.Context) = Unit
    fun openBatterySettings(context: android.content.Context, exempt: Boolean) = Unit
}
