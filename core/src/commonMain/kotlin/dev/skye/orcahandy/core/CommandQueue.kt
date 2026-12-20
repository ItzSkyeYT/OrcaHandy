package dev.skye.orcahandy.core

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Sends each printer's setting commands (fans, light, heaters, speed) one at a
 * time and in order, so nothing overlaps or arrives scrambled. A newer command
 * for the same setting replaces one still waiting: dragging a fan from 30 to
 * 50 to 80 % while an earlier command is out sends only 80 %. Each caller
 * hears how its command ended. Printers don't wait for each other.
 *
 * While a printer isn't connected ([isReady] false) its commands wait for it,
 * each for up to [holdMs] from when it was last changed; the moment the
 * printer connects they go out. One still waiting after that is dropped
 * ([Outcome.Expired]).
 *
 * [send] runs in [scope]; outcomes are delivered there too.
 */
class CommandQueue(
    private val scope: CoroutineScope,
    private val send: suspend (PrinterCommand) -> CommandResult,
    private val isReady: (PrinterId) -> Boolean = { true },
    private val holdMs: Long = 10_000,
    private val clock: () -> Long = ::epochMillisNow,
) {
    sealed interface Outcome {
        /** Sent; the printer's answer (or why it could not go). */
        data class Done(val result: CommandResult) : Outcome

        /** A newer command for the same setting took its place before it went out. */
        data object Replaced : Outcome

        /** The printer didn't connect within the hold time; nothing was sent. */
        data object Expired : Outcome
    }

    private class Entry(val command: PrinterCommand, val key: String?, val at: Long, val done: (Outcome) -> Unit)

    private val lock = SynchronizedObject()
    private val waiting = HashMap<PrinterId, ArrayDeque<Entry>>()
    private val draining = HashSet<PrinterId>()

    fun submit(command: PrinterCommand, done: (Outcome) -> Unit = {}) {
        val printer = command.printerId
        val entry = Entry(command, keyOf(command), clock(), done)
        var replaced: Entry? = null
        val start = synchronized(lock) {
            val queue = waiting.getOrPut(printer) { ArrayDeque() }
            val at = entry.key?.let { key -> queue.indexOfFirst { it.key == key } } ?: -1
            if (at >= 0) {
                replaced = queue[at]
                queue[at] = entry
            } else {
                queue.addLast(entry)
            }
            draining.add(printer)
        }
        replaced?.done?.invoke(Outcome.Replaced)
        if (start) scope.launch { drain(printer) }
    }

    /** Commands waiting (not yet sent) for [printerId]. */
    fun waitingFor(printerId: PrinterId): Int = synchronized(lock) { waiting[printerId]?.size ?: 0 }

    private suspend fun drain(printer: PrinterId) {
        while (true) {
            val head = synchronized(lock) {
                val entry = waiting[printer]?.firstOrNull()
                if (entry == null) {
                    waiting.remove(printer)
                    draining.remove(printer)
                }
                entry
            } ?: return
            if (!isReady(printer)) {
                // Not connected: the command stays in the queue (so a newer change can still
                // replace it) until the printer connects or its hold time runs out.
                if (clock() - head.at < holdMs) {
                    delay(READY_POLL_MS)
                    continue
                }
                val expired = synchronized(lock) { waiting[printer]?.takeIf { it.firstOrNull() === head }?.removeFirst() }
                expired?.done?.invoke(Outcome.Expired)
                continue
            }
            val next = synchronized(lock) { waiting[printer]?.removeFirstOrNull() } ?: continue
            val result = try {
                send(next.command)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                CommandResult(accepted = false, message = error.message ?: "Couldn't send that to the printer.")
            }
            next.done(Outcome.Done(result))
        }
    }

    companion object {
        private const val READY_POLL_MS = 200L

        /** The setting a command changes; commands for the same one replace each other while waiting. */
        fun keyOf(command: PrinterCommand): String? = when (command) {
            is PrinterCommand.SetFan -> "fan:${command.fanId}"
            is PrinterCommand.SetLight -> "light"
            is PrinterCommand.SetVideoRecording -> "video_recording"
            is PrinterCommand.SetNozzleTemperature -> "nozzle"
            is PrinterCommand.SetBedTemperature -> "bed"
            is PrinterCommand.SetSpeed -> "speed"
            is PrinterCommand.SetAirduct -> "airduct"
            // Print actions are never merged.
            is PrinterCommand.Pause, is PrinterCommand.Resume, is PrinterCommand.Stop -> null
            // Moves go through MotionQueue: never merged either.
            is PrinterCommand.Motion -> null
            is FilamentCommand -> filamentSettingKey(command)
        }
    }
}
