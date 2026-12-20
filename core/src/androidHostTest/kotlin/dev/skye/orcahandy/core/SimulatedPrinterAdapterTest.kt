package dev.skye.orcahandy.core

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Drives the demo adapter through the real bridge path:
 * BridgePrinterGateway → encoder → adapter → v1 envelopes → strict decoder → repository.
 */
class SimulatedPrinterAdapterTest {
    private object ManualRunner : SimulatedPrinterAdapter.Runner {
        override fun execute(task: () -> Unit) = task()
        override fun every(periodMs: Long, task: () -> Unit) = Unit
        override fun shutdown() = Unit
    }

    private var now = 1_700_000_000_000L
    private val ids = AtomicInteger()
    private val adapter = SimulatedPrinterAdapter(clock = { now }, timeScale = 30, runner = ManualRunner)
    private val gateway = BridgePrinterGateway(adapter, requestIds = { "req-${ids.incrementAndGet()}" })
    private val repository = PrinterRepository(gateway)
    private val errors = mutableListOf<GatewayEvent.GatewayError>()

    private val workshop = PrinterId("demo-workshop")
    private val studio = PrinterId("demo-studio")
    private val garage = PrinterId("demo-garage")

    init {
        gateway.observe { if (it is GatewayEvent.GatewayError) errors += it }
        gateway.start()
    }

    @After
    fun noProtocolErrors() {
        assertTrue("the simulator must only emit valid v1: $errors", errors.isEmpty())
        repository.close()
        gateway.close()
    }

    private fun advance(realSeconds: Int, steps: Int = 1) {
        repeat(steps) {
            now += realSeconds * 1000L / steps
            adapter.tick()
        }
    }

    private fun status(id: PrinterId): PrinterStatus = checkNotNull(repository.snapshot().statuses[id])

    @Test
    fun startupPublishesThreeLabelledDemoPrintersOneMidPrint() = runBlocking {
        repository.refresh()
        val snapshot = repository.snapshot()

        assertEquals(setOf(workshop, studio, garage), snapshot.printers.keys)
        assertTrue(snapshot.printers.values.all { it.name.startsWith("Demo") })
        assertEquals(PrinterState.PRINTING, status(workshop).state)
        assertEquals(37, status(workshop).progressPercent)
        assertEquals("Cable clips ×12", status(workshop).jobName)
        assertEquals(220, status(workshop).nozzleTargetCelsius)
        assertEquals(PrinterState.IDLE, status(studio).state)
        assertEquals(ConnectionState.DISCONNECTED, snapshot.printers[garage]?.connection)
        assertNull("an offline printer has no live status", snapshot.statuses[garage])
        assertEquals(now, status(workshop).observedAtEpochMs)
    }

    @Test
    fun theDemoMovesHomesAndExtrudesLikeACarefulPrinter() = runBlocking {
        assertEquals("the idle demo starts unhomed", emptySet<Axis>(), status(studio).homedAxes)
        assertEquals(setOf(Axis.X, Axis.Y, Axis.Z), status(workshop).homedAxes)

        val printing = gateway.send(PrinterCommand.Move(workshop, Axis.X, 10))
        assertFalse(printing.accepted)
        assertEquals("Pause the print to move things.", printing.message)

        val unhomed = gateway.send(PrinterCommand.Move(studio, Axis.X, -10))
        assertTrue("an unhomed axis moves anyway (the app warns first)", unhomed.accepted)
        assertTrue(unhomed.confirmed)
        assertTrue(gateway.send(PrinterCommand.Home(studio)).accepted)
        assertEquals(setOf(Axis.X, Axis.Y, Axis.Z), status(studio).homedAxes)
        assertFalse("homed: not past the end", gateway.send(PrinterCommand.Move(studio, Axis.Z, -1)).accepted)
        assertTrue(gateway.send(PrinterCommand.Move(studio, Axis.Z, 10)).accepted)

        assertFalse("cold nozzle", gateway.send(PrinterCommand.Extrude(studio, 10)).accepted)
        gateway.send(PrinterCommand.SetNozzleTemperature(studio, 220))
        advance(realSeconds = 30, steps = 3)
        assertTrue(gateway.send(PrinterCommand.Extrude(studio, 10)).accepted)
    }

