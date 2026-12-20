package dev.skye.orcahandy.core

import dev.skye.orcahandy.core.lan.LanPrinterConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test

class PhoneMoveTest {
    private val printer = LanPrinterConfig("id-1", "Test printer", "192.0.2.7", "22E00TEST000001", "testcode1", "ab".repeat(32))
    private val contents = PhoneMove.Contents(
        printers = listOf(printer),
        cameras = """{"v":1}""",
        settings = mapOf("theme_mode" to "DARK", "material_you" to false, "timelapse_interval_seconds" to 30L),
        queue = PrintQueue().add(QueuedPrint("q1", "id-1", "/cache/a.gcode.3mf", "a.gcode.3mf")).toJson(),
    )
    // Fewer rounds than the real 210 000, to keep the test quick; the format carries the count.
    private fun export(password: String) = PhoneMove.export(contents, password.toCharArray(), iterations = 20_000)

    @Test
    fun aMoveComesBackWhole() {
        val back = PhoneMove.import(export("correct horse"), "correct horse".toCharArray())
        assertEquals(contents, back)
    }

    @Test
    fun theAccessCodeIsNotReadableInTheFile() {
        val file = export("correct horse")
        assertFalse(String(file, Charsets.ISO_8859_1).contains("testcode1"))
        assertFalse(String(file, Charsets.ISO_8859_1).contains("22E00TEST"))
    }

    @Test
    fun aWrongPasswordOrAChangedFileIsRefused() {
        val file = export("correct horse")
        assertThrows(PhoneMove.CannotOpen::class.java) { PhoneMove.import(file, "wrong horse!".toCharArray()) }
        val changed = file.copyOf().also { it[it.size - 1] = (it[it.size - 1] + 1).toByte() }
        assertThrows(PhoneMove.CannotOpen::class.java) { PhoneMove.import(changed, "correct horse".toCharArray()) }
        assertThrows(PhoneMove.CannotOpen::class.java) { PhoneMove.import("not an export".toByteArray(), "correct horse".toCharArray()) }
        assertThrows(IllegalArgumentException::class.java) { PhoneMove.export(contents, "short".toCharArray()) }
    }
}
