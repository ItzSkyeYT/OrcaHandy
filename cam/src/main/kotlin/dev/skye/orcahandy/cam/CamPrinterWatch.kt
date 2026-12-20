package dev.skye.orcahandy.cam

import android.content.Context
import android.util.Log
import dev.skye.orcahandy.camcore.CamTimelapse
import dev.skye.orcahandy.camcore.CamPrintFollower
import dev.skye.orcahandy.camcore.CamTimelapseIds
import dev.skye.orcahandy.core.BridgePrinterGateway
import dev.skye.orcahandy.core.GatewayEvent
import dev.skye.orcahandy.core.PrinterState
import dev.skye.orcahandy.core.PrinterStatus
import dev.skye.orcahandy.core.lan.BambuLanTransport
import dev.skye.orcahandy.core.lan.LanPrinterConfig
import java.io.Closeable
import java.util.concurrent.Executors

/**
 * The Cam watches the printer it films by itself (timelapses missed their start whenever the main phone's
 * OrcaHandy was closed or away): read-only status over the home network, the same code OrcaHandy uses, and a picture
 * at the print's start and each new layer, into the timelapse both sides name alike ([CamTimelapseIds.forPrint]).
 * When the print ends the video is made here; OrcaHandy fetches it as before.
 *
 * The printer's address and access code come from OrcaHandy (`/printer/watch`, password only) and are kept in this
 * app's own storage (before, they were held only during a viewing).
 */
internal class CamPrinterWatch(
    context: Context,
    private val timelapse: CamTimelapse,
    /** A timelapse picture is about to be taken at [layer] (the moments around it are traced). */
    private val onPicture: (layer: Int?) -> Unit = {},
) : Closeable {
    private val prefs = context.applicationContext.getSharedPreferences("printer_watch", Context.MODE_PRIVATE)
    /** Statuses and pictures, one at a time, in order. */
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "cam-printer-watch").apply { isDaemon = true } }
    @Volatile private var gateway: BridgePrinterGateway? = null
    @Volatile private var subscription: AutoCloseable? = null
    private val follower = CamPrintFollower()
    /** A print whose timelapse waits for the last one's video to be made (logged once). */
    private var waiting: String? = null
    /** The print under way is filmed by the printer too (its timelapse on): its video joins the Cam's (19 Dec). */
    private var printerFilms = false

    /** Keeps the printer to watch and watches it from now on. */
    fun keep(host: String, serial: String, code: String, sha: String?, name: String): Boolean {
        val kept = prefs.edit()
            .putString(HOST, host).putString(SERIAL, serial).putString(CODE, code).putString(SHA, sha).putString(NAME, name)
            .commit()
        if (kept) start()
        Log.i(TAG, "a printer to watch: ${if (kept) "kept" else "not kept"}")
        return kept
    }

    /** Watches the kept printer, if there's one. */
    fun start() {
        val cfg = config() ?: return
        stopWatching()
        val g = BridgePrinterGateway(BambuLanTransport(listOf(cfg)))
        subscription = g.observe { event -> if (event is GatewayEvent.StatusChanged) worker.execute { onStatus(event.status, cfg.serial) } }
        runCatching { g.start() }.onFailure { Log.w(TAG, "watching the printer didn't start: ${it.javaClass.simpleName}") }
        gateway = g
        Log.i(TAG, "watching the printer on the home network")
    }

    /** The printer it watches, as OrcaHandy handed it over (its own timelapse is copied from it, 19 Dec); null: none yet. */
    fun printerConfig(): LanPrinterConfig? = config()

    private fun config(): LanPrinterConfig? {
        val host = prefs.getString(HOST, null) ?: return null
        val serial = prefs.getString(SERIAL, null) ?: return null
        val code = prefs.getString(CODE, null) ?: return null
        return LanPrinterConfig("cam-watch", prefs.getString(NAME, null) ?: "Printer", host, serial, code, prefs.getString(SHA, null))
    }

    private fun onStatus(s: PrinterStatus, serial: String) {
        when (s.state) {
            PrinterState.PRINTING -> {
                if (s.printerTimelapse == true) printerFilms = true
                val key = CamTimelapseIds.forPrint(serial, s.jobStartedAtEpochMs)
                val going = follower.printing(
                    key, s.jobName, s.layer, s.progressPercent, startKnown = s.jobStartedAtEpochMs != null,
                    // A folder an earlier print left under the same id is put aside first, or a finished or failed one
                    // would refuse this print's pictures. Not ready (that video still being made): the next report tries.
                    begin = { newPrint ->
                        runCatching { timelapse.begin(key, s.jobName, newPrint, s.progressPercent) }.getOrDefault(false).also { ok ->
                            if (ok) Log.i(TAG, "a print is running: its timelapse is taken here${if (newPrint) " (a new print under the same id)" else ""}")
                        }
                    },
                    rename = { name -> runCatching { timelapse.rename(key, name) } },
                    picture = {
                        runCatching { onPicture(s.layer) }
                        runCatching { timelapse.progress(key, s.progressPercent) }
                        runCatching { timelapse.frames(key) }.onFailure { Log.w(TAG, "a timelapse picture failed: ${it.javaClass.simpleName}") }
                    },
                )
                if (!going && waiting != key) Log.i(TAG, "a print is running: its timelapse waits for the last one's video")
                waiting = if (going) null else key
            }
            PrinterState.FINISHED, PrinterState.FAILED, PrinterState.IDLE -> follower.over()?.let { key ->
                Log.i(TAG, "the print is over: its video is made here" + if (printerFilms) ", the printer's own copied with it" else "")
                if (printerFilms) runCatching { timelapse.expectPrinterVideo(key) }
                printerFilms = false
                runCatching { timelapse.finish(key) }
            }
            else -> Unit
        }
    }


    private fun stopWatching() {
        runCatching { subscription?.close() }
        runCatching { gateway?.close() }
        subscription = null
        gateway = null
    }

    override fun close() {
        stopWatching()
        worker.shutdownNow()
    }

    private companion object {
        const val TAG = "CamPrinterWatch"
        const val HOST = "host"
        const val SERIAL = "serial"
        const val CODE = "code"
        const val SHA = "sha"
        const val NAME = "name"
    }
}
