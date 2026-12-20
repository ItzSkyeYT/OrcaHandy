package dev.skye.orcahandy.core

import dev.skye.orcahandy.core.cloud.toCloudCommand
import dev.skye.orcahandy.core.lan.BambuMotion
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The printer's own calibrations (issue #11): Bambu Studio's `calibration` command and its rules here. */
class CalibrateTest {
    private val printer = PrinterId("p2s")

    @Test
    fun theOptionBitsAreBambuStudios() {
        // MachineObject::command_start_calibration: bit 1 bed levelling, 2 vibration, 3 motor noise.
        assertEquals(2, CalibrationOptions.bits(bedLeveling = true, vibration = false, motorNoise = false))
        assertEquals(4, CalibrationOptions.bits(bedLeveling = false, vibration = true, motorNoise = false))
        assertEquals(8, CalibrationOptions.bits(bedLeveling = false, vibration = false, motorNoise = true))
        assertEquals(14, PrinterCommand.Calibrate(printer, bedLeveling = true, vibration = true, motorNoise = true).optionBits)
    }

    @Test
    fun neverDuringAPrintPausedOrNotButIdleFinishedOrFailed() {
        val calibrate = PrinterCommand.Calibrate(printer, bedLeveling = true, vibration = true, motorNoise = false)
        for (state in listOf(PrinterState.PRINTING, PrinterState.PREPARING, PrinterState.PAUSED)) {
            assertNotNull(calibrate.motionProblem(state, nozzleCelsius = 25.0), "$state")
        }
        assertNotNull(calibrate.motionProblem(PrinterState.UNKNOWN, nozzleCelsius = 25.0))
        for (state in listOf(PrinterState.IDLE, PrinterState.FINISHED, PrinterState.FAILED)) {
            assertNull(calibrate.motionProblem(state, nozzleCelsius = 25.0), "$state")
        }
        // A move may still happen while paused, as before.
        assertNull(PrinterCommand.Home(printer).motionProblem(PrinterState.PAUSED, nozzleCelsius = 25.0))
    }

    @Test
    fun nothingChosenIsRefusedAndItIsNeverSentTwice() {
        assertNotNull(PrinterCommand.Calibrate(printer, false, false, false).validationProblem())
        assertNull(PrinterCommand.Calibrate(printer, false, true, false).validationProblem())
        assertTrue(PrinterCommand.Calibrate(printer, true, false, false).isMotion)
        assertTrue(PrinterCommand.Calibrate(printer, true, false, false).toCloudCommand().sendOnce)
    }

    @Test
    fun theRequestReadsBackAsTheSameCalibration() {
        val sent = PrinterCommand.Calibrate(printer, bedLeveling = true, vibration = false, motorNoise = true)
        val json = GatewayRequestEncoder.command("r1", sent)
        val envelope = GatewayEnvelopeDecoder.parseEnvelope(json)
        assertEquals("calibrate", envelope.type)
        assertEquals(sent, motionCommandOf(envelope, printer))
    }

    @Test
    fun theLanBodyIsStudiosAndMotorNoiseComesFromFunBitTen() {
        assertEquals("""{"command":"calibration","option":14}""", BambuMotion.calibrationBody(14).render())
        val fields = { json: String -> (StrictJsonParser.parse(json, 16) as JsonValue.Obj).fields }
        // The test P2S's real flags have bit 10 (Studio's is_support_motor_noise_cali).
        assertTrue(BambuMotion.support(fields("""{"fun":"64039FD1B3FF9CB7"}""")).motorNoiseCalibration)
        assertFalse(BambuMotion.support(fields("""{"fun":"3"}""")).motorNoiseCalibration)
    }
}
