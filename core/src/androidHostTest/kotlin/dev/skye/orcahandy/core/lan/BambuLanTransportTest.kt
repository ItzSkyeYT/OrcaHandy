package dev.skye.orcahandy.core.lan

import dev.skye.orcahandy.core.Axis
import dev.skye.orcahandy.core.BridgePrinterGateway
import dev.skye.orcahandy.core.ConnectionState
import dev.skye.orcahandy.core.GatewayEvent
import dev.skye.orcahandy.core.GatewayException
import dev.skye.orcahandy.core.JsonValue
import dev.skye.orcahandy.core.PrinterCommand
import dev.skye.orcahandy.core.PrinterId
import dev.skye.orcahandy.core.PrinterRepository
import dev.skye.orcahandy.core.PrinterState
import dev.skye.orcahandy.core.PrinterStatus
import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class BambuReportTest {
    private fun obj(json: String) = dev.skye.orcahandy.core.StrictJsonParser.parse(json, 64) as JsonValue.Obj

    @Test
    fun aClassicReportMapsToTheAppsStatus() {
        val snapshot = BambuReport.read(
            obj(
                """{"gcode_state":"RUNNING","subtask_name":"Bracket","mc_percent":42,"mc_remaining_time":95,"layer_num":120,
                    "total_layer_num":300,"stg_cur":0,"nozzle_temper":219.6875,"nozzle_target_temper":220,"bed_temper":59.9,
                    "bed_target_temper":60,"fun":"193FF9CB7"}""",
            ),
        )

        assertEquals(PrinterState.PRINTING, snapshot.state)
        assertEquals("Bracket", snapshot.jobName)
        assertEquals(42, snapshot.progressPercent)
        assertEquals("mc_remaining_time is in minutes", 95L * 60, snapshot.remainingSeconds)
        assertEquals(120, snapshot.layer)
        assertEquals(219.6875, snapshot.nozzleCelsius!!, 0.0)
        assertEquals(220, snapshot.nozzleTargetCelsius)
        assertNull("stage 0 is plain printing", snapshot.message)
        assertEquals(true, snapshot.developerMode)
    }

    @Test
    fun thePrintsOwnStartTimeIsReadWhilePrinting() {
        val printing = BambuReport.read(obj("""{"gcode_state":"RUNNING","gcode_start_time":"1765100000"}"""))
        assertEquals(1_765_100_000_000L, printing.jobStartedAtEpochMs)
        assertNull(BambuReport.read(obj("""{"gcode_state":"IDLE","gcode_start_time":"1765100000"}""")).jobStartedAtEpochMs)
        assertNull(BambuReport.read(obj("""{"gcode_state":"RUNNING","gcode_start_time":"0"}""")).jobStartedAtEpochMs)
    }

    @Test
    fun packedTemperaturesAreUnpacked() {
        assertEquals(215.0 to 220, BambuReport.unpack((220L shl 16) or 215))
        assertEquals(24.0 to null, BambuReport.unpack(24))
        val snapshot = BambuReport.read(
            obj("""{"gcode_state":"PREPARE","device":{"extruder":{"info":[{"id":0,"temp":${(220 shl 16) or 180}}]},"bed":{"info":{"temp":${(60 shl 16) or 41}}}}}"""),
        )
        assertEquals(180.0, snapshot.nozzleCelsius!!, 0.0)
        assertEquals(220, snapshot.nozzleTargetCelsius)
        assertEquals(41.0, snapshot.bedCelsius!!, 0.0)
        assertEquals(60, snapshot.bedTargetCelsius)
    }

    @Test
    fun partialReportsMergeIntoTheRunningState() {
        val full = obj("""{"gcode_state":"RUNNING","mc_percent":10,"device":{"bed":{"info":{"temp":1}},"x":1},"hms":[{"code":1}]}""")
        val merged = BambuReport.merge(full, obj("""{"mc_percent":11,"device":{"x":2},"hms":[]}"""))

        val fields = merged.fields
        assertEquals(JsonValue.Str("RUNNING"), fields["gcode_state"])
        assertEquals(JsonValue.Num("11"), fields["mc_percent"])
        val device = (fields["device"] as JsonValue.Obj).fields
        assertTrue("nested objects merge", "bed" in device)
        assertEquals(JsonValue.Num("2"), device["x"])
        assertEquals("lists are replaced", JsonValue.Arr(emptyList()), fields["hms"])
    }

    @Test
    fun statesStagesAndErrorsReadPlainly() {
        assertEquals(PrinterState.PAUSED, BambuReport.read(obj("""{"gcode_state":"PAUSE"}""")).state)
        assertEquals(PrinterState.PREPARING, BambuReport.read(obj("""{"gcode_state":"SLICING"}""")).state)
        assertEquals(PrinterState.FINISHED, BambuReport.read(obj("""{"gcode_state":"FINISH"}""")).state)
        assertEquals("Auto bed levelling", BambuReport.read(obj("""{"gcode_state":"PREPARE","stg_cur":1}""")).message)
        assertEquals("Stabilising heatbed", BambuReport.read(obj("""{"gcode_state":"PREPARE","stg_cur":82}""")).message)

        val stopped = BambuReport.read(obj("""{"gcode_state":"FAILED","print_error":0}"""))
        assertEquals(PrinterState.IDLE, stopped.state)
        assertEquals("Print stopped", stopped.message)
        val cancelled = BambuReport.read(obj("""{"gcode_state":"FAILED","print_error":${0x0300400C}}"""))
        assertEquals(PrinterState.IDLE, cancelled.state)

        val failed = BambuReport.read(obj("""{"gcode_state":"FAILED","print_error":${0x07008011}}"""))
        assertEquals(PrinterState.FAILED, failed.state)
        assertEquals("Error 0700-8011", failed.message)
    }

    @Test
    fun developerModeComesFromBit29OfFun() {
        assertEquals(true, BambuReport.read(obj("""{"fun":"193FF9CB7"}""")).developerMode)
        assertEquals(false, BambuReport.read(obj("""{"fun":"1B3FF9CB7"}""")).developerMode)
        assertNull(BambuReport.read(obj("""{}""")).developerMode)
    }

    @Test
    fun jobNameFallsBackToTheFileName() {
        assertEquals("plate_1", BambuReport.read(obj("""{"gcode_file":"/data/Metadata/plate_1.gcode"}""")).jobName)
    }
}

