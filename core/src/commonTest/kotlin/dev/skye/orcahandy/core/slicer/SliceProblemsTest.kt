package dev.skye.orcahandy.core.slicer

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The engine's refusals (OrcaSlicer's own sentences from Print::validate) said plainly. */
class SliceProblemsTest {
    private val p2s = SliceProblems.Clearance(radius = 72f, heightToRod = 32.5f, heightToLid = 141.5f)

    @Test
    fun objectsTooCloseWhenPrintingOneAtATime() {
        val error = "Cube is too close to others, and collisions may be caused.\nCylinder is too close to others, and collisions may be caused."
        val said = SliceProblems.plain(error, byObject = true, clearance = p2s)!!
        // Short: what's wrong, the printer's number, the fix.
        assertEquals("Cube and Cylinder: too close for one at a time (72 mm). Tap Arrange.", said)
    }

    @Test
    fun anObjectTooTall() {
        val said = SliceProblems.plain("Tower is too tall, and collisions will be caused.", byObject = true, clearance = p2s)!!
        assertEquals("Tower: too tall for one at a time (over 32.5 mm). Tap Arrange, or print by layer.", said)
    }

    @Test
    fun bothAtOnceAndOneName() {
        val error = "A is too close to others, and collisions may be caused.\nB is too tall, and collisions will be caused."
        val said = SliceProblems.plain(error, byObject = true)!!
        assertEquals(2, said.lines().size)
        assertTrue(said.startsWith("A: too close") && "B: too tall" in said, said)
        // Without the printer's numbers, no numbers.
        assertTrue("mm" !in said, said)
    }

    @Test
    fun theTowerOffThePlate() {
        assertEquals(
            "Purge tower is off the plate. Move it in.",
            SliceProblems.plain("Prime tower is partially outside the printable area, and it cannot be printed.\n", byObject = false),
        )
    }

    @Test
    fun warningsAboutTheTower() {
        // Print::validate's warning before slicing, and the path conflicts found after it (Print::get_conflict_string).
        assertEquals("Purge tower is touching an object. Move it.", SliceProblems.warning("Prime tower is too close to others, and collisions may be caused.\n"))
        assertEquals("Purge tower overlaps Wing. Move it.", SliceProblems.warning("Found gcode path conflicts between object WipeTower and Wing"))
        assertEquals("Wing and Nose overlap. Tap Arrange.", SliceProblems.warning("Found gcode path conflicts between object Wing and Nose"))
        assertNull(SliceProblems.warning("Detected print stability issues"))
    }

    @Test
    fun anythingElseIsLeftAsItIs() {
        assertNull(SliceProblems.plain("Object 1 (cube) lies outside the printable area", byObject = false))
        assertNull(SliceProblems.plain("", byObject = true))
    }
}
