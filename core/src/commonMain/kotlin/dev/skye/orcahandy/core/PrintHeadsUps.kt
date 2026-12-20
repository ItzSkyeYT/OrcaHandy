package dev.skye.orcahandy.core

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized


/**
 * Issue #21: the smaller moments of a print, each one the user can switch off. [PrintMilestone] keeps the
 * two that always count (finished, failed).
 */
enum class PrintHeadsUp(val key: String, val title: String, val summary: String) {
    PAUSED("paused", "Paused", "With sound"),
    FIRST_LAYER("first_layer", "First layer done", "Check it stuck"),
    ALMOST_DONE("almost_done", "Almost done", "A few minutes before the end"),
    BED_COOLED("bed_cooled", "Bed cooled", "Plate cool enough to take off"),
    /** Not a moment of a print either: a preheat the owner started from OrcaHandy reaching its targets (PreheatWatch). */
    HEATING_DONE("heating_done", "Heating done", "When a set temperature is reached"),
    /** Not a moment of one print either: OrcaHandy's estimate of a loaded spool going under the line (LowSpoolWatch). */
    LOW_SPOOL("low_spool", "Spool running low", "Once per spool, under your line"),

    /** Not a moment of one print: Monday morning's summary of the week (see weeklySummary). */
    WEEKLY("weekly", "Weekly summary", "Monday morning: last week's prints, hours and filament"),
    ;

    companion object {
        fun fromKey(key: String): PrintHeadsUp? = entries.firstOrNull { it.key == key }

        /** All on until the user says otherwise. */
        val DEFAULTS: Set<PrintHeadsUp> = entries.toSet()

        /** Minutes before the end that [ALMOST_DONE] can be set to. */
        val ALMOST_DONE_CHOICES = listOf(2, 5, 10, 15)
        const val ALMOST_DONE_DEFAULT_MINUTES = 5

        /** Below this the plate is cool enough to flex the part off (PLA lets go around here). */
        const val BED_COOL_CELSIUS = 35.0

    }
}

/** Issue #20: what one printer may notify about. */
enum class PrinterAlertMode(val key: String, val title: String, val summary: String) {
    ALL("all", "Everything", "All the alerts you chose"),
    ESSENTIAL("essential", "Finished, failed and problems", "No smaller alerts"),
    NONE("none", "Nothing", "Progress still shows"),
    ;

    companion object {
        fun fromKey(key: String?): PrinterAlertMode = entries.firstOrNull { it.key == key } ?: ALL
    }
}

/**
 * Quiet hours (issue #21): from [startHour] to [endHour] (local time, may cross midnight), news that can
 * wait arrives without sound. Failures, pauses and printer problems still ring.
 */
data class QuietHours(val startHour: Int, val endHour: Int) {
    init {
        require(startHour in 0..23 && endHour in 0..23 && startHour != endHour) { "quiet hours need two different hours" }
    }

    fun contains(hour: Int): Boolean =
        if (startHour < endHour) hour in startHour until endHour else hour >= startHour || hour < endHour

    /** "22:00 to 07:00". */
    val words: String get() = "${startHour.zeroPadded(2)}:00 to ${endHour.zeroPadded(2)}:00"

    /** As stored: "22-7". */
    val key: String get() = "$startHour-$endHour"

    companion object {
        val CHOICES = listOf(QuietHours(21, 7), QuietHours(22, 7), QuietHours(23, 8), QuietHours(0, 8))

        fun fromKey(key: String?): QuietHours? {
            val parts = key?.split('-')?.mapNotNull { it.toIntOrNull() } ?: return null
            if (parts.size != 2) return null
            return runCatching { QuietHours(parts[0], parts[1]) }.getOrNull()
        }

        /** Whether a heads-up rings in quiet hours: only the ones that may need someone now. */
        fun rings(kind: PrintHeadsUp): Boolean = kind == PrintHeadsUp.PAUSED
    }
}

private fun running(state: PrinterState) = state == PrinterState.PREPARING || state == PrinterState.PRINTING

private fun sameJob(a: PrinterStatus, b: PrinterStatus) = a.jobName == b.jobName

/**
 * The heads-ups reached between two consecutive statuses of the same printer. Like [printMilestone], only
 * a change seen happening counts: opening the app halfway through a print, or after it paused, says
 * nothing. [BED_COOLED][PrintHeadsUp.BED_COOLED] needs memory of the finish, so it's [BedCoolWatch]'s.
 */
fun printHeadsUps(previous: PrinterStatus?, next: PrinterStatus, almostDoneMinutes: Int = PrintHeadsUp.ALMOST_DONE_DEFAULT_MINUTES): Set<PrintHeadsUp> {
    if (previous == null || previous.printerId != next.printerId) return emptySet()
    val found = mutableSetOf<PrintHeadsUp>()
    if (running(previous.state) && next.state == PrinterState.PAUSED) found += PrintHeadsUp.PAUSED
    if (next.state == PrinterState.PRINTING && sameJob(previous, next)) {
        // On the first layer (or not started, 0) and then past it, even when a report skipped layer 1.
        if (previous.layer != null && previous.layer <= 1 && (next.layer ?: 0) >= 2) found += PrintHeadsUp.FIRST_LAYER
        val limit = almostDoneMinutes * 60L
        val before = previous.remainingSeconds
        val now = next.remainingSeconds
        if (previous.state == PrinterState.PRINTING && before != null && now != null && before > limit && now in 1..limit) {
            found += PrintHeadsUp.ALMOST_DONE
        }
        // A spool running low is no longer judged here (the AMS's 10 %): OrcaHandy's own estimate of every
        // loaded spool, against the owner's line in grams, says it once per spool (SpoolStore, LowSpoolWatch).
    }
    return found
}

