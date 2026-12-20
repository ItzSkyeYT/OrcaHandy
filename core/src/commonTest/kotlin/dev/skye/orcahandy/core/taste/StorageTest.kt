package dev.skye.orcahandy.core.taste

import dev.skye.orcahandy.core.taste.TasteFixtures.DAY
import dev.skye.orcahandy.core.taste.TasteFixtures.NOW
import dev.skye.orcahandy.core.taste.TasteFixtures.item
import dev.skye.orcahandy.core.taste.TasteFixtures.mw
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Storage: the whole state as versioned JSON, tolerant of damage; Start over leaving nothing (§6.10, §7). */
class StorageTest {
    private fun rich(): Taste {
        val t = TasteFixtures.taste()
        t.addToPool(
            listOf(
                item(
                    "rich", "Quote \" backslash \\ tab \t newline \n bell \u0007 emoji 😀 accent é", tags = listOf("a\"b", "c\\d"),
                    designer = "d x", createdMs = NOW - DAY, staffPick = true, nsfw = true, boosts = 12,
                    fetchedWith = FetchedWith(setOf("N7", "C12"), multiColour = true, maxSeconds = 3600, relatedTo = mapOf(mw("p0") to 3)),
                    details = TasteDetails(
                        listOf(TastePrintProfile("N7", listOf("C12"), 0.4, true, 4, listOf("PLA", "PETG"), 5400, 120.5, 47.0, 10, true)),
                        summary = "A summary", rawFiles = true, makes = 7,
                    ),
                ),
            ),
            TasteRequest.Related(mw("p0")), NOW,
        )
        t.settings = TasteSettings(
            mode = RecommendationsMode.PRIVATE, learnFrom = LearnSwitch.entries.toSet() - LearnSwitch.PRINTS,
            myThings = setOf(ThingSwitch.PRINTERS, ThingSwitch.BLUETOOTH), askForThingsLikeMine = false, showMature = true,
        )
        t.setGear(listOf("Steam Deck", "Switch 2"))
        t.setInterest(ExplicitInterest("Cable management", 0.8f))
        t.setInterest(ExplicitInterest("Tools", -0.25f, "makerworld:300"))
        t.record(TasteEventKind.LIKED, t.item(mw("p0"))!!, NOW - 3 * DAY, surface = Surface.FOR_YOU)
        t.opened(t.item(mw("p1"))!!, 12_000, Surface.TRENDING, NOW - 2 * DAY)
        t.notInterested(t.item(mw("p2"))!!, NOW - DAY)
        t.pickInterest(TasteCategory("makerworld:500", "Decor"), NOW - 10 * DAY)
        t.removeInterest("tag:dragon")
        t.seen(mw("p3"), 4, Surface.FOR_YOU, NOW)
        t.seen(mw("p4"), 9, Surface.TRENDING, NOW)
        val page = t.feed(NOW, Random(1)).nextPage()
        for ((k, c) in page.withIndex()) t.seen(c.id, k, Surface.FOR_YOU, NOW)
        for (c in page.take(3)) t.opened(c.item, 20_000, Surface.FOR_YOU, NOW + 1)
        assertTrue(t.learn(NOW + 2))
        return t
    }

    @Test
    fun theLearnSwitchesSurviveAnotherModeBeingSaved() {
        val t = rich()
        val before = t.settings.learnFrom
        t.settings = t.settings.copy(mode = RecommendationsMode.MAKERWORLD)
        val back = Taste.decode(t.encode())
        assertEquals(before, back.settings.learnFrom)
        assertEquals(RecommendationsMode.MAKERWORLD, back.settings.mode)
    }

    @Test
    fun roundTripsEverything() {
        val t = rich()
        val text = t.encode()
        val back = Taste.decode(text)
        assertEquals(text, back.encode())
        assertEquals(t.settings, back.settings)
        assertEquals(t.gear, back.gear)
        assertEquals(t.interests, back.interests)
        assertEquals(t.removed, back.removed)
        assertEquals(t.item(mw("rich")), back.item(mw("rich")))
        assertEquals(t.poolSize, back.poolSize)
        val k1 = t.knows(NOW)
        val k2 = back.knows(NOW)
        assertEquals(k1.copy(learned = null), k2.copy(learned = null))
        for ((a, b) in k1.learned!!.weights.zip(k2.learned!!.weights)) assertEquals(a, b, 1e-6f)
        assertEquals(k1.learned.intercept, k2.learned.intercept, 1e-5f)
        for (id in listOf("p0", "p5", "p10", "rich")) {
            assertEquals(t.explainScore(mw(id), NOW)!!.score, back.explainScore(mw(id), NOW)!!.score, 1e-4f, id)
        }
        assertEquals(t.feed(NOW, Random(9)).nextPage().map { it.id }, back.feed(NOW, Random(9)).nextPage().map { it.id })
    }

