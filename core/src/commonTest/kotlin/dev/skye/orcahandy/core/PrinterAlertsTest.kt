package dev.skye.orcahandy.core

import kotlin.test.Test
import kotlin.test.assertEquals

class PrinterAlertsTest {
    private val serious = PrinterAlert("0C00_0300_0002_0001", AlertLevel.SERIOUS)
    private val note = PrinterAlert("0700_0100_0004_0002", AlertLevel.INFO)

    @Test
    fun onlyNewSeriousAlertsAreNotified() {
        assertEquals(listOf(serious), alertsToNotify(emptySet(), listOf(note, serious)))
        assertEquals(emptyList<PrinterAlert>(), alertsToNotify(setOf(serious.code), listOf(serious)), "already told")
    }
}
