package dev.skye.orcahandy.core

import kotlin.math.cbrt
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Which spool prints each of a file's filaments, as Bambu Studio sends it for a file on the printer
 * (SelectMachineDialog::get_ams_mapping_result, FROM_SDCARD_VIEW): one entry per project filament, in
 * order, in two forms. `ams_mapping`: the global tray number (AMS unit x 4 + slot, an AMS HT unit's own
 * number, 255/254 for the external spools) or -1 for a filament the plate doesn't use; `ams_mapping2`:
 * `{"ams_id":…,"slot_id":…}`, 255/255 for unused.
 */
data class PrintMapping(
    /** How many filaments the project has (the arrays' length). */
    val projectFilaments: Int,
    /** Project filament number (from 1) to the spool chosen for it. */
    val picks: Map<Int, SlotRef>,
) {
    /** From the AMS at all: false when every pick is an external spool (then the AMS isn't used). */
    val usesAms: Boolean get() = picks.values.any { !it.isExternal }

    /**
     * [fromPhone]: a file sent from the phone through Bambu Cloud (Studio's "from_normal", a file on the computer). Studio
     * writes an external spool as -1 there (SelectMachine: VIRTUAL_TRAY_MAIN/DEPUTY -> -1; `ams_mapping2` keeps
     * 255/254), and 255/254 for a file already on the printer.
     */
    fun amsMapping(fromPhone: Boolean = false): String = (1..projectFilaments).joinToString(",", "[", "]") { id ->
        picks[id]?.let { slot -> if (fromPhone && slot.isExternal) -1 else trayNumber(slot) }?.toString() ?: "-1"
    }

    /**
     * The slot each project filament prints from, as Bambu's flat tray numbers (-1 for none): the form of
     * `ams_mapping`, which [dev.skye.orcahandy.core.stats.ElsewherePrint.fromFlatSlots] reads.
     */
    fun flatSlots(): List<Int> = (1..projectFilaments).map { id -> picks[id]?.let(::trayNumber) ?: -1 }

    fun amsMapping2(): String = (1..projectFilaments).joinToString(",", "[", "]") { id ->
        val slot = picks[id]
        if (slot == null) """{"ams_id":255,"slot_id":255}""" else """{"ams_id":${slot.amsId},"slot_id":${slot.slotId}}"""
    }

    companion object {
        /** Bambu's global tray number for [slot]. */
        fun trayNumber(slot: SlotRef): Int = when {
            slot.amsId in FilamentIds.AMS_UNITS -> slot.amsId * 4 + slot.slotId
            else -> slot.amsId // an AMS HT unit (one slot) or an external spool
        }

        /**
         * The best spool for each filament [needed], as Bambu Studio pre-fills it (DevMapping.cpp, ams_mapping_distance):
         * only a spool of the same material, the closest colour first (CIE76 distance in Lab; a different transparency
         * counts as very far), the same filament id breaking a tie. Each round takes the closest pair of a filament without
         * a spool and a spool not given yet; a spool already given is shared only by the exact same colour, or when no
         * spool of the material is left free (two PETG colours and one PETG spool: both on it). A filament with no spool
         * of its material gets none (the user picks). Before 17 Dec this took the first free spool of the type when no
         * colour matched exactly, so a red in a file could go to the black spool beside the red one.
         */
        fun suggest(needed: List<NeededFilament>, spools: List<FilamentSlot>): Map<Int, SlotRef> {
            val trays = spools.filter { it.present != false && !it.type.isNullOrBlank() }
            fun distance(f: NeededFilament, t: FilamentSlot): Double? {
                if (!t.type.equals(f.type, ignoreCase = true)) return null
                val a = Rgba.parse(f.color); val b = Rgba.parse(t.color)
                if (a == null || b == null) return UNKNOWN_COLOUR
                if (a.alpha != b.alpha) return OTHER_ALPHA
                return a.distanceTo(b)
            }
            val picks = LinkedHashMap<Int, SlotRef>()
            val given = HashSet<SlotRef>()
            repeat(needed.size) {
                var best: Triple<NeededFilament, FilamentSlot, Double>? = null
                for (f in needed) {
                    if (f.id in picks) continue
                    for (t in trays) {
                        val d = distance(f, t) ?: continue
                        if (t.slot in given && d >= SAME) continue
                        val b = best
                        val better = b == null || d < b.third ||
                            (d == b.third && f.filamentId != null && f.filamentId == t.filamentId && b.first.filamentId != b.second.filamentId)
                        if (better) best = Triple(f, t, d)
                    }
                }
                if (best == null) {
                    // No spool of the material left free: the first filament still without one takes its closest, given or not.
                    for (f in needed) {
                        if (f.id in picks) continue
                        val closest = trays.mapNotNull { t -> distance(f, t)?.let { t to it } }.minByOrNull { it.second } ?: continue
                        best = Triple(f, closest.first, closest.second)
                        break
                    }
                }
                val b = best ?: return picks
                picks[b.first.id] = b.second.slot
                given += b.second.slot
            }
            return picks
        }

        /** Below this two colours are the same (Studio's 0.0001). */
        private const val SAME = 0.0001
        /** A colour the file or the spool doesn't give: matched by material alone, after any known colour. */
        private const val UNKNOWN_COLOUR = 1000.0
        /** A different transparency (Studio: 999999): a last resort among spools of the material. */
        private const val OTHER_ALPHA = 999999.0

        /**
         * [suggest] for the filaments of [needed] that have no spool in [picks] yet, from the spools not picked already: for
         * spools reported after the file was read (the printer's first report can come late), never touching a pick made.
         */
        fun suggestMissing(needed: List<NeededFilament>, picks: Map<Int, SlotRef>, spools: List<FilamentSlot>): Map<Int, SlotRef> {
            val taken = picks.values.toSet()
            return suggest(needed.filter { it.id !in picks }, spools.filter { it.slot !in taken })
        }

        /** True when [spool] holds a different material than [filament] asks for (the "double warn"). */
        fun mismatched(filament: NeededFilament, spool: FilamentSlot?): Boolean =
            spool == null || spool.type.isNullOrBlank() || !spool.type.equals(filament.type, ignoreCase = true)

        /**
         * The picked spools holding less than the plate takes from them (#16, "a print that won't fit the
         * spool"): the file's grams per filament, added up when filaments share a spool, against
         * OrcaHandy's own estimate of what is left ([gramsLeft]; null when it has none, which never warns).
         */
        /**
         * What the plate takes from each picked spool, by the file's own grams (#13, exact usage from the
         * print file): filaments sharing a spool add up; a filament without grams adds nothing.
         */
        fun gramsPerSpool(needed: List<NeededFilament>, picks: Map<Int, SlotRef>): Map<SlotRef, Double> =
            needed.mapNotNull { f -> val spool = picks[f.id]; val grams = f.grams; if (spool == null || grams == null) null else spool to grams }
                .groupBy({ it.first }, { it.second })
                .mapValues { (_, grams) -> grams.sum() }

        fun shortfalls(needed: List<NeededFilament>, picks: Map<Int, SlotRef>, gramsLeft: (SlotRef) -> Int?): List<Shortfall> =
            needed.mapNotNull { f -> picks[f.id]?.let { it to f } }
                .groupBy({ it.first }, { it.second })
                .mapNotNull { (spool, filaments) ->
                    val need = filaments.mapNotNull { it.grams }.takeIf { it.isNotEmpty() }?.sum() ?: return@mapNotNull null
                    val have = gramsLeft(spool) ?: return@mapNotNull null
                    if (have < need) Shortfall(spool, need, have) else null
                }
    }
}

