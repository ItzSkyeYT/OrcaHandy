@file:OptIn(kotlin.uuid.ExperimentalUuidApi::class)

package dev.skye.orcahandy.core

import kotlin.uuid.Uuid


/**
 * Small deterministic backend for screen development and domain tests.
 * It deliberately does not pretend to implement Bambu networking.
 */
class FakePrinterGateway : PrinterGateway {
    override val backendName: String = "fake"

    private val listeners = ListenerList<(GatewayEvent) -> Unit>()
    private var auth = AuthState.SIGNED_IN
    private val printers = listOf(
        PrinterSummary(
            id = PrinterId("fake-printer-1"),
            name = "Demo Printer",
            model = "Demo",
            connection = ConnectionState.CONNECTED,
            state = PrinterState.IDLE,
        ),
    )

    override fun authState(): AuthState = auth

    override suspend fun beginLogin(): LoginRequest = LoginRequest(
        authorizationUri = "orcamobile://fake-login",
        callbackScheme = "orcamobile",
    )

    override suspend fun completeLogin(callbackUri: String): AuthState {
        auth = if (callbackUri.startsWith("orcamobile://")) {
            AuthState.SIGNED_IN
        } else {
            AuthState.ERROR
        }
        emit(GatewayEvent.AuthChanged(auth))
        return auth
    }

    override suspend fun signOut() {
        auth = AuthState.SIGNED_OUT
        emit(GatewayEvent.AuthChanged(auth))
    }

    override suspend fun listPrinters(): List<PrinterSummary> = printers

    override suspend fun listFiles(printerId: PrinterId): List<JobFile> = listOf(
        JobFile(id = "fake-file-1", name = "Demo part.3mf", sizeBytes = 1_024, source = JobSource.PRINTER_STORAGE),
    )

    override fun observe(listener: (GatewayEvent) -> Unit): AutoCloseable {
        listeners += listener
        return AutoCloseable { listeners -= listener }
    }

    override suspend fun send(command: PrinterCommand): CommandResult {
        val problem = command.validationProblem()
        val result = CommandResult(
            accepted = problem == null,
            operationId = Uuid.random().toString(),
            message = problem ?: "Fake gateway accepted ${command::class.simpleName}",
            confirmed = problem == null,
        )
        emit(GatewayEvent.CommandFinished(result))
        return result
    }

    override suspend fun submitPrint(request: PrintRequest): CommandResult {
        val problem = request.cloudConsentProblem()
        val result = CommandResult(
            accepted = problem == null,
            operationId = Uuid.random().toString(),
            message = problem ?: "Fake gateway accepted print request",
        )
        emit(GatewayEvent.CommandFinished(result))
        return result
    }

    override suspend fun openCamera(printerId: PrinterId): CameraSession = CameraSession(
        printerId = printerId,
        streamDescriptor = "fake://camera/$printerId",
        close = {},
    )

    fun emitStatus(status: PrinterStatus) {
        emit(GatewayEvent.StatusChanged(status))
    }

    /** Test-only event seam for simulating backend connection transitions. */
    fun emitEvent(event: GatewayEvent) {
        emit(event)
    }

    private fun emit(event: GatewayEvent) {
        listeners.forEach { listener -> listener(event) }
    }
}
