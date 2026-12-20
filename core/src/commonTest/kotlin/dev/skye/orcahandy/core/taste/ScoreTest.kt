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

/** The score (§6.7), its parts and filters, Not interested, your own interests and gear, Why this? (§6.9). */
class ScoreTest {
    private fun part(t: Taste, id: String, f: TasteFeature) = t.explainScore(mw(id), NOW)!!.parts.getValue(f)
    private fun score(t: Taste, id: String) = t.explainScore(mw(id), NOW)!!.score

    @Test
    fun anEmptyProfileRanksByQualityFitHardwareAndFreshness() {
        val t = TasteFixtures.taste()
        val s = t.explainScore(mw("p0"), NOW)!!
        for (f in listOf(TasteFeature.LIKES, TasteFeature.DISLIKES, TasteFeature.CATEGORY, TasteFeature.TAGS, TasteFeature.DESIGNER, TasteFeature.RELATED)) {
            assertEquals(0f, s.parts.getValue(f), "$f")
        }
        assertTrue(s.parts.getValue(TasteFeature.QUALITY) > 0f)
        assertEquals(s.parts.values.sum(), s.score, 1e-5f)
    }

    @Test
    fun theWeightsAreTheHandSetOnes() {
        val t = TasteFixtures.taste()
        t.things = TasteThings(printers = listOf(TastePrinter("N7")))
        t.addToPool(listOf(item("fresh", "Spool holder", createdMs = NOW - 2 * DAY, fetchedWith = FetchedWith(printerCodes = setOf("N7")))), null, NOW)
        // fit 1 × 0.6, fresh 1 × 0.2, hardware: none.
        assertEquals(0.6f, part(t, "fresh", TasteFeature.FIT), 1e-6f)
        assertEquals(0.2f, part(t, "fresh", TasteFeature.FRESH), 1e-6f)
        t.addToPool(listOf(item("old", "Spool holder", createdMs = NOW - 400 * DAY)), null, NOW)
        assertEquals(0f, part(t, "old", TasteFeature.FRESH))
        t.addToPool(listOf(item("mid", "Spool holder", createdMs = NOW - (7 + 175 / 2) * DAY)), null, NOW)
        assertEquals(0.1f, part(t, "mid", TasteFeature.FRESH), 0.01f)
    }

    @Test
    fun likesRaiseLookAlikes() {
        val t = TasteFixtures.taste()
        val before = score(t, "p10") // Cable clip v1
        val other = score(t, "p13") // Dragon figure v1
        t.record(TasteEventKind.LIKED, t.item(mw("p0"))!!, NOW)
        t.record(TasteEventKind.DOWNLOADED, t.item(mw("p1"))!!, NOW)
        assertTrue(score(t, "p10") > before + 0.5f, "a cable clip like the one liked rises")
        assertEquals(other, score(t, "p13"), 0.05f)
        assertTrue(part(t, "p10", TasteFeature.TAGS) > 0f)
        assertTrue(part(t, "p10", TasteFeature.CATEGORY) > 0f)
        // Already had: filtered out, not just lowered.
        assertFalse(t.explainScore(mw("p0"), NOW)!!.allowed)
        assertFalse(t.explainScore(mw("p1"), NOW)!!.allowed)
    }

    @Test
    fun tagLoveIsTheMeanOfTheThreeStrongestNotTheSum() {
        val t = TasteFixtures.taste(emptyList())
        for (tag in listOf("a1x", "b1x", "c1x", "d1x", "e1x")) t.setInterest(ExplicitInterest(tag, 1f))
        t.addToPool(listOf(item("three", "Thing", tags = listOf("a1x", "b1x", "c1x")), item("stuffed", "Thing", tags = listOf("a1x", "b1x", "c1x", "d1x", "e1x"))), null, NOW)
        val love = tanh1()
        assertEquals(0.6f * love, part(t, "three", TasteFeature.TAGS), 1e-5f)
        assertEquals(part(t, "three", TasteFeature.TAGS), part(t, "stuffed", TasteFeature.TAGS), 1e-6f)
        // One loved tag of three: a third of it.
        t.addToPool(listOf(item("one", "Thing", tags = listOf("a1x", "zzz", "yyy"))), null, NOW)
        assertEquals(0.6f * love / 3, part(t, "one", TasteFeature.TAGS), 1e-5f)
    }

    private fun tanh1() = kotlin.math.tanh(1.0).toFloat()

