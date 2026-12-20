package dev.skye.orcahandy.core.stats

import dev.skye.orcahandy.core.lan.PrinterFile
import dev.skye.orcahandy.core.FilamentIds
import dev.skye.orcahandy.core.SlotRef
import dev.skye.orcahandy.core.lan.PlateDetails

/**
 * Exact grams for a print started elsewhere (#13): from the job's own print file on the printer, with
 * Bambu's task history as a fallback. The printer names the print (`subtask_name`), the
 * plate (`plate_idx`, or the plate in `gcode_file`) and which AMS slot each of the file's filaments went to
 * (`mapping`); the file itself is on the printer's storage, where Bambu Studio and OrcaSlicer leave it:
 * "/<name>.gcode.3mf" after a print over the network, "/cache/<name>.3mf" after one through the cloud or
 * from MakerWorld (as Home Assistant's Bambu integration found). Its plate's grams per filament, through the
 * mapping, give the grams per spool. Pure: the app fetches the list and the file's details.
 */
object ElsewherePrint {
    /** What the print on now says about its file, from the printer's report. */
    data class Hints(val subtaskName: String?, val gcodeFile: String?, val plateIndex: Int?, val mapping: List<Int>)

    /** The plate printing: `plate_idx` when given, else the N of "plate_N" in `gcode_file`, else 1. */
    fun plateOf(hints: Hints): Int =
        hints.plateIndex?.takeIf { it > 0 }
            ?: hints.gcodeFile?.let { PLATE.find(it)?.groupValues?.get(1)?.toIntOrNull() }?.takeIf { it > 0 }
            ?: 1

    /**
     * The file the print came from, the newest that matches: by `gcode_file` when it names a .3mf, else by the
     * task name as Studio saves it (".gcode.3mf" or ".3mf"; spaces and underscores alike, case ignored).
     */
    fun findFile(files: List<PrinterFile>, hints: Hints): PrinterFile? {
        val wanted = buildList {
            hints.gcodeFile?.substringAfterLast('/')?.takeIf { it.endsWith(".3mf", ignoreCase = true) }?.let { add(it) }
            hints.subtaskName?.takeIf { it.isNotBlank() }?.let { name -> add("$name.gcode.3mf"); add("$name.3mf") }
        }.map(::normal)
        if (wanted.isEmpty()) return null
        return files.sortedByDescending { it.modifiedEpochSeconds ?: 0 }.firstOrNull { normal(it.name.substringAfterLast('/')) in wanted }
    }

    /**
     * Grams per spool: each of the plate's filaments (numbered from 1) through the printer's mapping (index
     * from 0; each value packs ams id << 8 | slot, 0xFFFF unused). Empty when nothing maps.
     */
    fun gramsPerSlot(plate: PlateDetails, mapping: List<Int>): Map<SlotRef, Double> {
        val perSlot = LinkedHashMap<SlotRef, Double>()
        for (filament in plate.filaments) {
            val grams = filament.usedGrams?.takeIf { it > 0 } ?: continue
            val ref = mapping.getOrNull(filament.id - 1)?.let(::slotOf) ?: continue
            perSlot[ref] = (perSlot[ref] ?: 0.0) + grams
        }
        return perSlot
    }

    /** The AMS slot a `mapping` value names (ams id << 8 | slot; 0xFFFF unused; 254/255 the external spools). */
    fun slotOf(value: Int): SlotRef? {
        if (value !in 0 until UNUSED) return null
        val ams = (value shr 8) and 0xFF
        return if (FilamentIds.isExternal(ams)) SlotRef(ams, 0) else SlotRef(ams, value and 0xFF)
    }

    /**
     * #14: the grams per spool of a print's G-code ([usage], filaments numbered from 0) by the end of [layer],
     * through the printer's [mapping].
     */
    fun gramsPerSlot(usage: GcodeUsage, layer: Int, mapping: List<Int>): Map<SlotRef, Double> {
        val perSlot = LinkedHashMap<SlotRef, Double>()
        usage.gramsAfter(layer).forEach { (filament, grams) ->
            val ref = mapping.getOrNull(filament)?.let(::slotOf) ?: return@forEach
            perSlot[ref] = (perSlot[ref] ?: 0.0) + grams
        }
        return perSlot
    }

    /**
     * Older firmware sends no `mapping`, only `ams_mapping` once as a print starts: flat slot numbers (unit * 4 +
     * tray for the four AMS units, 16 to 23 for the AMS HT units 128 to 135, 254 and 255 the external spools,
     * -1 unused; Home Assistant's Bambu integration saw the same). Turned into `mapping`'s form.
     */
    fun fromFlatSlots(flat: List<Int>): List<Int> = flat.map { index ->
        when (index) {
            in 0..15 -> ((index / 4) shl 8) or (index % 4)
            in 16..23 -> ((128 + index - 16) shl 8)
            // The AMS HT's own id, as OrcaHandy's [dev.skye.orcahandy.core.PrintMapping.trayNumber] writes it.
            in 128..135 -> (index shl 8)
            FilamentIds.EXTERNAL_MAIN, FilamentIds.EXTERNAL_DEPUTY -> index shl 8
            else -> UNUSED
        }
    }

    private fun normal(name: String): String = name.lowercase().replace('_', ' ').replace(Regex("\\s+"), " ").trim()

    private val PLATE = Regex("plate_(\\d+)", RegexOption.IGNORE_CASE)
    private const val UNUSED = 0xFFFF
}
