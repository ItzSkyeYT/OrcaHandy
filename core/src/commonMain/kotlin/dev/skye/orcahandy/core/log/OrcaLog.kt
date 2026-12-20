package dev.skye.orcahandy.core.log

import dev.skye.orcahandy.core.LockedMap
import kotlin.concurrent.Volatile
import kotlin.coroutines.cancellation.CancellationException

/**
 * OrcaHandy's log, for the shared core and the app alike. It logs everything, so that a print failing with "Failed
 * to get AMS mapping table" leaves a record of what had been sent. Every message goes through
 * [Redact.text] before it is written, so a line can name an address, a reply or a failure without carrying a secret.
 *
 * The app points [sink] at Android's log as it starts (the log keeper then keeps every line on the phone); with no
 * sink (unit tests, iOS for now) lines go nowhere. Writing never throws and never blocks for long.
 */
object OrcaLog {
    enum class Level { DEBUG, INFO, WARN, ERROR }

    /** Where lines go: a tag, a level, and the message already redacted (with its trace, when there is one). */
    fun interface Sink {
        fun write(level: Level, tag: String, message: String)
    }

    @Volatile
    var sink: Sink? = null

    fun d(tag: String, message: String) = write(Level.DEBUG, tag, message, null)

    fun i(tag: String, message: String) = write(Level.INFO, tag, message, null)

    fun w(tag: String, message: String, error: Throwable? = null) = write(Level.WARN, tag, message, error)

    fun e(tag: String, message: String, error: Throwable? = null) = write(Level.ERROR, tag, message, error)

    /** [message], and [error]'s trace under it in full: for crashes and failures that matter on their own. */
    fun write(level: Level, tag: String, message: String, error: Throwable?) {
        val out = sink ?: return
        try {
            val text = if (error == null) message else message + "\n" + traceOf(error)
            out.write(level, tag, Redact.text(text))
        } catch (_: Throwable) {
            // The log never breaks what it watches.
        }
    }

    /**
     * Something that failed and was dealt with (a fallback, a retry, a message on screen): one line saying what was
     * being done and what went wrong, with the trace the first time this failure is seen in this run (the same
     * [tag], [doing] and kind of error), so a failure repeating every second can't push the rest out of the log.
     * A coroutine's cancellation is not a failure and is not written.
     */
    fun failed(tag: String, doing: String, error: Throwable, level: Level = Level.WARN) {
        if (error is CancellationException) return
        if (sink == null) return
        val key = "$tag|$doing|${error::class.simpleName}"
        val first = seen.size < SEEN_MAX && seen.putIfAbsent(key, true) == null
        val line = "$doing failed: ${describe(error)}"
        write(level, tag, if (first) line else "$line (again)", if (first) error else null)
    }

    /** "IOException: Connection refused", with each cause after it: the error in one line. */
    fun describe(error: Throwable): String = generateSequence(error) { it.cause?.takeIf { cause -> cause !== it } }
        .take(4)
        .joinToString(" <- ") { e -> (e::class.simpleName ?: "Error") + (e.message?.takeIf { it.isNotBlank() }?.let { ": ${it.take(300)}" } ?: "") }

    /** The trace, at most [TRACE_LINES] lines: a cause's frames are what say where; the rest repeats. */
    private fun traceOf(error: Throwable): String {
        val lines = error.stackTraceToString().lineSequence().filter { it.isNotBlank() }.toList()
        return if (lines.size <= TRACE_LINES) lines.joinToString("\n")
        else (lines.take(TRACE_LINES) + "\t... ${lines.size - TRACE_LINES} more lines").joinToString("\n")
    }

    private const val TRACE_LINES = 60
    private const val SEEN_MAX = 2000
    private val seen = LockedMap<String, Boolean>()
}

/**
 * This result's failure, if it failed, goes in the log ([OrcaLog.failed]) with what was being done; the result is
 * returned as it was. For `runCatching { … }` whose failure used to vanish: `runCatching { … }.logFailure(TAG,
 * "reading the plate pictures").getOrNull()`.
 */
fun <T> Result<T>.logFailure(tag: String, doing: String, level: OrcaLog.Level = OrcaLog.Level.WARN): Result<T> {
    exceptionOrNull()?.let { OrcaLog.failed(tag, doing, it, level) }
    return this
}
