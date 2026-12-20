package dev.skye.orcahandy.core.stats

import dev.skye.orcahandy.core.stats.SpoolList.Place
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SpoolListTest {
    private val day = 24 * 60 * 60 * 1000L
    private val now = 100 * day

    private fun spool(key: String, grams: Double?, slot: String, name: String? = "PLA Basic", seenDaysAgo: Long? = 0, net: Int = 1000) =
        SpoolLedger.Spool(
            key, net, grams, null,
            seen = seenDaysAgo?.let { SpoolLedger.Seen("p2s", slot, "PLA", name, "161616FF", null, now - it * day) },
        )

    @Test
    fun loadedThenShelfThenUsedUp() {
        val rows = SpoolList.build(
            listOf(
                spool("tag:A", 240.0, "A2"),
                spool("tag:B", 900.0, "A1"),
                spool("tag:C", 300.0, "A3", seenDaysAgo = 3),
                spool("tag:D", 2.0, "A4", seenDaysAgo = 1),
            ),
            loadedKeys = setOf("tag:A", "tag:B"),
            nowMs = now,
        )
        assertEquals(listOf("tag:B", "tag:A", "tag:C", "tag:D"), rows.map { it.key })
        assertEquals(listOf(Place.LOADED, Place.LOADED, Place.SHELF, Place.USED_UP), rows.map { it.place })
        assertEquals(24, rows[1].percent)
        assertEquals("PLA Basic", rows[0].name)
        // Used up but still in the AMS: said as loaded.
        val still = SpoolList.build(listOf(spool("tag:E", 3.0, "A2")), setOf("tag:E"), now).single()
        assertEquals(Place.USED_UP, still.place)
        assertEquals(true, still.loaded)
    }

    @Test
    fun usedUpStaysAMonthAndUnseenSpoolsOnlyWhenLoaded() {
        val rows = SpoolList.build(
            listOf(
                spool("tag:old", 0.0, "A1", seenDaysAgo = 31),
                spool("tag:recent", 0.0, "A1", seenDaysAgo = 29),
                spool("slot:p2s|A2|PLA|", 500.0, "A2", seenDaysAgo = null),
                spool("slot:p2s|A3|PLA|", 500.0, "A3", seenDaysAgo = null, name = null),
            ),
            loadedKeys = setOf("slot:p2s|A3|PLA|"),
            nowMs = now,
        )
        assertEquals(listOf("slot:p2s|A3|PLA|", "tag:recent"), rows.map { it.key })
        assertEquals("Filament", rows[0].name)
        assertNull(rows[0].slot)
        assertEquals(false, rows[0].tagged)
    }

    @Test
    fun spoolsAddedByHandAreOnTheShelfAndKept() {
        val ledger = SpoolLedger()
        val key = ledger.addByHand(SpoolLedger.Added("Polymaker", "PLA", "PolyTerra PLA", "1E90FFFF", now - day), netGrams = 1000, grams = 612)
        val saved = SpoolLedger.decode(ledger.encode())
        val row = SpoolList.build(saved.spools().values, emptySet(), now).single()
        assertEquals(key, row.key)
        assertEquals(Place.SHELF, row.place)
        assertEquals("PolyTerra PLA", row.name)
        assertEquals("Polymaker", row.brand)
        assertEquals(true, row.byHand)
        assertEquals(612, row.grams)
        // Weighed again, then thrown away.
        saved.setGramsLeft(key, 2)
        assertEquals(Place.USED_UP, SpoolList.build(saved.spools().values, emptySet(), now).single().place)
        saved.forget(key)
        assertEquals(0, SpoolList.build(saved.spools().values, emptySet(), now).size)
    }

    @Test
    fun aHandAddedSpoolWithoutANameIsCalledByBrandAndMaterial() {
        val ledger = SpoolLedger()
        ledger.addByHand(SpoolLedger.Added("Sunlu", "PETG", null, null, now), netGrams = 1000, grams = 1000)
        assertEquals("Sunlu PETG", SpoolList.build(ledger.spools().values, emptySet(), now).single().name)
    }

    @Test
    fun aStickerFindsItsSpool() {
        val ledger = SpoolLedger()
        val a = ledger.addByHand(SpoolLedger.Added("Sunlu", "PETG", null, null, now), 1000, 800)
        val b = ledger.addByHand(SpoolLedger.Added("eSun", "PLA", null, null, now), 1000, 300)
        ledger.setSticker(a, "04a1b2c3d4e5f6")
        val saved = SpoolLedger.decode(ledger.encode())
        assertEquals(a, saved.keyBySticker("04A1B2C3D4E5F6"))
        // The same sticker moved to another spool: only that one has it now.
        saved.setSticker(b, "04A1B2C3D4E5F6")
        assertEquals(b, saved.keyBySticker("04a1b2c3d4e5f6"))
        assertNull(SpoolList.build(saved.spools().values, emptySet(), now).first { it.key == a }.stickerId)
    }

    @Test
    fun aShelfSpoolLoadedIntoTheAmsBecomesOne() {
        val ledger = SpoolLedger()
        val shelf = ledger.addByHand(SpoolLedger.Added("Polymaker", "PLA", "PolyTerra PLA", "1E90FFFF", now), 1000, 622)
        ledger.setSticker(shelf, "04AABBCCDD")
        val slot = "slot:p2s|A4|PLA|1E90FFFF"
        val loaded = SpoolLedger.decode(
            ledger.encode().replace("\"spools\":[", "\"spools\":[{\"key\":\"$slot\",\"net\":1000,\"grams\":1000.00,\"seen\":{\"printer\":\"p2s\",\"slot\":\"A4\",\"type\":\"PLA\",\"name\":\"Generic PLA\",\"at\":$now}},"),
        )
        loaded.merge(shelf, slot)
        val rows = SpoolList.build(loaded.spools().values, setOf(slot), now)
        assertEquals(1, rows.size)
        assertEquals(Place.LOADED, rows[0].place)
        assertEquals("PolyTerra PLA", rows[0].name)
        assertEquals(622, rows[0].grams)
        assertEquals("04AABBCCDD", rows[0].stickerId)
        assertEquals("A4", rows[0].slot)
    }
}