class BambuLanTransportTest {
    private val printer = FakeBambuPrinter()
    private val config = LanPrinterConfig(
        id = "lan-printer-1",
        name = "Workshop P2S",
        host = "127.0.0.1",
        serial = printer.serial,
        accessCode = printer.accessCode,
    )
    private val printerId = PrinterId(config.id)
    private val fast = BambuLanTransport.Timing(
        reconnectBackoffMs = listOf(100, 200),
        afterDropMs = 100,
        authRetryMs = 60_000,
        heartbeatMs = 200,
        pushallEveryMs = 60_000,
        commandAckMs = 700,
    )

    private fun plainConnector(port: () -> Int) = BambuLanTransport.Connector { cfg ->
        MqttConnection(
            openSocket = { Socket(InetAddress.getLoopbackAddress(), port()) },
            clientId = "test",
            username = "bblp",
            password = cfg.accessCode.toByteArray(),
            keepAliveSeconds = 2,
        )
    }

    private val transport = BambuLanTransport(listOf(config), plainConnector { printer.port }, timing = fast)
    private val gateway = BridgePrinterGateway(transport, requestTimeoutMs = 3_000)
    private val repository = PrinterRepository(gateway)
    private val events = CopyOnWriteArrayList<GatewayEvent>()

    init {
        gateway.observe(events::add)
    }

    @After
    fun cleanUp() {
        repository.close()
        gateway.close()
        printer.close()
    }

