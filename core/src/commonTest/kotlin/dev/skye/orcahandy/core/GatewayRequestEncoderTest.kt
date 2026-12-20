package dev.skye.orcahandy.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class GatewayRequestEncoderTest {
    private val printer = PrinterId("opaque-printer-id")

    @Test
    fun listPrintersIsAnEmptyPayloadRequest() {
        val envelope = GatewayEnvelopeDecoder.parseEnvelope(GatewayRequestEncoder.listPrinters("op-1"))

        assertEquals(EnvelopeKind.REQUEST, envelope.kind)
        assertEquals("list_printers", envelope.type)
        assertEquals("op-1", envelope.requestId)
        assertEquals(emptyMap<String, JsonValue>(), envelope.payload.fields)
    }

    @Test
    fun listFilesNamesItsPrinter() {
        val envelope = GatewayEnvelopeDecoder.parseEnvelope(GatewayRequestEncoder.listFiles("op-9", printer))

        assertEquals("list_files", envelope.type)
        assertEquals(mapOf<String, JsonValue>("printer_id" to JsonValue.Str("opaque-printer-id")), envelope.payload.fields)
    }

    @Test
    fun everyTypedCommandMapsToItsAllowListedRequest() {
        val cases = listOf(
            PrinterCommand.Pause(printer) to "pause",
            PrinterCommand.Resume(printer) to "resume",
            PrinterCommand.Stop(printer) to "stop",
            PrinterCommand.SetNozzleTemperature(printer, 220) to "set_nozzle_temperature",
            PrinterCommand.SetBedTemperature(printer, 60) to "set_bed_temperature",
        )

        for ((command, type) in cases) {
            val envelope = GatewayEnvelopeDecoder.parseEnvelope(GatewayRequestEncoder.command("op-2", command))
            assertEquals(type, envelope.type)
            assertEquals(EnvelopeKind.REQUEST, envelope.kind)
            assertEquals(JsonValue.Str("opaque-printer-id"), envelope.payload.fields["printer_id"])
        }
    }

    @Test
    fun motionRequestsCarryTheirAxisAndDistance() {
        val move = GatewayEnvelopeDecoder.parseEnvelope(GatewayRequestEncoder.command("op-6", PrinterCommand.Move(printer, Axis.Z, -10)))
        assertEquals("move", move.type)
        assertEquals(JsonValue.Str("Z"), move.payload.fields["axis"])
        assertEquals(JsonValue.Num("-10"), move.payload.fields["millimetres"])

        val home = GatewayEnvelopeDecoder.parseEnvelope(GatewayRequestEncoder.command("op-7", PrinterCommand.Home(printer)))
        assertEquals("home", home.type)
        assertEquals(setOf("printer_id"), home.payload.fields.keys)

        val extrude = GatewayEnvelopeDecoder.parseEnvelope(GatewayRequestEncoder.command("op-8", PrinterCommand.Extrude(printer, 10)))
        assertEquals("extrude", extrude.type)
        assertEquals(JsonValue.Num("10"), extrude.payload.fields["millimetres"])
    }

    @Test
    fun motionBoundsAndPrinterStateRules() {
        assertNull(PrinterCommand.Move(printer, Axis.X, -1).validationProblem())
        assertNull(PrinterCommand.Move(printer, Axis.Y, 10).validationProblem())
        assertNotNull(PrinterCommand.Move(printer, Axis.X, 50).validationProblem(), "50 mm is five moves, never one")
        assertNotNull(PrinterCommand.Move(printer, Axis.X, 0).validationProblem())
        assertNotNull(PrinterCommand.Move(printer, Axis.X, 5).validationProblem())
        assertNull(PrinterCommand.Extrude(printer, -10).validationProblem())
        assertNotNull(PrinterCommand.Extrude(printer, 50).validationProblem())

        val move = PrinterCommand.Move(printer, Axis.Z, 1)
        for (state in listOf(PrinterState.IDLE, PrinterState.PAUSED, PrinterState.FINISHED, PrinterState.FAILED)) {
            assertNull(move.motionProblem(state, null), state.name)
        }
        for (state in listOf(PrinterState.PRINTING, PrinterState.PREPARING, PrinterState.UNKNOWN)) {
            assertNotNull(move.motionProblem(state, null), state.name)
            assertNotNull(PrinterCommand.Home(printer).motionProblem(state, null), state.name)
        }
        assertNotNull(PrinterCommand.Extrude(printer, 10).motionProblem(PrinterState.IDLE, 169.9), "cold nozzle")
        assertNotNull(PrinterCommand.Extrude(printer, 10).motionProblem(PrinterState.IDLE, null), "unknown nozzle")
        assertNull(PrinterCommand.Extrude(printer, 10).motionProblem(PrinterState.IDLE, 170.0))
        assertNull(PrinterCommand.SetLight(printer, true).motionProblem(PrinterState.PRINTING, null), "not motion")
    }

    @Test
    fun temperatureRequestsCarryAnIntegerCelsius() {
        val nozzle = GatewayEnvelopeDecoder.parseEnvelope(
            GatewayRequestEncoder.command("op-3", PrinterCommand.SetNozzleTemperature(printer, 215)),
        )
        val bed = GatewayEnvelopeDecoder.parseEnvelope(
            GatewayRequestEncoder.command("op-4", PrinterCommand.SetBedTemperature(printer, 0)),
        )

        assertEquals(JsonValue.Num("215"), nozzle.payload.fields["celsius"])
        assertEquals(JsonValue.Num("0"), bed.payload.fields["celsius"])
    }

    @Test
    fun submitPrintCarriesFileReferenceCloudModeAndConsent() {
        val request = PrintRequest(
            printerId = printer,
            file = JobFile(id = "file-1", name = "bracket.3mf", sizeBytes = null, source = JobSource.CLOUD_LIBRARY),
            cloudMode = CloudPrintMode.LAN_FIRST,
            confirmUploadToCloud = true,
        )

        val payload = GatewayEnvelopeDecoder.parseEnvelope(GatewayRequestEncoder.submitPrint("op-5", request)).payload.fields
        val file = (payload.getValue("file") as JsonValue.Obj).fields

        assertEquals(JsonValue.Str("LAN_FIRST"), payload["cloud_mode"])
        assertEquals(JsonValue.Bool(true), payload["confirm_upload_to_cloud"])
        assertEquals(JsonValue.Str("file-1"), file["id"])
        assertEquals(JsonValue.Str("CLOUD_LIBRARY"), file["source"])
        assertNull(file["size_bytes"], "unknown size is omitted, not encoded as a guess")
    }

    @Test
    fun awkwardStringsRoundTripThroughTheStrictParser() {
        val awkward = "quote\" backslash\\ newline\n tab\t nul\u0000 bell\u0007 é 打印 🖨"
        val request = PrintRequest(
            printerId = PrinterId(awkward),
            file = JobFile(id = awkward, name = awkward, sizeBytes = 1, source = JobSource.PRINTER_STORAGE),
            cloudMode = CloudPrintMode.LAN_ONLY,
            confirmUploadToCloud = false,
        )

        val encoded = GatewayRequestEncoder.submitPrint(awkward, request)
        val envelope = GatewayEnvelopeDecoder.parseEnvelope(encoded)

        assertFalse(encoded.any { it < ' ' }, "control characters must be escaped")
        assertEquals(awkward, envelope.requestId)
        assertEquals(JsonValue.Str(awkward), envelope.payload.fields["printer_id"])
        assertEquals(JsonValue.Str(awkward), (envelope.payload.fields.getValue("file") as JsonValue.Obj).fields["name"])
    }
}
