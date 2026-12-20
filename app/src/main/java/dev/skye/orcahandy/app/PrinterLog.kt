package dev.skye.orcahandy.app

import dev.skye.orcahandy.core.printSteps

import dev.skye.orcahandy.core.PrinterId
import dev.skye.orcahandy.core.PrinterRepositoryState
import dev.skye.orcahandy.core.PrinterStatus
import dev.skye.orcahandy.core.log.LogWords
import dev.skye.orcahandy.core.log.OrcaLog
import dev.skye.orcahandy.core.log.Redact

/**
 * The printers as the app shows them, a line per change: each printer's model and
 * firmware once known, then its state, connection, job and message as the screens and notifications go by them, and
 * the problems the app was told of. The transports log what each printer sends (its errors and HMS codes, with
 * Bambu's words); this says what the app made of it, whichever way the printer is reached.
 * Progress alone is not a change: a 6-hour print would fill the log.
 */
class PrinterLog(private val serialOf: (String) -> String?) {
    private val lastKey = HashMap<PrinterId, String>()
    private val lastSummary = HashMap<PrinterId, String>()
    /** The summary with only connected or not: flips between not-connected states (every two minutes for hours, the
     * phone away) aren't logged, the first of them is. */
    private val lastCoarse = HashMap<PrinterId, String>()
    private val lastFilament = HashMap<PrinterId, String>()
    /** The printer's step at a print's start ("Auto bed leveling", "Changing filament"…) and its plan, as last logged. */
    private val lastStage = HashMap<PrinterId, String>()
    private var lastProblem: String? = null

    @Synchronized
    fun observe(state: PrinterRepositoryState) {
        try {
            for ((id, printer) in state.printers) {
                val summary = "${printer.model ?: "model ?"}, firmware ${printer.firmware ?: "?"}, ${printer.connection.name}"
                val connected = printer.connection == dev.skye.orcahandy.core.ConnectionState.CONNECTED
                val coarse = "${printer.model ?: "model ?"}, firmware ${printer.firmware ?: "?"}, ${if (connected) "connected" else "not connected"}"
                if (lastSummary.put(id, summary) != summary && lastCoarse.put(id, coarse) != coarse) {
                    OrcaLog.i(LogWords.PRINTER, "${printer.name.trim()} ${Redact.serial(serialOf(id.value))}: $summary")
                }
            }
            for ((id, status) in state.statuses) {
                val name = state.printers[id]?.name?.trim() ?: "printer ${Redact.serial(serialOf(id.value))}"
                val key = keyOf(status)
                if (lastKey.put(id, key) != key) OrcaLog.i(LogWords.PRINTER, "$name: now ${LogWords.status(status)}")
                // The AMS when its spools change (not for what is loaded, which a multicolour print changes hundreds of
                // times, nor its humidity or what is left).
                val filament = status.filament?.let { f ->
                    LogWords.filament(
                        f.copy(
                            units = f.units.map { u ->
                                u.copy(humidityPercent = null, humidityLevel = null, temperatureCelsius = null, dryingMinutesLeft = null, slots = u.slots.map { it.copy(remainPercent = null) })
                            },
                            external = f.external.map { it.copy(remainPercent = null) },
                            loaded = null,
                            change = null,
                        ),
                    )
                }
                if (filament != null && lastFilament.put(id, filament) != filament) OrcaLog.i(LogWords.PRINTER, "$name: AMS now ${LogWords.filament(status.filament)}")
                // Its steps while getting ready (what the printer's page lists), so a start can be followed afterwards.
                val steps = status.printSteps()
                val stage = steps.firstOrNull { it.state == dev.skye.orcahandy.core.PrintStep.State.NOW }?.let { now ->
                    "step \"${now.name}\" (${steps.indexOf(now) + 1} of ${steps.size}: ${steps.joinToString(", ") { it.name }})"
                }.orEmpty()
                if (lastStage.put(id, stage) != stage && stage.isNotEmpty()) OrcaLog.i(LogWords.PRINTER, "$name: $stage")
            }
            for (gone in lastKey.keys - state.statuses.keys) lastKey.remove(gone)
            for (gone in lastStage.keys - state.statuses.keys) lastStage.remove(gone)
            val problem = state.lastError?.let { "${it.code}: ${it.message}" + (it.printerId?.let { p -> " (printer ${state.printers[p]?.name?.trim() ?: Redact.serial(serialOf(p.value))})" } ?: "") }
            if (problem != lastProblem) {
                lastProblem = problem
                if (problem != null) OrcaLog.w(LogWords.PRINTER, "problem shown: $problem") else OrcaLog.i(LogWords.PRINTER, "problem cleared")
            }
        } catch (failure: Exception) {
            OrcaLog.failed(LogWords.PRINTER, "logging the printers' changes", failure)
        }
    }

    /** What makes a change worth a line: everything [LogWords.status] says but the progress and the layer. */
    private fun keyOf(status: PrinterStatus): String =
        listOf(status.state, status.connection, status.viaCloud, status.jobName, status.message, status.controlsAvailable, status.firmwareUpdate)
            .joinToString("|")
}