    private fun waitFor(what: String, timeoutMs: Long = 5_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!condition()) {
            if (System.currentTimeMillis() > deadline) fail("timed out waiting for $what")
            Thread.sleep(20)
        }
    }

    private fun status(): PrinterStatus? = repository.snapshot().statuses[printerId]

    private fun connected() {
        gateway.start()
        waitFor("a status report") { status() != null }
    }

    @Test
    fun itConnectsWithTheAccessCodeSubscribesAndReadsAStatus() {
        connected()

        assertEquals(listOf("device/${printer.serial}/report"), printer.broker.subscriptions)
        val requests = printer.broker.published.map { String(it.second) }
        assertTrue(requests.any { it.contains("\"pushall\"") })
        assertTrue(requests.any { it.contains("\"get_version\"") })
        val status = checkNotNull(status())
        assertEquals(ConnectionState.CONNECTED, status.connection)
        assertEquals(PrinterState.PRINTING, status.state)
        assertEquals("Bracket v2", status.jobName)
        assertEquals(42, status.progressPercent)
        assertEquals(95L * 60, status.remainingSeconds)
        assertEquals(220, status.nozzleTargetCelsius)
        assertEquals(true, status.controlsAvailable)
    }

    @Test
    fun theListShowsTheModelAndFirmwareFromThePrinter() = runBlocking {
        connected()
        waitFor("version info") { repository.snapshot().printers[printerId]?.firmware != null }

        val summary = gateway.listPrinters().single()
        assertEquals("Workshop P2S", summary.name)
        assertEquals("Bambu Lab P2S", summary.model)
        assertEquals("01.03.00.00", summary.firmware)
        assertEquals(ConnectionState.CONNECTED, summary.connection)
    }

    @Test
    fun partialReportsUpdateOnlyWhatChanged() {
        connected()

        printer.sendPartial(""""mc_percent":43""")

        waitFor("progress 43") { status()?.progressPercent == 43 }
        assertEquals("Bracket v2", status()?.jobName)
        assertEquals(220, status()?.nozzleTargetCelsius)
    }

    @Test
    fun packedTemperaturesFromNewerFirmwareAreShown() {
        connected()

        printer.sendPackedReport(nozzle = 180, nozzleTarget = 220, bed = 41, bedTarget = 60)

        waitFor("packed temperatures") { status()?.jobName == "Packed" }
        // The packed report replaces the classic fields only where it says something; the merged state keeps them.
        assertEquals("Heatbed preheating", status()?.message)
        assertEquals(PrinterState.PREPARING, status()?.state)
    }

    @Test
    fun theVideoRecordingSwitchGoesUnderCameraAndItsEchoConfirmsIt() = runBlocking {
        // The P2S's own video of each print can fill its 8 GB drive. Bambu Studio's command_ipcam_record.
        connected()
        waitFor("the recording setting") { status()?.videoRecording == true }

        val result = gateway.send(PrinterCommand.SetVideoRecording(printerId, false))

        assertTrue(result.message, result.accepted)
        assertEquals("Recording set", result.message)
        val command = printer.cameraCommands.single()
        assertEquals(JsonValue.Str("ipcam_record_set"), command.fields["command"])
        assertEquals(JsonValue.Str("disable"), command.fields["control"])
        assertTrue(command.fields["sequence_id"] is JsonValue.Str)
        assertTrue("nothing goes under print", printer.commands.isEmpty())
        waitFor("recording off") { status()?.videoRecording == false }
    }

    @Test
    fun pauseIsPublishedAsATypedCommandAndConfirmedByTheEcho() = runBlocking {
        connected()

        val result = gateway.send(PrinterCommand.Pause(printerId))

        assertTrue(result.message, result.accepted)
        assertEquals("Paused", result.message)
        val command = printer.commands.single()
        assertEquals(JsonValue.Str("pause"), command.fields["command"])
        assertEquals(JsonValue.Str(""), command.fields["param"])
        assertTrue((command.fields["sequence_id"] as JsonValue.Str).value.toInt() > 30_000)
        waitFor("paused state") { status()?.state == PrinterState.PAUSED }
        // Published at QoS 1, as Bambu's own software sends pause (the light and G-code stay at QoS 0).
        val pauseIndex = printer.broker.publishedQos.indices.first { index ->
            String(printer.broker.published.toList()[index].second).contains("\"pause\"")
        }
        assertEquals(1, printer.broker.publishedQos[pauseIndex])
    }

    @Test
    fun temperaturesBecomeGcodeLinesInsideTheAdapterOnly() = runBlocking {
        connected()

        assertTrue(gateway.send(PrinterCommand.SetNozzleTemperature(printerId, 215)).accepted)
        assertTrue(gateway.send(PrinterCommand.SetBedTemperature(printerId, 0)).accepted)

        assertEquals(
            listOf("M104 S215\n", "M140 S0\n"),
            printer.commands.map { (it.fields["param"] as JsonValue.Str).value },
        )
    }

    @Test
    fun nothingMovesWhileAPrintRuns() = runBlocking {
        connected() // the fake printer is printing

        for (command in listOf(PrinterCommand.Move(printerId, Axis.X, 10), PrinterCommand.Home(printerId), PrinterCommand.Extrude(printerId, 10))) {
            val result = gateway.send(command)
            assertFalse(result.accepted)
            assertEquals("Pause the print to move things.", result.message)
        }
        assertTrue(printer.commands.isEmpty())
    }

    @Test
    fun anIdlePrinterMovesWithStudiosGcodeAndItsEchoConfirmsIt() = runBlocking {
        printer.gcodeState = "IDLE"
        connected()

        val result = gateway.send(PrinterCommand.Move(printerId, Axis.X, 10))

        assertTrue(result.message, result.accepted)
        assertTrue(result.confirmed)
        val command = printer.commands.single()
        assertEquals(JsonValue.Str("gcode_line"), command.fields["command"])
        assertEquals(
            "M211 S \nM211 X1 Y1 Z1\nM1002 push_ref_mode\nG91 \nG1 X10.0 F3000\nM1002 pop_ref_mode\nM211 R\n",
            (command.fields["param"] as JsonValue.Str).value,
        )
    }

    @Test
    fun aPausedPrinterMayMove() = runBlocking {
        printer.gcodeState = "PAUSE"
        connected()

        assertTrue(gateway.send(PrinterCommand.Move(printerId, Axis.Z, 1)).accepted)
        // No back_to_center bit in this printer's flags: G28, only X while paused (as Studio does).
        printer.sendPartial(""""fun":"93FF9CB7","home_flag":3""")
        waitFor("the new flags") { status()?.homedAxes == setOf(Axis.X, Axis.Y) }
        assertTrue(gateway.send(PrinterCommand.Home(printerId)).accepted)
        assertEquals("G28 X\n", (printer.commands.last().fields["param"] as JsonValue.Str).value)
    }

    @Test
    fun printersWithTheirOwnCommandsGetXyzCtrlAndBackToCenter() = runBlocking {
        printer.gcodeState = "IDLE"
        connected()
        // Bits 32 and 38 set, Developer Mode on; X, Y and Z homed.
        printer.sendPartial(""""fun":"4193FF9CB7","home_flag":7""")
        waitFor("homed axes") { status()?.homedAxes == setOf(Axis.X, Axis.Y, Axis.Z) }

        assertTrue(gateway.send(PrinterCommand.Move(printerId, Axis.Z, -1)).confirmed)
        assertTrue(gateway.send(PrinterCommand.Home(printerId)).confirmed)

        val (move, home) = printer.commands
        assertEquals(JsonValue.Str("xyz_ctrl"), move.fields["command"])
        assertEquals(JsonValue.Str("Z"), move.fields["axis"])
        assertEquals(JsonValue.Num("-1"), move.fields["dir"])
        assertEquals(JsonValue.Num("0"), move.fields["mode"])
        assertEquals(JsonValue.Str("back_to_center"), home.fields["command"])
    }

    @Test
    fun theExtruderMovesOnlyWithAHotNozzle() = runBlocking {
        printer.gcodeState = "IDLE"
        connected() // nozzle at 219.7 °C

        assertTrue(gateway.send(PrinterCommand.Extrude(printerId, -10)).accepted)
        assertEquals("M83 \nG0 E-10.0 F900\n", (printer.commands.single().fields["param"] as JsonValue.Str).value)

        printer.sendPartial(""""nozzle_temper":25.0""")
        waitFor("a cold nozzle") { status()?.nozzleCelsius == 25.0 }
        val cold = gateway.send(PrinterCommand.Extrude(printerId, 10))
        assertFalse(cold.accepted)
        assertEquals("Heat the nozzle to 170 °C or more first.", cold.message)
        assertEquals(1, printer.commands.size)
    }

    @Test
    fun withoutAnEchoAMoveIsSentButNotConfirmed() = runBlocking {
        printer.gcodeState = "IDLE"
        printer.echoCommands = false
        connected()

        val result = gateway.send(PrinterCommand.Move(printerId, Axis.Y, 1))

        assertTrue(result.accepted)
        assertFalse(result.confirmed)
        assertEquals("never sent twice", 1, printer.commands.size)
    }

    @Test
    fun withDeveloperModeOffNothingIsSentAndTheReasonIsShown() = runBlocking {
        printer.developerMode = false
        connected()
        assertEquals(false, status()?.controlsAvailable)
        assertEquals(BambuLanTransport.DEVELOPER_MODE_NOTE, status()?.controlsNote)

        val result = gateway.send(PrinterCommand.Stop(printerId))

        assertFalse(result.accepted)
        assertEquals(BambuLanTransport.DEVELOPER_MODE_NOTE, result.message)
        assertTrue("an unsigned command would raise an error on the printer's screen", printer.commands.isEmpty())
    }

    @Test
    fun aVerifyFailureEchoIsExplainedAsDeveloperMode() = runBlocking {
        connected()
        // The printer's mode changed but no report has said so yet.
        printer.developerMode = false

        val result = gateway.send(PrinterCommand.Pause(printerId))

        assertFalse(result.accepted)
        assertEquals(BambuLanTransport.DEVELOPER_MODE_NOTE, result.message)
    }

    @Test
    fun withoutAnEchoTheCommandIsReportedAsSentNotDone() = runBlocking {
        printer.echoCommands = false
        connected()

        val result = gateway.send(PrinterCommand.Resume(printerId))

        assertTrue(result.accepted)
        assertEquals("Sent to the printer.", result.message)
    }

    @Test
    fun aDroppedConnectionShowsReconnectingThenRecovers() {
        connected()
        val pushallsBefore = printer.broker.published.count { String(it.second).contains("pushall") }

        printer.broker.dropClient()

        waitFor("reconnecting") { status()?.connection == ConnectionState.RECONNECTING }
        waitFor("connected again") {
            status()?.connection == ConnectionState.CONNECTED && printer.broker.connects.get() >= 2
        }
        assertTrue(printer.broker.published.count { String(it.second).contains("pushall") } > pushallsBefore)
    }

    @Test
    fun anUnreachablePrinterGoesOfflineWithTheReasonButRaisesNoAlarm() {
        val closedPort = java.net.ServerSocket(0).use { it.localPort }
        val away = BambuLanTransport(listOf(config), plainConnector { closedPort }, timing = fast)
        val awayGateway = BridgePrinterGateway(away, requestTimeoutMs = 3_000)
        val awayEvents = CopyOnWriteArrayList<GatewayEvent>()
        awayGateway.observe(awayEvents::add)
        awayGateway.start()

        waitFor("offline after three tries") {
            awayEvents.filterIsInstance<GatewayEvent.PrinterChanged>().any { it.printer.connection == ConnectionState.DISCONNECTED }
        }
        val status = awayEvents.filterIsInstance<GatewayEvent.StatusChanged>().last().status
        assertTrue(status.message.orEmpty().startsWith("Could not reach the printer"))
        // A printer that is switched off is normal: the card says so, nothing pops up.
        assertTrue(awayEvents.none { it is GatewayEvent.GatewayError })
        awayGateway.close()
    }

    @Test
    fun joiningANetworkRetriesAtOnceInsteadOfWaitingOutTheBackOff() {
        val closedPort = java.net.ServerSocket(0).use { it.localPort }
        val port = java.util.concurrent.atomic.AtomicInteger(closedPort)
        val away = BambuLanTransport(listOf(config), plainConnector { port.get() }, timing = fast.copy(reconnectBackoffMs = listOf(60_000)))
        val awayGateway = BridgePrinterGateway(away, requestTimeoutMs = 3_000)
        val awayEvents = CopyOnWriteArrayList<GatewayEvent>()
        awayGateway.observe(awayEvents::add)
        awayGateway.start()
        try {
            waitFor("the first failure") {
                awayEvents.filterIsInstance<GatewayEvent.StatusChanged>().any { it.status.message.orEmpty().startsWith("Could not reach the printer") }
            }
            port.set(printer.port)
            away.refreshNow()
            waitFor("connected without waiting for the back-off") {
                awayEvents.filterIsInstance<GatewayEvent.PrinterChanged>().any { it.printer.connection == ConnectionState.CONNECTED }
            }
        } finally {
            awayGateway.close()
        }
    }

    @Test
    fun refreshingAConnectedPrinterAsksForAnotherFullReport() {
        connected()
        val pushallsBefore = printer.broker.published.count { String(it.second).contains("pushall") }

        transport.refreshNow()

        waitFor("another pushall") {
            printer.broker.published.count { String(it.second).contains("pushall") } > pushallsBefore
        }
    }

    @Test
    fun aWrongAccessCodeIsSaidOnceAndNotHammered() {
        val wrong = BambuLanTransport(
            listOf(config.copy(accessCode = "nope0000")),
            plainConnector { printer.port },
            timing = fast,
        )
        val wrongGateway = BridgePrinterGateway(wrong, requestTimeoutMs = 3_000)
        val wrongEvents = CopyOnWriteArrayList<GatewayEvent>()
        wrongGateway.observe(wrongEvents::add)
        wrongGateway.start()

        waitFor("the refusal") { wrongEvents.any { it is GatewayEvent.GatewayError } }
        Thread.sleep(500)

        val errors = wrongEvents.filterIsInstance<GatewayEvent.GatewayError>()
        assertEquals(1, errors.size)
        assertEquals("Workshop P2S: Wrong access code.", errors.single().message)
        assertEquals(PrinterId(config.id), errors.single().printerId)
        assertEquals("one attempt, then a long wait", 1, printer.broker.connects.get())
        val printerEvent = wrongEvents.filterIsInstance<GatewayEvent.PrinterChanged>().last()
        assertEquals(ConnectionState.DISCONNECTED, printerEvent.printer.connection)
        // Nothing was ever heard from this printer, yet the screens still learn why it is offline.
        val status = wrongEvents.filterIsInstance<GatewayEvent.StatusChanged>().last().status
        assertEquals(ConnectionState.DISCONNECTED, status.connection)
        assertEquals(PrinterState.UNKNOWN, status.state)
        assertEquals("Wrong access code.", status.message)
        wrongGateway.close()
    }

    @Test
    fun aStatusStaysFreshWhileTheConnectionIsAliveEvenIfThePrinterIsQuiet() {
        connected()
        val first = checkNotNull(status()).observedAtEpochMs

        waitFor("a heartbeat refresh", timeoutMs = 4_000) { (status()?.observedAtEpochMs ?: 0) > first }
    }

    @Test
    fun removingAPrinterDisconnectsIt() = runBlocking {
        connected()

        transport.removePrinter(config.id)
        repository.refresh()

        waitFor("the disconnect") { printer.broker.disconnects.get() >= 1 }
        assertTrue(repository.snapshot().printers.isEmpty())
        assertNull(status())
    }
}

