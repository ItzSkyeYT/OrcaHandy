package dev.skye.orcahandy.core

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Sends each printer's motion commands (move, home, extrude) one at a time and
 * in order:
 *
 * - A tap is one entry: one command, or a long move made of several 10 mm
 *   steps ([moveSteps]). A long move goes on to its next step only after the
 *   printer confirmed the last one ([CommandResult.confirmed]).
 * - Nothing is merged and nothing is sent twice: a lost answer must not move
 *   the head twice.
 * - Up to [maxWaiting] taps wait behind the one in flight; more are turned
 *   away at once ([Outcome.Ignored]).
 * - Nothing waits for a printer that isn't connected ([isReady] false): the
 *   tap is dropped ([Outcome.NotConnected]).
 * - When a tap stops (refused, unconfirmed, printer gone), the taps waiting
 *   behind it are dropped too, quietly: they would have met the same problem,
 *   and one note is enough.
 *
 * [send] runs in [scope]; outcomes are delivered there too.
 */
class MotionQueue(
    private val scope: CoroutineScope,
    private val send: suspend (PrinterCommand) -> CommandResult,
    private val isReady: (PrinterId) -> Boolean,
    private val maxWaiting: Int = 3,
) {
    sealed interface Outcome {
        /** Every step went and the printer confirmed each. */
        data object Done : Outcome

        /** Refused, not confirmed, or the printer went away part way: [message] says what happened. */
        data class Stopped(val message: String) : Outcome

        /** Too many taps were waiting: this one was not queued. */
        data object Ignored : Outcome

        /** The printer wasn't connected: nothing was sent. */
        data object NotConnected : Outcome

        /** Dropped unsent because the tap before it stopped. */
        data object Dropped : Outcome
    }

    private class Entry(val steps: List<PrinterCommand>, val done: (Outcome) -> Unit)

    private val lock = SynchronizedObject()
    private val waiting = HashMap<PrinterId, ArrayDeque<Entry>>()
    private val draining = HashSet<PrinterId>()

    /**
     * Queues [steps] (all for one printer, at least one) as one tap. Returns
     * false when it was turned away (not connected, or too many waiting); [done]
     * then hears why at once.
     */
    fun submit(steps: List<PrinterCommand>, done: (Outcome) -> Unit = {}): Boolean {
        require(steps.isNotEmpty()) { "a tap needs at least one command" }
        val printer = steps.first().printerId
        require(steps.all { it.printerId == printer && it.isMotion }) { "one printer's motion commands only" }
        if (!isReady(printer)) {
            done(Outcome.NotConnected)
            return false
        }
        // Null: too many waiting. Otherwise whether this tap starts the printer's drain.
        val start: Boolean? = synchronized(lock) {
            val queue = waiting.getOrPut(printer) { ArrayDeque() }
            if (queue.size >= maxWaiting) return@synchronized null
            queue.addLast(Entry(steps, done))
            draining.add(printer)
        }
        if (start == null) {
            done(Outcome.Ignored)
            return false
        }
        if (start) scope.launch { drain(printer) }
        return true
    }

    /** Taps waiting (not yet started) for [printerId]. */
    fun waitingFor(printerId: PrinterId): Int = synchronized(lock) { waiting[printerId]?.size ?: 0 }

    private suspend fun drain(printer: PrinterId) {
        while (true) {
            val entry = synchronized(lock) {
                val next = waiting[printer]?.removeFirstOrNull()
                if (next == null) {
                    waiting.remove(printer)
                    draining.remove(printer)
                }
                next
            } ?: return
            val outcome = run(printer, entry)
            entry.done(outcome)
            if (outcome != Outcome.Done) {
                val dropped = synchronized(lock) { waiting.remove(printer)?.toList().orEmpty() }
                dropped.forEach { it.done(Outcome.Dropped) }
            }
        }
    }

    private suspend fun run(printer: PrinterId, entry: Entry): Outcome {
        val steps = entry.steps
        val total = steps.sumOf { (it as? PrinterCommand.Move)?.millimetres?.let(::abs) ?: 0 }
        var moved = 0
        steps.forEachIndexed { index, step ->
            if (!isReady(printer)) {
                return if (index == 0) Outcome.NotConnected else Outcome.Stopped("The printer went away after $moved of $total mm.")
            }
            val result = try {
                send(step)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                CommandResult(accepted = false, message = error.message ?: "Couldn't send that to the printer.")
            }
            val stepMm = (step as? PrinterCommand.Move)?.millimetres?.let(::abs) ?: 0
            val last = index == steps.lastIndex
            if (!result.accepted) {
                val why = result.message ?: "The printer didn't take that."
                return Outcome.Stopped(if (index == 0) why else "Moved $moved of $total mm, then: $why")
            }
            if (!result.confirmed) {
                return Outcome.Stopped(
                    when {
                        steps.size == 1 -> "Sent, but the printer didn't confirm it."
                        last -> "Sent all $total mm, but the printer didn't confirm the last $stepMm."
                        else -> "Stopped at ${moved + stepMm} of $total mm: a step wasn't confirmed. Check the camera."
                    },
                )
            }
            moved += stepMm
        }
        return Outcome.Done
    }

    companion object {
        /** The long move (a long press on a 10 mm button). */
        const val LONG_MOVE_MM = 50

        /**
         * A move of [millimetres] as the steps the contract allows: ±1 and ±10
         * go as they are, ±50 as five 10 mm moves. Anything else is refused.
         */
        fun moveSteps(printerId: PrinterId, axis: Axis, millimetres: Int): List<PrinterCommand.Move> {
            val size = abs(millimetres)
            require(size in MotionLimits.MOVE_STEPS_MM || size == LONG_MOVE_MM) { "a move is 1, 10 or 50 mm" }
            if (size != LONG_MOVE_MM) return listOf(PrinterCommand.Move(printerId, axis, millimetres))
            val step = if (millimetres > 0) 10 else -10
            return List(LONG_MOVE_MM / 10) { PrinterCommand.Move(printerId, axis, step) }
        }
    }
}
