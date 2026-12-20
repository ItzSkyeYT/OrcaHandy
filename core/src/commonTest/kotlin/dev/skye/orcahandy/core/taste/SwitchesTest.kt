package dev.skye.orcahandy.core.taste

import dev.skye.orcahandy.core.taste.TasteFixtures.NOW
import dev.skye.orcahandy.core.taste.TasteFixtures.mw
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Every switch of §6.11 on its own, and its effect. */
class SwitchesTest {
    @Test
    fun defaultsAreAllOnButBluetoothAndMatureIsHidden() {
        val s = TasteSettings()
        assertEquals(RecommendationsMode.PRIVATE, s.mode)
        assertEquals(LearnSwitch.entries.toSet(), s.learnFrom)
        assertEquals(ThingSwitch.entries.toSet() - ThingSwitch.BLUETOOTH, s.myThings)
        assertTrue(s.askForThingsLikeMine)
        assertFalse(s.showMature)
    }

    /** A kind switched off: new events aren't kept, old ones are ignored but kept, and come back when it's on again. */
    private fun learnSwitch(sw: LearnSwitch, kind: TasteEventKind) {
        val t = TasteFixtures.taste()
        val m = t.item(mw("p0"))!!
        assertTrue(t.record(kind, m, NOW), "$kind")
        val on = t.explainScore(mw("p10"), NOW)!!
        assertTrue(on.parts.getValue(TasteFeature.TAGS) > 0f, "$kind counts")
        assertFalse(on.parts.isEmpty())
        t.settings = t.settings.withLearn(sw, false)
        val off = t.explainScore(mw("p10"), NOW)!!
        assertEquals(0f, off.parts.getValue(TasteFeature.TAGS), "$kind ignored with $sw off")
        assertEquals(0f, off.parts.getValue(TasteFeature.LIKES), "$kind ignored with $sw off")
        if (kind.had) assertTrue(t.explainScore(mw("p0"), NOW)!!.allowed, "not 'already had' either")
        assertFalse(t.record(kind, t.item(mw("p1"))!!, NOW), "$kind not kept with $sw off")
        assertEquals(1, t.knows(NOW).events, "the old one is kept")
        assertEquals(0, t.knows(NOW).counts.let { it.likes + it.downloads + it.prints + it.opens })
        t.settings = t.settings.withLearn(sw, true)
        assertEquals(on.score, t.explainScore(mw("p10"), NOW)!!.score, 1e-5f, "back on: counted again")
    }

    @Test
    fun likes() = learnSwitch(LearnSwitch.LIKES, TasteEventKind.LIKED)

    @Test
    fun collections() = learnSwitch(LearnSwitch.LIKES, TasteEventKind.COLLECTED)

    @Test
    fun downloads() = learnSwitch(LearnSwitch.DOWNLOADS, TasteEventKind.DOWNLOADED)

    @Test
    fun openedInTheSlicer() = learnSwitch(LearnSwitch.DOWNLOADS, TasteEventKind.OPENED_IN_SLICER)

    @Test
    fun prints() = learnSwitch(LearnSwitch.PRINTS, TasteEventKind.PRINTED)

    @Test
    fun whatISearchFor() {
        val t = TasteFixtures.taste()
        val clip = mw("p0")
        val dragon = mw("p3")
        val before = t.explainScore(clip, TasteFixtures.NOW)!!.score - t.explainScore(dragon, TasteFixtures.NOW)!!.score
        assertTrue(t.searched("cable management", TasteFixtures.NOW))
        val after = t.explainScore(clip, TasteFixtures.NOW)!!.score - t.explainScore(dragon, TasteFixtures.NOW)!!.score
        assertTrue(after > before, "a search for cable things lifts the cable clip over the dragon")
        // Never a model of its own: not in the pool, not shown.
        assertEquals(null, t.item("search:cable management"))
        t.settings = t.settings.withLearn(LearnSwitch.SEARCHES, false)
        assertFalse(t.searched("dragon", TasteFixtures.NOW), "switched off: not kept")
    }

    @Test
    fun whatIOpen() {
        val t = TasteFixtures.taste()
        val m = t.item(mw("p0"))!!
        assertTrue(t.opened(m, 40_000, Surface.FOR_YOU, NOW))
        assertTrue(t.explainScore(mw("p10"), NOW)!!.parts.getValue(TasteFeature.TAGS) > 0f)
        assertTrue(t.seen(mw("p5"), 0, Surface.FOR_YOU, NOW))
        t.settings = t.settings.withLearn(LearnSwitch.OPENS, false)
        assertEquals(0f, t.explainScore(mw("p10"), NOW)!!.parts.getValue(TasteFeature.TAGS))
        assertFalse(t.opened(m, 40_000, Surface.FOR_YOU, NOW))
        // Nor what is shown: no seen table, no Seen rule, no learning.
        assertFalse(t.seen(mw("p5"), 0, Surface.FOR_YOU, NOW))
        assertEquals(1, t.knows(NOW).seen)
        repeat(3) { t.seen(mw("p6"), 0, Surface.FOR_YOU, NOW) }
        assertEquals(1, t.knows(NOW).seen)
        assertFalse(t.learn(NOW))
        assertEquals(TasteRates(1, 1, 0, 0), t.knows(NOW).rates)
    }