class LanPrinterProbeTest {
    private val printer = FakeBambuPrinter()

    @After
    fun cleanUp() = printer.close()

    private val opener = LanPrinterProbe.SocketOpener { _, _, seen ->
        seen("ab".repeat(32))
        Socket(InetAddress.getLoopbackAddress(), printer.port)
    }

    private fun form(code: String = printer.accessCode, serial: String = printer.serial) =
        LanPrinterForm(name = "P2S", host = "127.0.0.1", serial = serial.lowercase(), accessCode = code)

    @Test
    fun aGoodConnectionReturnsWhatTheScreenShows() {
        val result = LanPrinterProbe.probe(form(), opener = opener)

        assertEquals("ab".repeat(32), result.certificateSha256)
        assertEquals("Bambu Lab P2S", result.model)
        assertEquals("01.03.00.00", result.firmware)
        assertEquals(PrinterState.PRINTING, result.state)
        assertEquals(true, result.developerMode)
    }

    @Test
    fun aWrongCodeIsAWrongCode() {
        try {
            LanPrinterProbe.probe(form(code = "wrong123"), opener = opener)
            fail("expected a refusal")
        } catch (refused: GatewayException) {
            assertEquals(LanPrinterProbe.WRONG_CODE, refused.code)
            assertEquals("Wrong access code.", refused.message)
        }
    }

