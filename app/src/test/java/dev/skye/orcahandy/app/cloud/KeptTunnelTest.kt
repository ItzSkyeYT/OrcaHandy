package dev.skye.orcahandy.app.cloud

import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class KeptTunnelTest {
    private class Tunnel(val number: Int) { var ended = false }

    private val waiting = ArrayDeque<() -> Unit>()
    private val closed = mutableListOf<String>()
    private var opened = 0
    private var can = true
    private val kept = KeptTunnel<Tunnel>({ ms, task -> assertEquals(60_000, ms); waiting += task }, { t, why -> t.ended = true; closed += "${t.number}: $why" })

    private fun <T> use(lingerMs: Long = 60_000, block: (Tunnel) -> T): T? =
        kept.use(lingerMs, { !it.ended }, { if (can) Tunnel(++opened) else null }, { it is IllegalStateException }, block)

    @Test
    fun aListAndTheFileOpenedAfterItAreOneVisit() {
        assertEquals(1, use { it.number })
        assertEquals("the same tunnel", 1, use { it.number })
        waiting.removeFirst()() // the first use's close comes due after the second use: it's off
        assertEquals(emptyList<String>(), closed)
        waiting.removeFirst()()
        assertEquals(listOf("1: not used for 60 s"), closed)
        assertEquals("a new one after that", 2, use { it.number })
    }

    @Test
    fun backgroundWorkClosesItsOwnAtOnceButNotOneInUseOnScreen() {
        assertEquals(1, use(lingerMs = 0) { it.number })
        assertEquals(listOf("1: done"), closed)
        assertEquals(2, use { it.number })
        assertEquals("the screen's", 2, use(lingerMs = 0) { it.number })
        assertEquals("still open", 1, closed.size)
        assertEquals(2, use { it.number })
    }

    @Test
    fun aTunnelThatEndedMeanwhileIsReplaced() {
        lateinit var first: Tunnel
        use { first = it }
        first.ended = true // the live view took the printer
        assertEquals(2, use { it.number })
        assertEquals(listOf("1: it had ended"), closed)
    }

    @Test
    fun aRefusedFileKeepsItAndABrokenOneDoesNot() {
        assertThrows(IllegalStateException::class.java) { use { error("the printer keeps that file to itself") } }
        assertEquals("the refusal was the printer's answer", 1, use { it.number })
        assertThrows(IOException::class.java) { use { throw IOException("no answer") } }
        assertEquals(listOf("1: it stopped working"), closed)
        assertEquals(2, use { it.number })
    }

    @Test
    fun whenNoneOpensNothingIsKept() {
        can = false
        assertNull(use { it.number })
        assertEquals(0, waiting.size)
        can = true
        assertEquals(1, use { it.number })
        kept.close("signed out")
        assertEquals(listOf("1: signed out"), closed)
        waiting.removeFirst()()
        assertEquals("closed once", 1, closed.size)
    }
}
