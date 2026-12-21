package dev.skye.orcahandy.core.cloud

import dev.skye.orcahandy.core.AuthState
import dev.skye.orcahandy.core.Axis
import dev.skye.orcahandy.core.BridgePrinterGateway
import dev.skye.orcahandy.core.ConnectionState
import dev.skye.orcahandy.core.FanControl
import dev.skye.orcahandy.core.FanIds
import dev.skye.orcahandy.core.FanStatus
import dev.skye.orcahandy.core.GatewayEvent
import dev.skye.orcahandy.core.PrinterCommand
import dev.skye.orcahandy.core.PrinterId
import dev.skye.orcahandy.core.JobSource
import dev.skye.orcahandy.core.GatewayException
import dev.skye.orcahandy.core.PrinterState
import dev.skye.orcahandy.core.PrinterStatus
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudTransportTest {
    private val plugin = FakeCloudPlugin()
    private var excluded = setOf<String>()
    private val transport = CloudTransport(plugin, excludedSerials = { excluded })
    private val gateway = BridgePrinterGateway(transport)
    private val events = CopyOnWriteArrayList<GatewayEvent>()

    init {
        gateway.observe { events += it }
        gateway.start()
    }

    @After
    fun tearDown() = gateway.close()

    private fun p2s(serial: String = "SERIAL0001", online: Boolean = true) =
        CloudPrinter(serial = serial, name = "Workshop P2S", model = "P2S", online = online)

    private fun <T> eventually(timeoutMs: Long = 2_000, probe: () -> T?): T {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (System.nanoTime() < deadline) {
            probe()?.let { return it }
            Thread.sleep(10)
        }
        throw AssertionError("condition not met within $timeoutMs ms")
    }

    private fun latestStatus(id: String): PrinterStatus? =
        events.filterIsInstance<GatewayEvent.StatusChanged>().lastOrNull { it.status.printerId.value == id }?.status

    @Test
    fun signedOutThereAreNoCloudPrinters() = runBlocking<Unit> {
        assertEquals(emptyList<Any>(), gateway.listPrinters())
        val auth = eventually { events.filterIsInstance<GatewayEvent.AuthChanged>().lastOrNull() }
        assertEquals(AuthState.SIGNED_OUT, auth.state)
    }

    @Test
    fun accountPrintersAppearExceptThoseAlreadyOnTheLocalNetwork() = runBlocking<Unit> {
        excluded = setOf("SERIAL0002")
        plugin.signIn(p2s("SERIAL0001"), p2s("SERIAL0002"))
        eventually { events.filterIsInstance<GatewayEvent.AuthChanged>().lastOrNull()?.takeIf { it.state == AuthState.SIGNED_IN } }

        val printers = gateway.listPrinters()
        assertEquals(1, printers.size)
        assertEquals(CloudTransport.printerId("SERIAL0001"), printers.single().id.value)
        assertEquals("Workshop P2S", printers.single().name)
        assertEquals("Bambu Lab P2S", printers.single().model)
        assertEquals(ConnectionState.CONNECTED, printers.single().connection)
        assertEquals("unknown until the printer answers get_version", null, printers.single().firmware)
    }

    /** A printer's files, listed through Bambu's tunnel as they are at home. */
    @Test
    fun aPrintersFilesAreListedAwayFromHome() = runBlocking<Unit> {
        plugin.signIn(p2s("SERIAL0001"))
        eventually { events.filterIsInstance<GatewayEvent.AuthChanged>().lastOrNull()?.takeIf { it.state == AuthState.SIGNED_IN } }
        val answers = java.util.concurrent.LinkedBlockingQueue<ByteArray>()
        plugin.printerFiles = { serial ->
            assertEquals("SERIAL0001", serial)
            dev.skye.orcahandy.core.lan.TunnelFileChannel(
                send = { text ->
                    val seq = Regex("\"sequence\":(\\d+)").find(text)!!.groupValues[1]
                    answers += (
                        if ("\"storage\"" in text) """{"result":0,"sequence":$seq,"reply":{"file_lists":[{"name":"Cube.3mf","path":"/cache/Cube.3mf","size":120000,"time":1766000000}]}}"""
                        else """{"result":2,"sequence":$seq,"reply":{}}"""
                        ).encodeToByteArray()
                },
                receive = { timeoutMs -> answers.poll(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS) },
            )
        }
        val files = gateway.listFiles(PrinterId(CloudTransport.printerId("SERIAL0001")))
        assertEquals(listOf("Cube.3mf"), files.map { it.name })
        assertEquals(listOf("/cache/Cube.3mf"), files.map { it.id })
        assertEquals(JobSource.PRINTER_STORAGE, files.single().source)

        plugin.printerFiles = { null } // the camera open, for one
        val refused = runCatching { gateway.listFiles(PrinterId(CloudTransport.printerId("SERIAL0001"))) }.exceptionOrNull()
        assertEquals("Can't reach the printer's files right now.", (refused as GatewayException).message)
        plugin.filesWhy = "Bambu is refusing right now. Try again in 9 min."
        val why = runCatching { gateway.listFiles(PrinterId(CloudTransport.printerId("SERIAL0001"))) }.exceptionOrNull()
        assertEquals("Bambu is refusing right now. Try again in 9 min.", (why as GatewayException).message)
    }

    @Test
    fun anAccountPrintersFirmwareIsListed() = runBlocking<Unit> {
        plugin.signIn(p2s("SERIAL0001").copy(firmware = "01.03.00.00"))
        eventually { events.filterIsInstance<GatewayEvent.AuthChanged>().lastOrNull()?.takeIf { it.state == AuthState.SIGNED_IN } }
        assertEquals("01.03.00.00", gateway.listPrinters().single().firmware)
    }

    /** A printer switched off still showed "Finished", connected, its camera retrying. */
    @Test
    fun aPrinterSwitchedOffSaysSoPlainly() {
        var now = 1_000_000L
        val fake = FakeCloudPlugin()
        val offGateway = BridgePrinterGateway(CloudTransport(fake, excludedSerials = { emptySet() }, clock = { now }))
        val seen = CopyOnWriteArrayList<GatewayEvent>()
        offGateway.observe { seen += it }
        offGateway.start()
        try {
            val id = CloudTransport.printerId("SERIAL0001")
            fun last() = seen.filterIsInstance<GatewayEvent.StatusChanged>().lastOrNull { it.status.printerId.value == id }?.status
            fake.signIn(p2s())
            fake.report("SERIAL0001", """{"gcode_state":"FINISH","nozzle_temper":23.0,"bed_temper":20.0}""")
            eventually { last()?.takeIf { it.connection == ConnectionState.CONNECTED } }

            // Switched off: nothing heard for over two minutes, and Bambu Cloud's list now says offline.
            now += CloudTransport.QUIET_MS + 1
            fake.signIn(p2s(online = false))
            val off = eventually { last()?.takeIf { it.connection == ConnectionState.DISCONNECTED } }
            assertEquals("Workshop P2S isn't answering. Switched off?", off.message)
        } finally {
            offGateway.close()
        }
    }

    /** The list lags behind the printer: a report a moment ago counts, whatever the list still says. */
    @Test
    fun aFreshReportBeatsAListThatStillSaysOffline() {
        plugin.signIn(p2s(online = false))
        plugin.report("SERIAL0001", """{"gcode_state":"IDLE"}""")
        val status = eventually { latestStatus(CloudTransport.printerId("SERIAL0001"))?.takeIf { it.state == PrinterState.IDLE } }
        assertEquals(ConnectionState.CONNECTED, status.connection)
    }

    @Test
    fun reportsBecomeStatusWithSignedControls() {
        plugin.signIn(p2s())
        // `fun` says Developer Mode is off: irrelevant here, the plugin signs.
        plugin.report(
            "SERIAL0001",
            """{"gcode_state":"RUNNING","mc_percent":42,"mc_remaining_time":30,"layer_num":12,"total_layer_num":100,
               |"bed_temper":60.5,"bed_target_temper":60,"nozzle_temper":219.8,"nozzle_target_temper":220,
               |"subtask_name":"Bracket","fun":"3EC1AFFF9CFF","lights_report":[{"node":"chamber_light","mode":"on"}],
               |"cooling_fan_speed":"15","big_fan1_speed":"9","big_fan2_speed":"0","spd_lvl":3}""".trimMargin(),
        )
        val status = eventually { latestStatus(CloudTransport.printerId("SERIAL0001")) }
        assertEquals(PrinterState.PRINTING, status.state)
        assertEquals(ConnectionState.CONNECTED, status.connection)
        assertEquals(42, status.progressPercent)
        assertEquals(1_800L, status.remainingSeconds)
        assertEquals(12, status.layer)
        assertEquals(60, status.bedTargetCelsius)
        assertEquals("Bracket", status.jobName)
        assertEquals(true, status.controlsAvailable)
        assertNull(status.controlsNote)
        assertEquals(true, status.lightOn)
        // No air duct: the classic part, aux and chamber fans, all set by the user.
        assertEquals(
            listOf(FanStatus(FanIds.PART, 100), FanStatus(FanIds.AUX, 60), FanStatus(FanIds.CHAMBER, 0)),
            status.fans,
        )
        assertFalse(status.airduct)
        assertEquals(3, status.speedLevel)

        // Reports are deltas: a later one only changes what it carries.
        plugin.report("SERIAL0001", """{"mc_percent":43}""")
        eventually { latestStatus(CloudTransport.printerId("SERIAL0001"))?.takeIf { it.progressPercent == 43 } }
        assertEquals(PrinterState.PRINTING, latestStatus(CloudTransport.printerId("SERIAL0001"))!!.state)
    }

    @Test
    fun airductPrintersListTheirOwnFans() = runBlocking<Unit> {
        plugin.signIn(p2s())
        // A P2S-like air duct: the part fan (16 = id 1), the right aux (32 = id 2), the left aux (160 = id 10),
        // and an air door (17: kind 1) that is not a fan. Cooling mode lets the user set all three fans;
        // heating mode holds the right one off and runs the left one itself.
        plugin.report(
            "SERIAL0001",
            """{"gcode_state":"IDLE","cooling_fan_speed":"15","big_fan1_speed":"0","big_fan2_speed":"0",
               |"device":{"airduct":{"modeCur":0,"subMode":-1,
               |"modeList":[{"modeId":0,"ctrl":[16,32,160],"off":[]},{"modeId":1,"ctrl":[16],"off":[32]}],
               |"parts":[{"id":16,"func":1,"state":40,"range":6553600},{"id":32,"func":2,"state":0,"range":6553600},
               |{"id":160,"func":10,"state":100,"range":6553600},{"id":17,"func":0,"state":1,"range":0}]}}}""".trimMargin(),
        )
        val idText = CloudTransport.printerId("SERIAL0001")
        val cooling = eventually { latestStatus(idText) }
        assertTrue(cooling.airduct)
        assertEquals(0, cooling.airductMode)
        assertEquals(-1, cooling.airductSubMode)
        assertEquals(
            listOf(FanStatus(1, 40), FanStatus(2, 0), FanStatus(10, 100)),
            cooling.fans,
        )

        plugin.report("SERIAL0001", """{"device":{"airduct":{"modeCur":1}}}""")
        val heating = eventually { latestStatus(idText)?.takeIf { it.airductMode == 1 } }
        assertEquals(
            listOf(FanStatus(1, 40), FanStatus(2, 0, FanControl.OFF), FanStatus(10, 100, FanControl.AUTO)),
            heating.fans,
        )

        // The exhaust mode (2) is the printer's own, as in Bambu Studio.
        plugin.report("SERIAL0001", """{"device":{"airduct":{"modeCur":2}}}""")
        val exhaust = eventually { latestStatus(idText)?.takeIf { it.airductMode == 2 } }
        assertTrue(exhaust.fans.all { it.control == FanControl.AUTO })

        gateway.listPrinters()
        gateway.send(PrinterCommand.SetFan(PrinterId(idText), 10, 60))
        assertEquals("SERIAL0001" to CloudCommand("set_fan", fanId = 10, percent = 60, airduct = true), plugin.sent.last())
    }

    @Test
    fun movesFollowThePrintersOwnReport() = runBlocking<Unit> {
        plugin.signIn(p2s())
        gateway.listPrinters()
        val idText = CloudTransport.printerId("SERIAL0001")
        val id = PrinterId(idText)

        val unknown = gateway.send(PrinterCommand.Home(id))
        assertFalse("nothing moves before the first report", unknown.accepted)

        plugin.report("SERIAL0001", """{"gcode_state":"RUNNING","nozzle_temper":220,"home_flag":7}""")
        eventually { latestStatus(idText)?.takeIf { it.homedAxes == setOf(Axis.X, Axis.Y, Axis.Z) } }
        assertEquals("Pause the print to move things.", gateway.send(PrinterCommand.Move(id, Axis.X, 1)).message)
        assertTrue(plugin.sent.isEmpty())

        plugin.report("SERIAL0001", """{"gcode_state":"IDLE"}""")
        eventually { latestStatus(idText)?.takeIf { it.state == PrinterState.IDLE } }
        plugin.reply = { CloudCommandResult(accepted = true, message = "Moved", confirmed = true) }
        val moved = gateway.send(PrinterCommand.Move(id, Axis.Y, -1))
        assertTrue(moved.confirmed)
        gateway.send(PrinterCommand.Extrude(id, 10))
        assertEquals(
            listOf(CloudCommand("move", axis = "Y", millimetres = -1), CloudCommand("extrude", millimetres = 10)),
            plugin.sent.map { it.second },
        )

        plugin.reply = { CloudCommandResult(accepted = true, message = "Sent to the printer.") }
        assertFalse(gateway.send(PrinterCommand.Home(id)).confirmed)
    }

    @Test
    fun commandsAreSentThroughThePlugin() = runBlocking<Unit> {
        plugin.signIn(p2s())
        gateway.listPrinters()
        val id = PrinterId(CloudTransport.printerId("SERIAL0001"))

        val paused = gateway.send(PrinterCommand.Pause(id))
        assertTrue(paused.accepted)
        assertEquals("Done", paused.message)
        gateway.send(PrinterCommand.SetBedTemperature(id, 60))
        assertEquals(
            listOf("SERIAL0001" to CloudCommand("pause"), "SERIAL0001" to CloudCommand("set_bed_temperature", 60)),
            plugin.sent.take(2),
        )

        gateway.send(PrinterCommand.SetLight(id, on = true))
        assertEquals("SERIAL0001" to CloudCommand("set_light", on = true), plugin.sent.last())
        gateway.send(PrinterCommand.SetFan(id, FanIds.AUX, 60))
        assertEquals("SERIAL0001" to CloudCommand("set_fan", fanId = 2, percent = 60, airduct = false), plugin.sent.last())
        gateway.send(PrinterCommand.SetSpeed(id, 4))
        assertEquals("SERIAL0001" to CloudCommand("set_speed", level = 4), plugin.sent.last())
        assertFalse("out of range never leaves the app", gateway.send(PrinterCommand.SetFan(id, FanIds.PART, 120)).accepted)
        assertFalse("an impossible fan never leaves the app", gateway.send(PrinterCommand.SetFan(id, 999, 50)).accepted)

        plugin.reply = { CloudCommandResult(accepted = false, message = "The printer refused: busy.") }
        val refused = gateway.send(PrinterCommand.Stop(id))
        assertFalse(refused.accepted)
        assertEquals("The printer refused: busy.", refused.message)
    }

    @Test
    fun aPrinterThatKeepsReportingStaysCurrentAndAQuietOneGoesStale() {
        val now = AtomicLong(1_000_000L)
        val clocked = CloudTransport(plugin, excludedSerials = { emptySet() }, clock = { now.get() }, heartbeatMs = 20)
        val seen = CopyOnWriteArrayList<GatewayEvent>()
        val bridge = BridgePrinterGateway(clocked)
        bridge.observe { seen += it }
        bridge.start()
        fun observed() = seen.filterIsInstance<GatewayEvent.StatusChanged>().lastOrNull()?.status?.observedAtEpochMs
        try {
            plugin.signIn(p2s())
            val reportedAt = now.get()
            plugin.report("SERIAL0001", """{"gcode_state":"IDLE"}""")
            eventually { observed()?.takeIf { it == reportedAt } }

            // A quiet minute: the report is still live, so the heartbeat sends it as current.
            val later = now.addAndGet(60_000)
            eventually { observed()?.takeIf { it == later } }

            // Silent for longer than LIVE_REPORT_MS: the status keeps the time it was really seen.
            now.set(reportedAt + CloudTransport.LIVE_REPORT_MS + 1)
            plugin.signIn(p2s()) // re-announces, which re-sends the status
            eventually { observed()?.takeIf { it == reportedAt } }
        } finally {
            bridge.close()
        }
    }

    @Test
    fun offlinePrintersAndSigningOut() = runBlocking<Unit> {
        plugin.signIn(p2s(online = false))
        assertEquals(ConnectionState.DISCONNECTED, gateway.listPrinters().single().connection)
        val refused = gateway.send(PrinterCommand.Pause(PrinterId(CloudTransport.printerId("SERIAL0001"))))
        assertFalse(refused.accepted)

        plugin.signOut()
        eventually { events.filterIsInstance<GatewayEvent.AuthChanged>().lastOrNull()?.takeIf { it.state == AuthState.SIGNED_OUT } }
        assertEquals(emptyList<Any>(), gateway.listPrinters())
    }
}
