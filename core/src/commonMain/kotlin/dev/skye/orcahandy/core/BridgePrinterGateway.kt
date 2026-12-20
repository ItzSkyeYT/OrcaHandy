@file:OptIn(kotlin.uuid.ExperimentalUuidApi::class, kotlin.concurrent.atomics.ExperimentalAtomicApi::class)

package dev.skye.orcahandy.core

import kotlin.uuid.Uuid
import kotlin.concurrent.Volatile
import kotlin.concurrent.atomics.AtomicBoolean
import dev.skye.orcahandy.core.log.LogWords
import dev.skye.orcahandy.core.log.OrcaLog
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/**
 * [PrinterGateway] that speaks gateway protocol v1 over a [BridgeTransport].
 *
 * This is the app-side half of every real backend: the transport may later be
 * the JNI wrapper around the open-bamboo-networking adapter or the temporary
 * companion bridge, and this class does not change. It
 *
 * - encodes typed requests only (no raw MQTT, G-code, or passthrough);
 * - checks command bounds and cloud-upload consent before anything is sent;
 * - correlates responses by `request_id`, with a timeout so nothing hangs;
 * - turns malformed adapter output into [GatewayEvent.GatewayError];
 * - marks known printers DISCONNECTED when the transport dies.
 *
 * Login and camera are not part of bridge v1 and fail with
 * [UNSUPPORTED_CODE] rather than pretending to work.
 */
