package dev.skye.orcahandy.core.taste

import dev.skye.orcahandy.core.taste.TasteFixtures.DAY
import dev.skye.orcahandy.core.taste.TasteFixtures.NOW
import dev.skye.orcahandy.core.taste.TasteFixtures.item
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.time.TimeSource

/** Scoring 600 models must stay cheap (well under 50 ms on a phone): here, on the build machine, with room to spare. */
class TastePerformanceTest {
    private val words = ("cable clip desk organizer hook wall vase spiral dragon figure dice tower box lid hinge gear bracket " +
        "stand phone holder headphone lamp shade planter pot garden tool rack spool filament nozzle wrench key chain " +
        "fidget toy puzzle mask helmet sword shield ring pendant coaster tray drawer divider label sign").split(' ')

    private fun pool(r: Random): List<TasteItem> = (0 until 600).map { n ->
        item(
            "perf$n", (0 until 6).joinToString(" ") { words[r.nextInt(words.size)] },
            tags = (0 until 10).map { words[r.nextInt(words.size)] + " " + words[r.nextInt(words.size)] },
            designer = "d${r.nextInt(80)}", categories = listOf(TasteCategory("makerworld:${r.nextInt(12)}", "Cat ${r.nextInt(12)}")),
            likes = r.nextInt(5000), downloads = r.nextInt(8000), prints = r.nextInt(2000), boosts = r.nextInt(50),
            createdMs = NOW - r.nextInt(300) * DAY,
            fetchedWith = FetchedWith(printerCodes = if (r.nextBoolean()) setOf("N7") else emptySet(), relatedTo = if (n % 7 == 0) mapOf("makerworld:perf${n + 1}" to n % 30) else emptyMap()),
            details = if (n % 15 == 0) TasteDetails(listOf(TastePrintProfile("N7", nozzle = 0.4, colours = 1 + n % 6, filamentTypes = listOf("PLA", "PETG")))) else null,
        )
    }

    @Test
    fun scoring600IsCheap() {
        val r = Random(1)
        val items = pool(r)
        val t = Taste.empty()
        t.addToPool(items, null, NOW)
        t.things = TasteThings(printers = listOf(TastePrinter("N7", 0.4)), ams = listOf("AMS 2 Pro"), amsSlots = 4, spoolTypes = setOf("PLA"), phone = "Galaxy S23 Ultra")
        t.setGear(listOf("Steam Deck", "Switch 2", "Galaxy Watch 7"))
        for (k in 0 until 300) t.record(TasteEventKind.entries[k % 6], items[r.nextInt(items.size)], NOW - r.nextInt(200) * DAY)
        for (k in 0 until 100) t.opened(items[r.nextInt(items.size)], r.nextLong(60_000), Surface.FOR_YOU, NOW - r.nextInt(30) * DAY)

        // The parts, as the facade puts them together, timed apart.
        val st = Storage.decode(t.encode())!!
        st.pool.rebuild()
        val profile = Profile.build(st, st.pool.idf, NOW)
        val products = productsOf(t.things, st.gear, st.settings)
        val fit = FitContext(t.things, st.settings)
        repeat(20) { Ranker.score(st.pool.entries.values, profile, fit, products, 1, TasteFeature.HAND, st, NOW) }
        val mark = TimeSource.Monotonic.markNow()
        val runs = 50
        repeat(runs) { Ranker.score(st.pool.entries.values, profile, fit, products, 1, TasteFeature.HAND, st, NOW) }
        val perScore = mark.elapsedNow().inWholeMicroseconds / runs / 1000.0
        println("Taste: scoring ${st.pool.entries.size} models takes $perScore ms (hardware cached)")
        assertTrue(perScore < 25.0, "scoring took $perScore ms")

        // A whole first page, from a fresh profile and fresh scores, with the hardware worked out again.
        val mark2 = TimeSource.Monotonic.markNow()
        repeat(10) { k ->
            val p = Profile.build(st, st.pool.idf, NOW)
            val s = Ranker.score(st.pool.entries.values, p, fit, products, 100 + k, TasteFeature.HAND, st, NOW)
            TasteFeed.build(s, st, NOW, Random(k), 20).nextPage()
        }
        val perPage = mark2.elapsedNow().inWholeMicroseconds / 10 / 1000.0
        println("Taste: profile + scores + first page: $perPage ms")
        assertTrue(perPage < 250.0, "a first page took $perPage ms")
    }
}
