// android.os, android.widget, android.view and android.nfc stand-ins (OrcaHandy on iOS).
package android.os

object Build {
    const val MODEL = "iPhone"
    const val MANUFACTURER = "Apple"
    const val BRAND = "Apple"
    const val DEVICE = "iphone"
    val SUPPORTED_ABIS: Array<String> = arrayOf("x86_64")

    object VERSION {
        /** Below every Android check (Material You, notification permission, …): none of them apply on iOS. */
        const val SDK_INT = 0
        const val RELEASE = "iOS"
        const val SECURITY_PATCH = "-"
    }

    object VERSION_CODES {
        const val O = 26
        const val P = 28
        const val Q = 29
        const val R = 30
        const val S = 31
        const val TIRAMISU = 33
        const val UPSIDE_DOWN_CAKE = 34
        const val VANILLA_ICE_CREAM = 35
    }
}

object SystemClock {
    fun uptimeMillis(): Long = dev.skye.orcahandy.core.monotonicNanos() / 1_000_000
    fun elapsedRealtime(): Long = dev.skye.orcahandy.core.monotonicNanos() / 1_000_000
}
