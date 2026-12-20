@file:OptIn(kotlin.concurrent.atomics.ExperimentalAtomicApi::class)

package dev.skye.orcahandy.core

import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.incrementAndFetch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield

class BridgePrinterGatewayTest {
    /** In-memory stand-in for the JNI or companion transport. */
    private class ScriptedTransport : BridgeTransport {
        private var listener: BridgeTransport.Listener? = null
        val sent = ArrayList<GatewayEnvelope>()
        var sendResult = BridgeSendResult.QUEUED
        var onRequest: ScriptedTransport.(GatewayEnvelope) -> Unit = {}
        var startCalls = 0
        var stopCalls = 0

        override fun start(listener: BridgeTransport.Listener) {
            startCalls += 1
            this.listener = listener
        }

        override fun send(messageUtf8: ByteArray): BridgeSendResult {
            val envelope = GatewayEnvelopeDecoder.parseEnvelope(messageUtf8.decodeToString())
            sent += envelope
            if (sendResult == BridgeSendResult.QUEUED) onRequest(envelope)
            return sendResult
        }

        override fun stop() {
            stopCalls += 1
        }

        fun deliver(message: String) = deliverBytes(message.encodeToByteArray())

        fun deliverBytes(bytes: ByteArray) = checkNotNull(listener).onMessage(bytes)

        fun closeFromEngine(reason: String) = checkNotNull(listener).onClosed(reason)

        fun reply(request: GatewayEnvelope, payload: String) = deliver(
            """{"version":1,"kind":"response","type":"${request.type}","request_id":"${request.requestId}","payload":$payload}""",
        )
    }

    private val printer = PrinterId("opaque-printer-id")
    private val transport = ScriptedTransport()
    private val ids = AtomicInt(0)
    private val events = ArrayList<GatewayEvent>()

    private fun gateway(timeoutMs: Long = 2_000): BridgePrinterGateway =
        BridgePrinterGateway(transport, requestTimeoutMs = timeoutMs, requestIds = { "req-${ids.incrementAndFetch()}" })
            .also {
                it.observe(events::add)
                it.start()
            }

    @Test
    fun startAndCloseDriveTheTransportLifecycle() {
        val gateway = gateway()
        gateway.start()
        assertEquals(1, transport.startCalls, "start is idempotent")

        gateway.close()
        gateway.close()
        assertEquals(1, transport.stopCalls, "close is idempotent")
        assertTrue(gateway.backendName.startsWith("bridge"))
    }

    @Test
    fun listPrintersIsATypedRequestAnsweredByAResponse() = runBlocking {
        transport.onRequest = { request ->
            reply(
                request,
                """{"printers":[{"printer_id":"opaque-printer-id","name":"Workshop","model":"X1C",
                   "connection":"CONNECTED","state":"IDLE"}]}""",
            )
        }
        val gateway = gateway()

        val printers = gateway.listPrinters()

        assertEquals("list_printers", transport.sent.single().type)
        assertEquals("req-1", transport.sent.single().requestId)
        assertEquals(listOf(PrinterSummary(printer, "Workshop", "X1C", ConnectionState.CONNECTED, PrinterState.IDLE)), printers)
    }

    @Test
    fun listFilesDecodesStoredFiles() = runBlocking {
        transport.onRequest = { request ->
            reply(request, """{"files":[{"id":"f1","name":"bracket.3mf","size_bytes":2048,"source":"PRINTER_STORAGE"}]}""")
        }
        val gateway = gateway()

        val files = gateway.listFiles(printer)

        assertEquals(JsonValue.Str("opaque-printer-id"), transport.sent.single().payload.fields["printer_id"])
        assertEquals(listOf(JobFile("f1", "bracket.3mf", 2048, JobSource.PRINTER_STORAGE)), files)
    }

    @Test
    fun queryRefusalsCarryTheAdaptersMessage() = runBlocking {
        transport.onRequest = { request -> reply(request, """{"accepted":false,"message":"Printer is offline."}""") }
        val gateway = gateway()

        try {
            gateway.listFiles(printer)
            fail("expected GatewayException")
        } catch (expected: GatewayException) {
            assertEquals(BridgePrinterGateway.REQUEST_REFUSED_CODE, expected.code)
            assertEquals("Printer is offline.", expected.message)
        }
        assertTrue(events.isEmpty(), "a refusal is not a protocol error")
    }