    @Test
    fun damagedInputGivesAnEmptyState() {
        val empty = Taste.empty().encode()
        val good = rich().encode()
        val bad = listOf(
            null, "", " ", "{", "}", "null", "[]", "42", "\"text\"", "{}", "{\"v\":\"one\"}", "{\"v\":0}", "{\"v\":1,}",
            good.substring(0, good.length / 2), good.dropLast(1), good + "x", "{\"v\":1,\"v\":1}",
            "\u0000\u0001garbage", "[".repeat(10_000), "{\"a\":".repeat(5_000),
        )
        for (b in bad) {
            assertEquals(empty, Taste.decode(b).encode(), "for ${b?.take(40)}")
        }
        // Random bytes, many times: never throws.
        val r = Random(5)
        repeat(300) {
            val s = String(CharArray(r.nextInt(200)) { (r.nextInt(127 - 32) + 32).toChar() })
            Taste.decode(s)
        }
        // Flipping characters of a good text: never throws, and whatever is read is usable.
        repeat(200) {
            val chars = good.toCharArray()
            repeat(3) { chars[r.nextInt(chars.size)] = "{}[]\",:0a\\".random(r) }
            val t = Taste.decode(String(chars))
            t.feed(NOW, Random(1)).nextPage()
            t.knows(NOW)
            t.plan(NOW, Random(1))
        }
    }

    @Test
    fun unknownFieldsAndWrongTypesAreIgnored() {
        val text = """{"v":1,"future":{"x":[1,2,3]},"gear":["Steam Deck",3,null],"interests":[{"label":"Vases","strength":"high"},{"strength":1}],
            |"events":[{"k":"liked","id":"makerworld:a","t":1},{"k":"teleported","id":"makerworld:b","t":2},{"k":"printed","t":3}],
            |"settings":{"mode":"sideways","learn":{"likes":false},"extra":true},"pool":{"items":[{"item":{"id":"makerworld:z","title":"Zed","likes":"many"}},{"item":{"title":"no id"}}]}}""".trimMargin()
        val t = Taste.decode(text)
        assertEquals(listOf("Steam Deck"), t.gear)
        assertEquals(listOf(ExplicitInterest("Vases", 1f)), t.interests)
        assertEquals(RecommendationsMode.PRIVATE, t.settings.mode)
        assertTrue(LearnSwitch.LIKES !in t.settings.learnFrom)
        assertTrue(LearnSwitch.PRINTS in t.settings.learnFrom, "missing switches keep their defaults")
        assertEquals(1, t.knows(NOW).events)
        assertEquals(1, t.poolSize)
        assertEquals(0, t.item(mw("z"))!!.likes)
    }

    @Test
    fun startOverLeavesNothingButTheSettings() {
        val t = rich()
        val settings = t.settings
        t.startOver()
        val fresh = Taste.empty()
        fresh.settings = settings
        assertEquals(fresh.encode(), t.encode())
        val k = t.knows(NOW)
        assertTrue(k.interests.isEmpty() && k.designers.isEmpty() && k.hidden.isEmpty() && k.gear.isEmpty() && k.explicitInterests.isEmpty())
        assertEquals(0, k.events)
        assertEquals(0, k.seen)
        assertEquals(0, k.poolSize)
        assertEquals(null, k.learned)
        assertEquals(TasteRates(0, 0, 0, 0), k.rates)
        assertTrue(t.removed.isEmpty())
        assertTrue(t.feed(NOW, Random(1)).done)
        // And it works again from there.
        t.addToPool(TasteFixtures.pool(), null, NOW)
        assertTrue(t.feed(NOW, Random(1)).nextPage().size >= 10)
    }

    @Test
    fun eventsAreCappedAndSeenIsKeptApart() {
        val t = Taste.empty()
        val m = item("m", "Model")
        // 19 months ago: gone; Not interested that old stays.
        t.record(TasteEventKind.LIKED, m, NOW - 580 * DAY)
        t.notInterested(item("old", "Old"), NOW - 580 * DAY)
        t.record(TasteEventKind.LIKED, m, NOW)
        assertEquals(2, t.knows(NOW).events)
        assertEquals(1, t.knows(NOW).hidden.size)
        // At most 5000: the oldest go.
        for (k in 0 until 5100) t.record(TasteEventKind.OPENED, item("e$k", "E $k"), NOW + k, dwellMs = 10_000)
        assertEquals(5000, t.knows(NOW + 6000).events)
        // Shown cards are not events.
        t.seen(mw("e1"), 0, Surface.FOR_YOU, NOW + 7000)
        assertEquals(5000, t.knows(NOW + 7000).events)
        assertEquals(1, t.knows(NOW + 7000).seen)
        // Remembered models are only those the log still names (and the hidden ones).
        assertTrue(t.encode().length < 2_000_000)
    }
}
