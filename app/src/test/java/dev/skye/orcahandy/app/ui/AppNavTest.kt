package dev.skye.orcahandy.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppNavTest {
    private val home = Place()
    private val files = Place(AppTab.FILES)
    private val slicer = Place(AppTab.SLICER)
    private val p2s = Place(printer = "p2s")

    /** Every place Back goes through until it leaves the app. */
    private fun AppNav.wayOut(): List<Place> = buildList { while (back()) { add(place); check(size < 50) } }

    @Test
    fun fromTheSlicerBackToTheFile() {
        // Files > Models > 3DBenchy > slice it, and Back landed on the printers.
        val nav = AppNav()
        nav.go { Place(AppTab.FILES) }
        nav.go { Place(AppTab.SLICER) }
        assertEquals(listOf(files, home), nav.wayOut())
    }

    @Test
    fun aPrinterOpenedFromSomewhereReturnsThere() {
        for (from in listOf(files, Place(wall = true), Place(AppTab.ME, account = true))) {
            val nav = AppNav()
            nav.go { from }
            nav.go { Place(tab = tab, printer = "p2s") }
            assertTrue(nav.back())
            assertEquals(from, nav.place)
        }
    }

    @Test
    fun settingsPagesGoBackToWhatOpenedThem() {
        // From the Me tab: its hub. From a printer's page: that page. From the wall's quiet hours: the wall.
        val me = AppNav().apply { go { Place(AppTab.ME) }; go { copy(settings = true, section = SettingsSection.STATS) } }
        assertEquals(listOf(Place(AppTab.ME), home), me.wayOut())
        val wall = AppNav().apply { go { copy(wall = true) }; go { bare().copy(settings = true, section = SettingsSection.ALERTS) } }
        assertEquals(listOf(Place(wall = true), home), wall.wayOut())
        val page = AppNav().apply { go { p2s }; go { copy(printerSettings = "p2s") } }
        assertEquals(listOf(p2s, home), page.wayOut())
    }

    @Test
    fun theFirstScreenIsTheEnd() {
        val nav = AppNav()
        nav.go { files }
        nav.go { slicer }
        nav.go { home }
        assertTrue(nav.atStart)
        assertFalse(nav.back())
    }

    @Test
    fun goingToAndFroDoesNotPileUp() {
        val nav = AppNav()
        repeat(20) { nav.go { files }; nav.go { slicer } }
        assertEquals(listOf(files, home), nav.wayOut())
        nav.go { files }
        nav.go { files }
        assertEquals(listOf(home), nav.wayOut())
    }

    @Test
    fun openedRightOnAPageTheresStillAWayOut() {
        // The app can open on the only printer, the camera wall, or a notification's page.
        assertEquals(listOf(home), AppNav().apply { start(p2s) }.wayOut())
        assertEquals(listOf(home), AppNav().apply { start(Place(wall = true)) }.wayOut())
        assertEquals(
            listOf(Place(settings = true), home),
            AppNav().apply { start(Place(settings = true, section = SettingsSection.STATS)) }.wayOut(),
        )
    }

    @Test
    fun aSharedFileGoesBackToTheAppItCameFrom() {
        val nav = AppNav().apply { go { files } }
        nav.startFromOutside(slicer)
        nav.go { Place(AppTab.FILES) }
        assertTrue(nav.back())
        assertEquals(slicer, nav.place)
        assertFalse("out to the other app", nav.back())
        // Opened again later it's an ordinary app again.
        assertEquals(listOf(home), nav.wayOut())
    }

    @Test
    fun removedPrintersAndFinishedSignInsAreNowhere() {
        val nav = AppNav().apply { go { files }; go { copy(printer = "p2s") }; go { copy(printerSettings = "p2s") } }
        nav.drop { it.printer == "p2s" || it.printerSettings == "p2s" }
        assertEquals(files, nav.place)
        val signIn = AppNav().apply { go { copy(help = true) }; go { copy(account = true) } }
        signIn.drop { it.account }
        assertEquals(Place(help = true), signIn.place)
        val only = AppNav().apply { start(p2s) }
        only.drop { it.printer == "p2s" }
        assertEquals(home, only.place)
    }

    @Test
    fun surviveTheAppBeingStoppedInTheBackground() {
        val nav = AppNav().apply { go { files }; go { Place(AppTab.ME, settings = true, section = SettingsSection.STATS, highlight = "x") }; go { p2s } }
        for (p in nav.trail + nav.place) assertEquals(p, Place.decode(p.encode()))
        assertEquals(null, Place.decode("nonsense"))
    }
}