    @Test
    fun commandsAwaitTheirResponseAndUseTheRequestIdAsOperationId() = runBlocking {
        transport.onRequest = { request -> reply(request, """{"accepted":true,"message":"Queued"}""") }
        val gateway = gateway()

        val result = gateway.send(PrinterCommand.SetNozzleTemperature(printer, 215))

        val request = transport.sent.single()
        assertEquals("set_nozzle_temperature", request.type)
        assertEquals(JsonValue.Num("215"), request.payload.fields["celsius"])
        assertEquals(CommandResult(accepted = true, operationId = "req-1", message = "Queued"), result)
    }

    @Test
    fun onlyAnAcceptedAnswerCanBeConfirmed() = runBlocking {
        val answers = ArrayDeque(
            listOf(
                """{"accepted":true,"message":"Moved","confirmed":true}""",
                """{"accepted":true,"message":"Sent to the printer."}""",
                """{"accepted":false,"message":"No","confirmed":true}""",
            ),
        )
        transport.onRequest = { request -> reply(request, answers.removeFirst()) }
        val gateway = gateway()

        assertTrue(gateway.send(PrinterCommand.Move(printer, Axis.X, 10)).confirmed)
        assertFalse(gateway.send(PrinterCommand.Move(printer, Axis.X, 10)).confirmed)
        assertFalse(gateway.send(PrinterCommand.Move(printer, Axis.X, 10)).confirmed)
        assertEquals(listOf("move", "move", "move"), transport.sent.map { it.type })
    }

    @Test
    fun aFiftyMillimetreMoveNeverReachesTheTransportAsOne() = runBlocking {
        val gateway = gateway()
        assertFalse(gateway.send(PrinterCommand.Move(printer, Axis.Y, 50)).accepted)
        assertFalse(gateway.send(PrinterCommand.Extrude(printer, 1)).accepted)
        assertTrue(transport.sent.isEmpty())
    }

    @Test
    fun outOfRangeTemperaturesNeverReachTheTransport() = runBlocking {
        val gateway = gateway()

        val nozzle = gateway.send(PrinterCommand.SetNozzleTemperature(printer, 400))
        val bed = gateway.send(PrinterCommand.SetBedTemperature(printer, -5))

        assertFalse(nozzle.accepted)
        assertFalse(bed.accepted)
        assertTrue(transport.sent.isEmpty())
    }

    @Test
    fun cloudCapablePrintsNeedExplicitConsentBeforeAnythingIsSent() = runBlocking {
        transport.onRequest = { request -> reply(request, """{"accepted":true}""") }
        val gateway = gateway()
        val file = JobFile(id = "file-1", name = "bracket.3mf", sizeBytes = 2048, source = JobSource.CLOUD_LIBRARY)

        val cloudOnly = gateway.submitPrint(PrintRequest(printer, file, CloudPrintMode.CLOUD_ONLY, confirmUploadToCloud = false))
        val lanFirst = gateway.submitPrint(PrintRequest(printer, file, CloudPrintMode.LAN_FIRST, confirmUploadToCloud = false))
        assertFalse(cloudOnly.accepted)
        assertFalse(lanFirst.accepted)
        assertTrue(transport.sent.isEmpty())

        val lanOnly = gateway.submitPrint(PrintRequest(printer, file, CloudPrintMode.LAN_ONLY, confirmUploadToCloud = false))
        val consented = gateway.submitPrint(PrintRequest(printer, file, CloudPrintMode.CLOUD_ONLY, confirmUploadToCloud = true))
        assertTrue(lanOnly.accepted)
        assertTrue(consented.accepted)
        assertEquals(listOf("submit_print", "submit_print"), transport.sent.map { it.type })
    }

    @Test
    fun aFileAlreadyOnThePrinterNeedsNoCloudConsent() = runBlocking {
        // Android's Start print sends a printer's own file as LAN_FIRST without consent (13 Dec): nothing leaves.
        transport.onRequest = { request -> reply(request, """{"accepted":true}""") }
        val gateway = gateway()
        val file = JobFile(id = "/data/Metadata/cable-clips.3mf", name = "cable-clips.3mf", sizeBytes = 2048, source = JobSource.PRINTER_STORAGE)

        val lanFirst = gateway.submitPrint(PrintRequest(printer, file, CloudPrintMode.LAN_FIRST, confirmUploadToCloud = false))
        val cloudOnly = gateway.submitPrint(PrintRequest(printer, file, CloudPrintMode.CLOUD_ONLY, confirmUploadToCloud = false))

        assertTrue(lanFirst.accepted)
        assertTrue(cloudOnly.accepted)
        assertEquals(listOf("submit_print", "submit_print"), transport.sent.map { it.type })
    }

