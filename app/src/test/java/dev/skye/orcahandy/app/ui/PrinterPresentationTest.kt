package dev.skye.orcahandy.app.ui

import dev.skye.orcahandy.core.Axis
import dev.skye.orcahandy.core.ConnectionState
import dev.skye.orcahandy.core.PrinterId
import dev.skye.orcahandy.core.PrinterState
import dev.skye.orcahandy.core.PrinterStatus
import dev.skye.orcahandy.core.PrinterSummary
import java.time.ZoneId
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PrinterPresentationTest {
    private val id = PrinterId("p")
    private val now = 1_765_022_400_000L // 2025-12-06 13:00 Paris
    private val paris = ZoneId.of("Europe/Paris")

    private fun summary(connection: ConnectionState = ConnectionState.CONNECTED, state: PrinterState = PrinterState.IDLE) =
        PrinterSummary(id, "Workshop", "X", connection, state)

    private fun status(
        state: PrinterState,
        connection: ConnectionState = ConnectionState.CONNECTED,
        observedAt: Long = now,
        progress: Int? = null,
        remaining: Long? = null,
    ) = PrinterStatus(
        printerId = id,
        connection = connection,
        state = state,
        jobName = "Bracket",
        progressPercent = progress,
        layer = 40,
        totalLayers = 100,
        remainingSeconds = remaining,
        nozzleCelsius = 219.6,
        nozzleTargetCelsius = 220,
        bedCelsius = 24.0,
        bedTargetCelsius = 0,
        observedAtEpochMs = observedAt,
    )

    private fun present(summary: PrinterSummary, status: PrinterStatus?) =
        presentPrinter(summary, status, now, paris, Locale.UK)

    @Test
    fun motionIsGreyedWhileAPrintRunsButAllowedWhilePaused() {
        val printing = present(summary(), status(PrinterState.PRINTING, progress = 40))
        assertFalse(printing.canMove)
        assertEquals("Pause the print to move things.", printing.moveNote)
        assertFalse(present(summary(), status(PrinterState.PREPARING)).canMove)
        for (state in listOf(PrinterState.IDLE, PrinterState.PAUSED, PrinterState.FINISHED, PrinterState.FAILED)) {
            val ui = present(summary(), status(state))
            assertTrue(state.name, ui.canMove)
            assertNull(ui.moveNote)
        }
        val offline = present(summary(ConnectionState.DISCONNECTED), status(PrinterState.IDLE, ConnectionState.DISCONNECTED))
        assertFalse(offline.canMove)
        assertEquals("Workshop isn't connected.", offline.moveNote)
        val refusing = present(summary(), status(PrinterState.IDLE).copy(controlsAvailable = false, controlsNote = "Developer Mode"))
        assertFalse(refusing.canMove)
        assertEquals("Developer Mode", refusing.moveNote)
        assertFalse("not reported yet", present(summary(), status(PrinterState.UNKNOWN)).canMove)
        // Old news: a print may have started meanwhile from the printer's screen, Handy or Studio.
        val stale = present(summary(), status(PrinterState.IDLE, observedAt = now - STALE_AFTER_MS - 1))
        assertTrue(stale.isStale)
        assertFalse(stale.canMove)
        assertEquals("Waiting for Workshop to update.", stale.moveNote)
    }

    @Test
    fun aNameEndingInASpaceIsShownWithout() {
        // "Workshop P2S " as Bambu Handy saved it: lines built around it got a double space.
        assertEquals("Workshop P2S", present(summary().copy(name = "Workshop P2S "), status(PrinterState.IDLE)).name)
    }

    @Test
    fun homedAxesAndBedSlingersReachTheMovePage() {
        val p2s = present(summary().copy(model = "Bambu Lab P2S"), status(PrinterState.IDLE).copy(homedAxes = setOf(Axis.X)))
        assertEquals(setOf(Axis.X), p2s.homedAxes)
        assertFalse(p2s.bedSlinger)
        assertTrue(present(summary().copy(model = "Bambu Lab A1 mini"), status(PrinterState.IDLE)).bedSlinger)
        assertNull(present(summary(), status(PrinterState.IDLE)).homedAxes)
    }

    @Test
    fun turningTheLightOffMidPrintAsksFirst() {
        val printing = present(summary(), status(PrinterState.PRINTING, progress = 40)).copy(lightOn = true)
        assertTrue(printing.printInProgress)
        assertTrue(shouldWarnBeforeLightOff(printing, notAgainFor = null))
        // Paused and preparing count too: the print is still under way.
        assertTrue(shouldWarnBeforeLightOff(present(summary(), status(PrinterState.PAUSED)).copy(lightOn = true), null))
        assertTrue(shouldWarnBeforeLightOff(present(summary(), status(PrinterState.PREPARING)).copy(lightOn = true), null))
    }

    @Test
    fun theLightIsNeverHeldUpWhenThereIsNothingToWarnAbout() {
        val printing = present(summary(), status(PrinterState.PRINTING, progress = 40))
        // Turning it on, or a light whose state is unknown: no question.
        assertFalse(shouldWarnBeforeLightOff(printing.copy(lightOn = false), null))
        assertFalse(shouldWarnBeforeLightOff(printing.copy(lightOn = null), null))
        // No print under way.
        for (state in listOf(PrinterState.IDLE, PrinterState.FINISHED, PrinterState.FAILED)) {
            val ui = present(summary(), status(state)).copy(lightOn = true)
            assertFalse(ui.printInProgress)
            assertFalse(shouldWarnBeforeLightOff(ui, null))
        }
    }

    @Test
    fun dontAskAgainHoldsForThisPrintOnly() {
        val printing = present(summary(), status(PrinterState.PRINTING, progress = 40)).copy(lightOn = true)
        val fine = printing.lightWarningKey
        assertFalse(shouldWarnBeforeLightOff(printing, notAgainFor = fine))
        // The next print (another job) asks again.
        val next = printing.copy(job = printing.job?.copy(name = "Hinge"))
        assertTrue(shouldWarnBeforeLightOff(next, notAgainFor = fine))
    }

    @Test
    fun aPrintingPrinterShowsProgressTimesAndControls() {
        val ui = present(summary(), status(PrinterState.PRINTING, progress = 40, remaining = 92 * 60))

        assertEquals("Printing", ui.statusLabel)
        assertEquals(StatusTone.ACTIVE, ui.tone)
        val job = checkNotNull(ui.job)
        assertEquals(0.4f, checkNotNull(job.progress), 0.0001f)
        assertEquals("40%", job.percentText)
        assertEquals("1 h 32 min left", job.remainingText)
        assertEquals("Done 14:32", job.etaText)
        assertEquals("Layer 40 of 100", job.layerText)
        assertTrue(ui.canPause)
        assertTrue(ui.canStop)
        assertFalse(ui.canResume)
        assertFalse(ui.canStartPrint)
        assertEquals("220°", ui.nozzle?.current)
        assertEquals("At 220°", ui.nozzle?.target)
        assertEquals("Off", ui.bed?.target)
        assertEquals("Updated just now", ui.updatedText)
    }

    @Test
    fun aPausedPrintHasNoFinishTimeButCanResume() {
        val ui = present(summary(), status(PrinterState.PAUSED, progress = 40, remaining = 600))

        assertEquals(StatusTone.PAUSED, ui.tone)
        assertNull(ui.job?.etaText)
        assertEquals("10 min left", ui.job?.remainingText)
        assertTrue(ui.canResume)
        assertFalse(ui.canPause)
        assertTrue(ui.canStop)
    }

    @Test
    fun preparingWithoutProgressHasNoPercentage() {
        val ui = present(summary(), status(PrinterState.PREPARING, progress = 0, remaining = 600))

        assertEquals("Preparing", ui.statusLabel)
        assertNull(ui.job?.progress)
        assertTrue(ui.canPause)
    }

    @Test
    fun finishedShowsTheJobAndAllowsANewPrint() {
        val ui = present(summary(), status(PrinterState.FINISHED, progress = 100, remaining = 0))

        assertEquals(StatusTone.SUCCESS, ui.tone)
        assertEquals("100%", ui.job?.percentText)
        assertNull(ui.job?.remainingText)
        assertTrue(ui.canStartPrint)
        assertFalse(ui.canStop)
    }

    @Test
    fun offlinePrintersHideTheJobAndPrintActions() {
        val fromSummary = present(summary(ConnectionState.DISCONNECTED, PrinterState.UNKNOWN), null)
        val fromStatus = present(summary(), status(PrinterState.PRINTING, connection = ConnectionState.DISCONNECTED, progress = 50))

        for (ui in listOf(fromSummary, fromStatus)) {
            assertEquals("Offline", ui.statusLabel)
            assertEquals(StatusTone.OFFLINE, ui.tone)
            assertFalse(ui.isOnline)
            assertNull(ui.job)
            assertFalse(ui.canPause || ui.canResume || ui.canStop || ui.canStartPrint)
        }
        // Nothing known at all: no settings either.
        assertNull(fromSummary.nozzle)
        assertFalse(fromSummary.canSetTemperature || fromSummary.canToggleLight || fromSummary.canSetFans)
        assertEquals("Reconnecting", present(summary(ConnectionState.RECONNECTING), null).statusLabel)
    }

    @Test
    fun whileReconnectingSettingsStayUsableOnTheLastKnownValues() {
        // A change made while the printer is away waits for it (up to 10 s) and goes out on connect.
        val ui = present(summary(), status(PrinterState.IDLE, connection = ConnectionState.RECONNECTING))
        assertFalse(ui.isOnline)
        assertTrue(ui.canSetTemperature && ui.canToggleLight && ui.canSetFans)
        assertFalse(ui.canStartPrint)
        val refused = present(summary(), status(PrinterState.IDLE, connection = ConnectionState.RECONNECTING).copy(controlsAvailable = false))
        assertFalse(refused.canSetTemperature)
    }

    @Test
    fun aStageThatRepeatsTheStatusIsDropped() {
        val repeated = present(summary(), status(PrinterState.PAUSED, progress = 40).copy(message = "Paused"))
        val informative = present(summary(), status(PrinterState.PREPARING).copy(message = "Heating"))

        assertNull(repeated.stage)
        assertEquals("Heating", informative.stage)
    }

    @Test
    fun theSummaryCountsWhatMattersAndSkipsZeros() {
        val printing = present(summary(), status(PrinterState.PRINTING, progress = 5))
        val paused = present(summary(), status(PrinterState.PAUSED, progress = 5))
        val idle = present(summary(), status(PrinterState.IDLE))
        val finished = present(summary(), status(PrinterState.FINISHED, progress = 100))
        val offline = present(summary(ConnectionState.DISCONNECTED), null)

        assertEquals("1 printing  ·  1 paused  ·  2 ready  ·  1 offline", summarize(listOf(printing, paused, idle, finished, offline)))
        assertEquals("2 ready", summarize(listOf(idle, finished)))
        assertEquals("No printers", summarize(emptyList()))
    }

    @Test
    fun aPrinterThatRefusesCommandsShowsStatusButNoControls() {
        val ui = present(
            summary(),
            status(PrinterState.PRINTING, progress = 40, remaining = 600)
                .copy(controlsAvailable = false, controlsNote = "Turn on Developer Mode."),
        )

        assertEquals("Printing", ui.statusLabel)
        assertEquals("40%", ui.job?.percentText)
        assertFalse(ui.canPause || ui.canStop || ui.canSetTemperature || ui.canStartPrint)
        assertEquals("Turn on Developer Mode.", ui.controlsNote)
        assertNull(present(summary(), status(PrinterState.PRINTING)).controlsNote)
    }

    @Test
    fun anOldStatusIsMarkedStale() {
        val fresh = present(summary(), status(PrinterState.IDLE, observedAt = now - STALE_AFTER_MS))
        val stale = present(summary(), status(PrinterState.IDLE, observedAt = now - STALE_AFTER_MS - 1))

        assertFalse(fresh.isStale)
        assertTrue(stale.isStale)
        assertEquals("Updated 30 s ago", stale.updatedText)
    }

    @Test
    fun theLiveStatusWinsOverTheListSummary() {
        val ui = present(summary(state = PrinterState.IDLE), status(PrinterState.PRINTING, progress = 5))

        assertEquals("Printing", ui.statusLabel)
    }

    @Test
    fun heatingIsDetectedFromTheGapToTarget() {
        val heating = present(summary(), status(PrinterState.PREPARING).copy(nozzleCelsius = 150.0))
        val ready = present(summary(), status(PrinterState.PREPARING).copy(nozzleCelsius = 218.0))

        assertTrue(checkNotNull(heating.nozzle).isHeating)
        assertEquals("Heating to 220°", heating.nozzle?.target)
        assertFalse(checkNotNull(ready.nozzle).isHeating)
        assertEquals(HeatTrend.HOLDING, ready.nozzle?.trend)
        assertFalse("a heater that is off is not heating", checkNotNull(ready.bed).isHeating)
    }

    @Test
    fun aTargetBelowTheReadingIsCoolingNotHeating() {
        // 22° with a 5° target said "Heating", then 35° with a 2° target "Cooling to 2°": a target under room
        // temperature is a heater that's off.
        val below = present(summary(), status(PrinterState.IDLE).copy(nozzleCelsius = 22.0, nozzleTargetCelsius = 5))
        assertEquals(HeatTrend.OFF, below.nozzle?.trend)
        assertEquals("Off", below.nozzle?.target)
        val afterAPrint = present(summary(), status(PrinterState.FINISHED).copy(nozzleCelsius = 35.0, nozzleTargetCelsius = 2))
        assertEquals("Off", afterAPrint.nozzle?.target)
        val stillHot = present(summary(), status(PrinterState.FINISHED).copy(nozzleCelsius = 150.0, nozzleTargetCelsius = 2))
        assertEquals("Off · cooling down", stillHot.nozzle?.target)
        // A real low target still reads as one.
        val warmBed = present(summary(), status(PrinterState.IDLE).copy(bedCelsius = 60.0, bedTargetCelsius = 35))
        assertEquals("Cooling to 35°", warmBed.bed?.target)

        val warmButOff = present(summary(), status(PrinterState.IDLE).copy(bedCelsius = 58.0, bedTargetCelsius = 0))
        assertEquals(HeatTrend.COOLING, warmButOff.bed?.trend)
        assertEquals("Off · cooling down", warmButOff.bed?.target)

        val coldAndOff = present(summary(), status(PrinterState.IDLE).copy(bedCelsius = 21.0, bedTargetCelsius = 0))
        assertEquals(HeatTrend.OFF, coldAndOff.bed?.trend)
    }

    @Test
    fun modelAndFirmwareShowWhicheverIsKnown() {
        val withBoth = PrinterSummary(id, "My P2S", "Bambu Lab P2S", ConnectionState.CONNECTED, PrinterState.IDLE, firmware = "01.03.00.00")
        assertEquals("Bambu Lab P2S · firmware 01.03.00.00", presentPrinter(withBoth, null, now, paris, Locale.UK).modelAndFirmware)
        assertEquals("X", presentPrinter(summary(), null, now, paris, Locale.UK).modelAndFirmware)
        val neither = PrinterSummary(id, "Workshop", null, ConnectionState.CONNECTED, PrinterState.IDLE)
        assertNull(presentPrinter(neither, null, now, paris, Locale.UK).modelAndFirmware)
    }

    @Test
    fun anOfflinePrinterSaysWhyWhenTheBackendKnows() {
        val down = summary(ConnectionState.DISCONNECTED)
        val wrongCode = status(PrinterState.UNKNOWN, ConnectionState.DISCONNECTED).copy(message = "Wrong access code.")
        val printer = presentPrinter(down, wrongCode, now, paris, Locale.UK)
        assertEquals("Wrong access code.", printer.offlineReason)
        assertEquals("Wrong access code", printer.offlineHeadline)

        val changed = wrongCode.copy(message = "Printer identity changed. Its certificate is new.")
        assertEquals("Printer identity changed", presentPrinter(down, changed, now, paris, Locale.UK).offlineHeadline)

        assertEquals("Not reachable", presentPrinter(down, null, now, paris, Locale.UK).offlineHeadline)
        // Online, the message is the printer's stage, not a reason for being offline.
        val online = status(PrinterState.PREPARING).copy(message = "Heating the bed")
        assertNull(presentPrinter(summary(), online, now, paris, Locale.UK).offlineReason)
    }

    @Test
    fun aFailedPrintsErrorInBambusWords() {
        val words = { code: Long -> if (code == 0x07008011L) "Failed to get AMS mapping table; please select Resume to retry." else null }
        assertEquals("Failed to get AMS mapping table (0700-8011)", errorInWords("Error 0700-8011", words))
        // Words not on the phone yet, or not an error: as it was.
        assertEquals("Error 0300-4000", errorInWords("Error 0300-4000", words))
        assertEquals("Changing filament", errorInWords("Changing filament", words))
        assertEquals(null, errorInWords(null, words))
    }
}
