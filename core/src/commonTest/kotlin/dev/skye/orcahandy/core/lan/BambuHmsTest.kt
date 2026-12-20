package dev.skye.orcahandy.core.lan

import dev.skye.orcahandy.core.AlertLevel
import dev.skye.orcahandy.core.JsonValue
import dev.skye.orcahandy.core.PrinterAlert
import dev.skye.orcahandy.core.StrictJsonParser
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BambuHmsTest {
    @Test
    fun theWikisHmsHomeIsToldApartFromACodesPage() {
        // Where e.bambulab.com sent these on 13 Dec 2026.
        assertTrue(PrinterAlert.isHmsHome("https://wiki.bambulab.com/en/hms/home"))
        assertTrue(PrinterAlert.isHmsHome("https://wiki.bambulab.com/zh/hms/home/"))
        assertTrue(!PrinterAlert.isHmsHome("https://wiki.bambulab.com/en/x1/troubleshooting/hmscode/0700_0100_0001_0001"))
        assertTrue(!PrinterAlert.isHmsHome(null))
        assertTrue(!PrinterAlert.isHmsHome("https://example.com/en/hms/home"))
    }

    /** Bambu's wiki example: 0500_0500_0001_0007 is module 05, part 05, level 1 (fatal), message 7. */
    @Test
    fun codesAreWrittenAsBambuWritesThem() {
        val alert = BambuHms.alert(attr = 0x05000500L, code = 0x00010007L)
        assertEquals(PrinterAlert("0500_0500_0001_0007", AlertLevel.FATAL), alert)
        assertEquals("Mainboard", alert.part)
        assertEquals("https://e.bambulab.com/index.php?e=0500050000010007&s=device_hms&lang=en", alert.helpUrl)
        assertEquals(PrinterAlert("0C00_0300_0002_0001", AlertLevel.SERIOUS), BambuHms.alert(201327360L, 131073L))
        assertEquals(AlertLevel.UNKNOWN, BambuHms.alert(0x07000000L, 0x00090001L).level, "an unknown level reads as unknown")
    }

    @Test
    fun theReportsListIsReadClearedAndBounded() {
        fun hms(text: String) = (StrictJsonParser.parse("""{"hms":$text}""", 16) as JsonValue.Obj).fields["hms"]
        assertNull(BambuHms.read(null), "no list: nothing known")
        assertEquals(emptyList<PrinterAlert>(), BambuHms.read(hms("[]")))
        val read = BambuHms.read(hms("""[{"attr":201327360,"code":131073},{"attr":201327360,"code":131073},{"attr":"x"},{"code":1},7]"""))!!
        assertEquals(listOf(PrinterAlert("0C00_0300_0002_0001", AlertLevel.SERIOUS)), read, "duplicates and broken entries left out")
        val many = (0 until 50).joinToString(",", "[", "]") { """{"attr":${0x07000000 + it},"code":196609}""" }
        assertTrue(BambuHms.read(hms(many))!!.size <= 32)
    }

    @Test
    fun alertsTravelToTheStatusAndBack() {
        val report = StrictJsonParser.parse("""{"gcode_state":"IDLE","hms":[{"attr":201327360,"code":131073}]}""", 16) as JsonValue.Obj
        val fields = BambuReport.motionFields(BambuReport.read(report))
        val alerts = (fields["alerts"] as JsonValue.Arr).items
        assertEquals(1, alerts.size)
        assertEquals(JsonValue.Str("0C00_0300_0002_0001"), (alerts[0] as JsonValue.Obj).fields["code"])
        assertEquals(JsonValue.Str("SERIOUS"), (alerts[0] as JsonValue.Obj).fields["level"])
    }
}
