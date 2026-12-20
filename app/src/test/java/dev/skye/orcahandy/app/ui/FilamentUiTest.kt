package dev.skye.orcahandy.app.ui

import androidx.compose.ui.graphics.Color
import dev.skye.orcahandy.app.filament.SpoolAmounts
import dev.skye.orcahandy.core.AmsKind
import dev.skye.orcahandy.core.AmsUnit
import dev.skye.orcahandy.core.FilamentCommand
import dev.skye.orcahandy.core.FilamentSetting
import dev.skye.orcahandy.core.FilamentSlot
import dev.skye.orcahandy.core.FilamentStatus
import dev.skye.orcahandy.core.FilamentStep
import dev.skye.orcahandy.core.PrinterId
import dev.skye.orcahandy.core.PrinterState
import dev.skye.orcahandy.core.SlotRef
import dev.skye.orcahandy.core.stats.SpoolLedger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FilamentUiTest {
    private val a2 = SlotRef(0, 1)
    private val spool = FilamentSlot(a2, present = true, type = "PLA", color = "0A2989FF", remainPercent = 21, rfid = true, spoolId = "S1")

    private fun ui(state: PrinterState = PrinterState.IDLE, canControl: Boolean = true) = FilamentUi(
        printerId = "p2s",
        printerName = "Workshop P2S",
        state = state,
        filament = FilamentStatus(units = listOf(AmsUnit(0, AmsKind.AMS_2_PRO, slots = listOf(spool)))),
        amounts = SpoolAmounts(grams = mapOf(SpoolLedger.keyOf("p2s", spool)!! to 210)),
        canControl = canControl,
    )

    @Test
    fun spoolColoursReadBambusRgba() {
        assertEquals(Color(0x0A, 0x29, 0x89), spoolColor("0A2989FF"))
        assertNull("no opacity: unset", spoolColor("FFFFFF00"))
        assertNull(spoolColor("nonsense"))
        assertEquals("0A2989FF", Color(0x0A, 0x29, 0x89).toRgba())
        assertEquals(24, BAMBU_PALETTE.size)
        assertTrue(BAMBU_PALETTE.all { spoolColor(it) != null })
    }

    @Test
    fun buttonsSayWhyTheyAreOff() {
        assertNull(ui().loadProblem(SlotRef(0, 1)))
        assertEquals("Not while it's printing.", ui(state = PrinterState.PRINTING).loadProblem(a2))
        assertEquals("Workshop P2S isn't taking commands right now.", ui(canControl = false).loadProblem(a2))
        assertEquals("Waiting for Workshop P2S to answer the last command.", ui().copy(busy = true).loadProblem(a2))
        assertEquals("Waiting for Workshop P2S to answer the last command.", ui().copy(busy = true).unloadProblem())
        assertEquals(210, ui().amounts.grams("p2s", spool))
    }

    @Test
    fun theWordsAreShort() {
        val printer = PrinterId("p2s")
        assertEquals("Loading A2", filamentSuccessText(FilamentCommand.Load(printer, a2)))
        assertEquals("Ext set to PETG", filamentSuccessText(FilamentCommand.SetSlot(printer, SlotRef(255, 0), FilamentSetting("GFG99", "", "PETG", "FF0000FF", 220, 270))))
        assertEquals("Heating the nozzle", FilamentStep.HEATING.words())
        assertEquals("2 h 10 min", hoursAndMinutes(130))
        assertEquals("45 min", hoursAndMinutes(45))
        assertEquals("8 h", hoursAndMinutes(480))
    }
}