    @Test
    fun phoneFilesAreRefusedUntilTheProtocolCanTransferThem() = runBlocking {
        val gateway = gateway()
        val file = JobFile(id = "local-1", name = "part.3mf", sizeBytes = 10, source = JobSource.PHONE)

        val result = gateway.submitPrint(PrintRequest(printer, file, CloudPrintMode.LAN_ONLY, confirmUploadToCloud = false))

        assertFalse(result.accepted)
        assertTrue(transport.sent.isEmpty())
    }

    @Test
    fun aSilentAdapterTimesOutInsteadOfHanging() = runBlocking {
        val gateway = gateway(timeoutMs = 50)

        val result = gateway.send(PrinterCommand.Pause(printer))

        assertFalse(result.accepted)
        assertEquals("req-1", result.operationId)
        assertTrue(result.message.orEmpty().contains("in time"))

        // A late reply after the timeout is dropped without surfacing an error.
        transport.reply(transport.sent.single(), """{"accepted":true}""")
        assertTrue(events.none { it is GatewayEvent.GatewayError })
    }

    @Test
    fun transportRefusalsAreReportedImmediately() = runBlocking {
        val gateway = gateway(timeoutMs = 60_000)

        transport.sendResult = BridgeSendResult.NOT_IMPLEMENTED
        val notImplemented = gateway.send(PrinterCommand.Pause(printer))
        transport.sendResult = BridgeSendResult.NOT_STARTED
        val notStarted = gateway.send(PrinterCommand.Pause(printer))

        assertFalse(notImplemented.accepted)
        assertTrue(notImplemented.message.orEmpty().contains("not implemented"))
        assertFalse(notStarted.accepted)
        assertTrue(notStarted.message.orEmpty().contains("not running"))
    }

    @Test
    fun nativeReturnCodesMapToSendResults() {
        assertEquals(BridgeSendResult.QUEUED, BridgeSendResult.fromNativeCode(0))
        assertEquals(BridgeSendResult.NOT_STARTED, BridgeSendResult.fromNativeCode(-1))
        assertEquals(BridgeSendResult.NOT_IMPLEMENTED, BridgeSendResult.fromNativeCode(-2))
        assertEquals(BridgeSendResult.FAILED, BridgeSendResult.fromNativeCode(-99))
    }

    @Test
    fun listPrintersFailureIsATypedExceptionAndTheRepositoryKeepsWhatItHad() = runBlocking {
        transport.onRequest = { request ->
            reply(request, """{"printers":[{"printer_id":"opaque-printer-id","name":"Workshop","model":null,"connection":"CONNECTED","state":"IDLE"}]}""")
        }
        val gateway = gateway()
        val repository = PrinterRepository(gateway)
        repository.refresh()
        assertEquals(setOf(printer), repository.snapshot().printers.keys)

        transport.sendResult = BridgeSendResult.FAILED
        try {
            gateway.listPrinters()
            fail("expected GatewayException")
        } catch (expected: GatewayException) {
            assertEquals(BridgePrinterGateway.REQUEST_FAILED_CODE, expected.code)
        }

        repository.refresh()
        assertEquals(BridgePrinterGateway.REQUEST_FAILED_CODE, repository.snapshot().lastError?.code)
        assertEquals(setOf(printer), repository.snapshot().printers.keys)
        repository.close()
    }

    @Test
    fun inboundEventsReachObserversAndAuthState() {
        val gateway = gateway()
        assertEquals(AuthState.SIGNED_OUT, gateway.authState())

        transport.deliver("""{"version":1,"kind":"event","type":"auth_changed","payload":{"state":"SIGNED_IN"}}""")
        transport.deliver(
            """{"version":1,"kind":"event","type":"status_changed","payload":{"printer_id":"opaque-printer-id",
                "connection":"CONNECTED","state":"PRINTING","progress_percent":10,"observed_at_epoch_ms":5}}""",
        )

        assertEquals(AuthState.SIGNED_IN, gateway.authState())
        assertEquals(GatewayEvent.AuthChanged(AuthState.SIGNED_IN), events[0])
        assertEquals(PrinterState.PRINTING, (events[1] as GatewayEvent.StatusChanged).status.state)
    }

