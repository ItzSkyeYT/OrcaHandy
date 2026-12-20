package dev.skye.orcahandy.app.ui

import dev.skye.orcahandy.app.speedName
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class SpeedOptionsTest {
    @Test
    fun fastestIsAtTheTop() {
        assertEquals(listOf(4, 3, 2, 1), SPEED_OPTIONS.map { it.level })
        assertEquals(SPEED_OPTIONS.map { it.percent }.sortedDescending(), SPEED_OPTIONS.map { it.percent })
    }

    @Test
    fun theNamesMatchTheRestOfTheApp() {
        SPEED_OPTIONS.forEach { assertEquals(speedName(it.level), it.name) }
    }

    @Test
    fun eachLevelHasItsOwnIconAndAnUnknownOneTheGauge() {
        assertEquals(4, SPEED_OPTIONS.map { it.icon }.toSet().size)
        assertSame(OrcaIcons.Rocket, speedIcon(4))
        assertSame(OrcaIcons.Speed, speedIcon(null))
        assertSame(OrcaIcons.Speed, speedIcon(9))
    }
}
