package dev.skye.orcahandy.core

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized


/**
 * Domain-facing state holder above PrinterGateway.
 *
 * The repository normalizes gateway events into one snapshot that a screen or
 * a future notification service can consume. It does not know MQTT, REST,
 * JNI, or which gateway implementation produced an event.
 */
class PrinterRepository(
    private val gateway: PrinterGateway,
) : AutoCloseable {
    private val listeners = ListenerList<(PrinterRepositoryState) -> Unit>()
    private val lock = SynchronizedObject()
    private var state = PrinterRepositoryState(auth = gateway.authState())

    // Guarded by lock. Each printer_changed event gets the next number, so a refresh can tell
    // which printers changed while its list answer was on the way.
    private var printerEvents = 0L
    private val printerChangedAt = HashMap<PrinterId, Long>()
    private val gatewaySubscription = gateway.observe(::accept)

    val backendName: String
        get() = gateway.backendName

    fun snapshot(): PrinterRepositoryState = synchronized(lock) { state.copy() }

    fun observe(listener: (PrinterRepositoryState) -> Unit): AutoCloseable {
        listeners += listener
        listener(snapshot())
        return AutoCloseable { listeners -= listener }
    }

    /**
     * Reloads the printer list. A gateway failure is recorded in
     * [PrinterRepositoryState.lastError] and the previous list is kept, so a
     * screen never crashes or empties itself because the backend is down.
     */
    suspend fun refresh() {
        val startedAt = synchronized(lock) { printerEvents }
        val printers = try {
            gateway.listPrinters()
        } catch (error: GatewayException) {
            update { it.copy(lastError = GatewayProblem(error.code, error.message.orEmpty())) }
            return
        }
        val known = printers.map { it.id }.toSet()
        update { old ->
            printerChangedAt.keys.retainAll(known)
            // A printer that left the list (removed, or its backend switched off)
            // takes its live data with it. A printer that changed while the list was
            // on its way keeps that newer event rather than the list's older copy.
            old.copy(
                printers = printers.associate { listed ->
                    val newer = old.printers[listed.id]?.takeIf { (printerChangedAt[listed.id] ?: 0L) > startedAt }
                    listed.id to (newer ?: listed)
                },
                statuses = old.statuses.filterKeys { it in known },
                jobs = old.jobs.filterKeys { it in known },
                files = old.files.filterKeys { it in known },
                fileProblems = old.fileProblems.filterKeys { it in known },
                lastError = old.lastError.takeUnless { problem -> problem?.printerId?.let { it !in known } == true },
            )
        }
    }

    /**
     * Reloads the files stored on [printerId]. A failure is recorded for that
     * printer in [PrinterRepositoryState.fileProblems] (shown in its files
     * section), not as an app-wide error.
     */
    suspend fun refreshFiles(printerId: PrinterId) {
        val files = try {
            gateway.listFiles(printerId)
        } catch (error: GatewayException) {
            // The list from before stays: one try that failed doesn't mean the files are gone.
            update { it.copy(fileProblems = it.fileProblems + (printerId to error.message.orEmpty())) }
            return
        }
        update { it.copy(files = it.files + (printerId to files), fileProblems = it.fileProblems - printerId) }
    }

    /** Clears [PrinterRepositoryState.lastError] once the user has seen it. */
    fun clearError() {
        update { it.copy(lastError = null) }
    }

    suspend fun send(command: PrinterCommand): CommandResult = gateway.send(command)

    suspend fun submitPrint(request: PrintRequest): CommandResult = gateway.submitPrint(request)

    suspend fun openCamera(printerId: PrinterId): CameraSession = gateway.openCamera(printerId)

    override fun close() {
        gatewaySubscription.close()
        listeners.clear()
    }

    private fun accept(event: GatewayEvent) {
        when (event) {
            is GatewayEvent.AuthChanged -> update { it.copy(auth = event.state) }
            is GatewayEvent.PrinterChanged -> update {
                printerChangedAt[event.printer.id] = ++printerEvents
                // A problem with this printer is over once it is connected again.
                val solved = event.printer.connection == ConnectionState.CONNECTED && it.lastError?.printerId == event.printer.id
                it.copy(
                    printers = it.printers + (event.printer.id to event.printer),
                    lastError = it.lastError.takeUnless { solved },
                )
            }
            is GatewayEvent.StatusChanged -> update {
                it.copy(statuses = it.statuses + (event.status.printerId to event.status))
            }
            is GatewayEvent.JobChanged -> update {
                it.copy(jobs = it.jobs + (event.printerId to event.job))
            }
            is GatewayEvent.GatewayError -> update {
                it.copy(lastError = GatewayProblem(event.code, event.message, event.printerId))
            }
            is GatewayEvent.CommandFinished -> Unit
        }
    }

    /** Runs [transform] exactly once, under [lock] (so it may touch the event bookkeeping), then notifies. */
    private fun update(transform: (PrinterRepositoryState) -> PrinterRepositoryState) {
        val next = synchronized(lock) {
            state = transform(state)
            state.copy()
        }
        listeners.forEach { listener -> listener(next) }
    }
}

data class PrinterRepositoryState(
    val auth: AuthState,
    val printers: Map<PrinterId, PrinterSummary> = emptyMap(),
    val statuses: Map<PrinterId, PrinterStatus> = emptyMap(),
    val jobs: Map<PrinterId, JobFile?> = emptyMap(),
    val files: Map<PrinterId, List<JobFile>> = emptyMap(),
    /** Why a printer's files could not be listed, per printer. */
    val fileProblems: Map<PrinterId, String> = emptyMap(),
    val lastError: GatewayProblem? = null,
)

data class GatewayProblem(
    val code: String,
    val message: String,
    /** The printer this is about, if any: the problem goes away when that printer connects or is removed. */
    val printerId: PrinterId? = null,
)
