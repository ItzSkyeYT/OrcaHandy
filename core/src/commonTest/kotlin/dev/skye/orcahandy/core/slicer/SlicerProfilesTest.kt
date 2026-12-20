package dev.skye.orcahandy.core.slicer

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SlicerProfilesTest {
    // The shape tools/slicer/flatten_profiles.py writes, cut down.
    private val index = """
        {"vendor":"BBL","profile_version":"02.00.00.67","machines":[{
          "name":"Bambu Lab P2S 0.4 nozzle","file":"machine/Bambu Lab P2S 0.4 nozzle.json",
          "printer_model":"Bambu Lab P2S","nozzle_diameter":"0.4",
          "printable_area":["0x0","256x0","256x256","0x256"],"printable_height":"256",
          "default_process":"0.20mm Standard @BBL P2S","default_filament":"Bambu PLA Basic @BBL P2S",
          "processes":[
            {"name":"0.08mm High Quality @BBL P2S","file":"process/0.08mm High Quality @BBL P2S.json","layer_height":"0.08"},
            {"name":"0.20mm Standard @BBL P2S","file":"process/0.20mm Standard @BBL P2S.json","layer_height":"0.2"}],
          "filaments":[
            {"name":"Bambu PLA Basic @BBL P2S","file":"filament/Bambu PLA Basic @BBL P2S.json","filament_id":"OFoiVqVM","bambu_id":"GFA00","type":"PLA","vendor":"Bambu Lab","colour":""},
            {"name":"Generic PETG @BBL P2S","file":"filament/Generic PETG @BBL P2S.json","filament_id":"GFG99","type":"PETG","vendor":"Generic","colour":"#FFFFFF"}]
        }]}
    """.trimIndent()

    @Test
    fun theIndexListsTheP2sPresets() {
        val profiles = SlicerProfiles.parse(index)
        val p2s = profiles.machine("Bambu Lab P2S 0.4 nozzle")!!
        assertEquals("Bambu Lab P2S", p2s.printerModel)
        assertEquals(256.0, p2s.bedWidth, 0.0)
        assertEquals(256.0, p2s.bedDepth, 0.0)
        assertEquals(256.0, p2s.maxHeight, 0.0)
        assertEquals("0.20mm Standard @BBL P2S", p2s.defaultProcess.name)
        assertEquals("Bambu PLA Basic @BBL P2S", p2s.defaultFilament.name)
        assertEquals(listOf(0.08, 0.2), p2s.processes.map { it.layerHeight })
        assertEquals("OFoiVqVM", p2s.filaments.first().filamentId)
    }

    @Test
    fun aFilamentIsFoundByTheAmsTrayId() {
        val p2s = SlicerProfiles.parse(index).machines.single()
        assertEquals("Generic PETG @BBL P2S", p2s.filamentFor(trayInfoIdx = "GFG99", type = "PETG")?.name)
        // No id at all: Bambu's product name.
        assertEquals("Bambu PLA Basic @BBL P2S", p2s.filamentFor(trayInfoIdx = "", type = "PLA", name = "PLA Basic")?.name)
        // Unknown id: the first preset of that type.
        assertEquals("Bambu PLA Basic @BBL P2S", p2s.filamentFor(trayInfoIdx = "GFX42", type = "PLA")?.name)
        assertNull(p2s.filamentFor(trayInfoIdx = "", type = "TPU"))
        // A Bambu RFID spool: the AMS says GFA00; Orca's preset has its own id and Bambu's beside it.
        assertEquals("Bambu PLA Basic @BBL P2S", p2s.filamentFor(trayInfoIdx = "GFA00", type = "PETG")?.name)
        assertEquals("GFA00", p2s.filaments.first().bambuId)
    }

    @Test
    fun shortNamesDropThePrinterSuffix() {
        assertEquals("0.20mm Standard", SlicerProfiles.shortName("0.20mm Standard @BBL P2S"))
        assertEquals("Bambu PLA Basic", SlicerProfiles.shortName("Bambu PLA Basic @BBL P2S"))
        assertEquals("Bambu ASA", SlicerProfiles.shortName("Bambu ASA @BBL P2S 0.4 nozzle"))
        assertEquals("Plain", SlicerProfiles.shortName("Plain"))
    }
}