    @Test
    fun malformedOrMisdirectedInboundMessagesBecomeProtocolErrors() {
        gateway()

        transport.deliver("""{"version":1,"kind":"event","type":"status_changed","payload":{"token":"x"}}""")
        transport.deliver("""{"version":1,"kind":"request","type":"pause","request_id":"r","payload":{"printer_id":"p"}}""")
        transport.deliver("""{"version":1,"kind":"response","type":"pause","payload":{"accepted":true}}""")
        transport.deliverBytes(byteArrayOf(0xC3.toByte())) // truncated UTF-8, as JNI could deliver it

        assertEquals(4, events.size)
        assertTrue(events.all {
                it is GatewayEvent.GatewayError && it.code == GatewayEnvelopeDecoder.PROTOCOL_ERROR_CODE
            })
    }

    @Test
    fun aResponseOfTheWrongTypeFailsTheRequest() = runBlocking {
        transport.onRequest = { request ->
            deliver("""{"version":1,"kind":"response","type":"resume","request_id":"${request.requestId}","payload":{"accepted":true}}""")
        }
        val gateway = gateway()

        val result = gateway.send(PrinterCommand.Pause(printer))

        assertFalse(result.accepted)
        assertTrue(events.any { it is GatewayEvent.GatewayError && it.code == GatewayEnvelopeDecoder.PROTOCOL_ERROR_CODE })
    }

    @Test
    fun anInvalidResponsePayloadFailsTheRequest() = runBlocking {
        transport.onRequest = { request -> reply(request, """{"accepted":"yes"}""") }
        val gateway = gateway()

        val result = gateway.send(PrinterCommand.Stop(printer))

        assertFalse(result.accepted)
        assertTrue(events.any { it is GatewayEvent.GatewayError && it.code == GatewayEnvelopeDecoder.PROTOCOL_ERROR_CODE })
    }

    @Test
    fun transportClosureFailsPendingRequestsAndMarksPrintersDisconnected() = runBlocking {
        val gateway = gateway(timeoutMs = 60_000)
        transport.deliver(
            """{"version":1,"kind":"event","type":"printer_changed","payload":{"printer_id":"opaque-printer-id",
                "name":"Workshop","model":"X1C","connection":"CONNECTED","state":"PRINTING"}}""",
        )
        transport.deliver(
            """{"version":1,"kind":"event","type":"status_changed","payload":{"printer_id":"opaque-printer-id",
                "connection":"CONNECTED","state":"PRINTING","observed_at_epoch_ms":5}}""",
        )
        val repository = PrinterRepository(gateway)
        events.clear()

        val pending = async { gateway.send(PrinterCommand.Pause(printer)) }
        yield()
        transport.closeFromEngine("native engine stopped")
        val result = pending.await()

        assertFalse(result.accepted)
        assertTrue(events.any { it is GatewayEvent.GatewayError && it.code == BridgePrinterGateway.TRANSPORT_CLOSED_CODE })
        val snapshot = repository.snapshot()
        assertEquals(ConnectionState.DISCONNECTED, snapshot.printers[printer]?.connection)
        assertEquals(ConnectionState.DISCONNECTED, snapshot.statuses[printer]?.connection)
        assertEquals(5L, snapshot.statuses[printer]?.observedAtEpochMs, "observation time is not invented")
        repository.close()
    }

    @Test
    fun loginAndCameraAreExplicitlyUnsupportedOverBridgeV1() = runBlocking {
        val gateway = gateway()

        for (operation in listOf<suspend () -> Unit>(
            { gateway.beginLogin() },
            { gateway.completeLogin("orcamobile://callback") },
            { gateway.signOut() },
            { gateway.openCamera(printer) },
        )) {
            try {
                operation()
                fail("expected GatewayException")
            } catch (expected: GatewayException) {
                assertEquals(BridgePrinterGateway.UNSUPPORTED_CODE, expected.code)
            }
        }
        assertTrue(transport.sent.isEmpty())
    }
}
