package dev.skye.orcahandy.core.stats

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SpoolBrandsTest {
    @Test
    fun weighingASpool() {
        // SpoolmanDB, 11 Dec 2026: Bambu Lab's 1 kg spools weigh 250 g empty, Polymaker's cardboard ones 140 g.
        assertEquals(250, SpoolBrands.emptySpoolGrams("Bambu Lab"))
        assertEquals(140, SpoolBrands.emptySpoolGrams(" polymaker "))
        assertNull(SpoolBrands.emptySpoolGrams("My own spools"))
        assertEquals(612, SpoolBrands.gramsLeft(862, 250))
        assertEquals(0, SpoolBrands.gramsLeft(200, 250))
        assertTrue(SpoolBrands.names.size > 50)
    }
}
