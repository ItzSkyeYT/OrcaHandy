package dev.skye.orcahandy.core.stats

import dev.skye.orcahandy.core.SlotRef
import dev.skye.orcahandy.core.lan.BambuReport
import dev.skye.orcahandy.core.lan.PlateDetails
import dev.skye.orcahandy.core.lan.PlateFilament
import dev.skye.orcahandy.core.lan.PrinterFile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ElsewherePrintTest {
    private fun hints(name: String? = "Clamshell Parts Box", gcode: String? = "/data/Metadata/plate_2.gcode", plate: Int? = null, mapping: List<Int> = emptyList()) =
        ElsewherePrint.Hints(name, gcode, plate, mapping)

    @Test
    fun thePlate() {
        assertEquals(3, ElsewherePrint.plateOf(hints(plate = 3)))
        assertEquals(2, ElsewherePrint.plateOf(hints(plate = 0)))
        assertEquals(1, ElsewherePrint.plateOf(hints(gcode = "36mm.gcode.3mf")))
    }

    @Test
    fun theFileWhereStudioLeftIt() {
        val files = listOf(
            PrinterFile("/Clamshell_Parts_Box.gcode.3mf", "Clamshell_Parts_Box.gcode.3mf", 1, 100),
            PrinterFile("/cache/Clamshell Parts Box.3mf", "Clamshell Parts Box.3mf", 1, 300),
            PrinterFile("/Other.gcode.3mf", "Other.gcode.3mf", 1, 400),
        )
        // The newest match wins (a cloud print's copy in /cache here).
        assertEquals("/cache/Clamshell Parts Box.3mf", ElsewherePrint.findFile(files, hints())!!.path)
        // A P1 names the file itself.
        assertEquals("/Other.gcode.3mf", ElsewherePrint.findFile(files, hints(name = "x", gcode = "Other.gcode.3mf"))!!.path)
        assertNull(ElsewherePrint.findFile(files, hints(name = "Nothing like it")))
        assertNull(ElsewherePrint.findFile(files, hints(name = null, gcode = "/data/Metadata/plate_1.gcode")))
    }

    @Test
    fun gramsGoToTheSlotsTheMappingSays() {
        val plate = PlateDetails(
            2, null, null, null,
            listOf(
                PlateFilament(1, "PLA", null, null, 12.5),
                PlateFilament(2, "PLA", null, null, 3.0),
                PlateFilament(3, "PETG", null, null, 40.0),
                PlateFilament(4, "PLA", null, null, 7.0),
            ),
            "Metadata/plate_2.png",
        )
        // Filament 1 in A3, 2 also in A3, 3 on the external spool, 4 not used.
        val mapping = listOf(0x0002, 0x0002, 0xFF00, 0xFFFF)
        assertEquals(mapOf(SlotRef(0, 2) to 15.5, SlotRef(255, 0) to 40.0), ElsewherePrint.gramsPerSlot(plate, mapping))
        assertEquals(emptyMap<SlotRef, Double>(), ElsewherePrint.gramsPerSlot(plate, emptyList()))
    }
}

class ElsewherePrintReportTest {
    @Test
    fun theReportsHints() {
        val report = dev.skye.orcahandy.core.StrictJsonParser.parse(
            """{"subtask_name":"Clamshell Parts Box","gcode_file":"/data/Metadata/plate_2.gcode","plate_idx":"2","mapping":[2,2,65280,65535]}""",
            4,
        ) as dev.skye.orcahandy.core.JsonValue.Obj
        assertEquals(ElsewherePrint.Hints("Clamshell Parts Box", "/data/Metadata/plate_2.gcode", 2, listOf(2, 2, 0xFF00, 0xFFFF)), dev.skye.orcahandy.core.lan.BambuReport.jobFileHints(report))
        assertNull(dev.skye.orcahandy.core.lan.BambuReport.jobFileHints(dev.skye.orcahandy.core.JsonValue.Obj(emptyMap())))
    }

    @Test
    fun olderFirmwaresFlatSlots() {
        // A1 (slot 1), A3 (2), B1 (4), the first AMS HT (16), the external spool (254), unused (-1).
        assertEquals(listOf(0x0001, 0x0002, 0x0100, 0x8000, 0xFE00, 0xFFFF), ElsewherePrint.fromFlatSlots(listOf(1, 2, 4, 16, 254, -1)))
        val report = parse("""{"subtask_name":"Cube","gcode_file":"Cube.gcode.3mf","ams_mapping":[2,-1]}""")
        val origin = BambuReport.mappingOrigin(null, report, report)
        assertEquals(listOf(0x0002, 0xFFFF), BambuReport.jobFileHints(report, amsMapping = origin)!!.mapping)
        // Left over from another print: not believed.
        assertEquals(emptyList<Int>(), BambuReport.jobFileHints(report, amsMapping = BambuReport.MappingOrigin("Lid", null))!!.mapping)
        assertEquals(emptyList<Int>(), BambuReport.jobFileHints(report)!!.mapping)
    }

    @Test
    fun aReprintOfTheSameFileDoesNotTakeTheLastPrintsMapping() {
        // The mapping comes first, the start time a report later: filled in then.
        val first = parse("""{"subtask_name":"Cube","ams_mapping":[2]}""")
        var origin = BambuReport.mappingOrigin(null, first, first)
        val started = parse("""{"subtask_name":"Cube","ams_mapping":[2],"gcode_start_time":"1765440000"}""")
        origin = BambuReport.mappingOrigin(origin, parse("""{"gcode_start_time":"1765440000"}"""), started)
        assertEquals(BambuReport.MappingOrigin("Cube", 1765440000L), origin)
        assertEquals(listOf(0x0002), BambuReport.jobFileHints(started, amsMapping = origin)!!.mapping)
        // The same file again, from the external spool: no new ams_mapping, another start. Not believed.
        val again = parse("""{"subtask_name":"Cube","ams_mapping":[2],"gcode_start_time":"1765450000"}""")
        origin = BambuReport.mappingOrigin(origin, parse("""{"gcode_start_time":"1765450000"}"""), again)
        assertEquals(emptyList<Int>(), BambuReport.jobFileHints(again, amsMapping = origin)!!.mapping)
    }

    private fun parse(json: String) = dev.skye.orcahandy.core.StrictJsonParser.parse(json, 4) as dev.skye.orcahandy.core.JsonValue.Obj
}
