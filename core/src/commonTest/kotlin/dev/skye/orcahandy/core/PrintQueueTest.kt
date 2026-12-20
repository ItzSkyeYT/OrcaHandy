package dev.skye.orcahandy.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PrintQueueTest {
    private fun q(id: String, printer: String = "p2s") = QueuedPrint(id, printer, "/cache/$id.gcode.3mf", "$id.gcode.3mf", 100, 1)

    @Test
    fun printsWaitInOrderAndCanBeMovedOrRemoved() {
        val queue = PrintQueue().add(q("a")).add(q("x", "other")).add(q("b")).add(q("c"))
        assertEquals("a", queue.next("p2s")?.id)
        val moved = queue.move("c", -1)
        assertEquals(listOf("a", "c", "b"), moved.of("p2s").map { it.id })
        assertEquals("x", moved.items[1].id, "the other printer's print keeps its place")
        assertEquals(listOf("c", "a", "b"), moved.move("c", -1).move("c", -1).of("p2s").map { it.id })
        assertEquals(listOf("a", "b"), queue.remove("c").of("p2s").map { it.id })
        assertNull(PrintQueue().next("p2s"))
        assertEquals(queue, queue.add(q("a")), "no duplicates")
    }

    @Test
    fun theQueueIsKeptAndReadBack() {
        val queue = PrintQueue().add(q("a")).add(q("b", "other"))
        assertEquals(queue, PrintQueue.fromJson(queue.toJson()))
        assertEquals(PrintQueue(), PrintQueue.fromJson("not json"))
        assertEquals(PrintQueue(), PrintQueue.fromJson(null))
        assertEquals(listOf("b"), queue.withoutPrinter("p2s").items.map { it.id })
    }

    @Test
    fun aRemovedPrintComesBackInItsPlace() {
        val queue = PrintQueue().add(q("a")).add(q("b")).add(q("c"))
        val undone = queue.remove("b").restore(q("b"), 1)
        assertEquals(listOf("a", "b", "c"), undone.items.map { it.id })
        // Never twice, and a place past the end is the end.
        assertEquals(listOf("a", "b", "c"), undone.restore(q("b"), 0).items.map { it.id })
        assertEquals(listOf("a", "c", "b"), queue.remove("b").restore(q("b"), 9).items.map { it.id })
    }
}