    @Test
    fun aPrintProgressesAndFinishesThenCoolsDown() {
        val before = status(workshop)
        advance(realSeconds = 10)
        val during = status(workshop)
        assertTrue(checkNotNull(during.progressPercent) > checkNotNull(before.progressPercent))
        assertTrue(checkNotNull(during.remainingSeconds) < checkNotNull(before.remainingSeconds))
        assertTrue(checkNotNull(during.layer) > checkNotNull(before.layer))

        advance(realSeconds = 80, steps = 8)
        val done = status(workshop)
        assertEquals(PrinterState.FINISHED, done.state)
        assertEquals(100, done.progressPercent)
        assertEquals(0L, done.remainingSeconds)
        assertEquals(done.totalLayers, done.layer)
        assertEquals(0, done.nozzleTargetCelsius)
        assertEquals("Print finished", done.message)
        assertEquals(PrinterState.FINISHED, repository.snapshot().printers[workshop]?.state)

        advance(realSeconds = 60, steps = 6)
        assertTrue("nozzle cools toward ambient", checkNotNull(status(workshop).nozzleCelsius) < 40.0)
    }

    @Test
    fun pauseFreezesProgressAndResumeContinues() = runBlocking {
        val paused = gateway.send(PrinterCommand.Pause(workshop))
        assertTrue(paused.accepted)
        assertEquals("Paused", paused.message)
        assertEquals(PrinterState.PAUSED, status(workshop).state)

        val frozen = status(workshop).progressPercent
        advance(realSeconds = 20)
        assertEquals(frozen, status(workshop).progressPercent)

        assertTrue(gateway.send(PrinterCommand.Resume(workshop)).accepted)
        advance(realSeconds = 20)
        assertEquals(PrinterState.PRINTING, status(workshop).state)
        assertTrue(checkNotNull(status(workshop).progressPercent) > checkNotNull(frozen))
    }

    @Test
    fun resumeReheatsIfHeatersWereSwitchedOffWhilePaused() = runBlocking {
        gateway.send(PrinterCommand.Pause(workshop))
        gateway.send(PrinterCommand.SetNozzleTemperature(workshop, 0))
        advance(realSeconds = 30, steps = 3)

        gateway.send(PrinterCommand.Resume(workshop))
        assertEquals(PrinterState.PREPARING, status(workshop).state)
        assertEquals(220, status(workshop).nozzleTargetCelsius)

        advance(realSeconds = 10, steps = 10)
        assertEquals(PrinterState.PRINTING, status(workshop).state)
    }

    @Test
    fun stopReturnsToIdleAndRefusesASecondStop() = runBlocking {
        val stopped = gateway.send(PrinterCommand.Stop(workshop))

        assertTrue(stopped.accepted)
        assertEquals(PrinterState.IDLE, status(workshop).state)
        assertNull(status(workshop).jobName)
        assertEquals("Print stopped", status(workshop).message)
        assertEquals(0, status(workshop).bedTargetCelsius)

        val again = gateway.send(PrinterCommand.Stop(workshop))
        assertFalse(again.accepted)
        assertEquals("Nothing to stop.", again.message)
        assertFalse(gateway.send(PrinterCommand.Resume(workshop)).accepted)
    }

