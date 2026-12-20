package dev.skye.orcahandy.core


/**
 * The only networking dependency of the app/domain layer.
 *
 * Implementations may be fake, a temporary companion bridge, or a native
 * OpenBambooNetworking adapter. Transport details must not leak through this
 * interface.
 */
interface PrinterGateway {
    val backendName: String

    fun authState(): AuthState

    suspend fun beginLogin(): LoginRequest

    suspend fun completeLogin(callbackUri: String): AuthState

    suspend fun signOut()

    suspend fun listPrinters(): List<PrinterSummary>

    /** Print files stored on [printerId] (read-only). */
    suspend fun listFiles(printerId: PrinterId): List<JobFile>

    fun observe(listener: (GatewayEvent) -> Unit): AutoCloseable

    suspend fun send(command: PrinterCommand): CommandResult

    suspend fun submitPrint(request: PrintRequest): CommandResult

    suspend fun openCamera(printerId: PrinterId): CameraSession
}
