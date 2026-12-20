package dev.skye.orcahandy.app.filament

import org.junit.Assert.assertEquals
import org.junit.Test

class SpoolWarningsTest {
    @Test
    fun oneOrSeveralSpools() {
        assertEquals(
            "Spool running low" to "A2 on Workshop P2S: about 90 g of PLA Basic left.",
            SpoolWarnings.words("Workshop P2S", listOf(SpoolStore.LowSpool("A2", "PLA Basic", 90))),
        )
        assertEquals(
            "2 spools running low" to "On Workshop P2S: A2 (PLA Basic) about 90 g, Ext (PETG) about 40 g.",
            SpoolWarnings.words("Workshop P2S", listOf(SpoolStore.LowSpool("A2", "PLA Basic", 90), SpoolStore.LowSpool("Ext", "PETG", 40))),
        )
    }
}
