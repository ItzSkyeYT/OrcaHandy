package dev.skye.orcahandy.core.taste

import dev.skye.orcahandy.core.taste.TasteFixtures.DAY
import dev.skye.orcahandy.core.taste.TasteFixtures.NOW
import dev.skye.orcahandy.core.taste.TasteFixtures.TOOLS
import dev.skye.orcahandy.core.taste.TasteFixtures.item
import dev.skye.orcahandy.core.taste.TasteFixtures.mw
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The feed (§6.8): variety (MMR), caps, exploration, the Seen rule, rows. */
class FeedTest {
    private fun bigPool(): List<TasteItem> = (0 until 200).map { n ->
        item(
            "b$n", "Model ${n % 40} kind ${n % 13}", tags = listOf("t${n % 17}", "u${n % 11}"),
            designer = "d${n % 23}", categories = listOf(TasteCategory("makerworld:c${n % 9}", "C${n % 9}")),
            likes = (n * 31) % 1000, downloads = 100 + (n * 17) % 900, prints = (n * 13) % 300, boosts = n % 20,
        )
    }

    @Test
    fun pagesRespectTheCaps() {
        val t = TasteFixtures.taste(bigPool())
        val feed = t.feed(NOW, Random(7))
        val seen = HashSet<String>()
        repeat(5) {
            val page = feed.nextPage()
            assertEquals(20, page.size)
            for ((d, n) in page.groupingBy { it.item.designerId }.eachCount()) assertTrue(n <= 2, "designer $d: $n")
            for ((c, n) in page.flatMap { it.item.categories.map { c -> c.id } }.groupingBy { it }.eachCount()) assertTrue(n <= 5, "category $c: $n")
            for (c in page) assertTrue(seen.add(c.id), "${c.id} twice")
        }
    }

    @Test
    fun capsHoldEvenWhenOneDesignerDominates() {
        val one = (0 until 30).map { item("x$it", "Cable clip $it", tags = listOf("cable"), designer = "solo", categories = listOf(TOOLS)) }
        val t = TasteFixtures.taste(one + bigPool().take(40))
        t.record(TasteEventKind.LIKED, item("liked", "Cable clip", tags = listOf("cable"), designer = "solo", categories = listOf(TOOLS)), NOW)
        val page = t.feed(NOW, Random(1)).nextPage()
        assertTrue(page.count { it.item.designerId == mw("solo") } <= 2)
        assertTrue(page.count { c -> c.item.categories.any { it.id == TOOLS.id } } <= 5)
    }

    @Test
    fun varietyKeepsNearDuplicatesApart() {
        // Ten near-copies scoring highest, ten different ones a little lower, ten far lower.
        val copies = (0 until 10).map { item("dup$it", "Cable clip for desk", tags = listOf("cable", "clip"), designer = "a$it", likes = 5000, downloads = 2000, prints = 1500) }
        val others = listOf("Dragon", "Vase", "Hook", "Dice tower", "Plant pot", "Phone stand", "Lamp", "Coaster", "Box", "Whistle")
            .mapIndexed { k, title -> item("o$k", title, tags = listOf(title.lowercase()), designer = "b$k", likes = 4000, downloads = 2000, prints = 1400) }
        val fillers = listOf("Gear", "Bracket", "Knob", "Spacer", "Washer", "Clamp", "Shim", "Peg", "Plug", "Cap")
            .mapIndexed { k, title -> item("f$k", title, tags = listOf(title.lowercase()), designer = "c$k", likes = 0, downloads = 2000, prints = 0) }
        val t = TasteFixtures.taste(copies + others + fillers)
        val page = t.feed(NOW, Random(3), pageSize = 10).nextPage()
        val dups = page.count { it.id.contains("dup") }
        assertTrue(dups in 1..7, "near-copies on a page of 10: $dups")
        // Pure score order would have put every copy first.
        val byScore = (copies + others).sortedByDescending { t.explainScore(it.id, NOW)!!.score }.take(10)
        assertTrue(byScore.count { it.id.contains("dup") } > dups)
    }

    @Test
    fun explorationBringsTwoInTwentyFromOutsideYourInterests() {
        val t = TasteFixtures.taste(bigPool())
        // Interests in a few tags only.
        for (id in listOf("b0", "b17", "b34")) t.record(TasteEventKind.LIKED, t.item(mw(id))!!, NOW)
        val page = t.feed(NOW, Random(11)).nextPage()
        val explore = page.filter { it.exploration }
        assertEquals(2, explore.size)
        assertFalse(page.first().exploration, "never first")
        val qualities = (0 until 200).mapNotNull { t.explainScore(mw("b$it"), NOW) }.filter { it.allowed }.map { it.parts.getValue(TasteFeature.QUALITY) }.sorted()
        val cut = qualities[(qualities.size * 2) / 3]
        for (c in explore) {
            val s = t.explainScore(c.id, NOW)!!
            assertTrue(s.parts.getValue(TasteFeature.QUALITY) >= cut - 1e-6f, "top third by quality")
            assertTrue(s.parts.getValue(TasteFeature.TAGS) <= 0.05f * 0.6f + 1e-6f)
            assertTrue(s.parts.getValue(TasteFeature.DESIGNER) <= 0.05f * 0.5f + 1e-6f)
        }
    }

    @Test
    fun theSameSeedGivesTheSameFeed() {
        val a = TasteFixtures.taste(bigPool()).feed(NOW, Random(5)).nextPage().map { it.id }
        val b = TasteFixtures.taste(bigPool()).feed(NOW, Random(5)).nextPage().map { it.id }
        assertEquals(a, b)
    }

