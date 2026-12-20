package dev.skye.orcahandy.core.lan

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PrintFileDetailsTest {
    private val sliceInfo = """<?xml version="1.0" encoding="UTF-8"?>
<config>
  <header><header_item key="X-BBL-Client-Type" value="slicer"/></header>
  <plate>
    <metadata key="index" value="1"/>
    <metadata key="prediction" value="2723"/>
    <metadata key="weight" value="12.34"/>
    <object identify_id="1" name="3DBenchy" skipped="false"/>
    <filament id="1" tray_info_idx="GFA00" type="PLA" color="#FF6A13" used_m="3.36" used_g="10.02"/>
  </plate>
  <plate>
    <metadata key="index" value="2"/>
    <metadata key="plater_name" value="Clips"/>
    <metadata key="prediction" value="600"/>
    <filament id="3" type="PETG" color="#000000FF" used_g="2"/>
    <filament id="1" type="PLA" color="#ffffff" used_g="1"/>
  </plate>
</config>""".encodeToByteArray()

    @Test
    fun platesAndTheirFilaments() {
        val details = PrintFileDetails.parse(sliceInfo, """{"filament_colour":["#FF6A13","#00FF00","#000000","#FFFFFF"]}""".encodeToByteArray())!!
        assertEquals(4, details.projectFilaments)
        assertEquals(listOf(1, 2), details.plates.map { it.index })
        val first = details.plates[0]
        assertEquals(2723L, first.predictionSeconds)
        assertEquals(12.34, first.weightGrams!!, 0.001)
        assertEquals(PlateFilament(1, "PLA", "FF6A13FF", "GFA00", 10.02), first.filaments.single())
        assertEquals("Metadata/plate_1.png", first.thumbnailPath)
        val second = details.plates[1]
        assertEquals("Clips", second.name)
        assertEquals(listOf(1, 3), second.filaments.map { it.id })
        assertEquals("FFFFFFFF", second.filaments[0].color)
    }

    @Test
    fun withoutTheSettingsTheHighestFilamentCounts() {
        assertEquals(3, PrintFileDetails.parse(sliceInfo, null)!!.projectFilaments)
    }

    @Test
    fun notAFileToTrust() {
        assertNull(PrintFileDetails.parse("<config/>".encodeToByteArray(), null))
        assertNull(PrintFileDetails.parse("not xml".encodeToByteArray(), null))
        val doctype = """<?xml version="1.0"?><!DOCTYPE x [<!ENTITY e SYSTEM "file:///etc/passwd">]><config><plate><metadata key="index" value="1"/></plate></config>"""
        assertNull(PrintFileDetails.parse(doctype.encodeToByteArray(), null), "no DTDs")
    }
}
