package dev.skye.orcahandy.core.taste

import dev.skye.orcahandy.core.taste.TasteFixtures.DAY
import dev.skye.orcahandy.core.taste.TasteFixtures.NOW
import dev.skye.orcahandy.core.taste.TasteFixtures.item
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.tanh
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Decay (§6.4) and quality without trusting popularity (§6.5). */
class DecayAndQualityTest {
    private fun near(expected: Double, actual: Double, eps: Double = 1e-9) = assertTrue(abs(expected - actual) < eps, "expected $expected, got $actual")

    @Test
    fun eventsDecayByTheirHalfLife() {
        near(3.0, TasteEvent(TasteEventKind.LIKED, "x", NOW).weightAt(NOW))
        near(1.5, TasteEvent(TasteEventKind.LIKED, "x", NOW - 120 * DAY).weightAt(NOW))
        near(2.5, TasteEvent(TasteEventKind.PRINTED, "x", NOW - 180 * DAY).weightAt(NOW))
        near(0.75, TasteEvent(TasteEventKind.DOWNLOADED, "x", NOW - 180 * DAY).weightAt(NOW))
        near(1.0, TasteEvent(TasteEventKind.INTEREST_PICKED, null, NOW - 60 * DAY, categoryId = "c").weightAt(NOW))
        // Not interested lasts until undone.
        near(-4.0, TasteEvent(TasteEventKind.NOT_INTERESTED, "x", NOW - 2000 * DAY).weightAt(NOW))
        // A clock that went back doesn't make an event weigh more.
        near(3.0, TasteEvent(TasteEventKind.LIKED, "x", NOW + 10 * DAY).weightAt(NOW))
    }

    @Test
    fun openingCountsByHowLongYouStayed() {
        fun w(ms: Long) = TasteEvent(TasteEventKind.OPENED, "x", NOW, dwellMs = ms).weight
        near(-0.3, w(1_000))
        near(0.0, w(5_000))
        near(0.5, w(8_000))
        near(0.5, w(30_000))
        near(1.0, w(45_000))
        near(0.25, TasteEvent(TasteEventKind.OPENED, "x", NOW - 30 * DAY, dwellMs = 10_000).weightAt(NOW))
    }

    @Test
    fun lookingCloselyIsMoreThanALongLookAndLessThanTakingIt() {
        val studied = TasteEvent(TasteEventKind.STUDIED, "x", NOW, dwellMs = 4_000)
        // However short: zooming in or staying on a picture says more than the clock.
        near(1.8, studied.weight)
        kotlin.test.assertTrue(studied.weight > TasteEvent(TasteEventKind.OPENED, "x", NOW, dwellMs = 120_000).weight)
        kotlin.test.assertTrue(studied.weight < TasteEvent(TasteEventKind.DOWNLOADED, "x", NOW).weight)
        kotlin.test.assertTrue(studied.isOpen)
        kotlin.test.assertFalse(TasteEventKind.STUDIED.had)
        near(0.9, TasteEvent(TasteEventKind.STUDIED, "x", NOW - 45 * DAY).weightAt(NOW))
    }

    @Test
    fun strengthsAreSquashed() {
        // One like: L = tanh(3 / 10); its tags tanh(3 / 5).
        val t = TasteFixtures.taste()
        val clip = t.item("makerworld:p0")!!
        t.record(TasteEventKind.LIKED, clip, TasteFixtures.NOW)
        val k = t.knows(TasteFixtures.NOW)
        val cable = k.interests.single { it.key == "tag:cable management" }
        assertEquals(tanh(3.0 / 5).toFloat(), cable.strength, 1e-6f)
        assertEquals(TasteInterest.Kind.TAG, cable.kind)
        val tools = k.interests.single { it.key == "cat:makerworld:300" }
        assertEquals("Tools", tools.label)
        val likes = t.explainScore("makerworld:p10", NOW)!!.parts.getValue(TasteFeature.LIKES)
        assertTrue(likes > 0f)
    }

    @Test
    fun printsPerDownloadIsSmoothedTowardsThePool() {
        val a = item("a", "A", downloads = 1000, prints = 500)
        val b = item("b", "B", downloads = 1000, prints = 10)
        val c = item("c", "C", downloads = 0, prints = 0)
        val d = item("d", "D", downloads = 10, prints = 10)
        val stats = QualityStats.of(listOf(a, b, c, d))
        // p0 = median of 0.5, 0.01, 1.0 = 0.5. Nothing known: the pool's own rate.
        near(0.5, stats.printsPerDownload(c))
        near(510.0 / 1020, stats.printsPerDownload(a))
        // 10 of 10 is a lucky few: pulled down towards p0.
        near(20.0 / 30, stats.printsPerDownload(d))
        assertTrue(stats.quality(a) > stats.quality(b))
    }

    @Test
    fun ratingsAreBayesian() {
        fun rated(id: String, total: Double, count: Int) =
            item(id, id, details = TasteDetails(listOf(TastePrintProfile("N7", ratingTotal = total, ratingCount = count))))
        val e = rated("e", 50.0, 10) // 5.0 from 10
        val f = rated("f", 4.0, 1) // 4.0 from 1
        val g = rated("g", 300.0, 100) // 3.0 from 100
        val h = item("h", "unrated")
        val stats = QualityStats.of(listOf(e, f, g, h))
        val m = (5.0 + 4.0 + 3.0) / 3
        near((10 * m + 50) / 20, stats.rating(e)!!)
        near((10 * m + 4) / 11, stats.rating(f)!!)
        near((10 * m + 300) / 110, stats.rating(g)!!)
        // One rating barely moves it; a hundred do.
        assertTrue(abs(stats.rating(f)!! - m) < 0.1)
        assertTrue(stats.rating(g)!! < 3.2)
        assertEquals(null, stats.rating(h))
    }

    @Test
    fun likedBoostedAndBonuses() {
        near(1.0, QualityStats.liked(item("x", "x", likes = 99_999, collections = 0)))
        near(log10(10.0) / 5, QualityStats.liked(item("x", "x", likes = 5, collections = 4)))
        near(1.0, QualityStats.boosted(item("x", "x", boosts = 5000)))
        near(1.0 / 3, QualityStats.boosted(item("x", "x", boosts = 9)))
        val plain = item("p", "P")
        val pick = plain.copy(id = "makerworld:q", staffPick = true)
        val stats = QualityStats.of(listOf(plain, pick))
        assertEquals(0.1f, stats.quality(pick) - stats.quality(plain), 1e-6f)
        val official = plain.copy(id = "makerworld:o", details = TasteDetails(listOf(TastePrintProfile("N7", official = true))))
        val s2 = QualityStats.of(listOf(plain, official))
        assertEquals(0.05f, s2.quality(official) - s2.quality(plain), 1e-6f)
    }

    @Test
    fun unknownPartsCountAsThePoolMedian() {
        // Two rated models and one not: the unrated one's rating part is the median of the scaled ones (0.5 here).
        fun rated(id: String, total: Double, count: Int) =
            item(id, id, details = TasteDetails(listOf(TastePrintProfile("N7", ratingTotal = total, ratingCount = count))))
        val hi = rated("hi", 500.0, 100)
        val lo = rated("lo", 100.0, 100)
        val none = item("none", "none")
        val stats = QualityStats.of(listOf(hi, lo, none))
        // Same counts everywhere, so only rating differs: none sits halfway.
        val qHi = stats.quality(hi)
        val qLo = stats.quality(lo)
        val qNone = stats.quality(none)
        assertEquals((qHi + qLo) / 2, qNone, 1e-5f)
    }
}
