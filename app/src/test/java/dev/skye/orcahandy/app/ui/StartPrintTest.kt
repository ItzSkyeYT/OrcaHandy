package dev.skye.orcahandy.app.ui

import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.saveable.SaverScope
import dev.skye.orcahandy.core.AmsKind
import dev.skye.orcahandy.core.AmsUnit
import dev.skye.orcahandy.core.FilamentIds
import dev.skye.orcahandy.core.FilamentSlot
import dev.skye.orcahandy.core.FilamentStatus
import dev.skye.orcahandy.core.SlotRef
import org.junit.Assert.assertEquals
import org.junit.Test

/** The print setup's own pieces: the picked spools kept when the screen is made anew, and which spools show. */
class StartPrintTest {
    @Test
    fun picksComeBackAsTheyWere() {
        val picks = mutableStateMapOf(1 to SlotRef(0, 2), 2 to SlotRef(FilamentIds.EXTERNAL_MAIN, 0), 3 to SlotRef(1, 3))
        val saved = with(PicksSaver) { SaverScope { true }.save(picks) }!!
        assertEquals(picks.toMap(), PicksSaver.restore(saved)!!.toMap())
        assertEquals(emptyMap<Int, SlotRef>(), PicksSaver.restore(with(PicksSaver) { SaverScope { true }.save(mutableStateMapOf()) }!!)!!.toMap())
    }

    @Test
    fun theSpoolsShownAreThereOrTheFirstAms() {
        fun unit(id: Int) = AmsUnit(id, AmsKind.AMS_2_PRO, slots = (0..3).map { FilamentSlot(SlotRef(id, it), present = true, type = "PLA") })
        val back = FilamentSlot(SlotRef(FilamentIds.EXTERNAL_MAIN, 0), present = true, type = "PETG")
        val twoAms = FilamentStatus(units = listOf(unit(0), unit(1)))
        val withBack = twoAms.copy(external = listOf(back))
        val backOnly = FilamentStatus(external = listOf(back))
        // Opened before the printer's report: nothing chosen yet, the first AMS.
        assertEquals(0, spoolsShown(null, twoAms))
        // The external spool chosen where there is none: the first AMS, never an empty group.
        assertEquals(0, spoolsShown(FilamentIds.EXTERNAL_MAIN, twoAms))
        // What was chosen, when it's there.
        assertEquals(1, spoolsShown(1, twoAms))
        assertEquals(FilamentIds.EXTERNAL_MAIN, spoolsShown(FilamentIds.EXTERNAL_MAIN, withBack))
        // An AMS that went away: the first one.
        assertEquals(0, spoolsShown(3, withBack))
        // No AMS at all: the external spool.
        assertEquals(FilamentIds.EXTERNAL_MAIN, spoolsShown(null, backOnly))
    }
}
