package dev.skye.orcahandy.app.report

import dev.skye.orcahandy.app.AppearanceSettings
import dev.skye.orcahandy.app.CameraAutoStart
import dev.skye.orcahandy.app.CameraSettings
import dev.skye.orcahandy.app.ThemeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The report's layout: the build and the phone, the person's words, the settings and state, then the log. */
class ProblemReportTest {
    private val head = ProblemReport.Head(
        build = "1.1 (6, release)",
        phone = "samsung SM-A566B, Android 16 (API 36)",
        madeAt = "2026-12-17 14:20 +0000",
        phoneNow = "Wi-Fi, not metered; battery saver off",
    )

    private val sections = listOf(
        ProblemReport.Section("Settings", listOf("* = not the default", "* theme dark", "At default: Material You on")),
        ProblemReport.Section("Printers", listOf("Workshop P2S …6789: P2S, firmware 01.01.01.00, CONNECTED", "  AMS: A (AMS_2_PRO): A1 PLA #FFFFFFFF")),
        ProblemReport.Section("Empty", emptyList()),
    )

    @Test
    fun settingsComeFirstThenTheLog() {
        val top = ProblemReport.top(head, "The print failed at the start.", sections)
        val report = ProblemReport.full(top, "Log, oldest first (1 file, 2.0 KB):", listOf("2026-12-17 14:12:03.123  1234  1250 I OrcaPrint: start asked"))
        val order = listOf(
            "OrcaHandy 1.1 (6, release)",
            "samsung SM-A566B, Android 16 (API 36)",
            "Phone now: Wi-Fi, not metered; battery saver off",
            "Made 2026-12-17 14:20 +0000",
            "What happened:\nThe print failed at the start.",
            "Settings:\n* = not the default\n* theme dark",
            "Printers:\nWorkshop P2S …6789",
            "Log, oldest first",
            "I OrcaPrint: start asked",
        ).map { report.indexOf(it) }
        assertTrue("every part is there: $order\n$report", order.none { it < 0 })
        assertEquals("in that order:\n$report", order.sorted(), order)
        assertFalse("an empty section is left out", "Empty:" in report)
        assertTrue("a blank line between parts", "Made 2026-12-17 14:20 +0000\n\nWhat happened:" in report)
    }

    @Test
    fun noWordsNoHeading() {
        val top = ProblemReport.top(head, "   ", sections)
        assertFalse("What happened" in top)
        assertTrue(top.startsWith("OrcaHandy 1.1 (6, release)\n"))
    }

    @Test
    fun secretsAreTakenOutOfTheWholeReport() {
        val top = ProblemReport.top(head, "my code is access_code=12345678, mail me at robin@example.com", sections)
        val report = ProblemReport.full(top, "Log:", listOf("""2026-12-17 14:12:03.123  1 1 I OrcaCloud: {"token":"abcdef"}"""))
        assertFalse("12345678" in report)
        assertFalse("robin@example.com" in report)
        assertFalse("abcdef" in report)
    }

    @Test
    fun settingsChangedFromTheirDefaultComeFirstWithAStar() {
        val lines = ProblemReport.settings(
            listOf(
                ProblemReport.Setting("theme", "dark", changed = true),
                ProblemReport.Setting("Material You", "on", changed = false),
                ProblemReport.Setting("pure black", "off", changed = false),
                ProblemReport.Setting("timelapse", "every layer", changed = true),
            ),
        )
        assertEquals(listOf("* = not the default", "* theme dark", "* timelapse every layer", "At default: Material You on, pure black off"), lines)
        assertEquals("None changed from the default.", ProblemReport.settings(listOf(ProblemReport.Setting("theme", "system", false))).first())
    }

    @Test
    fun longListsWrap() {
        val lines = ProblemReport.wrapped("At default: ", List(12) { "setting number $it off" })
        assertTrue(lines.size > 1)
        lines.dropLast(1).forEach { assertTrue("$it ends with its comma", it.endsWith(",")) }
        lines.drop(1).forEach { assertTrue(it.startsWith("  ")) }
        assertTrue(lines.all { it.length <= ProblemReport.WIDTH + 1 })
    }

    @Test
    fun theCopyKeepsOrcaHandysLinesAndWarningsFromTheEnd() {
        val log = listOf(
            "2026-12-17 14:12:03.123  1234  1250 D ViewRootImpl: touch",
            "2026-12-17 14:12:03.200  1234  1250 I OrcaPrint: start asked on Workshop P2S",
            "2026-12-17 14:12:03.300  1234  1250 W System.err: java.io.IOException: refused",
            "\tat dev.skye.orcahandy.Foo.bar(Foo.kt:12)",
            "2026-12-17 14:12:03.400  1234  1250 I chromium: page drawn",
            "2026-12-17 14:12:04.000  1234  1250 W OrcaPrinter: Workshop P2S …6789: print_error 0700_8011: Failed to get AMS mapping table",
        )
        val kept = ProblemReport.forCopy(log)
        assertEquals(listOf(log[1], log[2], log[3], log[5]), kept)
        val copy = ProblemReport.fitted("TOP", log)
        assertTrue(copy.startsWith("TOP\n\nLog, OrcaHandy's own lines and every warning (4 lines"))
        assertTrue(copy.endsWith("Failed to get AMS mapping table"))
    }

    @Test
    fun theCopyFitsItsLimitAndSaysWhatWasLeftOut() {
        val log = List(5000) { i -> "2026-12-17 14:12:03.123  1234  1250 I OrcaPrinter: line $i " + "x".repeat(60) }
        val copy = ProblemReport.fitted("TOP", log, limit = 20_000)
        assertTrue(copy.length <= 20_000)
        assertTrue("the newest line is kept", copy.endsWith("line 4999 " + "x".repeat(60)))
        assertTrue(Regex("""the last \d+ \(\d+ earlier ones left out; the file has every line\)""").containsMatchIn(copy))
        assertTrue("the top is never cut", copy.startsWith("TOP\n\n"))
    }

    @Test
    fun theAppsSettingsWithTheirDefaults() {
        val items = ReportFacts.settingItems(AppearanceSettings(), CameraSettings(), printStart = false)
        assertTrue("nothing changed on a new phone", items.none { it.changed })
        val changed = ReportFacts.settingItems(
            AppearanceSettings(theme = ThemeMode.DARK),
            CameraSettings(autoStart = CameraAutoStart.ALWAYS, mediaFolder = "content://com.android.externalstorage.documents/tree/primary%3AMel"),
            printStart = true,
        ).filter { it.changed }.map { "${it.label} ${it.value}" }
        assertEquals(listOf("start prints from this phone on", "theme dark", "camera starts always", "media to a folder"), changed)
    }

    @Test
    fun aFailedPrintsMessageGivesBackItsCode() {
        assertEquals(0x07008011L, ReportFacts.printErrorOf("Error 0700-8011"))
        assertNull(ReportFacts.printErrorOf("Heating the bed"))
        assertNull(ReportFacts.printErrorOf(null))
    }
}
