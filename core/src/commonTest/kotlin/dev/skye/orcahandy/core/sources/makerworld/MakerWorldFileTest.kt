package dev.skye.orcahandy.core.sources.makerworld

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Made-up files shaped like the ones MakerWorld hands out (M0 d and e). */
class MakerWorldFileTest {
    private val model = """<?xml version="1.0" encoding="UTF-8"?>
<model unit="millimeter" xml:lang="en-US" xmlns="http://schemas.microsoft.com/3dmanufacturing/core/2015/02">
 <metadata name="Application">BambuStudio-02.08.01.55</metadata>
 <metadata name="Title">Hook &amp; Loop</metadata>
 <metadata name="Designer">Someone</metadata>
 <metadata name="License">BY-NC-SA</metadata>
 <metadata name="ProfileTitle">0.2mm layer, 4 walls, 40% infill</metadata>
 <metadata name="DesignModelId">US0000000000ab</metadata>
 <metadata name="DesignProfileId">123456</metadata>
 <metadata name="Thumbnail_Middle"></metadata>
 <resources/>
</model>"""
    private val settings = """{"printer_settings_id": "Bambu Lab P2S 0.4 nozzle", "print_settings_id": "0.20mm Standard @BBL P2S",
        "different_settings_to_system": ["brim_type;sparse_infill_density;wall_loops", "", ""], "layer_height": "0.2"}"""
    private val slice = """<config><header/><plate><metadata key="index" value="1"/><metadata key="printer_model_id" value="N7"/>
        <metadata key="prediction" value="1603"/><metadata key="weight" value="12.40"/></plate></config>"""

    @Test
    fun aMakerWorldProject() {
        val f = MakerWorldFile.read(model, settings, null)
        assertTrue(f.fromMakerWorld)
        assertEquals("Hook & Loop", f.title)
        assertEquals("Someone", f.designer)
        assertEquals("BY-NC-SA", f.licence)
        assertEquals("0.2mm layer, 4 walls, 40% infill", f.profile)
        assertEquals("US0000000000ab", f.designModelId)
        assertEquals("123456", f.profileId)
        assertEquals("0.20mm Standard @BBL P2S", f.processPreset)
        assertEquals(listOf("brim_type", "sparse_infill_density", "wall_loops"), f.changedProcess)
        // Not sliced: the printer from its preset, no time or grams.
        assertEquals("P2S", f.printer)
        assertNull(f.seconds)
        assertNull(f.plates)
    }

    @Test
    fun slicedItSaysMore() {
        val f = MakerWorldFile.read(model, settings, slice)
        assertEquals("N7", f.printerCode)
        assertEquals("P2S", f.printer)
        assertEquals(1603L, f.seconds)
        assertEquals(12.4, f.grams)
        assertEquals(1, f.plates)
    }

    @Test
    fun anythingElseIsNothingMuch() {
        val plain = MakerWorldFile.read("<model><metadata name=\"Title\">box</metadata></model>", "not json", "")
        assertFalse(plain.fromMakerWorld)
        assertEquals("box", plain.title)
        assertNull(plain.printer)
        assertEquals(emptyList(), plain.changedProcess)
        assertFalse(MakerWorldFile.read(null, null, null).fromMakerWorld)
        assertEquals("X1 Carbon", BambuPrinterCodes.nameOf("BL-P001"))
        assertNull(BambuPrinterCodes.nameOf("Z9"))
    }
}
