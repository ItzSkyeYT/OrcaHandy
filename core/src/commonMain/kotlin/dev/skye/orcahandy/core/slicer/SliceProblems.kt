package dev.skye.orcahandy.core.slicer

import dev.skye.orcahandy.core.exactPlain

/**
 * The engine's refusals about where things stand on the plate, in plain words. The engine says them as OrcaSlicer's
 * Print::validate does (src/libslic3r/Print.cpp: sequential_print_clearance_valid, layered_print_cleareance_valid), one
 * line per object: "Cube is too close to others, and collisions may be caused." and so on.
 */
object SliceProblems {
    /** The print head's room on the printer (the machine preset's extruder_clearance_radius, _height_to_rod, _height_to_lid). */
    data class Clearance(val radius: Float, val heightToRod: Float, val heightToLid: Float)

    private val TOO_CLOSE = Regex("""^(.+) is too close to others, and collisions may be caused\.$""")
    private val TOO_TALL = Regex("""^(.+) is too tall, and collisions will be caused\.$""")
    private val NEAR_EXCLUDED = Regex("""^(.+) is too close to exclusion area\. There may be collisions when printing\.$""")

    /**
     * [error] said simply, or null when it isn't one of these. [byObject]: the plate prints one object at a time.
     * [clearance]: the printer's numbers, said when known.
     */
    fun plain(error: String, byObject: Boolean, clearance: Clearance? = null): String? {
        val lines = error.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.isEmpty()) return null
        val close = lines.mapNotNull { TOO_CLOSE.find(it)?.groupValues?.get(1) }.distinct()
        val tall = lines.mapNotNull { TOO_TALL.find(it)?.groupValues?.get(1) }.distinct()
        val excluded = lines.mapNotNull { NEAR_EXCLUDED.find(it)?.groupValues?.get(1) }.distinct()
        val said = ArrayList<String>()
        // Short: what's wrong, then the fix.
        if (close.isNotEmpty()) {
            said += if (byObject) {
                val room = clearance?.let { " (${mm(it.radius)})" }.orEmpty()
                "${names(close)}: too close for one at a time$room. Tap Arrange."
            } else {
                "${names(close)}: too close to another object. Tap Arrange."
            }
        }
        if (tall.isNotEmpty()) {
            val rod = clearance?.let { " (over ${mm(it.heightToRod)})" }.orEmpty()
            said += "${names(tall)}: too tall for one at a time$rod. Tap Arrange, or print by layer."
        }
        if (excluded.isNotEmpty()) {
            said += "${names(excluded)}: in a no-print area. Move ${them(excluded)}."
        }
        if (lines.any { it.startsWith("Prime tower is partially outside the printable area") }) {
            said += "Purge tower is off the plate. Move it in."
        }
        if (lines.any { it.startsWith("Prime tower is too close to an exclusion area") }) {
            said += "Purge tower is in a no-print area. Move it."
        }
        return said.takeIf { it.isNotEmpty() }?.joinToString("\n")
    }

    private val PATHS_CROSS = Regex("""^Found gcode path conflicts between object (.+) and (.+)$""")

    /**
     * One of the engine's warnings said simply, or null when it isn't one of these: OrcaSlicer slices on with them, and
     * warns (Print.cpp's "Prime tower is too close to others…" before slicing, and Print::get_conflict_string's "Found
     * gcode path conflicts…" after, which Orca's plater shows as a serious warning).
     */
    fun warning(text: String): String? {
        val line = text.trim()
        if (line.startsWith("Prime tower is too close to others")) {
            return "Purge tower is touching an object. Move it."
        }
        PATHS_CROSS.find(line)?.let { m ->
            val (a, b) = m.destructured
            return if (a == "WipeTower" || b == "WipeTower") {
                "Purge tower overlaps ${if (a == "WipeTower") b else a}. Move it."
            } else "$a and $b overlap. Tap Arrange."
        }
        TOO_CLOSE.find(line)?.let { return "${it.groupValues[1]}: too close to another object. Tap Arrange." }
        return null
    }

    private fun names(list: List<String>): String = when (list.size) {
        1 -> list[0]
        2 -> "${list[0]} and ${list[1]}"
        else -> list.dropLast(1).joinToString(", ") + " and " + list.last()
    }

    private fun them(list: List<String>) = if (list.size == 1) "it" else "them"

    private fun mm(v: Float): String = v.toDouble().exactPlain(1).removeSuffix(".0") + " mm"
}
