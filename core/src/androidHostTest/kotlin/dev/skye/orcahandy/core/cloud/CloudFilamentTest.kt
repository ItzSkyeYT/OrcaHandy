package dev.skye.orcahandy.core.cloud

import dev.skye.orcahandy.core.AmsKind
import dev.skye.orcahandy.core.AuthState
import dev.skye.orcahandy.core.BridgePrinterGateway
import dev.skye.orcahandy.core.CameraSession
import dev.skye.orcahandy.core.CommandResult
import dev.skye.orcahandy.core.ConnectionState
import dev.skye.orcahandy.core.FilamentCommand
import dev.skye.orcahandy.core.FilamentParams
import dev.skye.orcahandy.core.FilamentPlanner
import org.junit.Assert.assertNotNull
import dev.skye.orcahandy.core.FilamentSlot
import dev.skye.orcahandy.core.FilamentStatus
import dev.skye.orcahandy.core.AmsUnit
import dev.skye.orcahandy.core.GatewayEvent
import dev.skye.orcahandy.core.JobFile
import dev.skye.orcahandy.core.LoginRequest
import dev.skye.orcahandy.core.PrintRequest
import dev.skye.orcahandy.core.PrinterCommand
import dev.skye.orcahandy.core.PrinterGateway
import dev.skye.orcahandy.core.PrinterId
import dev.skye.orcahandy.core.PrinterState
import dev.skye.orcahandy.core.PrinterStatus
import dev.skye.orcahandy.core.PrinterSummary
import dev.skye.orcahandy.core.SlotRef
import java.io.Closeable
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudFilamentTest {
    private val plugin = FakeCloudPlugin()
    private var now = 1_000_000L
    private val transport = CloudTransport(plugin, excludedSerials = { emptySet() }, clock = { now })
    private val gateway = BridgePrinterGateway(transport)
    private val events = CopyOnWriteArrayList<GatewayEvent>()
    private val id = PrinterId(CloudTransport.printerId("SERIAL0001"))

    init {
        gateway.observe { events += it }
        gateway.start()
    }

    @After
    fun tearDown() = gateway.close()

    private fun <T> eventually(probe: () -> T?): T {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
        while (System.nanoTime() < deadline) {
            probe()?.let { return it }
            Thread.sleep(10)
        }
        throw AssertionError("condition not met")
    }

    private fun withAms(state: String = "IDLE") {
        plugin.signIn(CloudPrinter("SERIAL0001", "Workshop P2S", "P2S", online = true))
        // What plugin-host passes on (its allow-list), shaped like a P2S's report.
        plugin.report(
            "SERIAL0001",
            """{"gcode_state":"$state","cfg":"489205FDA19","ams":{"ams":[{"id":"0","info":"10001003","humidity_raw":"43","tray":[
               |{"id":"0","tray_type":"PLA","nozzle_temp_min":"190","nozzle_temp_max":"230","tag_uid":"1000000000000100"},
               |{"id":"1","tray_type":"PETG","nozzle_temp_min":"230","nozzle_temp_max":"260","tag_uid":"0000000000000000"}]}],
               |"tray_exist_bits":"3","tray_now":"255"},
               |"vir_slot":[{"id":"255","tray_type":"","tray_color":"FFFFFF00"}],
               |"device":{"extruder":{"info":[{"id":0,"info":1034,"snow":0,"star":65535,"stat":0}],"state":1}}}""".trimMargin(),
        )
        eventually {
            events.filterIsInstance<GatewayEvent.StatusChanged>().lastOrNull()?.status?.filament?.takeIf { it.units.isNotEmpty() }
        }
    }

    @Test
    fun theAmsComesThroughTheCloudToo() {
        withAms()
        val filament = events.filterIsInstance<GatewayEvent.StatusChanged>().last().status.filament!!
        assertEquals(AmsKind.AMS_2_PRO, filament.units.single().kind)
        assertEquals(SlotRef(0, 0), filament.loaded)
        assertEquals(true, filament.nozzleHasFilament)
    }

    @Test
    fun aLoadIsPlannedFromTheReportAndSignedByThePlugin() = runBlocking {
        withAms()
        val result = gateway.send(FilamentCommand.Load(id, SlotRef(0, 1)))
        assertTrue(result.message, result.accepted)
        val (serial, command) = plugin.sent.last()
        assertEquals("SERIAL0001", serial)
        assertEquals(FilamentPlanner.LOAD, command.type)
        assertEquals(FilamentParams(amsId = 0, slotId = 1, currentCelsius = 210, targetCelsius = 245), command.filament)
    }

    @Test
    fun anOldReportIsRefreshedBeforeALoad() = runBlocking {
        withAms()
        now += 45_000
        val result = gateway.send(FilamentCommand.Load(id, SlotRef(0, 1)))
        assertFalse(result.accepted)
        assertEquals(FilamentPlanner.STALE_REPORT, result.message)
        assertEquals(listOf("SERIAL0001"), plugin.reportRequests)
        assertTrue(plugin.sent.isEmpty())
    }

    @Test
    fun loadsAreSentOnceOnly() {
        assertTrue(CloudCommand(FilamentPlanner.LOAD).sendOnce)
        assertTrue(CloudCommand(FilamentPlanner.UNLOAD).sendOnce)
        assertFalse(CloudCommand(FilamentPlanner.SET_SLOT).sendOnce)
        assertFalse(CloudCommand("set_fan").sendOnce)
        // One flag for everything sent once: moves too, but only moves get the motion checks and words.
        assertTrue(CloudCommand("move").sendOnce && CloudCommand("home").sendOnce && CloudCommand("extrude").sendOnce)
        assertTrue(CloudCommand("move").isMotion)
        assertFalse(CloudCommand(FilamentPlanner.LOAD).isMotion)
    }

    @Test
    fun whilePrintingTheCloudRefusesToo() = runBlocking {
        withAms(state = "RUNNING")
        val result = gateway.send(FilamentCommand.Unload(id))
        assertFalse(result.accepted)
        assertEquals("Not while it's printing.", result.message)
        assertTrue(plugin.sent.isEmpty())
    }
}

