package dev.skye.orcahandy.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield

class MotionQueueTest {
    private val printer = PrinterId("p1")
    private val other = PrinterId("p2")

    /** A queue whose sends wait until the test answers them, on runBlocking's single thread. */
    private class Harness(scope: CoroutineScope) {
        val inFlight = ArrayList<Pair<PrinterCommand, CompletableDeferred<CommandResult>>>()
        val outcomes = ArrayList<MotionQueue.Outcome>()
        var ready = true
        val queue = MotionQueue(scope, send = { command ->
            val answer = CompletableDeferred<CommandResult>()
            inFlight += command to answer
            answer.await()
        }, isReady = { ready })

        fun tap(vararg steps: PrinterCommand) = queue.submit(steps.toList()) { outcomes += it }

        suspend fun settle() = repeat(20) { yield() }

        suspend fun answer(accepted: Boolean = true, confirmed: Boolean = true, message: String = "ok") {
            settle()
            inFlight.first { !it.second.isCompleted }.second.complete(CommandResult(accepted, message = message, confirmed = confirmed))
            settle()
        }
    }

    private fun test(body: suspend Harness.() -> Unit) = runBlocking {
        val job = Job()
        try {
            Harness(CoroutineScope(coroutineContext + job)).body()
        } finally {
            job.cancel()
        }
    }

    private fun move(mm: Int, axis: Axis = Axis.X, id: PrinterId = printer) = PrinterCommand.Move(id, axis, mm)

    @Test
    fun movesGoOneAtATimeInOrderAndAreNeverMerged() = test {
        tap(move(10))
        tap(move(10))
        settle()
        assertEquals(1, inFlight.size, "only the first is out")
        answer()
        assertEquals(listOf(move(10), move(10)), inFlight.map { it.first }, "the same move twice is two moves")
        answer()
        assertEquals<List<MotionQueue.Outcome>>(listOf(MotionQueue.Outcome.Done, MotionQueue.Outcome.Done), outcomes)
    }

    @Test
    fun threeWaitBehindTheOneInFlightAndMoreAreIgnored() = test {
        assertTrue(tap(move(1)))
        settle()
        assertTrue(tap(move(1)))
        assertTrue(tap(move(1)))
        assertTrue(tap(move(1)))
        assertFalse(tap(move(1)), "a fourth waiting tap is turned away")
        assertEquals(listOf<MotionQueue.Outcome>(MotionQueue.Outcome.Ignored), outcomes)
        assertEquals(3, queue.waitingFor(printer))
        repeat(4) { answer() }
        assertEquals(4, inFlight.size)
    }

    @Test
    fun nothingWaitsForAPrinterThatIsNotConnected() = test {
        ready = false
        assertFalse(tap(move(10)))
        settle()
        assertEquals(listOf<MotionQueue.Outcome>(MotionQueue.Outcome.NotConnected), outcomes)
        assertTrue(inFlight.isEmpty(), "nothing sent")
    }

    @Test
    fun aLongMoveIsFiveConfirmedTenMillimetreSteps() = test {
        assertEquals(List(5) { move(-10, Axis.Z) }, MotionQueue.moveSteps(printer, Axis.Z, -50))
        assertEquals(listOf(move(1, Axis.Y)), MotionQueue.moveSteps(printer, Axis.Y, 1))
        tap(*MotionQueue.moveSteps(printer, Axis.X, 50).toTypedArray())
        repeat(5) { answer() }
        assertEquals(5, inFlight.size)
        assertEquals(listOf<MotionQueue.Outcome>(MotionQueue.Outcome.Done), outcomes)
    }

    @Test
    fun otherLongMovesAreRefused() {
        assertFailsWith<IllegalArgumentException> { MotionQueue.moveSteps(printer, Axis.X, 30) }
    }

    @Test
    fun aLongMoveStopsAtTheFirstUnconfirmedStep() = test {
        tap(*MotionQueue.moveSteps(printer, Axis.X, 50).toTypedArray())
        answer()
        answer()
        answer(confirmed = false, message = "Sent to the printer.")
        settle()
        assertEquals(3, inFlight.size, "the rest was not sent")
        val stopped = outcomes.single() as MotionQueue.Outcome.Stopped
        assertTrue(stopped.message.contains("30 of 50 mm"), stopped.message)
    }

    @Test
    fun aRefusalStopsTheMoveAndSaysWhy() = test {
        tap(*MotionQueue.moveSteps(printer, Axis.Y, 50).toTypedArray())
        answer()
        answer(accepted = false, confirmed = false, message = "Pause the print to move things.")
        val stopped = outcomes.single() as MotionQueue.Outcome.Stopped
        assertEquals("Moved 10 of 50 mm, then: Pause the print to move things.", stopped.message)
        assertEquals(2, inFlight.size)
    }

    @Test
    fun anUnconfirmedSingleMoveSaysSoAndIsNotResent() = test {
        tap(move(10))
        answer(confirmed = false, message = "Sent to the printer.")
        settle()
        assertEquals(1, inFlight.size)
        assertEquals(MotionQueue.Outcome.Stopped("Sent, but the printer didn't confirm it."), outcomes.single())
    }

    @Test
    fun tapsWaitingBehindOneThatStoppedAreDropped() = test {
        tap(move(10))
        settle()
        tap(move(10))
        tap(PrinterCommand.Home(printer))
        answer(accepted = false, confirmed = false, message = "No.")
        settle()
        assertEquals(1, inFlight.size, "nothing else went out")
        assertEquals(listOf(MotionQueue.Outcome.Stopped("No."), MotionQueue.Outcome.Dropped, MotionQueue.Outcome.Dropped), outcomes)
        // The queue takes new taps again afterwards.
        tap(move(1))
        answer()
        assertEquals(2, inFlight.size)
    }

    @Test
    fun printersDoNotWaitForEachOther() = test {
        tap(move(10))
        tap(move(10, id = other))
        settle()
        assertEquals(2, inFlight.size)
    }

    @Test
    fun aPrinterThatGoesAwayStopsALongMove() = test {
        tap(*MotionQueue.moveSteps(printer, Axis.X, -50).toTypedArray())
        answer()
        ready = false
        answer()
        settle()
        assertEquals(2, inFlight.size)
        assertEquals(MotionQueue.Outcome.Stopped("The printer went away after 20 of 50 mm."), outcomes.single())
    }

    @Test
    fun onlyMotionCommandsGoThroughIt() {
        assertFailsWith<IllegalArgumentException> {
            test { tap(PrinterCommand.SetLight(printer, true)) }
        }
    }
}
