package dev.skye.orcahandy.app.slicer

import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame

class ManualSupportsTest {
    @Test
    fun aManualSupportTypeSlicesAsItsAutomaticTwin() {
        assertEquals(mapOf("support_type" to "tree(auto)", "enable_support" to "1"),
            withoutManualSupports(mapOf("support_type" to "tree(manual)", "enable_support" to "1")))
        assertEquals(mapOf("support_type" to "normal(auto)"), withoutManualSupports(mapOf("support_type" to "normal(manual)")))
    }

    @Test
    fun otherSettingsAreLeftAlone() {
        val auto = mapOf("support_type" to "normal(auto)", "wall_loops" to "3")
        assertSame(auto, withoutManualSupports(auto))
        val none = mapOf("wall_loops" to "3")
        assertSame(none, withoutManualSupports(none))
    }
}
