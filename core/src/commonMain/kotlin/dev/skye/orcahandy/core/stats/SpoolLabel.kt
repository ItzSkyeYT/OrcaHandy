package dev.skye.orcahandy.core.stats

/**
 * What a spool's label says, from the text the phone's camera read on it (#12: label scan with
 * text recognition): the brand (one of [SpoolBrands]' names), the material and the net weight. Best effort:
 * whatever isn't found stays for the owner to pick. Pure.
 */
object SpoolLabel {
    data class Guess(val brand: String?, val material: String?, val netGrams: Int?) {
        val empty: Boolean get() = brand == null && material == null && netGrams == null
    }

    /** Longest first, so "PLA-CF" wins over "PLA" and "PETG" over "PET". */
    private val MATERIALS = listOf(
        "PETG-CF", "PLA-CF", "PA6-CF", "PA-CF", "PAHT-CF", "PET-CF", "ABS-GF", "ASA-CF",
        "PETG", "PCTG", "PLA", "ABS", "ASA", "TPU", "TPE", "PVA", "PVB", "HIPS", "PA12", "PA6", "PA", "PC", "PP", "PET",
    )

    // A weight: "1kg", "1 KG", "1.0 kg", "750g", "0,75 kg"; net weights only between 100 g and 5 kg.
    private val WEIGHT = Regex("""(\d+(?:[.,]\d+)?)\s*(kg|g)\b""", RegexOption.IGNORE_CASE)

    // Text recognition often reads the 1 of "1KG" as I or l (on its own, not ending a word).
    private val ONE_AS_LETTER = Regex("""(?<![A-Za-z0-9])[Il](?=\s*[kK][gG]\b)""")

    // Just before a weight: the net one ("Net weight", "N.W.", "NW"), or one that isn't (the spool's weight, empty, gross, tare).
    private val NET = Regex("""(^|[^A-Z])(NET|N\.?\s?W)([^A-Z]|$)""")
    private val NOT_NET = Regex("""SPOOL\s*WEIGHT|GROSS|EMPTY|TARE|(^|[^A-Z])G\.?\s?W([^A-Z]|$)""")

    fun read(text: String): Guess {
        val flat = text.replace('\n', ' ')
        val upper = flat.uppercase()
        val brand = SpoolBrands.names
            .filter { name ->
                // "Bambu Lab" read as "BambuLab" or "BAMBU-LAB" too.
                val words = name.uppercase().split(' ').joinToString("[\\s-]?") { Regex.escape(it) }
                Regex("(^|[^A-Z0-9])$words($|[^A-Z0-9])").containsMatchIn(upper)
            }
            .maxByOrNull { it.length }
        val material = MATERIALS.firstOrNull { m ->
            // "PLA+" and "PLA Basic" are PLA; a hyphen or a space may be written either way ("PLA CF").
            val pattern = m.split('-').joinToString("[-\\s]?") { Regex.escape(it) }
            Regex("(^|[^A-Z0-9])$pattern($|[^A-Z0-9])").containsMatchIn(upper)
        }
        return Guess(brand, material, netGrams(flat.replace(ONE_AS_LETTER, "1")))
    }

    /** The net weight: the one said to be net, else the first not said to be the spool's or the gross one. */
    private fun netGrams(text: String): Int? {
        class Weight(val grams: Int, val net: Boolean, val notNet: Boolean)
        var previousEnd = 0
        val weights = WEIGHT.findAll(text).mapNotNull { match ->
            // What's written just before it, back to the weight before (so "Gross 1.25kg N.W. 1kg" splits right).
            val before = text.substring(maxOf(previousEnd, match.range.first - 20), match.range.first).uppercase()
            previousEnd = match.range.last + 1
            val number = match.groupValues[1].replace(',', '.').toDoubleOrNull() ?: return@mapNotNull null
            val g = if (match.groupValues[2].equals("kg", ignoreCase = true)) number * 1000 else number
            g.toInt().takeIf { it in 100..5000 }?.let { Weight(it, NET.containsMatchIn(before), NOT_NET.containsMatchIn(before)) }
        }.toList()
        return (weights.firstOrNull { it.net } ?: weights.firstOrNull { !it.notNet })?.grams
    }
}
