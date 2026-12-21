package dev.skye.orcahandy.app.cloud

/**
 * A printer's file tunnel, kept open for a while after its last use: seeing the list and opening a file from it are one
 * visit. Closed in between, the second had to be asked for again (Bambu's address, then the printer), and the app's own
 * rule made it wait a minute and a half. One use at a time; the next one waits for it.
 *
 * [later] runs a task after a delay, on any thread; [end] closes a tunnel for good.
 */
internal class KeptTunnel<C : Any>(
    private val lingerMs: Long,
    private val later: (delayMs: Long, task: () -> Unit) -> Unit,
    private val end: (tunnel: C, why: String) -> Unit,
) {
    private var kept: C? = null
    private var turn = 0L

    /**
     * [block] with the tunnel that is still open and [good], else with a new one from [open]; null when none opens.
     * After an error it stays open only if [survives] says the tunnel itself is fine (the printer said no to that file).
     */
    @Synchronized
    fun <T> use(good: (C) -> Boolean, open: () -> C?, survives: (Throwable) -> Boolean, block: (C) -> T): T? {
        turn++ // a close waiting for its moment is off
        if (kept?.let(good) == false) close("it had ended")
        val tunnel = kept ?: open()?.also { kept = it } ?: return null
        var fine = false
        try {
            return block(tunnel).also { fine = true }
        } catch (e: Throwable) {
            fine = survives(e)
            throw e
        } finally {
            if (fine && good(tunnel)) lingerFrom(++turn) else close("it stopped working")
        }
    }

    @Synchronized
    fun close(why: String) {
        kept?.let { tunnel ->
            kept = null
            end(tunnel, why)
        }
    }

    private fun lingerFrom(mine: Long) = later(lingerMs) {
        synchronized(this) { if (turn == mine) close("not used for ${lingerMs / 1000} s") }
    }
}
