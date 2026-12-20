package dev.skye.orcahandy.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield

class CommandQueueTest {
    private val printer = PrinterId("p1")
    private val other = PrinterId("p2")

    /** A queue whose sends wait until the test answers them, on runBlocking's single thread. */
    private class Harness(scope: CoroutineScope) {
        val inFlight = ArrayList<Pair<PrinterCommand, CompletableDeferred<CommandResult>>>()
        val outcomes = ArrayList<Pair<PrinterCommand, CommandQueue.Outcome>>()
        val queue = CommandQueue(scope, send = { command ->
            val answer = CompletableDeferred<CommandResult>()
            inFlight += command to answer
            answer.await()
        })

        fun submit(command: PrinterCommand) = queue.submit(command) { outcomes += command to it }

        suspend fun settle() = repeat(20) { yield() }

        suspend fun answerNext(accepted: Boolean = true) {
            settle()
            inFlight.first { !it.second.isCompleted }.second.complete(CommandResult(accepted = accepted, message = "x"))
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

    @Test
    fun oneCommandAtATimeInOrder() = test {
        submit(PrinterCommand.SetLight(printer, true))
        submit(PrinterCommand.SetNozzleTemperature(printer, 200))
        settle()
        assertEquals(1, inFlight.size, "only the first is out")
        answerNext()
        assertEquals(2, inFlight.size)
        assertEquals(PrinterCommand.SetNozzleTemperature(printer, 200), inFlight[1].first)
        answerNext()
        assertEquals(listOf(true, true), outcomes.map { (it.second as CommandQueue.Outcome.Done).result.accepted })
    }

    @Test
    fun aNewerChangeToTheSameSettingReplacesTheWaitingOne() = test {
        submit(PrinterCommand.SetFan(printer, 1, 30)) // goes out at once
        settle()
        submit(PrinterCommand.SetFan(printer, 1, 50)) // waits
        submit(PrinterCommand.SetFan(printer, 2, 100)) // another fan: kept
        submit(PrinterCommand.SetFan(printer, 1, 80)) // replaces 50 %, keeps its place
        answerNext()
        answerNext()
        answerNext()
        assertEquals(listOf(
                PrinterCommand.SetFan(printer, 1, 30),
                PrinterCommand.SetFan(printer, 1, 80),
                PrinterCommand.SetFan(printer, 2, 100),
            ), inFlight.map { it.first })
        assertTrue(outcomes.any { it.first == PrinterCommand.SetFan(printer, 1, 50) && it.second == CommandQueue.Outcome.Replaced })
        assertEquals(0, queue.waitingFor(printer))
    }

    @Test
    fun printActionsAreNeverMerged() = test {
        submit(PrinterCommand.SetLight(printer, true))
        settle()
        submit(PrinterCommand.Pause(printer))
        submit(PrinterCommand.Pause(printer))
        assertEquals(2, queue.waitingFor(printer))
    }

    @Test
    fun printersDoNotWaitForEachOther() = test {
        submit(PrinterCommand.SetLight(printer, true))
        submit(PrinterCommand.SetLight(other, true))
        settle()
        assertEquals(2, inFlight.size)
    }

    @Test
    fun whileThePrinterIsAwayChangesWaitAndGoOutWhenItConnects() = runBlocking {
        val job = Job()
        var connected = false
        val sent = ArrayList<PrinterCommand>()
        val seen = ArrayList<CommandQueue.Outcome>()
        val held = CommandQueue(
            CoroutineScope(coroutineContext + job),
            send = { command -> sent += command; CommandResult(accepted = true) },
            isReady = { connected },
            holdMs = 2_000,
        )
        held.submit(PrinterCommand.SetFan(printer, 1, 30)) { seen += it }
        held.submit(PrinterCommand.SetFan(printer, 1, 70)) { seen += it } // replaces 30 % while waiting
        held.submit(PrinterCommand.SetLight(printer, true)) { seen += it }
        kotlinx.coroutines.delay(500)
        assertTrue(sent.isEmpty(), "nothing goes out while away")
        connected = true
        kotlinx.coroutines.delay(600)
        job.cancel()
        assertEquals(listOf(PrinterCommand.SetFan(printer, 1, 70), PrinterCommand.SetLight(printer, true)), sent.toList())
        assertEquals(CommandQueue.Outcome.Replaced, seen.first())
    }

    @Test
    fun aChangeThePrinterNeverConnectsForIsDropped() = runBlocking {
        val job = Job()
        val sent = ArrayList<PrinterCommand>()
        val seen = ArrayList<CommandQueue.Outcome>()
        val held = CommandQueue(
            CoroutineScope(coroutineContext + job),
            send = { command -> sent += command; CommandResult(accepted = true) },
            isReady = { false },
            holdMs = 300,
        )
        held.submit(PrinterCommand.SetLight(printer, true)) { seen += it }
        kotlinx.coroutines.delay(900)
        job.cancel()
        assertTrue(sent.isEmpty())
        assertEquals(listOf(CommandQueue.Outcome.Expired), seen.toList())
        assertEquals(0, held.waitingFor(printer))
    }

    @Test
    fun aFailureIsReportedAndTheQueueCarriesOn() = runBlocking {
        val job = Job()
        val failing = CommandQueue(CoroutineScope(coroutineContext + job), send = { command ->
            if (command is PrinterCommand.SetLight) error("link down") else CommandResult(accepted = true)
        })
        val seen = ArrayList<CommandQueue.Outcome>()
        failing.submit(PrinterCommand.SetLight(printer, true)) { seen += it }
        failing.submit(PrinterCommand.SetSpeed(printer, 3)) { seen += it }
        repeat(20) { yield() }
        job.cancel()
        assertEquals(CommandResult(accepted = false, message = "link down"), (seen[0] as CommandQueue.Outcome.Done).result)
        assertEquals(true, (seen[1] as CommandQueue.Outcome.Done).result.accepted)
    }
}
