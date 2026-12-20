package dev.skye.orcahandy.app.slicer

import dev.skye.orcahandy.core.slicer.scene.Mat4
import dev.skye.orcahandy.core.slicer.scene.Mesh
import dev.skye.orcahandy.core.slicer.scene.Shape
import org.junit.Assert.assertEquals
import org.junit.Test

/** 14 Dec: the same thing sliced the same way is the slice there already is; anything that changes the print isn't. */
class SliceKeyTest {
    private val block = Shape.BLOCK.mesh()
    private fun thing(mesh: Mesh = block, x: Float = 100f, spool: Int = 0, overrides: Map<String, String> = emptyMap()) =
        SliceKey.Thing(mesh, Mat4.translation(x, 100f, 0f), spool, overrides)

    private fun key(
        engine: String = "e", presets: String = "p", machine: String = "P2S 0.4", process: String = "0.20", bed: String = "PEI",
        spools: List<Pair<String?, String?>> = listOf("PLA" to "#00AE42"), overrides: Map<String, String> = mapOf("a" to "1", "b" to "2"),
        things: List<SliceKey.Thing> = listOf(thing()), tower: Any? = null, flush: List<Float>? = null, multiplier: Float = 1f,
    ) = SliceKey.of(engine, presets, machine, process, bed, spools, overrides, things, tower, flush, multiplier)

    @Test
    fun theSameAgainIsTheSame() {
        val again = Mesh(block.positions.copyOf())
        assertEquals(key(), key(things = listOf(thing(mesh = again)), overrides = linkedMapOf("b" to "2", "a" to "1")))
        assertEquals("one spool flushes nothing", key(), key(flush = listOf(1f, 2f), multiplier = 2f, tower = "15,220"))
    }

    @Test
    fun whateverChangesThePrintIsAnother() {
        val two = listOf("PLA" to "#00AE42", "PETG" to "#FFFFFF")
        val keys = listOf(
            key(), key(engine = "e2"), key(presets = "p2"), key(machine = "P2S 0.6"), key(process = "0.16"), key(bed = "Cool"),
            key(spools = listOf("PETG" to "#00AE42")), key(spools = listOf("PLA" to "#FF0000")), key(overrides = mapOf("a" to "1")),
            key(overrides = mapOf("a" to "1", "b" to "3")), key(overrides = mapOf("a" to "1|1:b")),
            key(things = listOf(thing(x = 100.1f))), key(things = listOf(thing(mesh = Shape.BLOCK.mesh(20.1f)))), key(things = listOf(thing(), thing(x = 50f))),
            key(things = listOf(thing(overrides = mapOf("a" to "1")))), key(spools = two), key(spools = two, things = listOf(thing(spool = 1))),
            key(spools = two, tower = "15,220"), key(spools = two, flush = listOf(1f, 2f)), key(spools = two, multiplier = 2f),
        )
        assertEquals(keys.size, keys.toSet().size)
    }
}