/** A spool with less left ([haveGrams], OrcaHandy's estimate) than the plate takes from it ([needGrams]). */
data class Shortfall(val spool: SlotRef, val needGrams: Double, val haveGrams: Int)

/** A filament a plate needs, for picking its spool. */
data class NeededFilament(val id: Int, val type: String, val color: String?, val filamentId: String?, val grams: Double?)

/** A colour as Bambu writes it ("#RRGGBB" or "RRGGBBAA"), for how close two are (Studio's calc_color_distance). */
internal data class Rgba(val r: Int, val g: Int, val b: Int, val alpha: Int) {
    /**
     * CIE76: the straight distance in Lab (sRGB, D65), as Studio's ColorSpaceConvert (RGB2XYZ, XYZ2Lab, DeltaE76). Studio
     * hands that code 0 to 255 values where it expects 0 to 1, which stretches its scale; the order of closeness for
     * the colours spools come in is the same, so this uses the conversion as meant.
     */
    fun distanceTo(o: Rgba): Double {
        val x = lab(); val y = o.lab()
        val dl = x[0] - y[0]; val da = x[1] - y[1]; val db = x[2] - y[2]
        return sqrt(dl * dl + da * da + db * db)
    }

    private fun lab(): DoubleArray {
        fun pivot(c: Int): Double { val n = c / 255.0; return (if (n > 0.04045) ((n + 0.055) / 1.055).pow(2.4) else n / 12.92) * 100.0 }
        val rr = pivot(r); val gg = pivot(g); val bb = pivot(b)
        val x = 0.412453 * rr + 0.357580 * gg + 0.180423 * bb
        val y = 0.212671 * rr + 0.715160 * gg + 0.072169 * bb
        val z = 0.019334 * rr + 0.119193 * gg + 0.950227 * bb
        fun f(n: Double) = if (n > 0.008856) cbrt(n) else 7.787 * n + 16.0 / 116.0
        val fx = f(x / 95.047); val fy = f(y / 100.0); val fz = f(z / 108.883)
        return doubleArrayOf(116.0 * fy - 16.0, 500.0 * (fx - fy), 200.0 * (fy - fz))
    }

    companion object {
        fun parse(text: String?): Rgba? {
            val hex = text?.trim()?.removePrefix("#") ?: return null
            if (hex.length != 6 && hex.length != 8) return null
            val v = hex.chunked(2).map { it.toIntOrNull(16) ?: return null }
            return Rgba(v[0], v[1], v[2], v.getOrElse(3) { 255 })
        }
    }
}
