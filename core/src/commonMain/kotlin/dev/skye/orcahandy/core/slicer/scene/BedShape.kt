package dev.skye.orcahandy.core.slicer.scene

enum class Placement { INSIDE, PARTLY_OUTSIDE, OUTSIDE }

/**
 * The printer's bed: Orca's `printable_area` polygon (P2S: 0..256 × 0..256), its excluded areas
 * (`bed_exclude_area`, each a polygon) and `printable_height`.
 */
data class BedShape(val outline: List<Vec2>, val excluded: List<List<Vec2>> = emptyList(), val maxHeight: Float) {
    /** The box around the outline: x0, y0, x1, y1. */
    val box: FloatArray get() = Polygons.bounds(outline)

    val center: Vec2 get() = box.let { Vec2((it[0] + it[2]) / 2f, (it[1] + it[3]) / 2f) }

    /**
     * Where an object with this [footprint] and [height] stands: INSIDE; PARTLY_OUTSIDE when any of
     * it is off the bed, too tall, or touching an excluded area; OUTSIDE when none of it is on the
     * bed. Touching the bed's edge from inside still counts as inside.
     */
    fun placement(footprint: List<Vec2>, height: Float): Placement {
        if (footprint.isEmpty() || outline.size < 3) return Placement.INSIDE
        val inside = footprint.count { Polygons.contains(outline, it, EDGE_EPS) }
        if (inside == 0 && !overlapsOutline(footprint)) return Placement.OUTSIDE
        if (inside < footprint.size) return Placement.PARTLY_OUTSIDE
        // Every corner is in; a notch of a non-convex outline can still cut across.
        for (i in footprint.indices) {
            val a = footprint[i]
            val b = footprint[(i + 1) % footprint.size]
            for (j in outline.indices) {
                if (Polygons.segmentsCross(a, b, outline[j], outline[(j + 1) % outline.size])) return Placement.PARTLY_OUTSIDE
            }
        }
        if (outline.any { Polygons.strictlyContains(footprint, it, EDGE_EPS) }) return Placement.PARTLY_OUTSIDE
        if (maxHeight > 0f && height > maxHeight + EDGE_EPS) return Placement.PARTLY_OUTSIDE
        if (excluded.any { it.size >= 3 && Polygons.touch(it, footprint, 0f) }) return Placement.PARTLY_OUTSIDE
        return Placement.INSIDE
    }

    /** Whether the footprint shares any area with the bed (corners outside but edges crossing it). */
    private fun overlapsOutline(footprint: List<Vec2>): Boolean {
        if (outline.any { Polygons.strictlyContains(footprint, it, 0f) }) return true
        for (i in footprint.indices) {
            val a = footprint[i]
            val b = footprint[(i + 1) % footprint.size]
            for (j in outline.indices) {
                if (Polygons.segmentsCross(a, b, outline[j], outline[(j + 1) % outline.size])) return true
            }
        }
        return false
    }

    companion object {
        private const val EDGE_EPS = 1e-3f

        /** A rectangular bed from (0, 0) to ([width], [depth]). */
        fun rectangle(width: Float, depth: Float, maxHeight: Float, excluded: List<List<Vec2>> = emptyList()): BedShape =
            BedShape(listOf(Vec2(0f, 0f), Vec2(width, 0f), Vec2(width, depth), Vec2(0f, depth)), excluded, maxHeight)
    }
}
