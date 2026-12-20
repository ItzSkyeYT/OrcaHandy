package dev.skye.orcahandy.core.log

import dev.skye.orcahandy.core.CloudPrintMode
import dev.skye.orcahandy.core.FilamentSlot
import dev.skye.orcahandy.core.JobFile
import dev.skye.orcahandy.core.JobSource
import dev.skye.orcahandy.core.NeededFilament
import dev.skye.orcahandy.core.PrintMapping
import dev.skye.orcahandy.core.PrintRequest
import dev.skye.orcahandy.core.PrinterId
import dev.skye.orcahandy.core.SlotRef
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class OrcaLogTest {
    private val lines = mutableListOf<Triple<OrcaLog.Level, String, String>>()

    @BeforeTest
    fun listen() {
        OrcaLog.sink = OrcaLog.Sink { level, tag, message -> lines += Triple(level, tag, message) }
    }

    @AfterTest
    fun stop() {
        OrcaLog.sink = null
    }

    @Test
    fun everyLineIsRedactedBeforeItIsWritten() {
        OrcaLog.i("OrcaTest", """sent {"access_code":"12345678"} to rtsps://bblp:12345678@192.0.2.10:322/x""")
        assertEquals(1, lines.size)
        assertFalse("12345678" in lines[0].third, lines[0].third)
        assertEquals("OrcaTest", lines[0].second)
        assertEquals(OrcaLog.Level.INFO, lines[0].first)
    }

    @Test
    fun anErrorsTraceIsRedactedToo() {
        OrcaLog.w("OrcaTest", "upload failed", IllegalStateException("refused for token=abcdef123456"))
        assertTrue("upload failed" in lines.single().third)
        assertTrue("IllegalStateException" in lines.single().third)
        assertFalse("abcdef123456" in lines.single().third, lines.single().third)
    }

    @Test
    fun aFailureHasItsTraceOnlyTheFirstTime() {
        val error = IllegalArgumentException("bad plate")
        OrcaLog.failed("OrcaTest", "reading the plate (first-time test)", error)
        OrcaLog.failed("OrcaTest", "reading the plate (first-time test)", error)
        assertEquals(2, lines.size)
        assertTrue("reading the plate (first-time test) failed: IllegalArgumentException: bad plate" in lines[0].third)
        assertTrue(lines[0].third.lines().size > 1, "the first one has its trace")
        assertTrue(lines[1].third.endsWith("(again)"), lines[1].third)
        assertEquals(1, lines[1].third.lines().size)
    }

    @Test
    fun cancellationIsNotAFailure() {
        OrcaLog.failed("OrcaTest", "waiting", CancellationException("left the screen"))
        assertTrue(lines.isEmpty())
    }

    @Test
    fun logFailureLogsAndGivesTheResultBack() {
        val failed = runCatching<Int> { error("no file") }
        // Result is a value class: the same result comes back, equal (not the same box).
        assertEquals(failed, failed.logFailure("OrcaTest", "opening the file (logFailure test)"))
        assertTrue("opening the file (logFailure test) failed: IllegalStateException: no file" in lines.single().third)
        val fine = runCatching { 3 }
        assertEquals(fine, fine.logFailure("OrcaTest", "never"))
        assertEquals(1, lines.size)
    }

    @Test
    fun withNoSinkNothingHappens() {
        OrcaLog.sink = null
        OrcaLog.e("OrcaTest", "nobody hears this", RuntimeException("x"))
        assertTrue(lines.isEmpty())
    }

    @Test
    fun aPrintRequestCarriesTheMappingExactlyAsSent() {
        val mapping = PrintMapping(projectFilaments = 3, picks = mapOf(1 to SlotRef(0, 0), 3 to SlotRef(1, 0)))
        val request = PrintRequest(
            PrinterId("p1"), JobFile("/cache/cube.3mf", "cube.3mf", 2048, JobSource.PRINTER_STORAGE), CloudPrintMode.LAN_FIRST,
            confirmUploadToCloud = false, useAms = true, plate = 2, mapping = mapping, timelapse = true,
        )
        val line = LogWords.request(request)
        assertTrue("file \"cube.3mf\" (PRINTER_STORAGE, id /cache/cube.3mf, 2.0 KB), plate 2" in line, line)
        assertTrue("use_ams=true" in line && "timelapse=true" in line && "bed_leveling=true" in line, line)
        assertTrue("ams_mapping=[0,-1,4]" in line, line)
        assertTrue("""ams_mapping2=[{"ams_id":0,"slot_id":0},{"ams_id":255,"slot_id":255},{"ams_id":1,"slot_id":0}]""" in line, line)
        assertTrue("(3 project filaments)" in line, line)
        assertEquals("no ams_mapping (the printer picks)", LogWords.mapping(null))
    }

    @Test
    fun whatWasNeededAndWhatWasPicked() {
        val needed = listOf(
            NeededFilament(1, "PLA", "FFFFFF", "GFA00", 12.34),
            NeededFilament(2, "PETG", "000000", null, null),
            NeededFilament(3, "PLA", "FF0000", null, 3.0),
        )
        val spools = mapOf(
            SlotRef(0, 1) to FilamentSlot(SlotRef(0, 1), present = true, type = "PLA", name = "PLA Basic", filamentId = "GFA00", color = "FFFFFFFF", remainPercent = 80, rfid = true),
            SlotRef(0, 2) to FilamentSlot(SlotRef(0, 2), present = true, type = "PLA", color = "000000FF"),
        )
        val line = LogWords.needs(needed, mapOf(1 to SlotRef(0, 1), 2 to SlotRef(0, 2))) { spools[it] }
        assertEquals(
            "1 PLA #FFFFFF GFA00 12.3 g -> A2 PLA Basic PLA GFA00 #FFFFFFFF 80% tag; " +
                "2 PETG #000000 -> A3 PLA #000000FF (other material); " +
                "3 PLA #FF0000 3.0 g -> nothing picked",
            line,
        )
    }

    @Test
    fun printErrorsAreWrittenAsBambusAppsWriteThem() {
        assertEquals("0700_8011", CodeWords.printErrorCode(0x07008011))
        assertEquals("print_error 0300_400C", CodeWords.describePrintError(null, 0x0300400C))
        CodeWords.printErrors = { _, code -> if (code == 0x07008011L) "Failed to get AMS mapping table" else null }
        try {
            assertEquals("print_error 0700_8011: Failed to get AMS mapping table", CodeWords.describePrintError("01P00A123456789", 0x07008011))
        } finally {
            CodeWords.printErrors = null
        }
    }
}
