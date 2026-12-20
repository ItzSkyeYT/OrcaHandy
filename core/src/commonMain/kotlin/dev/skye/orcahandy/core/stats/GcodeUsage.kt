package dev.skye.orcahandy.core.stats

/**
 * #14 (the plate's G-code, read once per print on the home network): how much of each filament a
 * print has used by the end of each layer, read from its G-code the way Bambu Studio and OrcaSlicer write it:
 * the header's `; filament_density:` and `; filament_diameter:` (one per filament), `; CHANGE_LAYER` before
 * each layer, `T<n>` to change filament, and extrusion in `G0`-`G3` moves (relative after M83, absolute after
 * M82, reset by G92). A failed or cancelled print at layer N has used exactly [gramsAfter] N. Pure; streams.
 */
class GcodeUsage private constructor(
    /** Filament length per filament (by index, from 0) at the end of each layer: [layerEnds][k-1] is layer k. */
    private val layerEnds: List<DoubleArray>,
    private val densities: List<Double>,
    private val diameters: List<Double>,
    /** The header's "; total layer number:", when it has one. */
    private val declaredLayers: Int? = null,
) {
    val layers: Int get() = layerEnds.size

    /** False when the file stopped early (fewer layers than its header says): its totals would be too small. */
    val complete: Boolean get() = declaredLayers == null || layers >= declaredLayers

    /** Millimetres of each filament used by the end of [layer] (1-based; past the last, the whole print). */
    fun millimetresAfter(layer: Int): Map<Int, Double> {
        if (layerEnds.isEmpty() || layer < 1) return emptyMap()
        val totals = layerEnds[(layer - 1).coerceAtMost(layerEnds.size - 1)]
        return totals.indices.filter { totals[it] > 0 }.associateWith { totals[it] }
    }

    /** Grams of each filament used by the end of [layer]: length times the filament's cross-section and density. */
    fun gramsAfter(layer: Int): Map<Int, Double> = millimetresAfter(layer).mapValues { (filament, mm) ->
        val diameter = diameters.getOrNull(filament) ?: diameters.firstOrNull() ?: 1.75
        val density = densities.getOrNull(filament) ?: densities.firstOrNull() ?: 1.24
        val area = kotlin.math.PI * (diameter / 2) * (diameter / 2) // mm²
        mm * area / 1000.0 * density // cm³ × g/cm³
    }

    companion object {
        private const val MAX_FILAMENTS = 32

        fun read(lines: Sequence<String>): GcodeUsage {
            var densities = emptyList<Double>()
            var diameters = emptyList<Double>()
            val totals = DoubleArray(MAX_FILAMENTS)
            val ends = mutableListOf<DoubleArray>()
            var tool = -1
            var relative = false
            var lastE = 0.0
            var started = false
            var declared: Int? = null
            for (raw in lines) {
                val line = raw.trim()
                if (line.startsWith(";")) {
                    when {
                        line.startsWith("; CHANGE_LAYER") -> {
                            if (started) ends += totals.copyOf()
                            started = true
                        }
                        declared == null && line.startsWith("; total layer number:") ->
                            declared = line.substringAfter(':').trim().toIntOrNull()
                        line.startsWith("; filament_density:") -> densities = numbers(line.substringAfter(':'))
                        line.startsWith("; filament_diameter:") -> diameters = numbers(line.substringAfter(':'))
                        // The filaments the plate uses (1-based): the first is in the nozzle before any T.
                        tool < 0 && line.startsWith("; filament:") ->
                            line.substringAfter(':').split(',').firstOrNull()?.trim()?.toIntOrNull()?.let { tool = it - 1 }
                    }
                    continue
                }
                val code = line.substringBefore(';').trim()
                if (code.isEmpty()) continue
                when {
                    code == "M83" || code.startsWith("M83 ") -> relative = true
                    code == "M82" || code.startsWith("M82 ") -> relative = false
                    code[0] == 'T' -> code.substring(1).takeWhile(Char::isDigit).toIntOrNull()?.let { if (it < MAX_FILAMENTS) tool = it }
                    code.startsWith("G92") -> eValue(code)?.let { lastE = it }
                    code.startsWith("G0") || code.startsWith("G1") || code.startsWith("G2") || code.startsWith("G3") -> {
                        val e = eValue(code) ?: continue
                        val delta = if (relative) e else e - lastE
                        if (!relative) lastE = e
                        totals[tool.coerceIn(0, MAX_FILAMENTS - 1)] += delta
                    }
                }
            }
            if (started) ends += totals.copyOf()
            return GcodeUsage(ends, densities, diameters, declared)
        }

        private fun numbers(text: String) = text.split(',').mapNotNull { it.trim().toDoubleOrNull() }

        /** The E word of a move ("G1 X10 E0.42 F1200"), or null. */
        private fun eValue(code: String): Double? {
            var i = code.indexOf(' ')
            while (i >= 0 && i < code.length) {
                val start = i + 1
                if (start < code.length && code[start] == 'E') {
                    val end = code.indexOf(' ', start).let { if (it < 0) code.length else it }
                    return code.substring(start + 1, end).toDoubleOrNull()
                }
                i = code.indexOf(' ', start)
            }
            return null
        }
    }
}
