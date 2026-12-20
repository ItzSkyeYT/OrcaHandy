package dev.skye.orcahandy.core.taste

import dev.skye.orcahandy.core.taste.TasteFixtures.NOW
import dev.skye.orcahandy.core.taste.TasteFixtures.mw
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The per-person learner (§6.7). */
class LearnerTest {
    private val fc = TasteFeature.COUNT

    @Test
    fun positionWeighting() {
        assertEquals(1f, Learner.positionWeight(0), 1e-6f)
        assertEquals(1f / 1.5849625f, Learner.positionWeight(1), 1e-5f)
        assertEquals(0.5f, Learner.positionWeight(2), 1e-6f)
        assertTrue(Learner.positionWeight(30) < Learner.positionWeight(3))
    }

    @Test
    fun weightsStayWithinBoundsWhateverTheData() {
        val random = Random(42)
        // Wild data: huge feature values, labels that follow one feature perfectly or contradict it.
        repeat(20) { round ->
            val n = 200
            val x = FloatArray(n * fc) { (random.nextFloat() * 2 - 1) * 50f }
            val y = FloatArray(n) { s -> if ((x[s * fc + round % fc] > 0) == (round % 2 == 0)) 1f else 0f }
            val sw = FloatArray(n) { 1f }
            var w: LearnedWeights? = null
            repeat(10) { w = Learner.train(x, y, sw, w, NOW) ?: w }
            val learned = w!!
            for (f in TasteFeature.entries) {
                val v = learned.weight(f)
                val lo = minOf(f.handWeight * 0.3f, f.handWeight * 3f)
                val hi = maxOf(f.handWeight * 0.3f, f.handWeight * 3f)
                assertTrue(v in lo..hi, "$f = $v outside $lo..$hi")
            }
            assertTrue(learned.intercept.isFinite())
        }
    }

    @Test
    fun itLearnsWhatYouOpenAndTheBaseRate() {
        // Opened cards have high fit, passed-over ones don't; one in ten is opened.
        val random = Random(1)
        val n = 300
        val x = FloatArray(n * fc)
        val y = FloatArray(n)
        for (s in 0 until n) {
            val opened = s % 10 == 0
            for (f in 0 until fc) x[s * fc + f] = random.nextFloat() * 0.2f
            x[s * fc + TasteFeature.FIT.ordinal] = if (opened) 1f else 0f
            y[s] = if (opened) 1f else 0f
        }
        val w = Learner.train(x, y, FloatArray(n) { 1f }, null, NOW)!!
        assertTrue(w.weight(TasteFeature.FIT) > TasteFeature.FIT.handWeight)
        assertTrue(w.intercept < 0f, "a free intercept takes the base rate")
        assertEquals(n, w.samples)
    }

    @Test
    fun tooLittleToLearnFrom() {
        assertNull(Learner.train(FloatArray(5 * fc), FloatArray(5) { 1f }, FloatArray(5) { 1f }, null, NOW))
        // All passed over: nothing to tell apart.
        assertNull(Learner.train(FloatArray(50 * fc), FloatArray(50), FloatArray(50) { 1f }, null, NOW))
    }

    @Test
    fun fromSeenCardsInForYou() {
        val t = TasteFixtures.taste()
        assertFalse(t.learn(NOW))
        val page = t.feed(NOW, Random(3)).nextPage()
        for ((pos, c) in page.withIndex()) t.seen(c.id, pos, Surface.FOR_YOU, NOW)
        // The first three opened, the rest passed over.
        for (c in page.take(3)) t.opened(c.item, 20_000, Surface.FOR_YOU, NOW + 1000)
        assertTrue(t.learn(NOW + 2000))
        val learned = t.knows(NOW + 2000).learned!!
        assertEquals(page.size, learned.samples)
        for (f in TasteFeature.entries) assertTrue(learned.weight(f) == Learner.clamp(learned.weight(f), f.handWeight))
        // Off with "what I open": no learning, and the hand-set weights are used again.
        val withLearned = t.explainScore(mw("p5"), NOW + 2000)!!
        t.settings = t.settings.withLearn(LearnSwitch.OPENS, false)
        assertFalse(t.learn(NOW + 3000))
        val hand = t.explainScore(mw("p5"), NOW + 2000)!!
        val quality = hand.parts.getValue(TasteFeature.QUALITY)
        assertEquals(TasteFeature.QUALITY.handWeight, quality / (withLearned.parts.getValue(TasteFeature.QUALITY) / learned.weight(TasteFeature.QUALITY)), 1e-4f)
    }

    @Test
    fun onlyOrcaHandysOwnForYouLearns() {
        val t = TasteFixtures.taste()
        val item = TasteFixtures.item("p1", "A cable clip")
        for (mode in listOf(RecommendationsMode.MAKERWORLD, RecommendationsMode.OFF)) {
            t.settings = t.settings.copy(mode = mode)
            assertFalse(t.record(TasteEventKind.DOWNLOADED, item, NOW), "$mode must not learn a download")
            assertFalse(t.seen(item.id, 0, Surface.FOR_YOU, NOW), "$mode must not keep what was seen")
        }
        t.settings = t.settings.copy(mode = RecommendationsMode.PRIVATE)
        assertTrue(t.record(TasteEventKind.DOWNLOADED, item, NOW))
    }
}
