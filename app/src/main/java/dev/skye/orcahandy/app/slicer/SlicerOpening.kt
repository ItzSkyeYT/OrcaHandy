package dev.skye.orcahandy.app.slicer

import android.os.SystemClock
import android.util.Log

/** How long the Slicer tab takes from the tap to each thing showing, for the log: `adb logcat -s OrcaSlicer3D`. */
object SlicerOpening {
    @Volatile private var tappedAt = 0L

    fun tapped() { tappedAt = SystemClock.elapsedRealtime() }

    fun shown(what: String) {
        val after = SystemClock.elapsedRealtime() - tappedAt
        if (tappedAt != 0L && after < 10_000) Log.i("OrcaSlicer3D", "opening the tab: $what after $after ms")
    }
}
