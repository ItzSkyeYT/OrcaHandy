package dev.skye.orcahandy.core.slicer

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SliceProtocolTest {
    @Test
    fun progressLinesBecomeProgress() {
        val event = SliceProtocol.parseLine("""{"event":"progress","percent":42,"text":"Generating perimeters"}""")
        assertEquals(SliceEvent.Progress(42, "Generating perimeters"), event)
    }

    @Test
    fun aSuccessfulSliceCarriesItsNumbers() {
        // The engine's real last line for a Benchy (10 Dec, PC), paths shortened.
        val line = """{"bed_type":"Textured PEI Plate","event":"done","filament":"Bambu PLA Basic @BBL P2S","filament_mm":3714.160035316885,""" +
            """"gcode":"/w/plate_1.gcode","gcode_3mf":"/w/benchy.gcode.3mf","layers":240,"ok":true,"print_seconds":2479,""" +
            """"printer":"Bambu Lab P2S 0.4 nozzle","process":"0.20mm Standard @BBL P2S","support_used":false,"warnings":[],"weight_g":11.256338287278163}"""
        val event = SliceProtocol.parseLine(line) as SliceEvent.Done
        assertEquals("/w/plate_1.gcode", event.result.gcodePath)
        assertEquals("/w/benchy.gcode.3mf", event.result.gcode3mfPath)
        assertEquals(2479L, event.result.printSeconds)
        assertEquals(11.256, event.result.weightGrams, 0.001)
        assertEquals(3714.16, event.result.filamentMm, 0.01)
        assertEquals(240, event.result.layers)
        assertEquals("Textured PEI Plate", event.result.bedType)
        assertEquals(false, event.result.supportUsed)
        assertTrue(event.result.warnings.isEmpty())
    }

    @Test
    fun aFailedSliceSaysWhereAndWhy() {
        val event = SliceProtocol.parseLine("""{"event":"done","ok":false,"stage":"validate","error":"Nothing to print."}""")
        assertEquals(SliceEvent.Failed("validate", "Nothing to print."), event)
    }

    @Test
    fun warningsAreKept() {
        val event = SliceProtocol.parseLine(
            """{"event":"done","ok":true,"gcode":"/g","gcode_3mf":"","print_seconds":1,"weight_g":0.5,"filament_mm":2,"layers":3,""" +
                """"support_used":true,"bed_type":"Cool Plate","warnings":["Floating regions"]}""",
        ) as SliceEvent.Done
        assertEquals(listOf("Floating regions"), event.result.warnings)
        assertNull(event.result.gcode3mfPath)
    }

    @Test
    fun anythingElseIsIgnored() {
        assertNull(SliceProtocol.parseLine(""))
        assertNull(SliceProtocol.parseLine("qemu: warning"))
        assertNull(SliceProtocol.parseLine("""{"event":"version","engine":"OrcaSlicer 2.5.3"}"""))
        assertNull(SliceProtocol.parseLine("""{"event":"progress"}"""))
    }

    @Test
    fun theRequestIsJsonTheEngineReads() {
        val request = SliceRequest(
            resourcesDir = "/r",
            workDir = "/w",
            machine = "/p/machine/Bambu Lab P2S 0.4 nozzle.json",
            process = "/p/process/0.20mm Standard @BBL P2S.json",
            filament = "/p/filament/Bambu PLA Basic @BBL P2S.json",
            model = "/m/boat \"v2\".stl",
            modelName = "boat \"v2\"",
            bedType = "Textured PEI Plate",
            filamentColour = "#F2754E",
            outputGcode = "/o/plate_1.gcode",
            output3mf = "/o/boat.gcode.3mf",
            overrides = mapOf("sparse_infill_density" to "20%", "enable_support" to "1"),
        )
        val json = request.toJson()
        assertTrue(json.contains(""""model":"/m/boat \"v2\".stl""""), json)
        assertTrue(json.contains(""""overrides":{"sparse_infill_density":"20%","enable_support":"1"}"""), json)
        assertTrue(json.contains(""""bed_type":"Textured PEI Plate""""), json)
        // It parses back as one strict JSON object.
        val parsed = SliceProtocol.parseObject(json)
        assertEquals("/o/boat.gcode.3mf", parsed["output_3mf"])
        assertEquals("#F2754E", parsed["filament_colour"])
    }

    @Test
    fun optionalFieldsAreLeftOut() {
        val json = SliceRequest(
            resourcesDir = "/r", workDir = "/w", machine = "/m", process = "/p", filament = "/f",
            model = "/x.stl", outputGcode = "/o.gcode",
        ).toJson()
        assertTrue(!json.contains("bed_type"), json)
        assertTrue(!json.contains("output_3mf"), json)
        assertTrue(!json.contains("overrides"), json)
    }
}
