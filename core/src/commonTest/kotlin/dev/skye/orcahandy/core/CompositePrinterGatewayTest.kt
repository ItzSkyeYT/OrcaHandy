package dev.skye.orcahandy.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlinx.coroutines.runBlocking

class CompositePrinterGatewayTest {
    /** A tiny in-memory backend with its own printers. */
    private class StubGateway(
        override val backendName: String,
        private val printers: List<PrinterSummary>,
        var failListing: Boolean = false,
    ) : PrinterGateway {
        val commands = ArrayList<PrinterCommand>()
        private val listeners = ListenerList<(GatewayEvent) -> Unit>()

        fun emit(event: GatewayEvent) = listeners.forEach { it(event) }

        override fun authState() = AuthState.SIGNED_OUT
        override suspend fun beginLogin(): LoginRequest = error("unused")
        override suspend fun completeLogin(callbackUri: String): AuthState = error("unused")
        override suspend fun signOut() = Unit
        override suspend fun listPrinters(): List<PrinterSummary> {
            if (failListing) throw GatewayException("down", "$backendName is down.")
            return printers
        }
        override suspend fun listFiles(printerId: PrinterId): List<JobFile> =
            listOf(JobFile("$backendName-file", "$backendName.3mf", 1, JobSource.PRINTER_STORAGE))
        override fun observe(listener: (GatewayEvent) -> Unit): AutoCloseable {
            listeners += listener
            return AutoCloseable { listeners -= listener }
        }
        override suspend fun send(command: PrinterCommand): CommandResult {
            commands += command
            return CommandResult(accepted = true, message = backendName)
        }
        override suspend fun submitPrint(request: PrintRequest) = CommandResult(accepted = true, message = backendName)
        override suspend fun openCamera(printerId: PrinterId): CameraSession = error("unused")
    }

    private fun printer(id: String) = PrinterSummary(PrinterId(id), id, null, ConnectionState.CONNECTED, PrinterState.IDLE)

    private val lan = StubGateway("lan", listOf(printer("lan-1")))
    private val demo = StubGateway("demo", listOf(printer("demo-1"), printer("demo-2")))
    private val composite = CompositePrinterGateway(listOf(lan, demo))

    @Test
    fun printersFromEverySourceAreListedAndCommandsGoToTheirOwner() = runBlocking {
        assertEquals(listOf("lan-1", "demo-1", "demo-2"), composite.listPrinters().map { it.id.value })

        assertEquals("lan", composite.send(PrinterCommand.Pause(PrinterId("lan-1"))).message)
        assertEquals("demo", composite.send(PrinterCommand.Stop(PrinterId("demo-2"))).message)
        assertEquals<List<PrinterCommand>>(listOf(PrinterCommand.Pause(PrinterId("lan-1"))), lan.commands)
        assertEquals("demo.3mf", composite.listFiles(PrinterId("demo-1")).single().name)
    }

    @Test
    fun anUnknownPrinterIsRefusedNotGuessed() = runBlocking {
        composite.listPrinters()

        val result = composite.send(PrinterCommand.Pause(PrinterId("nobody")))

        assertFalse(result.accepted)
        assertTrue(lan.commands.isEmpty() && demo.commands.isEmpty())
    }

    @Test
    fun ownershipIsAlsoLearnedFromEvents() = runBlocking {
        lan.emit(GatewayEvent.PrinterChanged(printer("lan-new")))

        assertEquals("lan", composite.send(PrinterCommand.Resume(PrinterId("lan-new"))).message)
    }

    @Test
    fun aDisabledSourceDisappearsAndIsSilenced() = runBlocking {
        val events = ArrayList<GatewayEvent>()
        composite.observe(events::add)
        composite.listPrinters()

        composite.setEnabled(demo, false)
        demo.emit(GatewayEvent.PrinterChanged(printer("demo-1")))

        assertEquals(listOf("lan-1"), composite.listPrinters().map { it.id.value })
        assertFalse(composite.send(PrinterCommand.Pause(PrinterId("demo-1"))).accepted)
        assertTrue(events.isEmpty(), "events from a disabled source are dropped")
        assertFalse(composite.isEnabled(demo))

        composite.setEnabled(demo, true)
        assertEquals(3, composite.listPrinters().size)
    }

    @Test
    fun oneSourceFailingDoesNotHideTheOthers() = runBlocking {
        val events = ArrayList<GatewayEvent>()
        composite.observe(events::add)
        lan.failListing = true

        val printers = composite.listPrinters()

        assertEquals(listOf("demo-1", "demo-2"), printers.map { it.id.value })
        assertEquals("lan is down.", (events.single() as GatewayEvent.GatewayError).message)
    }

    @Test
    fun whenEverySourceFailsTheFirstFailureIsThrown() = runBlocking {
        lan.failListing = true
        demo.failListing = true

        try {
            composite.listPrinters()
            fail("expected a GatewayException")
        } catch (expected: GatewayException) {
            assertEquals("lan is down.", expected.message)
        }
    }

    @Test
    fun refreshDropsLiveDataOfPrintersThatLeftTheList() = runBlocking {
        val repository = PrinterRepository(composite)
        repository.refresh()
        demo.emit(
            GatewayEvent.StatusChanged(
                PrinterStatus(PrinterId("demo-1"), ConnectionState.CONNECTED, PrinterState.PRINTING, observedAtEpochMs = 1),
            ),
        )
        repository.refreshFiles(PrinterId("demo-1"))
        assertTrue(PrinterId("demo-1") in repository.snapshot().statuses)

        composite.setEnabled(demo, false)
        repository.refresh()

        val snapshot = repository.snapshot()
        assertEquals(setOf(PrinterId("lan-1")), snapshot.printers.keys)
        assertFalse(PrinterId("demo-1") in snapshot.statuses)
        assertFalse(PrinterId("demo-1") in snapshot.files)
        assertFalse(PrinterId("demo-1") in snapshot.fileProblems)
        repository.close()
    }
}
