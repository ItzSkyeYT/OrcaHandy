package dev.skye.orcahandy.cam

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * Debug builds only, and only from adb (its manifest entry asks for the DUMP permission): drives
 * Cam's own timelapse without OrcaHandy, to check the pictures and the video on a real phone.
 *
 *     adb shell am broadcast -n dev.skye.orcahandy.cam/.CamDebugReceiver --es do frame --es job test1
 *
 * `do` is frame, finish, status or delete; the answer is in the log (tag CamDebug). `do motion` logs the
 * motion checks for a minute (tag CamService), to see how much a still scene changes by itself.
 */
class CamDebugReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.getStringExtra("do") ?: "status"
        if (action == "motion") {
            // Logs the motion checks for a minute (tag CamService), as if a phone wanted alerts; sends nothing.
            CamLink.debugMotionUntil = System.currentTimeMillis() + 60_000
            Log.i(TAG, "motion checks logged for 60 s")
            return
        }
        if (action == "camstatus") {
            // What OrcaHandy reads from /control/status, the phone's health included (nothing secret in it).
            val s = CamLink.controls?.status() ?: return run { Log.i(TAG, "camstatus: the camera isn't running") }
            Log.i(TAG, "camstatus: ${s.width}x${s.height} ${s.fps} fps, viewers ${s.viewers}, battery ${s.battery} % charging ${s.charging} falling ${s.falling}, thermal ${s.thermal}, quality ${s.quality} % ${s.qualityReason.orEmpty()}")
            return
        }
        val store = CamLink.timelapse ?: return run { Log.i(TAG, "no timelapse: the camera isn't running") }
        val job = intent.getStringExtra("job") ?: "debug"
        val pending = goAsync()
        Thread {
            try {
                val started = System.currentTimeMillis()
                val result = when (action) {
                    "frame" -> store.frame(job)
                    "finish" -> store.finish(job)
                    "delete" -> store.delete(job)
                    else -> store.status()
                }
                Log.i(TAG, "$action $job: $result (${System.currentTimeMillis() - started} ms)")
            } finally {
                pending.finish()
            }
        }.start()
    }

    private companion object {
        const val TAG = "CamDebug"
    }
}