/**
 * Which heads-ups each printer's print has had, so a bouncing estimate or a speed change can't say
 * "almost done" twice. A pause is news every time; a low spool once per slot (a fresh spool can run low
 * too). A new job name, or [newPrint], starts the list again.
 */
class HeadsUpMemory {
    private val told = mutableMapOf<PrinterId, Pair<String?, MutableSet<String>>>()

    /** [found] without the ones this print already had, remembering the rest as told. */
    fun firstTimes(status: PrinterStatus, found: Set<PrintHeadsUp>): Set<PrintHeadsUp> {
        val job = status.jobName
        val list = told[status.printerId]?.takeIf { it.first == job }?.second
            ?: mutableSetOf<String>().also { told[status.printerId] = job to it }
        val slot = status.filament?.loaded?.let { "${it.amsId}:${it.slotId}" }
        return found.filterTo(mutableSetOf()) { kind ->
            val key = if (kind == PrintHeadsUp.LOW_SPOOL) "${kind.key}:$slot" else kind.key
            kind == PrintHeadsUp.PAUSED || list.add(key)
        }
    }

    /** The printer started a print (even one of the same name): everything may be said again. */
    fun newPrint(printerId: PrinterId) {
        told -= printerId
    }
}

/**
 * Watches the bed after a finish: armed by a finished print, fires once when a bed seen hot has gone under
 * [PrintHeadsUp.BED_COOL_CELSIUS], and forgets the printer if a new print starts first. A bed already cool
 * at the finish (an unheated plate) says nothing: there was no wait.
 */
class BedCoolWatch {
    private class Armed(val atEpochMs: Long, var hotSeen: Boolean)

    /** Armed printers: when, and whether their bed has been seen above the line since. */
    private val armed = mutableMapOf<PrinterId, Armed>()

    /**
     * True when [status] is the moment to say the bed has cooled. Only a connected printer's reports count,
     * and a lost connection or two hours without the moment forgets it: a printer switched off and on
     * again an hour later has a cold bed, but nobody waited for it.
     */
    fun update(milestone: PrintMilestone?, status: PrinterStatus): Boolean {
        if (milestone == PrintMilestone.FINISHED) {
            armed[status.printerId] = Armed(status.observedAtEpochMs, hotSeen = false)
        }
        val watch = armed[status.printerId] ?: return false
        if (running(status.state) || status.state == PrinterState.PAUSED || status.connection != ConnectionState.CONNECTED ||
            status.observedAtEpochMs - watch.atEpochMs > WATCH_MS
        ) {
            armed -= status.printerId
            return false
        }
        val hotSeen = watch.hotSeen
        val bed = status.bedCelsius ?: return false
        if (bed > PrintHeadsUp.BED_COOL_CELSIUS) {
            watch.hotSeen = true
            return false
        }
        armed -= status.printerId
        return hotSeen
    }

    fun forget(printerId: PrinterId) {
        armed -= printerId
    }

    private companion object {
        const val WATCH_MS = 2 * 3600 * 1000L
    }
}

/**
 * "Heating done", only after a preheat started from OrcaHandy. The owner sets the nozzle or the
 * bed from OrcaHandy while the printer isn't printing: once every heater set is within [TOLERANCE] of its
 * target, [update] says so, once. A print starting, a heater set to 0 (off), a lost connection or an hour
 * without getting there forgets it.
 */
class PreheatWatch {
    private class Wanted(var nozzle: Int?, var bed: Int?, val atEpochMs: Long)

    private val wanted = mutableMapOf<PrinterId, Wanted>()
    private val lock = SynchronizedObject()

    /** The owner set [nozzle] or [bed] (one of them; 0 is off) on [printerId] from OrcaHandy. */
    fun asked(printerId: PrinterId, nozzle: Int? = null, bed: Int? = null, nowEpochMs: Long) {
        synchronized(lock) { askedLocked(printerId, nozzle, bed, nowEpochMs) }
    }

    /** True when [status] shows the preheat done (once). */
    fun update(status: PrinterStatus): Boolean = synchronized(lock) { updateLocked(status) }

    private fun askedLocked(printerId: PrinterId, nozzle: Int?, bed: Int?, nowEpochMs: Long) {
        val watch = wanted[printerId] ?: Wanted(null, null, nowEpochMs).also { wanted[printerId] = it }
        nozzle?.let { watch.nozzle = it.takeIf { c -> c > 0 } }
        bed?.let { watch.bed = it.takeIf { c -> c > 0 } }
        if (watch.nozzle == null && watch.bed == null) wanted -= printerId
    }

    private fun updateLocked(status: PrinterStatus): Boolean {
        val watch = wanted[status.printerId] ?: return false
        if (status.state == PrinterState.PREPARING || status.state == PrinterState.PRINTING || status.state == PrinterState.PAUSED ||
            status.connection != ConnectionState.CONNECTED || status.observedAtEpochMs - watch.atEpochMs > WATCH_MS
        ) {
            wanted -= status.printerId
            return false
        }
        fun reached(target: Int?, now: Double?) = target == null || (now != null && now >= target - TOLERANCE)
        if (!reached(watch.nozzle, status.nozzleCelsius) || !reached(watch.bed, status.bedCelsius)) return false
        wanted -= status.printerId
        return true
    }

    companion object {
        const val TOLERANCE = 3
        const val WATCH_MS = 60 * 60_000L
    }
}

