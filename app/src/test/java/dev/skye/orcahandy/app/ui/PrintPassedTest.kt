package dev.skye.orcahandy.app.ui

import dev.skye.orcahandy.core.stats.PrintRecord
import dev.skye.orcahandy.core.stats.PrintResult
import dev.skye.orcahandy.core.stats.PrintSource
import org.junit.Assert.assertEquals
import org.junit.Test

/** A print last seen printing, over though the app never saw its end ("Printing" a day later). */
class PrintPassedTest {
    private val h = 3_600_000L
    private fun print(id: String, startH: Long, result: PrintResult? = null, printer: String = "p2s") =
        PrintRecord(id = id, source = PrintSource.THIS_PHONE, printerId = printer, printerName = "Workshop P2S", jobName = "Hex", startedAtEpochMs = startH * h, result = result)

    @Test
    fun aRunningPrintIsOverWhenThePrinterIsIdleALaterOneBeganOrItIsDaysOld() {
        val now = 100 * h
        val running = print("a", startH = 99)
        assertEquals(false, printPassed(running, listOf(running), printerIdleNow = false, now = now))
        // The printer reports no print now.
        assertEquals(true, printPassed(running, listOf(running), printerIdleNow = true, now = now))
        // Another began after it on the same printer (but not on another one).
        assertEquals(true, printPassed(running, listOf(running, print("b", startH = 99 + 1)), printerIdleNow = false, now = now))
        assertEquals(false, printPassed(running, listOf(running, print("c", startH = 100, printer = "other")), printerIdleNow = false, now = now))
        // Began more than three days ago (the printer off since).
        val old = print("d", startH = 100 - 73)
        assertEquals(true, printPassed(old, listOf(old), printerIdleNow = false, now = now))
        // The printer offline (switched off since): over after a day, not before (a moment offline doesn't end it).
        val yesterday = print("f", startH = 100 - 25)
        assertEquals(true, printPassed(yesterday, listOf(yesterday), printerIdleNow = false, now = now, printerOffline = true))
        assertEquals(false, printPassed(yesterday, listOf(yesterday), printerIdleNow = false, now = now, printerOffline = false))
        assertEquals(false, printPassed(running, listOf(running), printerIdleNow = false, now = now, printerOffline = true))
        // One with a result is what its result says.
        val done = print("e", startH = 99, result = PrintResult.FINISHED)
        assertEquals(false, printPassed(done, listOf(done), printerIdleNow = true, now = now))
    }
}
