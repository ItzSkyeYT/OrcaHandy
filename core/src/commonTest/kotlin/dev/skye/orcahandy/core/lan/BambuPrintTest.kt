package dev.skye.orcahandy.core.lan

import dev.skye.orcahandy.core.JsonValue
import kotlin.test.Test
import kotlin.test.assertEquals

class BambuPrintTest {
    @Test
    fun aFileOnThePrinterIsPrintedByNameFromPlateOne() {
        val body = BambuPrint.projectFile("/cache/Fake benchy.gcode.3mf", useAms = true).fields
        assertEquals(JsonValue.Str("project_file"), body["command"])
        assertEquals(JsonValue.Str("Fake benchy.gcode.3mf"), body["file"])
        assertEquals(JsonValue.Str("Fake benchy"), body["subtask_name"])
        assertEquals(JsonValue.Str("Metadata/plate_1.gcode"), body["param"])
        assertEquals(JsonValue.Str("from_sd_card"), body["md5"])
        assertEquals(JsonValue.Bool(true), body["use_ams"])
        assertEquals(null, body["url"], "no URL: the printer finds it by name")
        assertEquals(JsonValue.Bool(false), BambuPrint.projectFile("x.3mf", useAms = false).fields["use_ams"])
    }
}
