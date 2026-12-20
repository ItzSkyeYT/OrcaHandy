// iOS version of CamTimelapseJobs.kt (timelapses an OrcaHandy Cam makes and sends home): none on iOS.
package dev.skye.orcahandy.app.media

import android.content.Context

class CamTimelapseJobs(@Suppress("UNUSED_PARAMETER") context: Context) {
    fun runningCount(): Int = 0
    fun waiting(): List<String> = emptyList()
}
