package dev.skye.orcahandy.core.slicer.scene

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PlateTest {
    @Test
    fun undoAndRedoWalkTheStates() {
        val h = History("a")
        assertFalse(h.canUndo)
        assertFalse(h.canRedo)
        h.push("b")
        h.push("c")
        assertEquals("c", h.current)
        assertEquals("b", h.undo())
        assertEquals("a", h.undo())
        assertFalse(h.canUndo)
        assertEquals("a", h.undo()) // nothing further back
        assertEquals("b", h.redo())
        assertTrue(h.canRedo)
        assertEquals("c", h.redo())
        assertFalse(h.canRedo)
        assertEquals("c", h.redo())
    }

    @Test
    fun aNewStepDropsWhatCouldBeRedone() {
        val h = History(1)
        h.push(2)
        h.push(3)
        h.undo()
        h.push(4)
        assertFalse(h.canRedo)
        assertEquals(4, h.current)
        assertEquals(2, h.undo())
        assertEquals(1, h.undo())
    }

    @Test
    fun onlyTheLastStatesAreKept() {
        val h = History(0, limit = 3)
        for (i in 1..5) h.push(i)
        assertEquals(5, h.current)
        assertEquals(4, h.undo())
        assertEquals(3, h.undo())
        assertFalse(h.canUndo)
        assertEquals(3, h.current)
    }

    @Test
    fun replaceChangesTheStepWithoutAddingOne() {
        val h = History("start")
        h.push("drag 1")
        h.replace("drag 2")
        h.replace("drag 3")
        assertEquals("drag 3", h.current)
        assertEquals("start", h.undo())
        assertEquals("drag 3", h.redo())
    }

    @Test
    fun objectsAreReplacedWhereverTheyAre() {
        val a = PlateObject(1, "a", "a.stl", Vec2(10f, 10f))
        val b = PlateObject(2, "b", "b.stl", Vec2(20f, 20f), extruder = 2)
        val c = PlateObject(5, "c", "c.stl", Vec2(30f, 30f))
        var project = PlateProject(listOf(Plate(listOf(a)), Plate(listOf(b, c))), current = 0)
        assertEquals(1, project.plateOf(2))
        assertEquals(-1, project.plateOf(9))
        assertEquals(6L, project.nextId())
        project = project.withObject(b.movedTo(Vec2(50f, 60f)))
        assertEquals(Vec2(50f, 60f), project.plates[1].objects[0].position)
        assertEquals(2, project.plates[1].objects.size)
        assertEquals(1, project.plates[0].objects.size)
        // A new id goes on the current plate.
        project = project.withObject(PlateObject(6, "d", "d.stl", Vec2.ZERO))
        assertEquals(0, project.plateOf(6))
        assertEquals(listOf(2, 1), project.withCurrent(1).currentPlate().let { p -> p.objects.map { it.extruder } })
        project = project.withoutObject(5)
        assertNull(project.objectById(5))
        project = project.withPlate(2, Plate())
        assertEquals(3, project.plates.size)
        assertEquals(2, project.withCurrent(2).withoutPlate(2).plates.size)
        assertEquals(1, project.withCurrent(2).withoutPlate(2).current)
    }

    @Test
    fun theTransformIsKeptPerMesh() {
        val mesh = TestMeshes.cube(10f)
        val o = PlateObject(1, "c", "c.stl", Vec2(50f, 50f), Quat.fromEulerDeg(0f, 45f, 0f))
        assertTrue(o.transform(mesh) === o.transform(mesh))
        // The engine gets the same transform: the file's corner (0, 0, 0) lands where the matrix says.
        val m = o.transform(mesh)
        assertEquals(0f, mesh.lowestZ(m), 1e-4f)
        assertEquals(10f * kotlin.math.sqrt(2f), o.height(mesh), 1e-3f)
    }

    @Test
    fun stepsThatNeedSomethingGoneAreForgotten() {
        val h = History("plain")
        for (step in listOf("ring", "ring and block", "joined", "joined and turned")) h.push(step)
        h.undo()
        h.drop { "ring" in it }
        assertEquals("joined", h.current)
        assertTrue(h.canRedo)
        assertEquals("plain", h.undo())
        assertFalse(h.canUndo)
        assertEquals("joined and turned", h.let { it.redo(); it.redo() })
        // The one that's shown stays, whatever is said of it.
        h.drop { true }
        assertEquals("joined and turned", h.current)
        assertFalse(h.canUndo || h.canRedo)
    }
}