class SignedFilamentTest {
    /** A local-network printer with Developer Mode off: it reports, but refuses commands. */
    private class LanStub : PrinterGateway {
        val commands = CopyOnWriteArrayList<PrinterCommand>()
        private val listeners = CopyOnWriteArrayList<(GatewayEvent) -> Unit>()
        fun emit(event: GatewayEvent) = listeners.forEach { it(event) }
        override val backendName = "lan"
        override fun authState() = AuthState.SIGNED_OUT
        override suspend fun beginLogin(): LoginRequest = error("unused")
        override suspend fun completeLogin(callbackUri: String): AuthState = error("unused")
        override suspend fun signOut() = Unit
        override suspend fun listPrinters(): List<PrinterSummary> = emptyList()
        override suspend fun listFiles(printerId: PrinterId): List<JobFile> = emptyList()
        override fun observe(listener: (GatewayEvent) -> Unit): Closeable {
            listeners += listener
            return Closeable { listeners -= listener }
        }
        override suspend fun send(command: PrinterCommand): CommandResult {
            commands += command
            return CommandResult(accepted = false, message = "lan refused")
        }
        override suspend fun submitPrint(request: PrintRequest) = CommandResult(accepted = false)
        override suspend fun openCamera(printerId: PrinterId): CameraSession = error("unused")
    }

    private val lan = LanStub()
    private val plugin = FakeCloudPlugin()
    private val p2s = PrinterId("lan-uuid-1")
    private val router = SignedControlRouter(lan, plugin, serialOf = { if (it == p2s) "SERIAL0001" else null }, clock = { 2 })

    private fun status(state: PrinterState, connection: ConnectionState = ConnectionState.CONNECTED) = PrinterStatus(
        printerId = p2s,
        connection = connection,
        state = state,
        controlsAvailable = false,
        filament = FilamentStatus(
            units = listOf(AmsUnit(0, AmsKind.AMS_2_PRO, slots = listOf(FilamentSlot(SlotRef(0, 2), present = true, type = "PLA")))),
            external = listOf(FilamentSlot(SlotRef(255, 0))),
        ),
        observedAtEpochMs = 1,
    )

    @Test
    fun awayFromHomeTheAccountsCopyPlansIt() = runBlocking {
        plugin.signIn(CloudPrinter("SERIAL0001", "Workshop P2S", "P2S", online = true))
        lan.emit(GatewayEvent.StatusChanged(status(PrinterState.IDLE, ConnectionState.DISCONNECTED)))
        router.send(FilamentCommand.Unload(p2s))
        assertEquals(listOf(PrinterId(CloudTransport.printerId("SERIAL0001"))), lan.commands.map { it.printerId })
        assertTrue("not planned from the local network's last word", plugin.sent.isEmpty())
    }

    @Test
    fun aLocalPrinterWithoutDeveloperModeLoadsThroughThePlugin() = runBlocking {
        plugin.signIn(CloudPrinter("SERIAL0001", "Workshop P2S", "P2S", online = true))
        lan.emit(GatewayEvent.StatusChanged(status(PrinterState.IDLE)))
        val result = router.send(FilamentCommand.Load(p2s, SlotRef(0, 2)))
        assertTrue(result.message, result.accepted)
        assertEquals(FilamentParams(amsId = 0, slotId = 2, currentCelsius = -1, targetCelsius = -1), plugin.sent.single().second.filament)
    }

    @Test
    fun theRouterRefusesWhatBambuWouldRefuse() = runBlocking {
        plugin.signIn(CloudPrinter("SERIAL0001", "Workshop P2S", "P2S", online = true))
        lan.emit(GatewayEvent.StatusChanged(status(PrinterState.PAUSED)))
        val result = router.send(FilamentCommand.Load(p2s, SlotRef(0, 2)))
        assertFalse(result.accepted)
        assertTrue(plugin.sent.isEmpty())
    }
}