    @Test
    fun aWrongSerialGetsNoReportAndSaysSo() {
        val started = System.nanoTime()
        try {
            LanPrinterProbe.probe(form(serial = "22E00OTHER00001"), opener = opener, reportTimeoutMs = 800)
            fail("expected no report")
        } catch (silent: GatewayException) {
            assertEquals(LanPrinterProbe.NO_REPORT, silent.code)
            assertTrue(silent.message.orEmpty().contains("serial number"))
        }
        assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) < 5_000)
    }
}

class LanPrinterFormTest {
    @Test
    fun formsAreNormalisedAndCheckedFieldByField() {
        val ok = LanPrinterForm(" My P2S ", " 192.168.1.40 ", " 22e00 test000001 ", " a1B2c3D4 ")
        assertTrue(ok.problems().isEmpty)
        assertEquals("22E00TEST000001", ok.normalized().serial)
        assertEquals("192.168.1.40", ok.normalized().host)

        val bad = LanPrinterForm("", "http://", "22E!", "")
        val problems = bad.problems()
        assertEquals("Enter the printer’s IP address.", problems.host)
        assertEquals("Serial numbers are letters and digits, usually 15 characters.", problems.serial)
        assertEquals("Enter the access code shown on the printer.", problems.accessCode)
    }

    @Test
    fun configsNeverPrintTheirSecrets() {
        val config = LanPrinterConfig("id", "P2S", "192.168.1.40", "22E00TEST000001", "s3cr3t99", "ff".repeat(32))
        val form = LanPrinterForm("P2S", "192.168.1.40", "22E00TEST000001", "s3cr3t99")
        for (text in listOf(config.toString(), form.toString())) {
            assertFalse(text.contains("192.168"))
            assertFalse(text.contains("22E00"))
            assertFalse(text.contains("s3cr3t99"))
        }
    }

    @Test
    fun theVaultCodecRoundTrips() {
        val config = LanPrinterConfig("id", "P2S \"shop\"", "192.168.1.40", "22E00TEST000001", "s3cr3t99", "ff".repeat(32))
        assertEquals(config, LanPrinterConfigCodec.decode(LanPrinterConfigCodec.encode(config)))
        assertEquals("P2S", config.model)
    }
}
