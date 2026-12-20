package dev.skye.orcahandy.core.stats

import kotlin.math.roundToLong

/**
 * "Your spools" (#12: a main-screen tab; the spools seen in an AMS plus ones added by hand; at 0 g
 * a spool moves to "Used up" and stays a month). Built from the ledger: what is loaded now, what was seen and
 * taken out (the shelf), and what is used up. Pure.
 */
object SpoolList {
    enum class Place { LOADED, SHELF, USED_UP }

    data class Row(
        val key: String,
        val place: Place,
        /** "PLA Basic", else the type, else "Filament". */
        val name: String,
        val type: String?,
        /** RRGGBBAA, or null. */
        val color: String?,
        val grams: Int?,
        val netGrams: Int,
        /** Where it is, or was last: the printer's id and the slot ("A2"). */
        val printerId: String?,
        val slot: String?,
        val seenAtMs: Long?,
        /** A Bambu spool known by its tag (otherwise by its slot, type and colour). */
        val tagged: Boolean,
        /** In a printer now (a used-up spool can still be). */
        val loaded: Boolean = place == Place.LOADED,
        /** Added by hand: its brand, when the owner said. */
        val byHand: Boolean = false,
        val brand: String? = null,
        /** Its NFC sticker's id, if it has one. */
        val stickerId: String? = null,
        /** What the AMS itself says is left, in percent (a Bambu roll), shown beside the count when they differ. */
        val amsPercent: Int? = null,
    ) {
        val percent: Int? get() = grams?.let { (it * 100 / netGrams.coerceAtLeast(1)).coerceIn(0, 100) }
    }

    /** Below this a spool is used up (a few grams stay on the hub). */
    const val USED_UP_GRAMS = 5
    const val USED_UP_KEEP_MS = 30L * 24 * 60 * 60 * 1000

    fun build(spools: Collection<SpoolLedger.Spool>, loadedKeys: Set<String>, nowMs: Long): List<Row> =
        spools.mapNotNull { spool ->
            val seen = spool.seen
            val added = spool.added
            val grams = spool.grams?.let { it.roundToLong().toInt().coerceAtLeast(0) }
            val place = when {
                grams != null && grams < USED_UP_GRAMS -> Place.USED_UP
                spool.key in loadedKeys -> Place.LOADED
                else -> Place.SHELF
            }
            // Used up a month ago (by when it was last seen, or added): gone from the list.
            val lastAt = seen?.atMs ?: added?.atMs
            if (place == Place.USED_UP && lastAt != null && nowMs - lastAt > USED_UP_KEEP_MS) return@mapNotNull null
            // Never seen with what it holds (before 11 Dec), not added by hand and not loaded now: nothing to show.
            if (seen == null && added == null && place != Place.LOADED) return@mapNotNull null
            Row(
                key = spool.key,
                place = place,
                // What the owner called it wins over the AMS preset's name (a hand-added spool later loaded).
                name = added?.name ?: seen?.name ?: seen?.type ?: listOfNotNull(added?.brand, added?.type).joinToString(" ").ifEmpty { "Filament" },
                type = seen?.type ?: added?.type,
                color = seen?.color ?: added?.color,
                grams = grams,
                netGrams = spool.netGrams,
                printerId = seen?.printerId,
                slot = seen?.slot,
                seenAtMs = lastAt,
                tagged = spool.key.startsWith("tag:"),
                loaded = spool.key in loadedKeys,
                byHand = added != null && seen == null,
                brand = added?.brand,
                stickerId = spool.stickerId,
                amsPercent = spool.amsPercent?.toInt(),
            )
        }.sortedWith(
            compareBy<Row> { it.place.ordinal }
                .thenBy { if (it.place == Place.LOADED) "${it.printerId}|${it.slot}" else "" }
                .thenByDescending { if (it.place == Place.LOADED) 0L else it.seenAtMs ?: 0L },
        )
}
