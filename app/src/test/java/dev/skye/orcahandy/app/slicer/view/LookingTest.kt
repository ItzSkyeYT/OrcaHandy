package dev.skye.orcahandy.app.slicer.view

import dev.skye.orcahandy.app.slicer.AddMode
import dev.skye.orcahandy.app.slicer.PlateEditor
import dev.skye.orcahandy.app.slicer.SlicerModel
import dev.skye.orcahandy.core.slicer.scene.Shape
import dev.skye.orcahandy.core.slicer.scene.StlWriter
import dev.skye.orcahandy.core.slicer.scene.Vec3
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 14 Dec: in the layer view a finger on the model moved it on the plate underneath, and the slice was gone. */
class LookingTest {
    @get:Rule val dir = TemporaryFolder()

    @Test
    fun aSliceIsLookedAtNotMoved() {
        val stl = dir.newFile("Block.stl").apply { writeBytes(StlWriter.write(Shape.BLOCK.mesh(60f))) }
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val editor = PlateEditor(scope, dir.newFolder().resolve("project.json")) { stl.path }
        val c = Scene3DController(editor) {}
        editor.load()
        editor.add(SlicerModel("block", "Block", stl.path, stl.length(), 0L), AddMode.THIS_PLATE, 1, c.bed)
        c.resized(1000f, 2000f)
        val before = editor.state.value
        assertEquals("a new model is picked", 1, before.selection.size)
        val o = before.plate.objects.single()
        val at = c.camera.project(Vec3(o.position.x, o.position.y, 30f), 1000f, 2000f)!!

        c.looking = true
        c.tool = Tool.MOVE
        assertFalse(c.grab(at.first, at.second))
        c.dragTo(at.first + 200f, at.second)
        c.endDrag()
        c.longPress(at.first, at.second)
        c.tap(5f, 5f)
        assertEquals(before.plate, editor.state.value.plate)
        assertEquals(before.selection, editor.state.value.selection)
        assertEquals(null, c.handles())

        c.looking = false
        c.tool = Tool.SELECT
        assertTrue("back on the plate it's grabbed", c.grab(at.first, at.second))
        c.dragTo(at.first + 200f, at.second)
        c.endDrag()
        assertFalse(before.plate == editor.state.value.plate)
        scope.cancel() // before it saves the project: that wants Android's own JSON
    }
}
