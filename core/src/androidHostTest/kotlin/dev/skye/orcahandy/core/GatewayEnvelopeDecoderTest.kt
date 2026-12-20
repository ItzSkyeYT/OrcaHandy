package dev.skye.orcahandy.core

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class GatewayEnvelopeDecoderTest {
    @Test
    fun everySharedFixtureCaseAgreesWithThePythonHarness() {
        val path = checkNotNull(System.getProperty(FIXTURE_PROPERTY)) {
            "$FIXTURE_PROPERTY is set by core/build.gradle.kts"
        }
        val document = StrictJsonParser.parse(File(path).readText(Charsets.UTF_8), maxDepth = 8)
        val cases = ((document as JsonValue.Obj).fields.getValue("cases") as JsonValue.Arr).items
        assertTrue("fixture has no cases", cases.isNotEmpty())

        val failures = mutableListOf<String>()
        for (case in cases) {
            val fields = (case as JsonValue.Obj).fields
            val name = (fields.getValue("name") as JsonValue.Str).value
            val accept = (fields.getValue("accept") as JsonValue.Bool).value
            val message = (fields.getValue("message") as JsonValue.Str).value
            val outcome = runCatching { GatewayEnvelopeDecoder.parseEnvelope(message) }
            if (accept) {
                outcome.exceptionOrNull()?.let { failures += "$name: rejected (${it.message})" }
            } else {
                val reason = (fields.getValue("reason") as JsonValue.Str).value
                val error = outcome.exceptionOrNull()
                when {
                    error == null -> failures += "$name: accepted, expected '$reason'"
                    error !is GatewayProtocolException -> failures += "$name: threw ${error::class.simpleName}"
                    reason !in error.message.orEmpty() -> failures += "$name: '${error.message}' lacks '$reason'"
                }
            }
        }
        assertTrue(failures.joinToString(separator = "\n"), failures.isEmpty())
    }

    @Test
    fun documentedStatusEventDecodesToEveryField() {
        val event = GatewayEnvelopeDecoder.decodeEvent(
            """{"version":1,"kind":"event","type":"status_changed","payload":{
                "printer_id":"opaque-printer-id","connection":"CONNECTED","state":"PRINTING",
                "job_name":"example","progress_percent":42,"layer":20,"total_layers":100,
                "remaining_seconds":3600,"message":"Layer 20","observed_at_epoch_ms":1700000000000}}""",
        )

        assertEquals(
            GatewayEvent.StatusChanged(
                PrinterStatus(
                    printerId = PrinterId("opaque-printer-id"),
                    connection = ConnectionState.CONNECTED,
                    state = PrinterState.PRINTING,
                    jobName = "example",
                    progressPercent = 42,
                    layer = 20,
                    totalLayers = 100,
                    remainingSeconds = 3600,
                    message = "Layer 20",
                    observedAtEpochMs = 1_700_000_000_000,
                ),
            ),
            event,
        )
    }

    @Test
    fun temperaturesDecodeAsReadingsAndIntegerTargets() {
        val status = (
            GatewayEnvelopeDecoder.decodeEvent(
                status(
                    """"connection":"CONNECTED","state":"PRINTING","nozzle_celsius":219.6,"nozzle_target_celsius":220,""" +
                        """"bed_celsius":60,"bed_target_celsius":60""",
                ),
            ) as GatewayEvent.StatusChanged
            ).status

        assertEquals(219.6, checkNotNull(status.nozzleCelsius), 0.0)
        assertEquals(220, status.nozzleTargetCelsius)
        assertEquals(60.0, checkNotNull(status.bedCelsius), 0.0)
        assertEquals(60, status.bedTargetCelsius)

        val bad = mapOf(
            "reading out of range" to """"connection":"CONNECTED","state":"IDLE","nozzle_celsius":900""",
            "reading as a string" to """"connection":"CONNECTED","state":"IDLE","bed_celsius":"60"""",
            "fractional target" to """"connection":"CONNECTED","state":"IDLE","bed_target_celsius":60.5""",
            "negative target" to """"connection":"CONNECTED","state":"IDLE","nozzle_target_celsius":-1""",
            "huge exponent" to """"connection":"CONNECTED","state":"IDLE","nozzle_celsius":1e999""",
        )
        for ((name, fields) in bad) {
            assertProtocolError(name, GatewayEnvelopeDecoder.decodeEvent(status(fields)), "status_changed")
        }
    }

    @Test
    fun minimalStatusLeavesOptionalFieldsNullAndAcceptsExplicitNulls() {
        val event = GatewayEnvelopeDecoder.decodeEvent(
            status(""""connection":"DISCONNECTED","state":"IDLE","job_name":null,"progress_percent":null"""),
        )
        val status = (event as GatewayEvent.StatusChanged).status

        assertEquals(ConnectionState.DISCONNECTED, status.connection)
        assertNull(status.jobName)
        assertNull(status.progressPercent)
        assertNull(status.remainingSeconds)
    }

    @Test
    fun homedAxesDecodeAsASetAndUnknownNamesAreLeftOut() {
        fun homed(fields: String) =
            (GatewayEnvelopeDecoder.decodeEvent(status(fields)) as GatewayEvent.StatusChanged).status.homedAxes

        assertEquals(setOf(Axis.X, Axis.Y), homed(""""connection":"CONNECTED","state":"IDLE","homed_axes":["X","Y"]"""))
        assertEquals(emptySet<Axis>(), homed(""""connection":"CONNECTED","state":"IDLE","homed_axes":[]"""))
        assertEquals(setOf(Axis.Z), homed(""""connection":"CONNECTED","state":"IDLE","homed_axes":["Z","E"]"""))
        assertNull("not reported means unknown", homed(""""connection":"CONNECTED","state":"IDLE""""))
        assertProtocolError(
            "homed_axes of numbers",
            GatewayEnvelopeDecoder.decodeEvent(status(""""connection":"CONNECTED","state":"IDLE","homed_axes":[1]""")),
            "homed_axes",
        )
        assertProtocolError(
            "homed_axes too long",
            GatewayEnvelopeDecoder.decodeEvent(status(""""connection":"CONNECTED","state":"IDLE","homed_axes":["X","X","X","X","X","X","X","X","X"]""")),
            "homed_axes",
        )
    }

    @Test
    fun unknownConnectionAndPrinterStatesBecomeUnknownForForwardCompatibility() {
        val event = GatewayEnvelopeDecoder.decodeEvent(
            status(""""connection":"SATELLITE","state":"CALIBRATING_LIDAR""""),
        )
        val status = (event as GatewayEvent.StatusChanged).status

        assertEquals(ConnectionState.UNKNOWN, status.connection)
        assertEquals(PrinterState.UNKNOWN, status.state)
    }

    @Test
    fun malformedStatusPayloadsBecomeProtocolErrors() {
        val cases = mapOf(
            "missing observed_at" to """{"version":1,"kind":"event","type":"status_changed","payload":{"printer_id":"p","connection":"CONNECTED","state":"IDLE"}}""",
            "empty printer_id" to """{"version":1,"kind":"event","type":"status_changed","payload":{"printer_id":"","connection":"CONNECTED","state":"IDLE","observed_at_epoch_ms":0}}""",
            "progress above 100" to status(""""connection":"CONNECTED","state":"PRINTING","progress_percent":101"""),
            "negative progress" to status(""""connection":"CONNECTED","state":"PRINTING","progress_percent":-1"""),
            "fractional progress" to status(""""connection":"CONNECTED","state":"PRINTING","progress_percent":42.5"""),
            "exponent layer" to status(""""connection":"CONNECTED","state":"PRINTING","layer":2e1"""),
            "negative remaining" to status(""""connection":"CONNECTED","state":"PRINTING","remaining_seconds":-60"""),
            "layer overflows Int" to status(""""connection":"CONNECTED","state":"PRINTING","layer":2147483648"""),
            "connection as a number" to status(""""connection":3,"state":"IDLE""""),
            "job_name as an object" to status(""""connection":"CONNECTED","state":"IDLE","job_name":{}"""),
        )

        for ((name, message) in cases) {
            val event = GatewayEnvelopeDecoder.decodeEvent(message)
            assertProtocolError(name, event, "status_changed")
        }
    }

    @Test
    fun authChangedRequiresAKnownState() {
        assertEquals(
            GatewayEvent.AuthChanged(AuthState.EXPIRED),
            GatewayEnvelopeDecoder.decodeEvent("""{"version":1,"kind":"event","type":"auth_changed","payload":{"state":"EXPIRED"}}"""),
        )
        assertProtocolError(
            "unknown auth state",
            GatewayEnvelopeDecoder.decodeEvent("""{"version":1,"kind":"event","type":"auth_changed","payload":{"state":"MAYBE"}}"""),
            "auth_changed",
        )
    }

    @Test
    fun printerChangedDecodesASummary() {
        val event = GatewayEnvelopeDecoder.decodeEvent(
            """{"version":1,"kind":"event","type":"printer_changed","payload":{
                "printer_id":"opaque","name":"Workshop","model":null,
                "connection":"RECONNECTING","state":"UNKNOWN"}}""",
        )

        assertEquals(
            GatewayEvent.PrinterChanged(
                PrinterSummary(
                    id = PrinterId("opaque"),
                    name = "Workshop",
                    model = null,
                    connection = ConnectionState.RECONNECTING,
                    state = PrinterState.UNKNOWN,
                ),
            ),
            event,
        )
    }

    @Test
    fun jobChangedDecodesAJobOrItsAbsence() {
        assertEquals(
            GatewayEvent.JobChanged(
                PrinterId("opaque"),
                JobFile(id = "job-1", name = "bracket.3mf", sizeBytes = 2048, source = JobSource.PRINTER_STORAGE),
            ),
            GatewayEnvelopeDecoder.decodeEvent(
                """{"version":1,"kind":"event","type":"job_changed","payload":{"printer_id":"opaque",
                    "job":{"id":"job-1","name":"bracket.3mf","size_bytes":2048,"source":"PRINTER_STORAGE"}}}""",
            ),
        )
        assertEquals(
            GatewayEvent.JobChanged(PrinterId("opaque"), null),
            GatewayEnvelopeDecoder.decodeEvent(
                """{"version":1,"kind":"event","type":"job_changed","payload":{"printer_id":"opaque","job":null}}""",
            ),
        )
        assertProtocolError(
            "unknown job source",
            GatewayEnvelopeDecoder.decodeEvent(
                """{"version":1,"kind":"event","type":"job_changed","payload":{"printer_id":"opaque",
                    "job":{"id":"job-1","name":"x","source":"USB_STICK"}}}""",
            ),
            "job.source",
        )
    }

    @Test
    fun commandFinishedUsesTheEnvelopeRequestIdAsTheOperationId() {
        assertEquals(
            GatewayEvent.CommandFinished(CommandResult(accepted = false, operationId = "op-9", message = "Printer busy")),
            GatewayEnvelopeDecoder.decodeEvent(
                """{"version":1,"kind":"event","type":"command_finished","request_id":"op-9",
                    "payload":{"accepted":false,"message":"Printer busy"}}""",
            ),
        )
        assertProtocolError(
            "accepted as a string",
            GatewayEnvelopeDecoder.decodeEvent(
                """{"version":1,"kind":"event","type":"command_finished","payload":{"accepted":"yes"}}""",
            ),
            "accepted",
        )
    }

    @Test
    fun adapterGatewayErrorsPassThroughWithTheirOwnCode() {
        assertEquals(
            GatewayEvent.GatewayError(code = "engine_offline", message = "Native engine stopped"),
            GatewayEnvelopeDecoder.decodeEvent(
                """{"version":1,"kind":"event","type":"gateway_error","payload":{"code":"engine_offline","message":"Native engine stopped"}}""",
            ),
        )
    }

    @Test
    fun requestAndResponseEnvelopesAreNotEvents() {
        val request = GatewayEnvelopeDecoder.decodeEvent(
            """{"version":1,"kind":"request","type":"pause","request_id":"op-1","payload":{"printer_id":"opaque"}}""",
        )
        val response = GatewayEnvelopeDecoder.decodeEvent(
            """{"version":1,"kind":"response","type":"list_printers","request_id":"op-2","payload":{}}""",
        )

        assertProtocolError("request", request, "expected an event")
        assertProtocolError("response", response, "expected an event")
    }

    @Test
    fun rejectionMessagesNeverEchoInputValues() {
        val secret = "A1B2C3D4-not-a-real-code"
        val messages = listOf(
            """{"version":1,"kind":"event","type":"gateway_error","payload":{"code":"c","message":"m","access_code":"$secret"}}""",
            """{"version":1,"kind":"event","type":"$secret","payload":{}}""",
            """{"version":1,"kind":"event","type":"status_changed","payload":{"printer_id":"$secret","connection":"CONNECTED","state":"IDLE","observed_at_epoch_ms":"$secret"}}""",
            """{"version":1,"kind":"event","type":"gateway_error","payload":{"$secret":1,"$secret":2}}""",
            """{"version":1,"kind":"event","type":"gateway_error","payload":{"code":"c","message":"$secret""",
        )

        for (message in messages) {
            val event = GatewayEnvelopeDecoder.decodeEvent(message)
            assertTrue("expected a protocol error for $message", event is GatewayEvent.GatewayError)
            assertFalse((event as GatewayEvent.GatewayError).message, secret in event.message)
            assertFalse(event.code, secret in event.code)
        }
    }

    @Test
    fun bytesMustBeValidUtf8() {
        val valid = """{"version":1,"kind":"event","type":"auth_changed","payload":{"state":"SIGNED_IN"}}"""
        assertEquals(
            GatewayEvent.AuthChanged(AuthState.SIGNED_IN),
            GatewayEnvelopeDecoder.decodeEvent(valid.toByteArray(Charsets.UTF_8)),
        )

        val truncatedSequence = valid.toByteArray(Charsets.UTF_8).copyOf(10) + byteArrayOf(0xE2.toByte(), 0x82.toByte())
        assertProtocolError(
            "invalid UTF-8",
            GatewayEnvelopeDecoder.decodeEvent(truncatedSequence),
            "UTF-8",
        )
    }

    @Test
    fun hostileNestingIsRejectedWithoutExhaustingTheStack() {
        val event = GatewayEnvelopeDecoder.decodeEvent("[".repeat(200_000))
        assertProtocolError("deep nesting", event, "nesting too deep")
    }

    @Test
    fun decodedEventsDriveTheRepositoryAndRejectedOnesSurfaceAsErrors() {
        val gateway = FakePrinterGateway()
        val repository = PrinterRepository(gateway)

        gateway.emitEvent(
            GatewayEnvelopeDecoder.decodeEvent(
                status(""""connection":"RECONNECTING","state":"PAUSED","job_name":"bracket""""),
            ),
        )
        val status = repository.snapshot().statuses[PrinterId("opaque-printer-id")]
        assertEquals(ConnectionState.RECONNECTING, status?.connection)
        assertEquals(PrinterState.PAUSED, status?.state)
        assertNull(repository.snapshot().lastError)

        gateway.emitEvent(GatewayEnvelopeDecoder.decodeEvent("""{"version":2,"kind":"event","type":"status_changed","payload":{}}"""))
        assertEquals(GatewayEnvelopeDecoder.PROTOCOL_ERROR_CODE, repository.snapshot().lastError?.code)
        assertEquals(PrinterState.PAUSED, repository.snapshot().statuses[PrinterId("opaque-printer-id")]?.state)
        repository.close()
    }

    private fun status(fields: String): String =
        """{"version":1,"kind":"event","type":"status_changed","payload":{"printer_id":"opaque-printer-id",""" +
            fields + ""","observed_at_epoch_ms":1000}}"""

    private fun assertProtocolError(name: String, event: GatewayEvent, messagePart: String) {
        if (event !is GatewayEvent.GatewayError) fail("$name: expected a protocol error, got $event")
        event as GatewayEvent.GatewayError
        assertEquals(name, GatewayEnvelopeDecoder.PROTOCOL_ERROR_CODE, event.code)
        assertTrue("$name: '${event.message}' lacks '$messagePart'", messagePart in event.message)
    }

    private companion object {
        const val FIXTURE_PROPERTY = "orcamobile.protocolFixture"
    }
}
