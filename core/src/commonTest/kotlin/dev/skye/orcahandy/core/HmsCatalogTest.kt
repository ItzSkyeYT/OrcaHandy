package dev.skye.orcahandy.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HmsCatalogTest {
    // The shape of Bambu's answer (query.php, 11 Dec), with made-up texts.
    private val answer = """{"result":0,"t":1765460000,"ver":202612092234,"data":{
        "device_hms":{"ver":202612092234,"en":[
          {"ecode":"0700210000020002","intro":"AMS A Slot 2 is empty."},
          {"ecode":"0c00030000020001","intro":"Spaghetti may be forming."},
          {"ecode":"0500020000030012","intro":""}]},
        "device_error":{"ver":202612092234,"en":[{"ecode":"05024005","intro":"The AMS is not calibrated."}]}}}"""

    @Test
    fun bambusWordsForAMessageAndAnError() {
        val catalog = (HmsCatalog.parse(answer) as HmsCatalog.Parsed.Catalog).catalog
        assertEquals(202612092234L, catalog.version)
        assertEquals("AMS A Slot 2 is empty.", catalog.explain(PrinterAlert("0700_2100_0002_0002", AlertLevel.COMMON)))
        // Codes are matched whatever their case; an empty text is no text.
        assertEquals("Spaghetti may be forming.", catalog.explain(PrinterAlert("0C00_0300_0002_0001", AlertLevel.SERIOUS)))
        assertNull(catalog.explain(PrinterAlert("0500_0200_0003_0012", AlertLevel.INFO)))
        assertEquals("The AMS is not calibrated.", catalog.explainError(0x05024005))
        assertEquals(3, catalog.size)
    }

    @Test
    fun upToDateAndRefusals() {
        assertTrue(HmsCatalog.parse("""{"result":201}""") is HmsCatalog.Parsed.UpToDate)
        assertNull(HmsCatalog.parse("""{"result":1}"""))
        assertNull(HmsCatalog.parse("not json"))
    }

    @Test
    fun onlyThePrinterTypeGoesToBambu() {
        assertEquals("22E", HmsCatalog.printerType("22e00fake000001"))
        assertEquals("https://e.bambulab.com/query.php?lang=en&d=22E&v=0", HmsCatalog.url("22E", 0))
        assertEquals("https://e.bambulab.com/query.php?lang=en&d=22E&v=5", HmsCatalog.url("22E/../x", 5))
    }
}
