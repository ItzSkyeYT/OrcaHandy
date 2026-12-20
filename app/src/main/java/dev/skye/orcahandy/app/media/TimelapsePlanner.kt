package dev.skye.orcahandy.app.media

import dev.skye.orcahandy.app.TimelapseMode
import dev.skye.orcahandy.core.PrinterState

/**
 * Decides, report by report, when OrcaHandy's own timelapse of one printer
 * takes a picture and when the print is over. No Android in here, so it is
 * tested on the JVM.
 *
 * Pictures are taken only while the printer is actually printing (not while
 * it prepares, and a pause just waits). The first printing report starts a
 * timelapse; finished, failed or idle ends it. Switching the setting off
 * mid-print ends it with the pictures taken so far.
 */
class TimelapsePlanner {
    enum class Decision { WAIT, CAPTURE, FINISH }

    private var running = false
    private var lastLayer: Int? = null
    private var lastCaptureAt = 0L

    fun next(mode: TimelapseMode, intervalSeconds: Int, state: PrinterState, layer: Int?, nowMs: Long): Decision {
        if (mode == TimelapseMode.OFF) return if (running) end() else Decision.WAIT
        if (state in ENDED) return if (running) end() else Decision.WAIT
        if (state != PrinterState.PRINTING) return Decision.WAIT
        if (!running) {
            running = true
            return captured(layer, nowMs)
        }
        val due = when (mode) {
            TimelapseMode.EVERY_LAYER -> layer != null && layer > (lastLayer ?: -1)
            TimelapseMode.EVERY_INTERVAL -> nowMs - lastCaptureAt >= intervalSeconds * 1_000L
            TimelapseMode.OFF -> false
        }
        return if (due) captured(layer, nowMs) else Decision.WAIT
    }

    private fun captured(layer: Int?, nowMs: Long): Decision {
        if (layer != null) lastLayer = layer
        lastCaptureAt = nowMs
        return Decision.CAPTURE
    }

    private fun end(): Decision {
        running = false
        lastLayer = null
        return Decision.FINISH
    }

    private companion object {
        val ENDED = setOf(PrinterState.FINISHED, PrinterState.FAILED, PrinterState.IDLE)
    }
}
