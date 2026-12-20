package dev.skye.orcahandy.camcore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CamMotionTest {
    private val cells = CamMotion.COLUMNS * CamMotion.ROWS

    /** A still scene, with something bright over [lit] cells (a person, a hand). */
    private fun scene(vararg lit: Int) = IntArray(cells) { if (it in lit) 200 else 60 }

    private var now = 0L

    /** Feeds checks half a second apart; how many alerts came. */
    private fun feed(motion: CamMotion, frames: List<IntArray>): Int = frames.count { frame ->
        now += 500
        motion.offer(frame, now)
    }

    private fun still(seconds: Int) = List(seconds * 2) { scene() }

    /** Something crossing the picture: a block of 6 cells moving one column each check. */
    private fun walk(checks: Int, from: Int = 0) = List(checks) { step ->
        val column = (from + step) % CamMotion.COLUMNS
        scene(*IntArray(6) { (8 + it % 3) * CamMotion.COLUMNS + column + it / 3 })
    }

    @Test
    fun noAlertWhileTheCameraStarts() {
        val motion = CamMotion()
        assertEquals(0, feed(motion, walk(10)))
        assertEquals(0, feed(motion, still(10)))
    }

    @Test
    fun movementAfterAQuietSpellAlertsOnce() {
        val motion = CamMotion()
        feed(motion, still(31))
        assertEquals(1, feed(motion, walk(20)))
        // Moving on and off with short pauses is the same visit.
        assertEquals(0, feed(motion, still(10) + walk(10) + still(5) + walk(10)))
        // After 30 s of nothing, the next movement alerts again (every time).
        assertEquals(1, feed(motion, still(31) + walk(6)))
    }

    @Test
    fun aSingleChangedCheckIsNotMovement() {
        val motion = CamMotion()
        feed(motion, still(31))
        // The printer's screen going dark: some cells change once, then stay.
        val dark = IntArray(cells) { if (it in 40..48) 5 else 60 }
        assertEquals(0, feed(motion, List(20) { dark }))
    }

    @Test
    fun theLightIsNotMovement() {
        val motion = CamMotion()
        feed(motion, still(31))
        // The light comes on and the exposure settles over a few checks.
        val frames = listOf(IntArray(cells) { 150 }, IntArray(cells) { 220 }, IntArray(cells) { 180 }, IntArray(cells) { 180 })
        assertEquals(0, feed(motion, frames))
    }

    /** A real room: every cell a different brightness (40 to 140). */
    private fun room() = IntArray(cells) { 40 + (it * 37 + (it / CamMotion.COLUMNS) * 11) % 101 }

    @Test
    fun aHandCloseToTheLensIsMovement() {
        // Waving at the camera gave nothing. A hand near the lens covers most of the picture, which
        // was taken for the light. It replaces the room with something else; the light only scales it.
        for (level in listOf("low", "normal", "high")) {
            val motion = CamMotion.forSensitivity(level)
            feed(motion, List(62) { room() })
            val waving = List(6) { step ->
                val room = room()
                IntArray(cells) { i -> if ((i % CamMotion.COLUMNS + step * 4) % CamMotion.COLUMNS < 24) 25 else room[i] }
            }
            assertEquals("$level: a hand moving across close to the lens", 1, feed(motion, waving))
        }
        // Waved in and out in front of the lens: most of the picture changes at every check, which was taken for
        // the light switching on and off.
        for (level in listOf("low", "normal", "high")) {
            val motion = CamMotion.forSensitivity(level)
            feed(motion, List(62) { room() })
            val hand = IntArray(cells) { i -> if (i % CamMotion.COLUMNS < 24) 25 + (i * 5) % 9 else room()[i] }
            val inAndOut = List(8) { if (it % 2 == 0) hand else room() }
            assertEquals("$level: a hand waved in and out in front of the lens", 1, feed(motion, inAndOut))
        }
    }

    @Test
    fun theLightInARealRoomIsNotMovement() {
        val motion = CamMotion.forSensitivity("high")
        feed(motion, List(62) { room() })
        // The light comes on: everything brighter by about half, with the sensor's grain; then it settles.
        val brighter = { factor: Double, n: Int -> room().let { r -> IntArray(cells) { (r[it] * factor).toInt() + (it * 7 + n) % 3 } } }
        assertEquals(0, feed(motion, listOf(brighter(1.5, 0), brighter(1.5, 1), brighter(1.3, 2), brighter(1.3, 0)) + List(10) { brighter(1.3, it) }))
    }

    @Test
    fun tinyFlickerIsNotMovement() {
        val motion = CamMotion()
        feed(motion, still(31))
        // Two cells blinking (a status light): fewer than the minimum.
        val frames = List(20) { if (it % 2 == 0) scene(3, 4) else scene() }
        assertEquals(0, feed(motion, frames))
    }

    @Test
    fun inTheDarkSmallerChangesCount() {
        // A dark printer (brightness 17) and something dim crossing it: 10 brighter, under the lit-scene 18.
        val dark = { lit: IntArray -> IntArray(cells) { if (it in lit) 27 else 17 } }
        val crossing = List(8) { step -> dark(IntArray(6) { (8 + it % 3) * CamMotion.COLUMNS + step + it / 3 }) }
        val motion = CamMotion()
        feed(motion, List(62) { dark(IntArray(0)) })
        assertEquals(1, feed(motion, crossing))
        // The camera's noise there, 3 at most, is still nothing.
        val noisy = List(40) { n -> IntArray(cells) { 17 + (it * 7 + n * 13) % 4 } }
        val quiet = CamMotion()
        assertEquals(0, feed(quiet, noisy + noisy))
    }

    @Test
    fun resetStartsAfresh() {
        val motion = CamMotion()
        feed(motion, still(31))
        motion.reset()
        assertFalse(feed(motion, walk(6)) > 0)
        feed(motion, still(31))
        assertTrue(feed(motion, walk(6)) > 0)
    }

    /** A block of [size] cells (in rows of 3) crossing the picture, [speed] columns each check. */
    private fun walkOf(size: Int, checks: Int, speed: Int = 1) = List(checks) { step ->
        val column = (step * speed) % CamMotion.COLUMNS
        scene(*IntArray(size) { (8 + it % 3) * CamMotion.COLUMNS + column + it / 3 })
    }

    private fun alertsFor(level: String, frames: List<IntArray>): Int {
        val motion = CamMotion.forSensitivity(level)
        feed(motion, still(31))
        return feed(motion, frames)
    }

    @Test
    fun theSensitivityDecidesWhatMovementCounts() {
        // A hand at the edge: 2 cells moving, 4 changing each check. Only high sees it.
        assertEquals(0, alertsFor("low", walkOf(2, 10)))
        assertEquals(0, alertsFor("normal", walkOf(2, 10)))
        assertEquals(1, alertsFor("high", walkOf(2, 10)))
        // Someone walking up: 6 cells, 6 changing each check. Normal and high, not low.
        assertEquals(0, alertsFor("low", walkOf(6, 10)))
        assertEquals(1, alertsFor("normal", walkOf(6, 10)))
        assertEquals(1, alertsFor("high", walkOf(6, 10)))
        // Someone close to the camera: 15 cells moving fast, 30 changing each check. All three.
        assertEquals(1, alertsFor("low", walkOf(15, 10, speed = 5)))
        assertEquals(1, alertsFor("normal", walkOf(15, 10, speed = 5)))
        // Anything unknown is normal.
        assertEquals(1, alertsFor("whatever", walkOf(6, 10)))
    }
}
