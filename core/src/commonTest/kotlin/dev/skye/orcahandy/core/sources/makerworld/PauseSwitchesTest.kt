package dev.skye.orcahandy.core.sources.makerworld

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The pause switch in a gist: it can only pause, and when unheard of for too long it does. */
class PauseSwitchesTest {
    private val all = PauseSwitches(native = true, signedIn = true, downloads = true, recommendations = true, pageTweaks = true)
    private val day = 24 * 60 * 60 * 1000L
    private val gist = """{ "v": 1, "makerworld": { "native": true, "signedIn": true, "downloads": true, "recommendations": true, "pageTweaks": true, "note": "" } }"""

    @Test
    fun theFileAsMade() {
        assertEquals(all, PauseSwitches.parse(gist))
    }

    @Test
    fun anythingButTrueIsPaused() {
        val p = PauseSwitches.parse("""{"makerworld": {"native": "true", "signedIn": 1, "downloads": false, "pageTweaks": true, "note": "Paused for a bit\nsorry"}}""")!!
        assertFalse(p.native)
        assertFalse(p.signedIn)
        assertFalse(p.downloads)
        assertFalse(p.recommendations)
        assertTrue(p.pageTweaks)
        // One plain line, no control characters.
        assertEquals("Paused for a bitsorry", p.note)
        // Not the file at all: no answer (the last good one stays).
        assertNull(PauseSwitches.parse("<html>rate limited</html>"))
        assertNull(PauseSwitches.parse("""{"something": {}}"""))
        assertNull(PauseSwitches.parse("x".repeat(20_000)))
    }

    @Test
    fun itCanOnlyTakeAway() {
        val now = 100 * day
        assertEquals(all, PauseSwitches.now(all, now - 1000, now, mine = all))
        // The owner's own switch or the build stays off whatever the file says.
        val mine = all.copy(pageTweaks = false, recommendations = false)
        val held = PauseSwitches.now(all, now, now, mine)
        assertFalse(held.pageTweaks)
        assertFalse(held.recommendations)
        assertTrue(held.native)
    }

    @Test
    fun unheardForAWeekIsPaused() {
        val now = 100 * day
        assertTrue(PauseSwitches.now(all, now - 6 * day, now, all).native)
        assertEquals(PauseSwitches.PAUSED, PauseSwitches.now(all, now - 8 * day, now, all))
        assertEquals(PauseSwitches.PAUSED, PauseSwitches.now(null, null, now, all))
        // A clock that jumped back: not trusted.
        assertEquals(PauseSwitches.PAUSED, PauseSwitches.now(all, now + 2 * day, now, all))
    }
}
