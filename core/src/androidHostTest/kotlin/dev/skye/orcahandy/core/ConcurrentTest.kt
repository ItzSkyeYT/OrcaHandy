package dev.skye.orcahandy.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class ConcurrentTest {
    @Test
    fun listenerListBehavesLikeCopyOnWriteArrayList() {
        val ours = ListenerList<String>()
        val java = CopyOnWriteArrayList<String>()
        val steps = listOf("+a", "+b", "+a", "-a", "+c", "-x", "-a", "+b", "-b")
        for (step in steps) {
            val item = step.drop(1)
            if (step[0] == '+') { ours += item; java += item } else { ours -= item; java -= item }
            assertEquals(step, java.toList(), ours.toList())
        }
        ours.clear()
        assertTrue(ours.isEmpty())
    }

    @Test
    fun aListenerMayRemoveItselfWhileTheListRuns() {
        val list = ListenerList<() -> Unit>()
        var calls = 0
        lateinit var self: () -> Unit
        self = { calls++; list -= self }
        list += self
        list += { calls++ }
        list.forEach { it() }
        assertEquals(2, calls)
        assertEquals(1, list.size)
    }

    @Test
    fun lockedMapOperations() {
        val map = LockedMap<String, Int>()
        map["a"] = 1
        assertNull(map.putIfAbsent("b", 2))
        assertEquals(2, map.putIfAbsent("b", 3))
        map.replaceAll { _, v -> v * 10 }
        assertEquals(setOf("a", "b"), map.keys)
        assertEquals(listOf(10, 20), map.values.sorted())
        map.removeIf { _, v -> v == 10 }
        assertEquals(setOf("b"), map.keys)
        assertEquals(20, map.remove("b"))
        assertEquals(0, map.size)
    }

    @Test
    fun manyThreadsAtOnce() {
        val map = LockedMap<Int, Int>()
        val list = ListenerList<Int>()
        val pool = Executors.newFixedThreadPool(8)
        repeat(8) { t -> pool.execute { repeat(1000) { i -> map[t * 1000 + i] = i; list += i } } }
        pool.shutdown()
        assertTrue(pool.awaitTermination(30, TimeUnit.SECONDS))
        assertEquals(8000, map.size)
        assertEquals(8000, list.size)
    }
}
