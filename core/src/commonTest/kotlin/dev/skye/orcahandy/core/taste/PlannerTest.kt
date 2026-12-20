package dev.skye.orcahandy.core.taste

import dev.skye.orcahandy.core.taste.TasteFixtures.DAY
import dev.skye.orcahandy.core.taste.TasteFixtures.NOW
import dev.skye.orcahandy.core.taste.TasteFixtures.mw
import dev.skye.orcahandy.core.taste.TasteRequest.Why
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The candidate planner (§6.2). */
class PlannerTest {
    private val categories = (1..11).map { TasteCategory("makerworld:${it * 100}", "Category $it") }

    private fun withHistory(): Taste {
        val t = TasteFixtures.taste()
        t.things = TasteThings(printers = listOf(TastePrinter("N7", 0.4)), phone = "Galaxy S23 Ultra")
        t.setGear(listOf("Steam Deck"))
        for (id in listOf("p0", "p1", "p6")) t.record(TasteEventKind.LIKED, t.item(mw(id))!!, NOW)
        t.record(TasteEventKind.PRINTED, t.item(mw("p3"))!!, NOW)
        return t
    }

    @Test
    fun anEmptyPoolAsksTheWideWorld() {
        val t = Taste.empty()
        val plan = t.plan(NOW, Random(1), categories = categories)
        assertEquals(6, plan.size)
        assertTrue(plan.all { it.why == Why.WIDE_WORLD })
        assertTrue(plan.any { it is TasteRequest.Trending })
        assertTrue(plan.any { it is TasteRequest.New })
        assertTrue(plan.all { it.limit == 100 })
    }

    @Test
    fun theSharesOfATopUp() {
        val t = withHistory()
        val plan = t.plan(NOW, Random(2), categories = categories)
        assertTrue(plan.size <= 6)
        val by = plan.groupingBy { it.why }.eachCount()
        assertEquals(2, by[Why.INTERESTS], "$plan")
        assertEquals(1, by[Why.HARDWARE], "$plan")
        assertEquals(1, (by[Why.RELATED] ?: 0) + (by[Why.DESIGNERS] ?: 0), "$plan")
        assertEquals(2, by[Why.WIDE_WORLD], "$plan")
        // A wide-world list first, and personal ones never as one burst of four.
        assertEquals(Why.WIDE_WORLD, plan.first().why)
        assertTrue(plan.windowed(3).none { w -> w.all { it.why != Why.WIDE_WORLD } }, "$plan")
        // Interest searches are filtered to your printer.
        for (r in plan.filter { it.why == Why.INTERESTS }) {
            val code = (r as? TasteRequest.Search)?.printerCode ?: (r as TasteRequest.Category).printerCode
            assertEquals("N7", code)
        }
        val hardware = plan.single { it.why == Why.HARDWARE } as TasteRequest.Search
        assertTrue(hardware.words in setOf("P2S", "Galaxy S23 Ultra", "Steam Deck"), hardware.words)
        // Related or a designer comes from what you liked or printed.
        val r = plan.single { it.why == Why.RELATED || it.why == Why.DESIGNERS }
        if (r is TasteRequest.Related) assertTrue(r.itemId in setOf(mw("p0"), mw("p1"), mw("p6"), mw("p3")))
    }

    @Test
    fun onlyWhenThePoolNeedsIt() {
        val t = withHistory()
        val big = (0 until 150).map { TasteFixtures.item("n$it", "New thing $it", tags = listOf("x$it")) }
        t.addToPool(big, TasteRequest.Trending(), NOW)
        // Fresh and plenty unseen: nothing.
        assertEquals(emptyList(), t.plan(NOW + 1000, Random(3)))
        // Six hours later: a top-up.
        assertTrue(t.plan(NOW + 6 * 3_600_000L, Random(3)).isNotEmpty())
        // Fewer than 100 unseen: a top-up.
        val t2 = Taste.empty()
        t2.addToPool(big.take(50), TasteRequest.Trending(), NOW)
        assertTrue(t2.plan(NOW + 1000, Random(3)).isNotEmpty())
    }

    @Test
    fun withoutAskingForThingsLikeMineOnlyGeneralLists() {
        val t = withHistory()
        t.settings = t.settings.copy(askForThingsLikeMine = false)
        repeat(5) { k ->
            val plan = t.plan(NOW + k * DAY, Random(k), categories = categories)
            assertTrue(plan.isNotEmpty())
            assertTrue(plan.size <= 6)
            for (r in plan) {
                assertEquals(Why.WIDE_WORLD, r.why, "$r")
                assertTrue(r is TasteRequest.Trending || r is TasteRequest.New || r is TasteRequest.StaffPicks || r is TasteRequest.Category, "$r")
                if (r is TasteRequest.Category) assertEquals(null, r.printerCode)
            }
        }
    }

    @Test
    fun printersOffMeansNoPrinterFilter() {
        val t = withHistory()
        t.settings = t.settings.withThing(ThingSwitch.PRINTERS, false).withThing(ThingSwitch.PHONE, false).withThing(ThingSwitch.GEAR, false)
        val plan = t.plan(NOW, Random(4), categories = categories)
        for (r in plan) {
            if (r is TasteRequest.Search) assertEquals(null, r.printerCode, "$r")
            if (r is TasteRequest.Category) assertEquals(null, r.printerCode, "$r")
        }
        // No things left to search for.
        assertTrue(plan.none { it.why == Why.HARDWARE })
    }

    @Test
    fun recommendationsNotOursPlanNothing() {
        for (mode in listOf(RecommendationsMode.MAKERWORLD, RecommendationsMode.OFF)) {
            val t = withHistory()
            t.settings = t.settings.copy(mode = mode)
            assertEquals(emptyList(), t.plan(NOW, Random(5), categories = categories))
            assertTrue(t.feed(NOW, Random(5)).nextPage().isEmpty())
            assertTrue(t.feed(NOW, Random(5)).done)
            assertTrue(t.rows(NOW).isEmpty())
        }
    }

    @Test
    fun hitsKeepWhatTheirRequestSaid() {
        val t = Taste.empty()
        val cat = TasteRequest.Category("makerworld:700", "Toys & Games", why = Why.WIDE_WORLD)
        t.addToPool(listOf(TasteFixtures.item("h1", "Fidget")), cat, NOW)
        assertEquals(listOf(TasteCategory("makerworld:700", "Toys & Games")), t.item(mw("h1"))!!.categories)
        t.addToPool(listOf(TasteFixtures.item("h1", "Fidget")), TasteRequest.Search("fidget", "N7", Why.INTERESTS), NOW)
        val again = t.item(mw("h1"))!!
        assertEquals(setOf("N7"), again.fetchedWith.printerCodes)
        assertEquals(1, again.categories.size, "the category it came from is kept")
        t.addToPool(listOf(TasteFixtures.item("h2", "Brand new")), TasteRequest.New(), NOW)
        assertEquals(NOW, t.item(mw("h2"))!!.createdMs)
        t.addToPool(listOf(TasteFixtures.item("a", "A"), TasteFixtures.item("h1", "Fidget")), TasteRequest.Related(mw("x")), NOW)
        assertEquals(mapOf(mw("x") to 1), t.item(mw("h1"))!!.fetchedWith.relatedTo)
    }
}