    @Test
    fun shownThreeTimesWithoutOpeningDropsOutForTwoWeeks() {
        val t = TasteFixtures.taste(bigPool())
        val first = t.feed(NOW, Random(2)).nextPage().first()
        repeat(3) { t.seen(first.id, 0, Surface.FOR_YOU, NOW + it * 1000) }
        assertFalse(first.id in allIds(t, NOW + 5000))
        assertFalse(first.id in t.wantDetails(NOW + 5000, 200))
        // Two weeks later it's back, counting from scratch.
        val later = NOW + 15 * DAY
        assertTrue(first.id in allIds(t, later))
        t.seen(first.id, 0, Surface.FOR_YOU, later)
        assertTrue(first.id in allIds(t, later))
        // Opened in between: it stays.
        val second = t.item(mw("b1"))!!
        repeat(2) { t.seen(second.id, 3, Surface.FOR_YOU, NOW) }
        t.opened(second, 10_000, Surface.FOR_YOU, NOW)
        t.seen(second.id, 3, Surface.FOR_YOU, NOW)
        assertTrue(second.id in allIds(t, NOW + 1000))
    }

    private fun allIds(t: Taste, now: Long): Set<String> {
        val feed = t.feed(now, Random(0))
        val out = HashSet<String>()
        while (!feed.done) {
            val page = feed.nextPage()
            if (page.isEmpty()) break
            page.forEach { out += it.id }
        }
        return out
    }

    @Test
    fun theFeedEndsWhenThePoolRunsOut() {
        val t = TasteFixtures.taste(bigPool().take(30))
        val feed = t.feed(NOW, Random(0))
        var total = 0
        while (!feed.done) {
            val page = feed.nextPage()
            if (page.isEmpty()) break
            total += page.size
        }
        assertEquals(30, total)
    }

    @Test
    fun rowsOnlyWithSixGoodModels() {
        val t = TasteFixtures.taste()
        t.things = TasteThings(printers = listOf(TastePrinter("N7", 0.4)))
        assertTrue(t.rows(NOW).none { it.kind == TasteRow.Kind.FOR_YOUR_PRINTER })
        // Five made for the P2S: not enough for a row.
        val forP2s = (0 until 12).map { item("fp$it", "Thing $it", likes = 4000, downloads = 3000, prints = 2000) }
        t.addToPool(forP2s.take(5), TasteRequest.Search("thing", "N7", TasteRequest.Why.INTERESTS), NOW)
        assertTrue(t.rows(NOW).none { it.kind == TasteRow.Kind.FOR_YOUR_PRINTER })
        t.addToPool(forP2s.drop(5), TasteRequest.Search("thing", "N7", TasteRequest.Why.INTERESTS), NOW)
        val row = t.rows(NOW).single { it.kind == TasteRow.Kind.FOR_YOUR_PRINTER }
        assertEquals("For your P2S", row.title)
        assertTrue(row.items.size in 6..12)
        assertTrue(row.items.all { it.id.contains("fp") })

        // Under an hour, from stage 2.
        val quick = (0 until 7).map { item("q$it", "Quick $it", likes = 4000, downloads = 3000, prints = 2000, details = TasteDetails(listOf(TastePrintProfile("N7", seconds = 1800)))) }
        t.addToPool(quick, null, NOW)
        assertEquals(7, t.rows(NOW).single { it.kind == TasteRow.Kind.UNDER_AN_HOUR }.items.size)
    }

    @Test
    fun aFewForYourThingsNotAPageOfThem() {
        // Without a limit, five cases for this phone came in the first six cards.
        val cases = (0 until 12).map { n -> item("case$n", "Xperia 5 phone case v$n", tags = listOf("xperia 5", "case"), designer = "maker$n") }
        val t = TasteFixtures.taste(cases + TasteFixtures.pool())
        t.things = TasteThings(phone = "Xperia 5")
        val feed = t.feed(TasteFixtures.NOW, kotlin.random.Random(3))
        val page = feed.nextPage()
        val forThePhone = page.count { "Xperia 5" in it.item.title }
        kotlin.test.assertTrue(forThePhone in 1..2, "Xperia 5 cards on the page: $forThePhone")
        kotlin.test.assertTrue(page.take(4).none { "Xperia 5" in it.item.title }, "an Xperia 5 card up top")
        // And not two more on every page after: at most 4 in the whole feed.
        val later = (0 until 3).sumOf { feed.nextPage().count { c -> "Xperia 5" in c.item.title } }
        kotlin.test.assertTrue(forThePhone + later <= 4, "Xperia 5 cards over four pages: ${forThePhone + later}")
    }

    @Test
    fun aRefreshShowsSomethingNew() {
        // The same ranking gave the same cards on every refresh.
        val t = TasteFixtures.taste()
        val first = t.feed(TasteFixtures.NOW, kotlin.random.Random(1)).nextPage().map { it.id }
        val again = t.feed(TasteFixtures.NOW, kotlin.random.Random(1), later = first.toSet()).nextPage().map { it.id }
        kotlin.test.assertTrue(again.none { it in first }, "shown again: ${again.filter { it in first }}")
        // Nothing else left: the shown ones still come.
        val small = TasteFixtures.taste(TasteFixtures.pool().take(10))
        val all = small.feed(TasteFixtures.NOW, kotlin.random.Random(1)).nextPage().map { it.id }
        kotlin.test.assertEquals(all.size, small.feed(TasteFixtures.NOW, kotlin.random.Random(1), later = all.toSet()).nextPage().size)
    }
}