    @Test
    fun notInterestedHidesItAndLowersLookAlikes() {
        val t = TasteFixtures.taste()
        val lookAlike = score(t, "p10") // Cable clip v1, same tags and category as p0
        val unrelated = score(t, "p13")
        assertTrue(t.notInterested(t.item(mw("p0"))!!, NOW))
        assertFalse(t.explainScore(mw("p0"), NOW)!!.allowed, "hidden")
        val after = t.explainScore(mw("p10"), NOW)!!
        assertTrue(after.score < lookAlike - 0.2f, "look-alike lowered: $lookAlike → ${after.score}")
        assertTrue(after.parts.getValue(TasteFeature.DISLIKES) < 0f)
        assertTrue(after.parts.getValue(TasteFeature.TAGS) < 0f)
        assertTrue(after.parts.getValue(TasteFeature.CATEGORY) < 0f)
        assertEquals(unrelated, score(t, "p13"), 0.05f)
        // Never in the feed.
        val ids = t.feed(NOW, Random(1), 60).nextPage().map { it.id }
        assertFalse(mw("p0") in ids)
        // Undo: back, and the look-alike recovers.
        t.undoHide(mw("p0"))
        assertTrue(t.explainScore(mw("p0"), NOW)!!.allowed)
        assertEquals(lookAlike, score(t, "p10"), 1e-4f)
        assertTrue(t.knows(NOW).hidden.isEmpty())
    }

    @Test
    fun fewerFromThisDesigner() {
        val t = TasteFixtures.taste()
        val m = t.item(mw("p0"))!!
        val before = part(t, "p0", TasteFeature.DESIGNER)
        assertTrue(t.fewerFromDesigner(m, NOW))
        assertTrue(part(t, "p0", TasteFeature.DESIGNER) < before - 0.2f)
        assertFalse(t.fewerFromDesigner(m.copy(designerId = null), NOW))
    }

    @Test
    fun matureModelsAreHiddenUnlessShown() {
        val t = TasteFixtures.taste(listOf(item("n", "Thing", nsfw = true)))
        assertFalse(t.explainScore(mw("n"), NOW)!!.allowed)
        t.settings = t.settings.copy(showMature = true)
        assertTrue(t.explainScore(mw("n"), NOW)!!.allowed)
    }

    @Test
    fun yourOwnInterestsCountAndCanBeRemoved() {
        val t = TasteFixtures.taste()
        val before = t.explainScore(mw("p6"), NOW)!! // Steam Deck stand v0, tag "steam deck"
        t.setInterest(ExplicitInterest("Steam Deck", 1f))
        val after = t.explainScore(mw("p6"), NOW)!!
        assertTrue(after.parts.getValue(TasteFeature.TAGS) > 0f)
        assertTrue(after.parts.getValue(TasteFeature.LIKES) > 0f)
        assertTrue(after.score > before.score + 0.3f)
        val k = t.knows(NOW)
        assertTrue(k.interests.first().explicit)
        assertEquals("Steam Deck", k.interests.first().label)
        assertEquals(listOf(ExplicitInterest("Steam Deck", 1f)), k.explicitInterests)
        // A category interest.
        t.setInterest(ExplicitInterest("Tools", 0.5f, TOOLS.id))
        assertTrue(part(t, "p0", TasteFeature.CATEGORY) > 0f)
        // Less of something: a negative strength lowers it.
        t.setInterest(ExplicitInterest("Dragon", -1f))
        assertTrue(part(t, "p3", TasteFeature.TAGS) < 0f)
        // × in What it knows: gone, learned or not.
        t.removeInterest("tag:steam deck")
        assertEquals(0f, part(t, "p6", TasteFeature.TAGS))
        assertTrue(t.interests.none { it.key == "tag:steam deck" })
        assertTrue("tag:steam deck" in t.removed)
        // Setting it again brings it back.
        t.setInterest(ExplicitInterest("steam deck", 0.5f))
        assertTrue(part(t, "p6", TasteFeature.TAGS) > 0f)
    }

    @Test
    fun removingALearnedInterestZeroesItsWeightAndWords() {
        val t = TasteFixtures.taste()
        t.record(TasteEventKind.PRINTED, t.item(mw("p0"))!!, NOW)
        assertTrue(part(t, "p10", TasteFeature.TAGS) > 0f)
        for (key in listOf("tag:cable management", "tag:clip", "tag:desk")) t.removeInterest(key)
        assertEquals(0f, part(t, "p10", TasteFeature.TAGS))
        t.removeInterest("cat:" + TOOLS.id)
        assertEquals(0f, part(t, "p10", TasteFeature.CATEGORY))
        val d = t.item(mw("p0"))!!.designerId!!
        assertTrue(t.knows(NOW).designers.any { it.id == d })
        t.removeDesigner(d)
        assertTrue(t.knows(NOW).designers.none { it.id == d })
        t.restore("designer:$d")
        assertTrue(t.knows(NOW).designers.any { it.id == d })
    }

