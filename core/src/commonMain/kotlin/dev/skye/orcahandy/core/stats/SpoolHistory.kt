package dev.skye.orcahandy.core.stats

import dev.skye.orcahandy.core.SlotRef

/**
 * What the spool in one slot has given since it went in, by the slicer's own figures
 * in Bambu's print history: walking back from the newest print, every print on that printer that took from that
 * slot counts, until one took a different filament from it (the spool before). Pure.
 */
object SpoolHistory {
    /**
     * [grams]: the slicer's figures added up ([prints] prints; a failed or cancelled print counts [FAILED_SHARE] of
     * its figure, as the history doesn't say how far it got). [complete]: the walk found where this spool started
     * (a different filament before it); false when the history ran out, or when the next print would have taken the
     * spool past its net weight (an earlier spool of the same filament).
     */
    data class Used(val grams: Double, val prints: Int, val complete: Boolean)

    /** Bambu writes "#1A1A1AFF", the AMS "1A1A1AFF": compared on the colour itself. */
    fun sameColor(a: String?, b: String?): Boolean {
        fun norm(c: String?) = c?.trim()?.removePrefix("#")?.uppercase()?.take(6)?.takeIf { it.length == 6 }
        val x = norm(a)
        val y = norm(b)
        return x == null || y == null || x == y
    }

    /**
     * [records]: Bambu's history, newest first. [printerId], [slot], [type], [color]: the spool as the AMS reports
     * it now. Running prints are left out (the ledger follows those as they go).
     */
    fun usedSince(records: List<PrintRecord>, printerId: String, slot: SlotRef, type: String?, color: String?, netGrams: Int): Used {
        var grams = 0.0
        var prints = 0
        for (record in records.sortedByDescending { it.startedAtEpochMs }) {
            if (record.printerId != printerId || record.endedAtEpochMs == null) continue
            val uses = record.filaments.filter { use -> use.tray?.let(SpoolLedger::slotOfTray) == slot }
            if (uses.isEmpty()) continue
            val other = uses.any { use -> (type != null && !use.type.equals(type, ignoreCase = true)) || !sameColor(use.color, color) }
            if (other) return Used(grams, prints, complete = true)
            val share = if (record.result == PrintResult.FAILED) FAILED_SHARE else 1.0
            val took = uses.sumOf { it.grams ?: 0.0 } * share
            if (grams + took > netGrams) return Used(grams, prints, complete = false)
            grams += took
            prints++
        }
        return Used(grams, prints, complete = false)
    }

    /** A failed or cancelled print: half its slicer figure (the history doesn't say at which layer it stopped). */
    const val FAILED_SHARE = 0.5
}
