package dev.skye.orcahandy.app

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import dev.skye.orcahandy.core.ConnectionState
import dev.skye.orcahandy.core.PrinterCommand
import dev.skye.orcahandy.core.PrinterId
import dev.skye.orcahandy.core.PrinterRepositoryState
import dev.skye.orcahandy.core.PrinterState
import dev.skye.orcahandy.core.log.OrcaLog
import dev.skye.orcahandy.core.log.logFailure
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Issue #27: quick settings tiles. Each follows the printer it is about while the panel is open; the
 * app's printer connections start with its process, so the tiles work with the app closed too.
 */
/** The chamber light of the first printer that reports one: on, off, or greyed out while it can't take it. */
class LightTileService : TileService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val main = Handler(Looper.getMainLooper())
    private var subscription: AutoCloseable? = null
    private var target: Pair<PrinterId, String>? = null
    private var lightOn: Boolean? = null

    /** What a tap asked for, kept over the reports that come before the printer has done it. */
    private var requested: Boolean? = null
    private var requestedUntil = 0L

    private val container: AppContainer get() = (application as OrcaHandyApplication).container

    override fun onStartListening() {
        super.onStartListening()
        subscription?.close()
        subscription = container.repository.observe { state -> main.post { show(state) } }
        show(container.repository.snapshot())
    }

    override fun onStopListening() {
        subscription?.close()
        subscription = null
        super.onStopListening()
    }

    private fun show(state: PrinterRepositoryState) {
        val tile = qsTile ?: return
        val own = container.ownPrinterIds(state)
        val printer = state.printers.values.filter { it.id.value in own }
            .firstOrNull { state.statuses[it.id]?.lightOn != null } ?: state.printers.values.firstOrNull { it.id.value in own }
        val status = printer?.let { state.statuses[it.id] }
        target = printer?.let { it.id to it.name }
        val reported = status?.lightOn
        val holding = requested != null && android.os.SystemClock.elapsedRealtime() < requestedUntil
        if (!holding || reported == requested) requested = null
        lightOn = requested ?: reported
        // The printer page's rule: a light that hasn't said whether it's on reads as off and can be switched on.
        val usable = status != null && status.controlsAvailable != false && status.connection in SETTABLE
        tile.label = "Printer light"
        tile.state = when {
            !usable -> Tile.STATE_UNAVAILABLE
            lightOn == true -> Tile.STATE_ACTIVE
            else -> Tile.STATE_INACTIVE
        }
        if (Build.VERSION.SDK_INT >= 29) {
            tile.subtitle = when {
                printer == null -> "No printer"
                !usable -> "${printer.name}: not now"
                else -> printer.name
            }
        }
        tile.updateTile()
    }

    override fun onClick() {
        super.onClick()
        val (printerId, _) = target ?: return
        val tile = qsTile ?: return
        if (tile.state == Tile.STATE_UNAVAILABLE) return
        val on = lightOn != true
        // Shown at once; the printer's next report confirms or puts it back.
        tile.state = if (on) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.updateTile()
        lightOn = on
        requested = on
        requestedUntil = android.os.SystemClock.elapsedRealtime() + REQUEST_HOLD_MS
        OrcaLog.i(TAG, "tile: light ${if (on) "on" else "off"} tapped")
        scope.launch {
            runCatching { container.repository.send(PrinterCommand.SetLight(printerId, on)) }
                .logFailure(TAG, "switching the light from the tile")
                .onSuccess { result ->
                    val line = "tile: light ${if (on) "on" else "off"}: ${if (result.accepted) "accepted" else "refused"}: \"${result.message}\""
                    if (result.accepted) OrcaLog.i(TAG, line) else OrcaLog.w(TAG, line)
                }
        }
    }

    override fun onDestroy() {
        subscription?.close()
        scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        super.onDestroy()
    }

    private companion object {
        const val TAG = "OrcaTiles"
        val SETTABLE = setOf(ConnectionState.CONNECTED, ConnectionState.CONNECTING, ConnectionState.RECONNECTING)

        /** Through the cloud a printer's report can take seconds to say the light changed. */
        const val REQUEST_HOLD_MS = 8_000L
    }
}

/** The running print: "Workshop P2S · 42% · 1h20"; a tap opens that printer. */
class ProgressTileService : TileService() {
    private val main = Handler(Looper.getMainLooper())
    private var subscription: AutoCloseable? = null
    private var printerId: String? = null

    private val container: AppContainer get() = (application as OrcaHandyApplication).container

    override fun onStartListening() {
        super.onStartListening()
        subscription?.close()
        subscription = container.repository.observe { state -> main.post { show(state) } }
        show(container.repository.snapshot())
    }

    override fun onStopListening() {
        subscription?.close()
        subscription = null
        super.onStopListening()
    }

    private fun show(state: PrinterRepositoryState) {
        val tile = qsTile ?: return
        val own = container.ownPrinterIds(state)
        val printers = state.printers.values.filter { it.id.value in own }
        val running = printers.firstOrNull { state.statuses[it.id]?.state in RUNNING }
        val printer = running ?: printers.firstOrNull()
        printerId = printer?.id?.value
        val status = printer?.let { state.statuses[it.id] }
        tile.label = running?.let { state.statuses[it.id]?.jobName } ?: "Print"
        tile.state = if (running != null) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        if (Build.VERSION.SDK_INT >= 29) {
            tile.subtitle = when {
                printer == null -> "No printer"
                running == null -> "${printer.name}: ${if (status?.connection == ConnectionState.CONNECTED) "idle" else "offline"}"
                else -> listOfNotNull(
                    printer.name,
                    status?.progressPercent?.let { "$it%" },
                    if (status?.state == PrinterState.PAUSED) "paused" else status?.remainingSeconds?.takeIf { it > 0 }?.let(::shortDuration),
                ).joinToString(" · ")
            }
        }
        tile.updateTile()
    }

    // Before Android 14 the Intent form is the only one; from 14 the PendingIntent one is used.
    @android.annotation.SuppressLint("StartActivityAndCollapseDeprecated")
    override fun onClick() {
        super.onClick()
        OrcaLog.i("OrcaTiles", "tile: progress tapped, opening ${if (printerId != null) "the printer" else "the app"}")
        val open = Intent(this, MainActivity::class.java)
            .apply { printerId?.let { putExtra(EXTRA_PRINTER_ID, it) } }
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(open)
        }
    }

    override fun onDestroy() {
        subscription?.close()
        super.onDestroy()
    }

    private companion object {
        val RUNNING = setOf(PrinterState.PREPARING, PrinterState.PRINTING, PrinterState.PAUSED)
    }
}
