@file:OptIn(kotlin.concurrent.atomics.ExperimentalAtomicApi::class)

package dev.skye.orcahandy.core

import kotlin.concurrent.atomics.AtomicReference
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PrinterRepositoryTest {
    @Test
    fun refreshCopiesPrintersIntoOneSnapshot() {
        val gateway = FakePrinterGateway()
        val repository = PrinterRepository(gateway)

        runSuspend { repository.refresh() }

        assertEquals(listOf("fake-printer-1"), repository.snapshot().printers.keys.map { it.value })
        repository.close()
    }

    @Test
    fun statusEventsAreNormalizedAndForwarded() {
        val gateway = FakePrinterGateway()
        val repository = PrinterRepository(gateway)
        val received = AtomicReference<PrinterRepositoryState?>(null)
        val subscription = repository.observe { received.store(it) }

        gateway.emitStatus(
            PrinterStatus(
                printerId = PrinterId("fake-printer-1"),
                connection = ConnectionState.CONNECTED,
                state = PrinterState.PRINTING,
                jobName = "test-job",
                progressPercent = 25,
                observedAtEpochMs = 0,
            ),
        )

        assertEquals(PrinterState.PRINTING, repository.snapshot().statuses[PrinterId("fake-printer-1")]?.state)
        assertEquals("test-job", received.load()!!.statuses[PrinterId("fake-printer-1")]?.jobName)
        subscription.close()
        repository.close()
    }

    @Test
    fun closingRepositoryStopsForwardingEvents() {
        val gateway = FakePrinterGateway()
        val repository = PrinterRepository(gateway)
        var calls = 0
        repository.observe { calls += 1 }
        repository.close()
        gateway.emitStatus(
            PrinterStatus(
                printerId = PrinterId("fake-printer-1"),
                connection = ConnectionState.CONNECTED,
                state = PrinterState.IDLE,
                observedAtEpochMs = 0,
            ),
        )

        assertTrue(calls == 1)
    }

    @Test
    fun reconnectingAndDisconnectedStatesRemainVisible() {
        val gateway = FakePrinterGateway()
        val repository = PrinterRepository(gateway)

        gateway.emitEvent(
            GatewayEvent.PrinterChanged(
                PrinterSummary(
                    id = PrinterId("fake-printer-1"),
                    name = "Demo Printer",
                    model = "Demo",
                    connection = ConnectionState.RECONNECTING,
                    state = PrinterState.UNKNOWN,
                ),
            ),
        )
        assertEquals(ConnectionState.RECONNECTING, repository.snapshot().printers[PrinterId("fake-printer-1")]?.connection)

        gateway.emitEvent(
            GatewayEvent.PrinterChanged(
                PrinterSummary(
                    id = PrinterId("fake-printer-1"),
                    name = "Demo Printer",
                    model = "Demo",
                    connection = ConnectionState.DISCONNECTED,
                    state = PrinterState.UNKNOWN,
                ),
            ),
        )
        assertEquals(ConnectionState.DISCONNECTED, repository.snapshot().printers[PrinterId("fake-printer-1")]?.connection)
        repository.close()
    }

    @Test
    fun fakeGatewayAppliesTheSameCommandAndConsentPolicy() {
        val gateway = FakePrinterGateway()
        val printer = PrinterId("fake-printer-1")
        val file = JobFile("f", "part.3mf", 1, JobSource.CLOUD_LIBRARY)
        val onPrinter = JobFile("g", "part.3mf", 1, JobSource.PRINTER_STORAGE)

        val hot = runSuspend { gateway.send(PrinterCommand.SetNozzleTemperature(printer, 351)) }
        val lanFirst = runSuspend { gateway.submitPrint(PrintRequest(printer, file, CloudPrintMode.LAN_FIRST, false)) }
        val lanOnly = runSuspend { gateway.submitPrint(PrintRequest(printer, file, CloudPrintMode.LAN_ONLY, false)) }
        // 13 Dec: a file already on the printer never leaves it, so it needs no consent (Android sends LAN_FIRST).
        val storage = runSuspend { gateway.submitPrint(PrintRequest(printer, onPrinter, CloudPrintMode.LAN_FIRST, false)) }

        assertFalse(hot.accepted)
        assertFalse(lanFirst.accepted, "LAN_FIRST may fall back to the cloud")
        assertTrue(lanOnly.accepted)
        assertTrue(storage.accepted)
    }

    @Test
    fun refreshFilesStoresFilesPerPrinterAndErrorsCanBeCleared() {
        val gateway = FakePrinterGateway()
        val repository = PrinterRepository(gateway)
        val printer = PrinterId("fake-printer-1")

        runSuspend { repository.refreshFiles(printer) }
        assertEquals(listOf("Demo part.3mf"), repository.snapshot().files[printer]?.map { it.name })

        gateway.emitEvent(GatewayEvent.GatewayError("x", "boom"))
        assertEquals("x", repository.snapshot().lastError?.code)
        repository.clearError()
        assertEquals(null, repository.snapshot().lastError)
        repository.close()
    }

    @Test
    fun statusFreshnessIsDeterministic() {
        val status = PrinterStatus(
            printerId = PrinterId("fake-printer-1"),
            connection = ConnectionState.CONNECTED,
            state = PrinterState.IDLE,
            observedAtEpochMs = 10_000,
        )

        assertEquals(StatusFreshness.FRESH, status.freshnessAt(nowEpochMs = 10_500, maxAgeMs = 500))
        assertEquals(StatusFreshness.STALE, status.freshnessAt(nowEpochMs = 10_501, maxAgeMs = 500))
        assertEquals(StatusFreshness.FRESH, status.freshnessAt(nowEpochMs = 9_999, maxAgeMs = 500))
    }

    /**
     * A gateway whose list answer was built before [whileListing] runs: events delivered
     * there reach the repository while the (by then stale) list is still on its way.
     */
    private class SlowListGateway(
        private val listed: List<PrinterSummary>,
    ) : PrinterGateway by FakePrinterGateway() {
        private val listeners = mutableListOf<(GatewayEvent) -> Unit>()
        var whileListing: () -> Unit = {}

        override fun observe(listener: (GatewayEvent) -> Unit): AutoCloseable {
            listeners += listener
            return AutoCloseable { listeners -= listener }
        }

        fun emit(event: GatewayEvent) = listeners.forEach { it(event) }

        override suspend fun listPrinters(): List<PrinterSummary> {
            whileListing()
            return listed
        }
    }

    private fun printer(id: String, state: PrinterState = PrinterState.IDLE, firmware: String? = null, name: String = id) =
        PrinterSummary(PrinterId(id), name, "Bambu Lab P2S", ConnectionState.CONNECTED, state, firmware)

    @Test
    fun anEventThatArrivesDuringARefreshIsNotOverwrittenByTheOlderList() {
        val gateway = SlowListGateway(listed = listOf(printer("p2s")))
        val repository = PrinterRepository(gateway)
        gateway.whileListing = { gateway.emit(GatewayEvent.PrinterChanged(printer("p2s", PrinterState.PRINTING, "01.03.00.00"))) }

        runSuspend { repository.refresh() }

        val p2s = repository.snapshot().printers.getValue(PrinterId("p2s"))
        assertEquals("01.03.00.00", p2s.firmware)
        assertEquals(PrinterState.PRINTING, p2s.state)
        repository.close()
    }

    @Test
    fun theListStillReplacesOlderEventsAndPrunesPrintersItNoLongerHas() {
        val gateway = SlowListGateway(listed = listOf(printer("a", name = "New name")))
        val repository = PrinterRepository(gateway)
        gateway.emit(GatewayEvent.PrinterChanged(printer("a", name = "Old name")))
        gateway.emit(GatewayEvent.PrinterChanged(printer("removed")))
        // Even an event during the refresh does not keep a printer the list no longer has.
        gateway.whileListing = { gateway.emit(GatewayEvent.PrinterChanged(printer("removed", PrinterState.PRINTING))) }

        runSuspend { repository.refresh() }

        val printers = repository.snapshot().printers
        assertEquals(setOf(PrinterId("a")), printers.keys)
        assertEquals("New name", printers.getValue(PrinterId("a")).name)

        // Later refreshes start from a clean slate: the list wins again.
        gateway.whileListing = {}
        gateway.emit(GatewayEvent.PrinterChanged(printer("a", name = "Event name")))
        runSuspend { repository.refresh() }
        assertEquals("New name", repository.snapshot().printers.getValue(PrinterId("a")).name)
        repository.close()
    }

    @Test
    fun aPrinterProblemClearsWhenThatPrinterConnectsAgain() {
        val gateway = SlowListGateway(listed = emptyList())
        val repository = PrinterRepository(gateway)
        gateway.emit(GatewayEvent.GatewayError("printer_unreachable", "P2S: Could not reach the printer.", PrinterId("p2s")))

        gateway.emit(GatewayEvent.PrinterChanged(printer("other")))
        assertEquals("P2S: Could not reach the printer.", repository.snapshot().lastError?.message, "another printer connecting changes nothing")
        gateway.emit(GatewayEvent.PrinterChanged(printer("p2s")))
        assertNull(repository.snapshot().lastError)

        // A problem that is not about one printer stays until the user dismisses it.
        gateway.emit(GatewayEvent.GatewayError("bridge_transport_closed", "Printer gateway stopped"))
        gateway.emit(GatewayEvent.PrinterChanged(printer("p2s")))
        assertEquals("Printer gateway stopped", repository.snapshot().lastError?.message)
        repository.close()
    }

    @Test
    fun aRemovedPrintersProblemGoesWithIt() {
        val gateway = SlowListGateway(listed = listOf(printer("kept")))
        val repository = PrinterRepository(gateway)
        gateway.emit(GatewayEvent.GatewayError("printer_unreachable", "Gone: Wrong access code.", PrinterId("gone")))

        runSuspend { repository.refresh() }

        assertNull(repository.snapshot().lastError)
        repository.close()
    }

    private fun <T> runSuspend(block: suspend () -> T): T {
        var outcome: Result<T>? = null
        block.startCoroutine(object : Continuation<T> {
            override val context = EmptyCoroutineContext

            override fun resumeWith(result: Result<T>) {
                outcome = result
            }
        })
        return checkNotNull(outcome).getOrThrow()
    }
}