class BridgePrinterGateway(
    private val transport: BridgeTransport,
    private val requestTimeoutMs: Long = DEFAULT_REQUEST_TIMEOUT_MS,
    private val requestIds: () -> String = { Uuid.random().toString() },
) : PrinterGateway, AutoCloseable {
    override val backendName: String = "bridge-v1"

    private val listeners = ListenerList<(GatewayEvent) -> Unit>()
    private val pending = LockedMap<String, PendingRequest>()
    private val knownPrinters = LockedMap<PrinterId, PrinterSummary>()
    private val knownStatuses = LockedMap<PrinterId, PrinterStatus>()
    private val started = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)

    @Volatile
    private var auth = AuthState.SIGNED_OUT

    private class PendingRequest(val type: String, val response: CompletableDeferred<GatewayEnvelope>)

    private val transportListener = object : BridgeTransport.Listener {
        override fun onMessage(messageUtf8: ByteArray) = accept(messageUtf8)

        override fun onClosed(reason: String) = transportClosed(reason)
    }

    /** Starts the transport. Safe to call more than once. */
    fun start() {
        check(!closed.load()) { "gateway is closed" }
        if (started.compareAndSet(false, true)) transport.start(transportListener)
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        if (started.load()) transport.stop()
        failPending(GatewayException(TRANSPORT_CLOSED_CODE, "The printer gateway was closed."))
    }

    override fun authState(): AuthState = auth

    override suspend fun beginLogin(): LoginRequest = unsupported("Sign-in")

    override suspend fun completeLogin(callbackUri: String): AuthState = unsupported("Sign-in")

    override suspend fun signOut() {
        unsupported("Sign-out")
    }

    override suspend fun openCamera(printerId: PrinterId): CameraSession = unsupported("The camera")

    override fun observe(listener: (GatewayEvent) -> Unit): AutoCloseable {
        listeners += listener
        return AutoCloseable { listeners -= listener }
    }

    override suspend fun listPrinters(): List<PrinterSummary> =
        query("list_printers", GatewayRequestEncoder::listPrinters, GatewayEnvelopeDecoder::printersFrom)
            .also { printers -> printers.forEach { knownPrinters[it.id] = it } }

    override suspend fun listFiles(printerId: PrinterId): List<JobFile> =
        query("list_files", { GatewayRequestEncoder.listFiles(it, printerId) }, GatewayEnvelopeDecoder::filesFrom)

    /** Runs a read-only request; failures throw [GatewayException] with a user-facing message. */
    private suspend fun <T> query(type: String, encode: (String) -> String, decode: (GatewayEnvelope) -> T): T {
        val outcome = request(type, requestIds(), encode)
        if (outcome is Outcome.Failed) throw GatewayException(REQUEST_FAILED_CODE, outcome.message)
        val envelope = (outcome as Outcome.Replied).envelope
        return try {
            GatewayEnvelopeDecoder.refusalFrom(envelope)?.let { throw GatewayException(REQUEST_REFUSED_CODE, it) }
            decode(envelope)
        } catch (error: GatewayProtocolException) {
            emit(GatewayEnvelopeDecoder.protocolError(error.message.orEmpty()))
            throw GatewayException(REQUEST_FAILED_CODE, INVALID_REPLY)
        }
    }

    override suspend fun send(command: PrinterCommand): CommandResult {
        command.validationProblem()?.let { return CommandResult(accepted = false, message = it) }
        return commandRequest(GatewayRequestEncoder.commandType(command)) { GatewayRequestEncoder.command(it, command) }
    }

    override suspend fun submitPrint(request: PrintRequest): CommandResult {
        request.cloudConsentProblem()?.let {
            OrcaLog.w(LogWords.PRINT, "$backendName ($transportName): start refused before sending: $it")
            return CommandResult(accepted = false, message = it)
        }
        if (request.file.source == JobSource.PHONE) {
            // v1 references files by id; it cannot carry file contents from the phone yet.
            OrcaLog.w(LogWords.PRINT, "$backendName ($transportName): start refused: a file on the phone can't go this way")
            return CommandResult(accepted = false, message = "Sending files from this phone is not supported yet.")
        }
        val began = monotonicNanos()
        return commandRequest("submit_print") { id ->
            GatewayRequestEncoder.submitPrint(id, request).also { envelope ->
                // The request as the transport gets it, ams_mapping and ams_mapping2 exactly.
                OrcaLog.i(LogWords.PRINT, "$backendName ($transportName): submit_print as sent: $envelope")
            }
        }.also { result ->
            OrcaLog.i(
                LogWords.PRINT,
                "$backendName ($transportName): submit_print answered after ${(monotonicNanos() - began) / 1_000_000} ms: " +
                    "accepted=${result.accepted}, confirmed=${result.confirmed}, message \"${result.message ?: ""}\"",
            )
        }
    }

    /** Which transport this gateway speaks through, for log lines: "BambuLanTransport", "CloudTransport". */
    private val transportName: String get() = transport::class.simpleName ?: "transport"

    private suspend fun commandRequest(type: String, encode: (String) -> String): CommandResult {
        val requestId = requestIds()
        return when (val outcome = request(type, requestId, encode)) {
            is Outcome.Failed -> CommandResult(accepted = false, operationId = requestId, message = outcome.message)
            is Outcome.Replied -> try {
                GatewayEnvelopeDecoder.commandResultFrom(outcome.envelope)
            } catch (error: GatewayProtocolException) {
                emit(GatewayEnvelopeDecoder.protocolError(error.message.orEmpty()))
                CommandResult(accepted = false, operationId = requestId, message = INVALID_REPLY)
            }
        }
    }

    private sealed interface Outcome {
        class Replied(val envelope: GatewayEnvelope) : Outcome
        class Failed(val message: String) : Outcome
    }

    private suspend fun request(type: String, requestId: String, encode: (String) -> String): Outcome {
        if (closed.load()) return Outcome.Failed("The printer gateway is closed.")
        val response = CompletableDeferred<GatewayEnvelope>()
        pending[requestId] = PendingRequest(type, response)
        try {
            when (val sent = transport.send(encode(requestId).encodeToByteArray())) {
                BridgeSendResult.QUEUED -> Unit
                BridgeSendResult.NOT_STARTED, BridgeSendResult.NOT_IMPLEMENTED, BridgeSendResult.FAILED -> {
                    OrcaLog.w(LogWords.PRINTER, "$transportName: $type not sent ($sent)")
                    return Outcome.Failed(
                        when (sent) {
                            BridgeSendResult.NOT_STARTED -> "The printer gateway is not running."
                            BridgeSendResult.NOT_IMPLEMENTED -> "This printer backend is not implemented yet."
                            else -> "The printer gateway could not send the request."
                        },
                    )
                }
            }
            // The file list waits its turn behind whatever else is being read from the printer's storage.
            val timeoutMs = if (type == "list_files") requestTimeoutMs * 4 else requestTimeoutMs
            val envelope = withTimeoutOrNull(timeoutMs) { response.await() }
                ?: run {
                    OrcaLog.w(if (type == "submit_print") LogWords.PRINT else LogWords.PRINTER, "$transportName: $type got no answer in $timeoutMs ms")
                    return Outcome.Failed("The printer didn't answer in time.")
                }
            return Outcome.Replied(envelope)
        } catch (error: GatewayException) {
            OrcaLog.w(if (type == "submit_print") LogWords.PRINT else LogWords.PRINTER, "$transportName: $type failed: ${error.message}")
            return Outcome.Failed(error.message.orEmpty())
        } finally {
            pending.remove(requestId)
        }
    }

    private fun accept(messageUtf8: ByteArray) {
        val envelope = try {
            GatewayEnvelopeDecoder.parseEnvelope(GatewayEnvelopeDecoder.utf8(messageUtf8))
        } catch (error: GatewayProtocolException) {
            OrcaLog.w(LogWords.PRINTER, "$transportName: a message that isn't valid gateway JSON (${messageUtf8.size} bytes): ${error.message}")
            emit(GatewayEnvelopeDecoder.protocolError(error.message.orEmpty()))
            return
        }
        when (envelope.kind) {
            EnvelopeKind.EVENT -> acceptEvent(envelope)
            EnvelopeKind.RESPONSE -> acceptResponse(envelope)
            EnvelopeKind.REQUEST -> emit(GatewayEnvelopeDecoder.protocolError("adapters must not send requests"))
        }
    }

    private fun acceptEvent(envelope: GatewayEnvelope) {
        val event = try {
            GatewayEnvelopeDecoder.eventFrom(envelope)
        } catch (error: GatewayProtocolException) {
            OrcaLog.w(LogWords.PRINTER, "$transportName: an event ${envelope.type} that couldn't be read: ${error.message}")
            GatewayEnvelopeDecoder.protocolError(error.message.orEmpty())
        }
        when (event) {
            is GatewayEvent.AuthChanged -> if (event.state != auth) OrcaLog.i(LogWords.PRINTER, "$transportName: sign-in state ${auth.name} -> ${event.state.name}")
            is GatewayEvent.GatewayError -> OrcaLog.w(LogWords.PRINTER, "$transportName: problem ${event.code}: ${event.message}")
            else -> Unit
        }
        when (event) {
            is GatewayEvent.AuthChanged -> auth = event.state
            is GatewayEvent.PrinterChanged -> knownPrinters[event.printer.id] = event.printer
            is GatewayEvent.StatusChanged -> knownStatuses[event.status.printerId] = event.status
            else -> Unit
        }
        emit(event)
    }

    private fun acceptResponse(envelope: GatewayEnvelope) {
        val requestId = envelope.requestId
        if (requestId == null) {
            emit(GatewayEnvelopeDecoder.protocolError("response without request_id"))
            return
        }
        // No pending entry means the request already timed out or was
        // cancelled; a late reply is expected occasionally and is dropped.
        val request = pending[requestId] ?: return
        if (envelope.type != request.type) {
            emit(GatewayEnvelopeDecoder.protocolError("response type does not match its request"))
            request.response.completeExceptionally(GatewayException(REQUEST_FAILED_CODE, INVALID_REPLY))
            return
        }
        request.response.complete(envelope)
    }

    private fun transportClosed(reason: String) {
        OrcaLog.w(LogWords.PRINTER, "$transportName: closed ($reason); ${knownPrinters.size} printer(s) now shown disconnected")
        failPending(GatewayException(TRANSPORT_CLOSED_CODE, "Lost the connection to the printer gateway."))
        emit(GatewayEvent.GatewayError(TRANSPORT_CLOSED_CODE, "Printer gateway stopped: $reason"))
        // The transport is the only thing that knew these printers were
        // reachable. Say so explicitly rather than leaving stale CONNECTED
        // state on screen. Observation times are kept, not invented.
        knownPrinters.replaceAll { _, printer -> printer.copy(connection = ConnectionState.DISCONNECTED) }
        knownStatuses.replaceAll { _, status -> status.copy(connection = ConnectionState.DISCONNECTED) }
        knownPrinters.values.forEach { emit(GatewayEvent.PrinterChanged(it)) }
        knownStatuses.values.forEach { emit(GatewayEvent.StatusChanged(it)) }
    }

    private fun failPending(error: GatewayException) {
        pending.values.forEach { it.response.completeExceptionally(error) }
    }

    private fun emit(event: GatewayEvent) {
        listeners.forEach { listener -> listener(event) }
    }

    private fun unsupported(what: String): Nothing =
        throw GatewayException(UNSUPPORTED_CODE, "$what is not available through this printer backend yet.")

    companion object {
        const val DEFAULT_REQUEST_TIMEOUT_MS = 10_000L
        const val TRANSPORT_CLOSED_CODE = "bridge_transport_closed"
        const val REQUEST_FAILED_CODE = "bridge_request_failed"
        const val REQUEST_REFUSED_CODE = "bridge_request_refused"
        const val UNSUPPORTED_CODE = "unsupported"
        private const val INVALID_REPLY = "The printer gateway sent an invalid reply."
    }
}
