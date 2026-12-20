package dev.skye.orcahandy.core

import kotlin.concurrent.Volatile


/**
 * Presents several backends as one [PrinterGateway]: for example the printers
 * on the local network plus the optional demo printers.
 *
 * Each printer belongs to exactly one source, learned from that source's
 * printer list and events; commands go to the owner. A source can be switched
 * off at runtime (the demo printers, say); its printers then disappear from
 * the list and its events are ignored. Call [PrinterRepository.refresh] after
 * switching so screens drop them.
 */
class CompositePrinterGateway(sources: List<PrinterGateway>) : PrinterGateway, AutoCloseable {
    private class Source(val gateway: PrinterGateway) {
        @Volatile
        var enabled: Boolean = true
        var subscription: AutoCloseable? = null
    }

    private val sources = sources.map(::Source)
    private val owners = LockedMap<PrinterId, Source>()
    private val listeners = ListenerList<(GatewayEvent) -> Unit>()

    init {
        require(this.sources.isNotEmpty()) { "at least one source is required" }
        this.sources.forEach { source ->
            source.subscription = source.gateway.observe { event -> accept(source, event) }
        }
    }

    override val backendName: String = this.sources.joinToString("+") { it.gateway.backendName }

    /** Turns a source on or off. Its printers leave the list until it is switched back on. */
    fun setEnabled(gateway: PrinterGateway, enabled: Boolean) {
        val source = sources.firstOrNull { it.gateway === gateway } ?: throw IllegalArgumentException("unknown source")
        source.enabled = enabled
        if (!enabled) owners.removeIf { _, owner -> owner === source }
    }

    fun isEnabled(gateway: PrinterGateway): Boolean = sources.firstOrNull { it.gateway === gateway }?.enabled == true

    override fun authState(): AuthState = AuthState.SIGNED_OUT

    override suspend fun beginLogin(): LoginRequest = unsupported("Sign-in")

    override suspend fun completeLogin(callbackUri: String): AuthState = unsupported("Sign-in")

    override suspend fun signOut() {
        unsupported("Sign-out")
    }

    override suspend fun listPrinters(): List<PrinterSummary> {
        val printers = mutableListOf<PrinterSummary>()
        var firstFailure: GatewayException? = null
        var anySucceeded = false
        for (source in sources.filter { it.enabled }) {
            try {
                source.gateway.listPrinters().forEach { printer ->
                    owners[printer.id] = source
                    printers += printer
                }
                anySucceeded = true
            } catch (failure: GatewayException) {
                if (firstFailure == null) firstFailure = failure
                // One backend being down must not hide the others; say so and carry on.
                emit(GatewayEvent.GatewayError(failure.code, failure.message.orEmpty()))
            }
        }
        if (!anySucceeded) firstFailure?.let { throw it }
        return printers
    }

    override suspend fun listFiles(printerId: PrinterId): List<JobFile> =
        owner(printerId)?.listFiles(printerId) ?: throw GatewayException(UNKNOWN_PRINTER_CODE, UNKNOWN_PRINTER)

    override fun observe(listener: (GatewayEvent) -> Unit): AutoCloseable {
        listeners += listener
        return AutoCloseable { listeners -= listener }
    }

    override suspend fun send(command: PrinterCommand): CommandResult =
        owner(command.printerId)?.send(command) ?: CommandResult(accepted = false, message = UNKNOWN_PRINTER)

    override suspend fun submitPrint(request: PrintRequest): CommandResult =
        owner(request.printerId)?.submitPrint(request) ?: CommandResult(accepted = false, message = UNKNOWN_PRINTER)

    override suspend fun openCamera(printerId: PrinterId): CameraSession =
        owner(printerId)?.openCamera(printerId) ?: throw GatewayException(UNKNOWN_PRINTER_CODE, UNKNOWN_PRINTER)

    override fun close() {
        sources.forEach { it.subscription?.close() }
        listeners.clear()
    }

    private fun owner(printerId: PrinterId): PrinterGateway? = owners[printerId]?.takeIf { it.enabled }?.gateway

    private fun accept(source: Source, event: GatewayEvent) {
        if (!source.enabled) return
        when (event) {
            is GatewayEvent.PrinterChanged -> owners[event.printer.id] = source
            is GatewayEvent.StatusChanged -> owners.putIfAbsent(event.status.printerId, source)
            else -> Unit
        }
        emit(event)
    }

    private fun emit(event: GatewayEvent) {
        listeners.forEach { it(event) }
    }

    private fun unsupported(what: String): Nothing =
        throw GatewayException(BridgePrinterGateway.UNSUPPORTED_CODE, "$what is not available yet.")

    companion object {
        const val UNKNOWN_PRINTER_CODE = "unknown_printer"
        private const val UNKNOWN_PRINTER = "That printer is not connected to this app."
    }
}
