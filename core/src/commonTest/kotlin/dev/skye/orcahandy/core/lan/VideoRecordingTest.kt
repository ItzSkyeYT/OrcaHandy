package dev.skye.orcahandy.core.lan

import dev.skye.orcahandy.core.ConnectionState
import dev.skye.orcahandy.core.JsonValue
import dev.skye.orcahandy.core.PrinterCommand
import dev.skye.orcahandy.core.PrinterId
import dev.skye.orcahandy.core.PrinterStatus
import dev.skye.orcahandy.core.PrinterState
import dev.skye.orcahandy.core.StrictJsonParser
import dev.skye.orcahandy.core.cloud.toCloudCommand
import dev.skye.orcahandy.core.render
import dev.skye.orcahandy.core.reported
import dev.skye.orcahandy.core.wantedValue
import dev.skye.orcahandy.core.withWanted
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The printer's own video of each print (it can fill a P2S's 8 GB drive mid-print). */
class VideoRecordingTest {
    private fun report(json: String) = BambuReport.read(StrictJsonParser.parse(json, 16) as JsonValue.Obj)

    @Test
    fun theReportSaysWhetherThePrinterRecords() {
        assertEquals(true, report("""{"ipcam":{"ipcam_record":"enable","timelapse":"disable"}}""").videoRecording)
        assertEquals(false, report("""{"ipcam":{"ipcam_record":"disable"}}""").videoRecording)
        // Not said, or a word this app doesn't know: unknown, so no switch is shown.
        assertNull(report("""{"ipcam":{"timelapse":"enable"}}""").videoRecording)
        assertNull(report("""{"ipcam":{"ipcam_record":"maybe"}}""").videoRecording)
        assertNull(report("""{"gcode_state":"IDLE"}""").videoRecording)
        assertEquals(JsonValue.Bool(false), BambuReport.cameraFields(report("""{"ipcam":{"ipcam_record":"disable"}}"""))["video_recording"])
    }

    @Test
    fun theReportSaysWhetherThePrinterMakesItsOwnTimelapse() {
        // Its own timelapse of the print (the print's "Timelapse" on): Bambu's video, offered next to OrcaHandy's (18 Dec).
        assertEquals(true, report("""{"ipcam":{"ipcam_record":"enable","timelapse":"enable"}}""").printerTimelapse)
        assertEquals(false, report("""{"ipcam":{"timelapse":"disable"}}""").printerTimelapse)
        assertNull(report("""{"ipcam":{"ipcam_record":"enable"}}""").printerTimelapse)
        assertEquals(JsonValue.Bool(true), BambuReport.cameraFields(report("""{"ipcam":{"timelapse":"enable"}}"""))["printer_timelapse"])
    }

    @Test
    fun theSwitchIsBambuStudiosCommand() {
        assertEquals("""{"command":"ipcam_record_set","control":"disable"}""", BambuReport.videoRecordingCommand(false).render())
        assertEquals("""{"command":"ipcam_record_set","control":"enable"}""", BambuReport.videoRecordingCommand(true).render())
        val cloud = PrinterCommand.SetVideoRecording(PrinterId("p"), false).toCloudCommand()
        assertEquals("set_video_recording", cloud.type)
        assertEquals(false, cloud.on)
    }

    @Test
    fun theSwitchFlipsAtOnceWhileThePrinterCatchesUp() {
        val command = PrinterCommand.SetVideoRecording(PrinterId("p"), false)
        assertEquals(0, command.wantedValue())
        val before = PrinterStatus(printerId = PrinterId("p"), connection = ConnectionState.CONNECTED, state = PrinterState.IDLE, observedAtEpochMs = 0, videoRecording = true)
        assertEquals(1, before.reported("video_recording"))
        assertEquals(false, before.withWanted(mapOf("video_recording" to 0)).videoRecording)
    }
}