    @Test
    fun notInterested() {
        val t = TasteFixtures.taste()
        val before = t.explainScore(mw("p10"), NOW)!!.score
        t.settings = t.settings.withLearn(LearnSwitch.NOT_INTERESTED, false)
        // Hiding still works: it's a direct command. Look-alikes aren't lowered, and nothing is logged.
        assertTrue(t.notInterested(t.item(mw("p0"))!!, NOW))
        assertFalse(t.explainScore(mw("p0"), NOW)!!.allowed)
        assertEquals(before, t.explainScore(mw("p10"), NOW)!!.score, 1e-5f)
        assertEquals(0, t.knows(NOW).events)
        assertFalse(t.fewerFromDesigner(t.item(mw("p1"))!!, NOW))
        // Logged while on, ignored while off.
        t.settings = t.settings.withLearn(LearnSwitch.NOT_INTERESTED, true)
        t.notInterested(t.item(mw("p20"))!!, NOW)
        val lowered = t.explainScore(mw("p10"), NOW)!!.score
        assertTrue(lowered < before)
        t.settings = t.settings.withLearn(LearnSwitch.NOT_INTERESTED, false)
        assertEquals(before, t.explainScore(mw("p10"), NOW)!!.score, 1e-5f)
    }

    @Test
    fun myThingsEachOnItsOwn() {
        val t = TasteFixtures.taste(
            listOf(
                TasteFixtures.item("pr", "P2S top mount", details = TasteDetails(listOf(TastePrintProfile("N7", nozzle = 0.4, colours = 3, filamentTypes = listOf("PLA"))))),
                TasteFixtures.item("am", "AMS 2 Pro riser"),
                TasteFixtures.item("cam", "Galaxy S9 camera mount"),
                TasteFixtures.item("ph", "Pixel 9 Pro stand"),
                TasteFixtures.item("ge", "Steam Deck dock"),
                TasteFixtures.item("bt", "Xbox Wireless Controller holder"),
            ),
        )
        t.things = TasteThings(
            printers = listOf(TastePrinter("N7", 0.4)), ams = listOf("AMS 2 Pro"), amsSlots = 4, spoolTypes = setOf("PLA"),
            cams = listOf("Galaxy S9"), phone = "Pixel 9 Pro", bluetooth = listOf("Xbox Wireless Controller"),
        )
        t.setGear(listOf("Steam Deck"))
        t.settings = t.settings.withThing(ThingSwitch.BLUETOOTH, true)
        fun hw(id: String) = t.explainScore(mw(id), NOW)!!.parts.getValue(TasteFeature.HARDWARE)
        fun fit(id: String) = t.explainScore(mw(id), NOW)!!.parts.getValue(TasteFeature.FIT)
        val all = mapOf(
            ThingSwitch.PRINTERS to "pr", ThingSwitch.AMS to "am", ThingSwitch.CAMS to "cam", ThingSwitch.PHONE to "ph",
            ThingSwitch.GEAR to "ge", ThingSwitch.BLUETOOTH to "bt",
        )
        // Printer, AMS and typed gear fully; this phone and Bluetooth devices half, a Cam less (kindWeight).
        val full = mapOf("pr" to 0.8f, "am" to 0.8f, "ge" to 0.8f, "ph" to 0.4f, "bt" to 0.4f, "cam" to 0.32f)
        for ((_, id) in all) assertEquals(full.getValue(id), hw(id), 1e-6f, id)
        assertEquals(0.6f * 1.6f, fit("pr"), 1e-5f)
        for ((sw, id) in all) {
            val saved = t.settings
            t.settings = saved.withThing(sw, false)
            assertEquals(0f, hw(id), "$sw off")
            for ((other, otherId) in all) if (other != sw) assertEquals(full.getValue(otherId), hw(otherId), 1e-6f, "$sw off leaves $other")
            t.settings = saved
        }
        // Spools: only the filament part of fit.
        t.settings = t.settings.withThing(ThingSwitch.SPOOLS, false)
        assertEquals(0.6f * 1.3f, fit("pr"), 1e-5f)
        t.settings = t.settings.withThing(ThingSwitch.SPOOLS, true).withThing(ThingSwitch.AMS, false)
        assertEquals(0.6f * 1.3f, fit("pr"), 1e-5f)
        t.settings = t.settings.withThing(ThingSwitch.AMS, true).withThing(ThingSwitch.PRINTERS, false)
        assertEquals(0.6f * 0.6f, fit("pr"), 1e-5f)
        // What it knows lists each thing with its switch; Bluetooth names only while that switch is on.
        val things = t.knows(NOW).things
        assertTrue(things.any { it.kind == ThingKind.PRINTER && it.name == "P2S" && !it.on })
        assertTrue(things.any { it.kind == ThingKind.BLUETOOTH })
        t.settings = t.settings.withThing(ThingSwitch.BLUETOOTH, false)
        assertTrue(t.knows(NOW).things.none { it.kind == ThingKind.BLUETOOTH })
    }

    @Test
    fun askingForThingsLikeMineAndModesAreInPlannerTest() {
        // See PlannerTest.withoutAskingForThingsLikeMineOnlyGeneralLists and recommendationsNotOursPlanNothing.
        val t = TasteFixtures.taste()
        t.settings = t.settings.copy(mode = RecommendationsMode.OFF)
        assertTrue(t.feed(NOW, Random(0)).done)
    }
}