    @Test
    fun aSubmittedPrintHeatsUpThenPrints() = runBlocking {
        repository.refreshFiles(studio)
        val cube = checkNotNull(repository.snapshot().files[studio]).first { it.name == "Calibration cube.3mf" }
        assertEquals(JobSource.PRINTER_STORAGE, cube.source)

        val started = gateway.submitPrint(PrintRequest(studio, cube, CloudPrintMode.LAN_ONLY, confirmUploadToCloud = false))
        assertTrue(started.accepted)
        assertEquals(PrinterState.PREPARING, status(studio).state)
        assertEquals("Calibration cube", status(studio).jobName)
        assertEquals(0, status(studio).layer)

        advance(realSeconds = 10, steps = 10)
        assertEquals(PrinterState.PRINTING, status(studio).state)
        assertTrue(checkNotNull(status(studio).nozzleCelsius) > 215.0)

        advance(realSeconds = 40, steps = 4)
        assertEquals(PrinterState.FINISHED, status(studio).state)
    }

    @Test
    fun aBusyPrinterRefusesAnotherPrint() = runBlocking {
        val files = gateway.listFiles(workshop)
        val result = gateway.submitPrint(PrintRequest(workshop, files.first(), CloudPrintMode.LAN_ONLY, false))

        assertFalse(result.accepted)
        assertEquals("Demo · Workshop is busy.", result.message)
    }

    @Test
    fun anOfflinePrinterRefusesCommandsAndFileListing() = runBlocking {
        val pause = gateway.send(PrinterCommand.Pause(garage))
        assertFalse(pause.accepted)
        assertEquals("Demo · Garage is offline.", pause.message)

        try {
            gateway.listFiles(garage)
            fail("expected a refusal")
        } catch (expected: GatewayException) {
            assertEquals(BridgePrinterGateway.REQUEST_REFUSED_CODE, expected.code)
            assertEquals("Demo · Garage is offline.", expected.message)
        }

        repository.refreshFiles(garage)
        assertEquals("Demo · Garage is offline.", repository.snapshot().fileProblems[garage])
        assertNull("a file listing problem is not an app-wide error", repository.snapshot().lastError)
    }

    @Test
    fun temperatureCommandsMoveTargetsAndReadings() = runBlocking {
        val nozzle = gateway.send(PrinterCommand.SetNozzleTemperature(studio, 200))
        val bed = gateway.send(PrinterCommand.SetBedTemperature(studio, 55))
        assertEquals("Nozzle target 200 °C", nozzle.message)
        assertEquals("Bed target 55 °C", bed.message)

        advance(realSeconds = 20, steps = 20)

        assertEquals(200, status(studio).nozzleTargetCelsius)
        assertEquals(200.0, checkNotNull(status(studio).nozzleCelsius), 1.0)
        assertEquals(55.0, checkNotNull(status(studio).bedCelsius), 1.0)
        assertFalse("bounds are enforced before the adapter", gateway.send(PrinterCommand.SetBedTemperature(studio, 150)).accepted)
    }

    @Test
    fun aStoppedAdapterIsReportedAsNotRunning() = runBlocking {
        adapter.stop()

        val result = gateway.send(PrinterCommand.Pause(workshop))

        assertFalse(result.accepted)
        assertEquals("The printer gateway is not running.", result.message)
    }
}

class SimulatedPrinterAdapterThreadingTest {
    @Test
    fun theBackgroundRunnerDeliversOnItsOwnThreadAndStopsCleanly() {
        val adapter = SimulatedPrinterAdapter(timeScale = 30)
        val gateway = BridgePrinterGateway(adapter, requestTimeoutMs = 2_000)
        val repository = PrinterRepository(gateway)
        val errors = CopyOnWriteArrayList<GatewayEvent>()
        gateway.observe { if (it is GatewayEvent.GatewayError) errors += it }
        gateway.start()

        val printers = runBlocking { gateway.listPrinters() }
        assertEquals(3, printers.size)
        val deadline = System.currentTimeMillis() + 3_000
        while (repository.snapshot().statuses.size < 2 && System.currentTimeMillis() < deadline) Thread.sleep(20)
        assertEquals(2, repository.snapshot().statuses.size)
        val result = runBlocking { gateway.send(PrinterCommand.Pause(PrinterId("demo-workshop"))) }
        assertTrue(result.accepted)

        gateway.close()
        repository.close()
        assertTrue(errors.isEmpty())
    }
}