    @Test
    fun gearAndThingsRaiseWhatIsForThem() {
        val t = TasteFixtures.taste()
        assertEquals(0f, part(t, "p6", TasteFeature.HARDWARE))
        t.setGear(listOf("Steam Deck", " Switch 2 ", "Galaxy Watch 7", "steam deck"))
        assertEquals(listOf("Steam Deck", "Switch 2", "Galaxy Watch 7"), t.gear)
        assertEquals(0.8f, part(t, "p6", TasteFeature.HARDWARE), 1e-6f)
        assertEquals(TasteFeature.HARDWARE, t.explainScore(mw("p6"), NOW)!!.parts.maxBy { it.value }.key)
        assertTrue("For your Steam Deck" in t.why(mw("p6"), NOW), "${t.why(mw("p6"), NOW)}")
        // The gear switch off: not used.
        t.settings = t.settings.withThing(ThingSwitch.GEAR, false)
        assertEquals(0f, part(t, "p6", TasteFeature.HARDWARE))
        t.settings = t.settings.withThing(ThingSwitch.GEAR, true)
        // This phone, family only.
        t.addToPool(listOf(item("ph", "Galaxy S23 desk stand")), null, NOW)
        t.things = TasteThings(phone = "Galaxy S23 Ultra")
        // Half: this phone counts half as much as your printer (kindWeight).
        assertEquals(0.8f * 0.4f * 0.5f, part(t, "ph", TasteFeature.HARDWARE), 1e-6f)
        t.settings = t.settings.withThing(ThingSwitch.PHONE, false)
        assertEquals(0f, part(t, "ph", TasteFeature.HARDWARE))
        // Bluetooth: off by default, on → its cleaned names count.
        t.addToPool(listOf(item("bt", "Galaxy Buds 2 Pro case")), null, NOW)
        t.things = TasteThings(bluetooth = listOf("Galaxy Buds2 Pro (A1B2)"))
        assertEquals(0f, part(t, "bt", TasteFeature.HARDWARE))
        t.settings = t.settings.withThing(ThingSwitch.BLUETOOTH, true)
        assertEquals(0.8f * 0.5f, part(t, "bt", TasteFeature.HARDWARE), 1e-6f)
    }

    @Test
    fun relatedToRecentPositives() {
        val t = TasteFixtures.taste()
        val carabiner = item("cara", "Carabiner", tags = listOf("carabiner"))
        t.addToPool(listOf(carabiner), null, NOW)
        val related = (0 until 8).map { item("rel$it", "Keychain $it", tags = listOf("keychain")) }
        t.addToPool(related, TasteRequest.Related(mw("cara")), NOW)
        assertEquals(0f, part(t, "rel0", TasteFeature.RELATED))
        t.record(TasteEventKind.PRINTED, t.item(mw("cara"))!!, NOW)
        assertEquals(0.9f, part(t, "rel0", TasteFeature.RELATED), 1e-6f)
        assertEquals(0.9f / (1f + 5 / 10f), part(t, "rel5", TasteFeature.RELATED), 1e-6f)
        assertTrue(t.why(mw("rel0"), NOW).contains("Related to Carabiner, which you printed"))
        val because = t.rows(NOW).single { it.kind == TasteRow.Kind.BECAUSE_YOU }
        assertEquals("Because you printed Carabiner", because.title)
        // Opening isn't enough for Related, and old prints don't count.
        val t2 = TasteFixtures.taste()
        t2.addToPool(listOf(carabiner), null, NOW)
        t2.addToPool(related, TasteRequest.Related(mw("cara")), NOW)
        t2.opened(t2.item(mw("cara"))!!, 40_000, Surface.SEARCH, NOW)
        t2.record(TasteEventKind.LIKED, t2.item(mw("cara"))!!, NOW - 100 * DAY)
        assertEquals(0f, part(t2, "rel0", TasteFeature.RELATED))
    }

    @Test
    fun whyThisInPlainWords() {
        val t = TasteFixtures.taste()
        t.things = TasteThings(printers = listOf(TastePrinter("N7", 0.4)), amsSlots = 4, spoolTypes = setOf("PLA"))
        for (id in listOf("p0", "p1", "p20")) t.record(TasteEventKind.LIKED, t.item(mw(id))!!, NOW)
        val why = t.why(mw("p10"), NOW)
        assertTrue(why.size in 1..2)
        assertTrue(why.any { it.startsWith("You liked 3 models tagged") || it.startsWith("Like Cable") || it.startsWith("You liked 3 models in") }, "$why")
        t.addToPool(listOf(item("fit", "Thing", details = TasteDetails(listOf(TastePrintProfile("N7", nozzle = 0.4, colours = 4, filamentTypes = listOf("PLA")))))), null, NOW)
        assertTrue("Made for your P2S" in t.why(mw("fit"), NOW), "${t.why(mw("fit"), NOW)}")
        assertEquals("Something new, and popular", t.why(mw("p13"), NOW, exploration = true).first())
        assertTrue(t.why("makerworld:nope", NOW).isEmpty())
    }
}
