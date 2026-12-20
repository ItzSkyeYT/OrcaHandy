package dev.skye.orcahandy.app.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue

/**
 * Where in the app the user is: a tab, a printer's page over it, and whatever lies over that. [AppNav] keeps these;
 * a page's own insides (which file is open in Files, how far a list is scrolled) stay with the page.
 */
data class Place(
    val tab: AppTab = AppTab.PRINTERS,
    /** A printer's page, by its id. */
    val printer: String? = null,
    val settings: Boolean = false,
    val section: SettingsSection? = null,
    /** The row a settings search result opened, lit once on its page. */
    val highlight: String? = null,
    val help: Boolean = false,
    val account: Boolean = false,
    /** One printer's settings, by its id. */
    val printerSettings: String? = null,
    val wall: Boolean = false,
    val sources: Boolean = false,
) {
    /** The tab and the printer's page, with nothing over them. */
    fun bare() = Place(tab = tab, printer = printer)

    /** What this lies on, for when there's no way back to follow (the app opened right here); null for the first screen. */
    fun beneath(): Place? = when {
        sources -> copy(sources = false)
        wall -> copy(wall = false)
        printerSettings != null -> copy(printerSettings = null)
        account -> copy(account = false)
        help -> copy(help = false)
        // The Me tab is the settings' hub itself.
        settings && section != null && tab != AppTab.ME -> copy(section = null, highlight = null)
        settings -> copy(settings = false, section = null, highlight = null)
        printer != null -> copy(printer = null)
        tab != AppTab.PRINTERS -> Place()
        else -> null
    }

    internal fun encode(): String = listOf(
        tab.wire, printer.orEmpty(), flag(settings), section?.name.orEmpty(), highlight.orEmpty(), flag(help), flag(account),
        printerSettings.orEmpty(), flag(wall), flag(sources),
    ).joinToString("\u0001")

    companion object {
        private fun flag(on: Boolean) = if (on) "1" else ""

        internal fun decode(text: String): Place? = text.split('\u0001').takeIf { it.size == 10 }?.let { f ->
            fun word(i: Int) = f[i].ifEmpty { null }
            Place(
                tab = AppTab.fromWire(f[0]) ?: AppTab.PRINTERS, printer = word(1), settings = f[2] == "1",
                section = SettingsSection.entries.firstOrNull { it.name == f[3] }, highlight = word(4),
                help = f[5] == "1", account = f[6] == "1", printerSettings = word(7), wall = f[8] == "1", sources = f[9] == "1",
            )
        }
    }
}

/**
 * The way the user came, so Back always retraces it: Files > a model >
 * the Slicer, and Back from the Slicer is the model again. Every jump goes through [go]; nothing sets a place by itself.
 */
class AppNav(start: Place = Place(), trail: List<Place> = emptyList(), fromOutside: Boolean = false) {
    var place by mutableStateOf(start)
        private set

    /** The places behind this one, the latest last; each only once, so going to and fro between two doesn't pile up. */
    var trail by mutableStateOf(trail)
        private set

    /** Another app opened the first place of the trail (a file shared to OrcaHandy): Back from it returns there. */
    var fromOutside by mutableStateOf(fromOutside)
        private set

    /** Nowhere left to go back to but out of the app. */
    val atStart: Boolean get() = trail.isEmpty() && place.beneath() == null

    fun go(change: Place.() -> Place) {
        val next = place.change()
        if (next == place) return
        // The first screen is where the app begins: Back from it closes the app, however it was reached.
        if (next.beneath() == null) return start(next)
        trail = trail.filterNot { it == next || it == place } + place
        place = next
    }

    /** Something about this very place changes: no step, so Back doesn't stop at it. */
    fun here(change: Place.() -> Place) {
        place = place.change()
    }

    /** The app opens here: nothing behind it but what it lies on. */
    fun start(at: Place) {
        trail = emptyList()
        fromOutside = false
        place = at
    }

    /** Another app opens OrcaHandy here. */
    fun startFromOutside(at: Place) {
        start(at)
        fromOutside = true
    }

    /** One step back. False when the step leads out of the app: to its start's end, or to the app that opened this. */
    fun back(): Boolean {
        val before = trail.lastOrNull()
        if (before != null) {
            trail = trail.dropLast(1)
            place = before
            return true
        }
        if (fromOutside) {
            // Coming back to OrcaHandy later, Back goes through the app as usual.
            fromOutside = false
            return false
        }
        place = place.beneath() ?: return false
        return true
    }

    /** Places that are no more (a printer was removed, the sign-in is done): off the trail, and left if it's this one. */
    fun drop(gone: (Place) -> Boolean) {
        trail = trail.filterNot(gone)
        while (gone(place)) if (!back()) return start(Place())
    }

    companion object {
        val Saver: Saver<AppNav, Any> = Saver(
            save = { nav -> ArrayList((nav.trail + nav.place).map { it.encode() } + (if (nav.fromOutside) "1" else "")) },
            restore = { saved ->
                @Suppress("UNCHECKED_CAST")
                val list = saved as List<String>
                val places = list.dropLast(1).mapNotNull(Place::decode)
                places.lastOrNull()?.let { AppNav(it, places.dropLast(1), list.last() == "1") }
            },
        )
    }
}
