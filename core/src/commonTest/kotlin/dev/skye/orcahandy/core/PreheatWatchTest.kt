package dev.skye.orcahandy.core

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PreheatWatchTest {
    private val p2s = PrinterId("p2s")

    private fun status(nozzle: Double?, bed: Double?, at: Long, state: PrinterState = PrinterState.IDLE, connection: ConnectionState = ConnectionState.CONNECTED) =
        PrinterStatus(p2s, connection, state, nozzleCelsius = nozzle, bedCelsius = bed, observedAtEpochMs = at)

    @Test
    fun aPreheatStartedHereIsSaidOnceWhenEveryHeaterGetsThere() {
        val watch = PreheatWatch()
        watch.asked(p2s, nozzle = 220, nowEpochMs = 0)
        watch.asked(p2s, bed = 60, nowEpochMs = 1_000)
        assertFalse(watch.update(status(150.0, 40.0, 30_000)))
        // The nozzle is there, the bed isn't yet.
        assertFalse(watch.update(status(219.0, 50.0, 60_000)))
        // Within 3 degrees of both.
        assertTrue(watch.update(status(218.0, 57.5, 90_000)))
        assertFalse(watch.update(status(220.0, 60.0, 100_000)))
    }

    @Test
    fun nothingWithoutAPreheatOrAfterItIsCalledOff() {
        val watch = PreheatWatch()
        // Heating for a print (not asked here): nothing.
        assertFalse(watch.update(status(220.0, 60.0, 0)))
        // Asked, then set back to 0: forgotten.
        watch.asked(p2s, bed = 60, nowEpochMs = 0)
        watch.asked(p2s, bed = 0, nowEpochMs = 1_000)
        assertFalse(watch.update(status(25.0, 60.0, 5_000)))
        // Asked, then a print starts: forgotten, even once it's hot.
        watch.asked(p2s, nozzle = 220, nowEpochMs = 10_000)
        assertFalse(watch.update(status(150.0, 30.0, 20_000, state = PrinterState.PREPARING)))
        assertFalse(watch.update(status(220.0, 30.0, 30_000)))
        // Asked, and an hour goes by without getting there: forgotten.
        watch.asked(p2s, nozzle = 220, nowEpochMs = 100_000)
        assertFalse(watch.update(status(200.0, 30.0, 100_000 + 61 * 60_000)))
        assertFalse(watch.update(status(220.0, 30.0, 100_000 + 62 * 60_000)))
    }
}
