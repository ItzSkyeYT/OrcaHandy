package dev.skye.orcahandy.core

import org.junit.Assert.assertEquals
import org.junit.Test

class JavaRandomTest {
    @Test
    fun drawsWhatJavaDraws() {
        for (seed in listOf(0L, 1L, 3L, 7L, 8L, -1L, 20261212L, Long.MAX_VALUE, Long.MIN_VALUE)) {
            val java = java.util.Random(seed)
            val ours = JavaRandom(seed)
            repeat(2000) { n ->
                val bound = listOf(1, 2, 3, 4, 7, 65, 1 shl 20, 1 shl 30, Int.MAX_VALUE, 1_000_000_007)[n % 10]
                assertEquals("seed $seed draw $n", java.nextInt(bound), ours.nextInt(bound))
                if (n % 7 == 0) assertEquals("seed $seed draw $n", java.nextInt(), ours.nextInt())
            }
        }
    }
}
