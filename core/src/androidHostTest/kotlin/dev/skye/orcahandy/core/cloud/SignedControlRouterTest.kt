package dev.skye.orcahandy.core.cloud

import dev.skye.orcahandy.core.AuthState
import dev.skye.orcahandy.core.Axis
import dev.skye.orcahandy.core.CameraSession
import dev.skye.orcahandy.core.CommandResult
import dev.skye.orcahandy.core.ConnectionState
import dev.skye.orcahandy.core.GatewayEvent
import dev.skye.orcahandy.core.JobFile
import dev.skye.orcahandy.core.ListenerList
import dev.skye.orcahandy.core.LoginRequest
import dev.skye.orcahandy.core.PrintRequest
import dev.skye.orcahandy.core.PrinterCommand
import dev.skye.orcahandy.core.PrinterGateway
import dev.skye.orcahandy.core.PrinterId
import dev.skye.orcahandy.core.PrinterState
import dev.skye.orcahandy.core.PrinterStatus
import dev.skye.orcahandy.core.PrinterSummary
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class SignedControlRouterTest {
    /** The local-network side: refuses commands, as a printer with Developer Mode off does. */
    private class LanStub : PrinterGateway {
        val commands = ArrayList<PrinterCommand>()
        private val listeners = ListenerList<(GatewayEvent) -> Unit>()
        fun emit(event: GatewayEvent) = listeners.forEach { it(event) }
        override val backendName = "lan"
        override fun authState() = AuthState.SIGNED_OUT
        override suspend fun beginLogin(): LoginRequest = error("unused")
        override suspend fun completeLogin(callbackUri: String): AuthState = error("unused")
        override suspend fun signOut() = Unit
        var printers: List<PrinterSummary> = emptyList()
        override suspend fun listPrinters(): List<PrinterSummary> = printers
        /** Set: listing fails as away from home does. */
        var listFilesFailure: String? = null
        var listFilesCalls = 0
        override suspend fun listFiles(printerId: PrinterId): List<JobFile> {
            listFilesCalls++
            return listFilesFailure?.let { throw dev.skye.orcahandy.core.GatewayException("unreachable", it) } ?: emptyList()
        }
        override fun observe(listener: (GatewayEvent) -> Unit): AutoCloseable {
            listeners += listener
            return AutoCloseable { listeners -= listener }
        }
        override suspend fun send(command: PrinterCommand): CommandResult {
            commands += command
            return CommandResult(accepted = false, message = "lan refused")
        }
        override suspend fun submitPrint(request: PrintRequest) = CommandResult(accepted = false)
        override suspend fun openCamera(printerId: PrinterId): CameraSession = error("unused")
    }

    private val lan = LanStub()

    /** A home-network printer away from home lists its files through Bambu's tunnel when it's on the account. */
    @Test
    fun aHomePrintersFilesComeThroughTheTunnelOnlyWhenItsHomeLinkIsDown() = runBlocking<Unit> {
        lan.listFilesFailure = "No route to the printer."
        // Not on the account (signed out): the home network's problem stands.
        assertEquals("No route to the printer.", runCatching { router.listFiles(lanPrinter) }.exceptionOrNull()?.message)
        plugin.signIn(CloudPrinter("SERIAL0001", "P2S", "P2S", online = true))
        var asked = 0
        val tunnel = cubeTunnel()
        plugin.printerFiles = { serial -> asked++; assertEquals("SERIAL0001", serial); tunnel(serial) }
        // At home (the link up), a refusal there is the answer: the tunnel isn't asked.
        lan.emit(GatewayEvent.PrinterChanged(PrinterSummary(lanPrinter, "P2S", "P2S", ConnectionState.CONNECTED, PrinterState.IDLE)))
        assertEquals("No route to the printer.", runCatching { router.listFiles(lanPrinter) }.exceptionOrNull()?.message)
        assertEquals(0, asked)
        // Its home link down (away from home): through the tunnel.
        lan.emit(GatewayEvent.PrinterChanged(PrinterSummary(lanPrinter, "P2S", "P2S", ConnectionState.DISCONNECTED, PrinterState.UNKNOWN)))
        val files = router.listFiles(lanPrinter)
        assertEquals(listOf("Cube.3mf"), files.map { it.name })
        assertEquals(dev.skye.orcahandy.core.JobSource.PRINTER_STORAGE, files.single().source)
        // The tunnel can't open either (the camera open, for one): the home network's problem stands.
        plugin.printerFiles = { null }
        assertEquals("No route to the printer.", runCatching { router.listFiles(lanPrinter) }.exceptionOrNull()?.message)
        // Unless Bambu's way has a reason: that says more to someone who isn't home.
        plugin.filesWhy = "Bambu is refusing right now. Try again in 9 min."
        assertEquals("Bambu is refusing right now. Try again in 9 min.", runCatching { router.listFiles(lanPrinter) }.exceptionOrNull()?.message)
    }

    /** A reconnect announces itself in the summary; the status keeps the failure until the first report. */
    @Test
    fun aReconnectedHomeLinkCountsAsUpBeforeItsFirstReport() {
        lan.emit(GatewayEvent.StatusChanged(lanStatus(null).copy(connection = ConnectionState.RECONNECTING)))
        lan.emit(GatewayEvent.PrinterChanged(PrinterSummary(lanPrinter, "P2S", "P2S", ConnectionState.RECONNECTING, PrinterState.UNKNOWN)))
        assertTrue(router.homeLinkDown(lanPrinter))
        lan.emit(GatewayEvent.PrinterChanged(PrinterSummary(lanPrinter, "P2S", "P2S", ConnectionState.CONNECTED, PrinterState.IDLE)))
        assertFalse(router.homeLinkDown(lanPrinter))
        // Never heard of: not down (the home network is tried first).
        assertFalse(router.homeLinkDown(PrinterId("never-seen")))
    }

    private val plugin = FakeCloudPlugin()
    private val lanPrinter = PrinterId("lan-uuid-1")

    /** A tunnel that lists one file, Cube.3mf, from the internal storage. */
    private fun cubeTunnel(): (String) -> dev.skye.orcahandy.core.lan.TunnelFileChannel = { _ ->
        val answers = java.util.concurrent.LinkedBlockingQueue<ByteArray>()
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

    /** With the home link already down (away from home), the tunnel goes first: no wait for the home network. */
    @Test
    fun withTheHomeLinkDownTheTunnelGoesFirst() = runBlocking<Unit> {
        plugin.signIn(CloudPrinter("SERIAL0001", "P2S", "P2S", online = true))
        lan.emit(GatewayEvent.PrinterChanged(PrinterSummary(lanPrinter, "P2S", "P2S", ConnectionState.RECONNECTING, PrinterState.UNKNOWN)))
        plugin.printerFiles = cubeTunnel()
        assertEquals(listOf("Cube.3mf"), router.listFiles(lanPrinter).map { it.name })
        assertEquals(0, lan.listFilesCalls)
        // The tunnel can't open: the home network is still tried.
        plugin.printerFiles = { null }
        assertEquals(emptyList<JobFile>(), router.listFiles(lanPrinter))
        assertEquals(1, lan.listFilesCalls)
        // Connected again: home first, the tunnel isn't asked.
        lan.emit(GatewayEvent.PrinterChanged(PrinterSummary(lanPrinter, "P2S", "P2S", ConnectionState.CONNECTED, PrinterState.IDLE)))
        var asked = false
        plugin.printerFiles = { asked = true; null }
        router.listFiles(lanPrinter)
        assertFalse(asked)
        assertEquals(2, lan.listFilesCalls)
    }
    private val twin = PrinterId(CloudTransport.printerId("SERIAL0001"))
    private val home = LocalTarget("192.0.2.40", "code1234")
    private val router = SignedControlRouter(
        lan,
        plugin,
        serialOf = { if (it == lanPrinter) "SERIAL0001" else null },
        localIdOf = { if (it == "SERIAL0001") lanPrinter else null },
        localTargetOf = { if (it == lanPrinter) home else null },
    )
    private val seen = ArrayList<GatewayEvent>()

    init {
        router.observe { seen += it }
    }

    private fun lanStatus(controls: Boolean?) = PrinterStatus(
        printerId = lanPrinter,
        connection = ConnectionState.CONNECTED,
        state = PrinterState.PRINTING,
        controlsAvailable = controls,
        controlsNote = if (controls == false) "Turn on Developer Mode" else null,
        observedAtEpochMs = 1,
    )

    private fun lastStatus() = seen.filterIsInstance<GatewayEvent.StatusChanged>().last().status

    @Test
    fun signedOutTheLocalNetworkAnswerIsKept() = runBlocking {
        lan.emit(GatewayEvent.StatusChanged(lanStatus(controls = false)))
        assertEquals(false, lastStatus().controlsAvailable)
        assertEquals("Turn on Developer Mode", lastStatus().controlsNote)

        assertEquals("lan refused", router.send(PrinterCommand.Pause(lanPrinter)).message)
        assertEquals(1, lan.commands.size)
        assertTrue(plugin.sent.isEmpty())
    }

    @Test
    fun signedInRefusedControlsGoThroughTheSignedRoute() = runBlocking {
        plugin.signIn(CloudPrinter("SERIAL0001", "P2S", "P2S", online = true))
        lan.emit(GatewayEvent.StatusChanged(lanStatus(controls = false)))
        assertEquals(true, lastStatus().controlsAvailable)
        assertNull(lastStatus().controlsNote)

        val result = router.send(PrinterCommand.SetNozzleTemperature(lanPrinter, 210))
        assertTrue(result.accepted)
        assertEquals(listOf("SERIAL0001" to CloudCommand("set_nozzle_temperature", 210)), plugin.sent.toList())
        assertTrue(lan.commands.isEmpty())
    }

    @Test
    fun aFileStillOnThePhoneGoesUpThroughBambuCloud() = runBlocking {
        plugin.signIn(CloudPrinter("SERIAL0001", "P2S", "P2S", online = true))
        lan.emit(GatewayEvent.StatusChanged(lanStatus(controls = false).copy(state = PrinterState.IDLE)))
        val file = JobFile("/data/user/0/dev.skye.orcahandy/files/slicer/slices/ab/Whippet.gcode.3mf", "Whippet.gcode.3mf", 1000, dev.skye.orcahandy.core.JobSource.PHONE)
        val mapping = dev.skye.orcahandy.core.PrintMapping(1, mapOf(1 to dev.skye.orcahandy.core.SlotRef(0, 3)))
        val result = router.submitPrint(
            PrintRequest(lanPrinter, file, dev.skye.orcahandy.core.CloudPrintMode.LAN_FIRST, confirmUploadToCloud = true,
                plate = 1, mapping = mapping),
        )
        assertTrue(result.accepted)
        val (serial, print) = plugin.phonePrints.single()
        assertEquals("SERIAL0001", serial)
        assertEquals(file.id, print.path)
        assertEquals("Whippet", print.taskName)
        assertEquals("[3]", print.mapping!!.amsMapping())
        assertTrue(plugin.storagePrints.isEmpty())
        assertTrue(plugin.sent.isEmpty())
    }

    @Test
    fun aFileOnThePhoneNeedsTheUploadConsent() = runBlocking {
        plugin.signIn(CloudPrinter("SERIAL0001", "P2S", "P2S", online = true))
        lan.emit(GatewayEvent.StatusChanged(lanStatus(controls = false).copy(state = PrinterState.IDLE)))
        val file = JobFile("/data/user/0/dev.skye.orcahandy/files/a.gcode.3mf", "a.gcode.3mf", 1000, dev.skye.orcahandy.core.JobSource.PHONE)
        val result = router.submitPrint(PrintRequest(lanPrinter, file, dev.skye.orcahandy.core.CloudPrintMode.LAN_FIRST, confirmUploadToCloud = false))
        assertFalse(result.accepted)
        assertTrue(plugin.phonePrints.isEmpty())
    }

    @Test
    fun aFileOnThePhoneWithoutBambuCloudIsNotSentAnywhere() = runBlocking {
        val other = PrinterId("lan-only-2")
        val file = JobFile("/data/user/0/dev.skye.orcahandy/files/a.gcode.3mf", "a.gcode.3mf", 1000, dev.skye.orcahandy.core.JobSource.PHONE)
        val result = router.submitPrint(PrintRequest(other, file, dev.skye.orcahandy.core.CloudPrintMode.LAN_FIRST, confirmUploadToCloud = false))
        assertFalse(result.accepted)
        assertTrue(plugin.phonePrints.isEmpty())
    }

    @Test
    fun storagePrintsGoAsStudiosFileBrowserSendsThem() = runBlocking {
        plugin.signIn(CloudPrinter("SERIAL0001", "P2S", "P2S", online = true))
        lan.emit(GatewayEvent.StatusChanged(lanStatus(controls = false).copy(state = PrinterState.IDLE)))
        val file = JobFile("/sdcard/Cable clips.gcode.3mf", "Cable clips.gcode.3mf", 1000, dev.skye.orcahandy.core.JobSource.PRINTER_STORAGE)
        val mapping = dev.skye.orcahandy.core.PrintMapping(2, mapOf(2 to dev.skye.orcahandy.core.SlotRef(0, 2)))
        val result = router.submitPrint(
            PrintRequest(lanPrinter, file, dev.skye.orcahandy.core.CloudPrintMode.LAN_FIRST, confirmUploadToCloud = false,
                plate = 2, mapping = mapping, timelapse = true),
        )
        assertTrue(result.accepted)
        val (serial, print) = plugin.storagePrints.single()
        assertEquals("SERIAL0001", serial)
        assertEquals("/sdcard/Cable clips.gcode.3mf", print.path)
        assertEquals("Cable clips", print.taskName)
        assertEquals(2, print.plate)
        assertEquals("[-1,2]", print.mapping!!.amsMapping())
        assertTrue(print.timelapse)
        assertTrue(plugin.sent.isEmpty())
    }

    @Test
    fun atHomeSignedCommandsGoOverTheLocalNetwork() = runBlocking {
        plugin.signIn(CloudPrinter("SERIAL0001", "P2S", "P2S", online = true))
        lan.emit(GatewayEvent.StatusChanged(lanStatus(controls = false)))
        router.send(PrinterCommand.SetLight(lanPrinter, on = true))
        assertEquals(listOf<LocalTarget?>(home), plugin.sentLocal.toList())
        assertTrue(lan.commands.isEmpty())
    }

    @Test
    fun signedMovesAreCheckedAgainstWhatThePrinterIsDoing() = runBlocking {
        plugin.signIn(CloudPrinter("SERIAL0001", "P2S", "P2S", online = true))
        lan.emit(GatewayEvent.StatusChanged(lanStatus(controls = false))) // printing

        val refused = router.send(PrinterCommand.Move(lanPrinter, Axis.X, 10))
        assertFalse(refused.accepted)
        assertEquals("Pause the print to move things.", refused.message)
        assertTrue(plugin.sent.isEmpty(), "nothing signed")

        lan.emit(GatewayEvent.StatusChanged(lanStatus(controls = false).copy(state = PrinterState.PAUSED, nozzleCelsius = 25.0)))
        plugin.reply = { CloudCommandResult(accepted = true, message = "Moved", confirmed = true) }
        val moved = router.send(PrinterCommand.Move(lanPrinter, Axis.Z, -10))
        assertTrue(moved.accepted)
        assertTrue(moved.confirmed, "the printer's echo confirms it")
        assertEquals("SERIAL0001" to CloudCommand("move", axis = "Z", millimetres = -10), plugin.sent.single())
        assertTrue(plugin.sent.single().second.sendOnce)

        val cold = router.send(PrinterCommand.Extrude(lanPrinter, 10))
        assertFalse(cold.accepted)
        assertEquals(1, plugin.sent.size)
        assertFalse(router.send(PrinterCommand.Move(lanPrinter, Axis.X, 50)).accepted, "50 mm is never one command")
    }

    @Test
    fun anUnconfirmedSignedMoveStaysUnconfirmed() = runBlocking {
        plugin.signIn(CloudPrinter("SERIAL0001", "P2S", "P2S", online = true))
        lan.emit(GatewayEvent.StatusChanged(lanStatus(controls = false).copy(state = PrinterState.IDLE)))
        plugin.reply = { CloudCommandResult(accepted = true, message = "Sent to the printer.") }
        val result = router.send(PrinterCommand.Home(lanPrinter))
        assertTrue(result.accepted)
        assertFalse(result.confirmed)
        assertEquals("SERIAL0001" to CloudCommand("home"), plugin.sent.single())
    }

    @Test
    fun aBedSlingersYAndZAreFlippedLikeBambuStudio() = runBlocking {
        val a1Router = SignedControlRouter(
            lan,
            plugin,
            serialOf = { if (it == lanPrinter) "03900A000000001" else null },
        )
        plugin.signIn(CloudPrinter("03900A000000001", "A1", "A1", online = true))
        lan.emit(GatewayEvent.StatusChanged(lanStatus(controls = false).copy(state = PrinterState.IDLE)))
        a1Router.send(PrinterCommand.Move(lanPrinter, Axis.Y, 10))
        a1Router.send(PrinterCommand.Move(lanPrinter, Axis.X, 10))
        assertEquals(listOf(CloudCommand("move", axis = "Y", millimetres = -10), CloudCommand("move", axis = "X", millimetres = 10)), plugin.sent.map { it.second })
        a1Router.close()
    }

    @Test
    fun whileTheLocalLinkIsDownSignedCommandsGoThroughTheCloud() = runBlocking {
        plugin.signIn(CloudPrinter("SERIAL0001", "P2S", "P2S", online = true))
        lan.emit(GatewayEvent.StatusChanged(lanStatus(controls = false).copy(connection = ConnectionState.RECONNECTING)))
        router.send(PrinterCommand.SetLight(lanPrinter, on = true))
        assertEquals(listOf<LocalTarget?>(null), plugin.sentLocal.toList())
    }

    @Test
    fun theLocalTargetNeverPrintsItsAccessCode() {
        assertFalse(home.toString().contains("code1234"))
    }

    @Test
    fun signingInUpdatesTheLastStatusAtOnce() {
        lan.emit(GatewayEvent.StatusChanged(lanStatus(controls = false)))
        assertEquals(false, lastStatus().controlsAvailable)
        plugin.signIn(CloudPrinter("SERIAL0001", "P2S", "P2S", online = true))
        assertEquals(true, lastStatus().controlsAvailable)
        plugin.signOut()
        assertEquals(false, lastStatus().controlsAvailable)
    }

    @Test
    fun beforeTheLocalStatusSaysAnythingCommandsAreSigned() {
        // Right after the printer woke up its local status did not say whether
        // Developer Mode was on, the command went out unsigned and was ignored.
        plugin.signIn(CloudPrinter("SERIAL0001", "P2S", "P2S", online = true))
        lan.emit(GatewayEvent.StatusChanged(lanStatus(controls = null)))
        runBlocking { router.send(PrinterCommand.SetNozzleTemperature(lanPrinter, 0)) }
        assertEquals(listOf("SERIAL0001" to CloudCommand("set_nozzle_temperature", 0)), plugin.sent.toList())
        assertTrue(lan.commands.isEmpty())

        // Before any status at all, too.
        plugin.sent.clear()
        val fresh = PrinterId("lan-uuid-2")
        val router2 = SignedControlRouter(lan, plugin, serialOf = { if (it == fresh) "SERIAL0001" else null })
        runBlocking { router2.send(PrinterCommand.Pause(fresh)) }
        assertEquals(1, plugin.sent.size)
    }

    @Test
    fun awayFromTheLocalNetworkTheAccountCopyTakesOver() = runBlocking<Unit> {
        // Off Wi-Fi, the printer added by IP showed as unreachable,
        // although Bambu Cloud reached it fine.
        plugin.signIn(CloudPrinter("SERIAL0001", "P2S", "P2S", online = true))
        lan.printers = listOf(
            PrinterSummary(lanPrinter, "Workshop P2S", "P2S", ConnectionState.DISCONNECTED, PrinterState.UNKNOWN),
            PrinterSummary(twin, "Workshop P2S", "P2S", ConnectionState.CONNECTED, PrinterState.IDLE),
        )
        // The account copy never shows as a second printer; while it is the only way in, the local one is online.
        val listed = router.listPrinters()
        assertEquals(listOf(lanPrinter), listed.map { it.id })
        assertEquals(ConnectionState.CONNECTED, listed.single().connection)

        lan.emit(GatewayEvent.StatusChanged(lanStatus(controls = true).copy(connection = ConnectionState.DISCONNECTED)))
        lan.emit(
            GatewayEvent.StatusChanged(
                PrinterStatus(
                    printerId = twin,
                    connection = ConnectionState.CONNECTED,
                    state = PrinterState.IDLE,
                    nozzleCelsius = 25.0,
                    controlsAvailable = true,
                    airduct = true,
                    observedAtEpochMs = 2,
                ),
            ),
        )
        val away = lastStatus()
        assertEquals(lanPrinter, away.printerId)
        assertEquals(ConnectionState.CONNECTED, away.connection)
        assertEquals(25.0, away.nozzleCelsius)
        assertTrue(away.viaCloud)
        assertTrue(seen.none { it is GatewayEvent.StatusChanged && it.status.printerId == twin }, "the account copy never reaches the screens")
        assertTrue(seen.none { it is GatewayEvent.PrinterChanged && it.printer.id == twin })

        // Commands go through the account, even though the local status once said they work locally.
        router.send(PrinterCommand.SetFan(lanPrinter, 2, 50))
        assertEquals("SERIAL0001" to CloudCommand("set_fan", fanId = 2, percent = 50, airduct = true), plugin.sent.last())
        assertTrue(lan.commands.isEmpty())

        // Back home: the local network wins again, and later account reports don't override it.
        lan.emit(GatewayEvent.StatusChanged(lanStatus(controls = true)))
        assertFalse(lastStatus().viaCloud)
        assertEquals(PrinterState.PRINTING, lastStatus().state)
        lan.emit(GatewayEvent.StatusChanged(away.copy(printerId = twin, viaCloud = false, observedAtEpochMs = 3)))
        assertFalse(lastStatus().viaCloud)
        router.send(PrinterCommand.Resume(lanPrinter))
        assertEquals(1, lan.commands.size)
    }

    @Test
    fun signingOutAwayFromHomeDropsTheAccountCopysOldNews() {
        plugin.signIn(CloudPrinter("SERIAL0001", "P2S", "P2S", online = true))
        lan.emit(GatewayEvent.StatusChanged(lanStatus(controls = true).copy(connection = ConnectionState.DISCONNECTED)))
        lan.emit(
            GatewayEvent.StatusChanged(
                PrinterStatus(printerId = twin, connection = ConnectionState.CONNECTED, state = PrinterState.IDLE, observedAtEpochMs = 2),
            ),
        )
        assertTrue(lastStatus().viaCloud)
        plugin.signOut()
        // Without the account there is no cloud copy: the printer is as the local network sees it.
        assertFalse(lastStatus().viaCloud)
        assertEquals(ConnectionState.DISCONNECTED, lastStatus().connection)
    }

    @Test
    fun printersNotOnTheAccountOrWithLocalControlsStayLocal() = runBlocking {
        plugin.signIn(CloudPrinter("OTHER", "Other", "X1C", online = true))
        lan.emit(GatewayEvent.StatusChanged(lanStatus(controls = false)))
        assertEquals(false, lastStatus().controlsAvailable)

        plugin.signIn(CloudPrinter("SERIAL0001", "P2S", "P2S", online = true))
        lan.emit(GatewayEvent.StatusChanged(lanStatus(controls = true)))
        router.send(PrinterCommand.Resume(lanPrinter))
        assertEquals(1, lan.commands.size) // Developer Mode on: the local network does it
        assertTrue(plugin.sent.isEmpty())
    }
}
