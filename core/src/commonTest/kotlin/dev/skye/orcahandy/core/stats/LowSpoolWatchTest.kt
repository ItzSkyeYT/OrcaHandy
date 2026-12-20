package dev.skye.orcahandy.core.stats

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LowSpoolWatchTest {
    @Test
    fun warnsOnceWhenASpoolGoesUnder() {
        val watch = LowSpoolWatch()
        assertEquals(emptyList<String>(), watch.check(mapOf("a" to 140.0, "b" to 300.0), 100))
        assertEquals(listOf("a"), watch.check(mapOf("a" to 95.0, "b" to 290.0), 100))
        // Still low, or wobbling around the line: no second warning.
        assertEquals(emptyList<String>(), watch.check(mapOf("a" to 60.0), 100))
        assertEquals(emptyList<String>(), watch.check(mapOf("a" to 110.0), 100))
        assertEquals(emptyList<String>(), watch.check(mapOf("a" to 98.0), 100))
        // A new spool in that place (well over the line), then used up again: warns again.
        assertEquals(emptyList<String>(), watch.check(mapOf("a" to 1000.0), 100))
        assertEquals(listOf("a"), watch.check(mapOf("a" to 80.0), 100))
    }

    @Test
    fun severalAtOnceAndKeptBetweenRuns() {
        val first = LowSpoolWatch()
        assertEquals(listOf("a", "c"), first.check(mapOf("a" to 40.0, "b" to 500.0, "c" to 10.0), 100))
        // The app starts again with what it kept: nothing new.
        val again = LowSpoolWatch(first.remembered.toMutableSet())
        assertEquals(emptyList<String>(), again.check(mapOf("a" to 40.0, "b" to 500.0, "c" to 9.0), 100))
        assertTrue("c" in again.remembered)
    }

    @Test
    fun offWarnsAboutNothing() {
        val watch = LowSpoolWatch()
        assertEquals(emptyList<String>(), watch.check(mapOf("a" to 1.0), null))
        assertEquals(emptyList<String>(), watch.check(mapOf("a" to 1.0), 0))
        // Turned on later: the low spool warns then.
        assertEquals(listOf("a"), watch.check(mapOf("a" to 1.0), 50))
    }
}
