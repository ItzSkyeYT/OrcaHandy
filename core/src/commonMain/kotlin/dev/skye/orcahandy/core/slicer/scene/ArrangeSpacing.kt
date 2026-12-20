package dev.skye.orcahandy.core.slicer.scene

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Orca's arrange options (GLCanvas3D::ArrangeSettings and its menu, _render_arrange_menu), which Orca keeps apart for
 * printing by layer and by object ("min_object_distance_fff" and "…_fff_seq_print").
 */
data class ArrangeSettings(
    /** "Spacing", mm: Orca's slider goes from 0 to 100, and "0 means auto spacing". */
    val distance: Float = 0f,
    /** "Auto rotate for arrangement" (off in Orca until turned on). */
    val rotate: Boolean = false,
) {
    companion object {
        const val MAX_DISTANCE = 100f
    }
}

/** What Orca's arrange reads from the printer and the print settings (ArrangeJob.cpp, init_arrange_params). */
data class ArrangePrint(
    /** print_sequence "by object". */
    val byObject: Boolean = false,
    /** extruder_clearance_radius: how far round the nozzle the print head reaches (P2S: 72 mm). */
    val clearanceRadius: Float = 40f,
    /** extruder_clearance_height_to_rod: the gantry over the plate (P2S: 32.5 mm). */
    val heightToRod: Float = 40f,
    /** extruder_clearance_height_to_lid: the print head's top over the plate (P2S: 141.5 mm). */
    val heightToLid: Float = 120f,
    /** nozzle_height: an object no taller than this only has to clear the nozzle (P2S: 4.2 mm). */
    val nozzleHeight: Float = 2.5f,
    /** get_real_skirt_dist: the skirt's distance and loops round the objects, 0 without a skirt. */
    val skirtDistance: Float = 0f,
    /** Print::object_skirt_offset: a per-object skirt's reach, 0 without one. */
    val objectSkirtOffset: Float = 0f,
)

/** How far a thing is grown before nothing may touch it (Orca's inflation): a keep-out like the prime tower or an excluded area. */
data class KeepOut(val outline: List<Vec2>, val inflation: Float)

/**
 * Orca's rules for printing one object at a time (Arrange.cpp, objfunc): what can stand where, given that the print
 * head's gantry ([heightToRod] over the plate) sweeps the plate's whole width, and only the last object printed may be
 * taller than the head itself ([heightToLid]).
 */
data class SequentialRules(val heightToRod: Float, val heightToLid: Float)

/**
 * How far things keep apart on one arrange, worked out by [ArrangeSpacing]: each item's [inflation] (half the gap it keeps
 * from the next; two items keep the sum of theirs), the bed's margin ([binInsetX], [binInsetY]: the bed shrunk by this is
 * where the items' grown outlines must fit; negative grows it), the keep-outs on every plate and the excluded areas'
 * inflation, and the rules for printing by object.
 */
class ArrangeLayout(
    val inflation: Map<Long, Float>,
    val binInsetX: Float,
    val binInsetY: Float,
    val keepOuts: List<KeepOut> = emptyList(),
    val excludedInflation: Float = ArrangeSpacing.EXCLUSION_GAP,
    val sequential: SequentialRules? = null,
    /** The gap two arranged items keep (Orca's min_obj_distance, 0 for auto): what the screens say. */
    val distance: Float = 0f,
) {
    fun inflationOf(item: ArrangeItem): Float = inflation[item.id] ?: 0f

    companion object {
        /**
         * Everything [spacing] apart, keep-outs too, excluded areas at least half a millimetre off, and items free to touch
         * the bed's edge: OrcaHandy's arrange before it had Orca's rules.
         */
        fun uniform(items: List<ArrangeItem>, spacing: Float, avoid: List<List<Vec2>> = emptyList()): ArrangeLayout {
            val half = spacing / 2f
            return ArrangeLayout(
                inflation = items.associate { it.id to half },
                binInsetX = -half, binInsetY = -half,
                keepOuts = avoid.map { KeepOut(it, half) },
                excludedInflation = max(half, 0.5f) - half,
                distance = spacing,
            )
        }
    }
}

/**
 * The spacing OrcaSlicer 2.5.3's arrange keeps, ported from libslic3r/Arrange.cpp (update_arrange_params,
 * update_selected_items_inflation, update_unselected_items_inflation), libslic3r/ModelArrange.cpp
 * (get_instance_arrange_poly: each object's "brim") and slic3r/GUI/Jobs/ArrangeJob.cpp (init_arrange_params).
 *
 * By layer with automatic spacing every object is grown by its own brim (1 mm, 6 with normal supports, half of 24 with
 * tree supports anywhere on the plate), so two plain objects end up 2 mm apart; a spacing set by hand is the gap itself.
 * The objects keep 1 mm plus the skirt plus their brim (at most) from the plate's edges, and 1 mm more than their own
 * growth from the prime tower and excluded areas. By object every object is grown by half the print head's reach
 * (extruder_clearance_radius, 72 mm on a P2S: 4 mm instead when every object is shorter than the nozzle), and keeps 5 mm
 * from the edges.
 */
object ArrangeSpacing {
    /** ArrangeParams::bed_shrink_x's default (Arrange.hpp). */
    const val BED_SHRINK = 1f

    /** BED_SHRINK_SEQ_PRINT (Arrange.hpp). */
    const val BED_SHRINK_SEQ_PRINT = 5f

    /** MAX_OUTER_NOZZLE_DIAMETER (Print.hpp). */
    const val MAX_OUTER_NOZZLE_DIAMETER = 4f

    /** update_unselected_items_inflation's exclusion_gap. */
    const val EXCLUSION_GAP = 1f

    /** get_instance_arrange_poly's brims: plain, with normal supports, with tree supports (2 × MAX_BRANCH_RADIUS_FIRST_LAYER). */
    const val BRIM_PLAIN = 1f
    const val BRIM_NORMAL_SUPPORT = 6f
    const val BRIM_TREE_SUPPORT = 24f

    /** libslic3r's EPSILON, kept between an item and the bed's edge (the "slack"). */
    private const val SLACK = 1e-4f

    /** An object's arrange brim from its support settings (enable_support, support_type), and whether it has tree supports. */
    fun brimOf(enableSupport: Boolean, supportType: String): Pair<Float, Boolean> = when {
        !enableSupport -> BRIM_PLAIN to false
        supportType.startsWith("normal") -> BRIM_NORMAL_SUPPORT to false
        else -> BRIM_TREE_SUPPORT to true
    }

    /**
     * The gap printing by object needs between two objects (Arrange.cpp's min_obj_distance for sequential printing): the
     * print head's clearance, or the nozzle's when every object is shorter than it, never less than [settings]' spacing.
     */
    fun sequentialDistance(print: ArrangePrint, heights: List<Float>, distance: Float = 0f): Float {
        val allShort = heights.all { it < print.nozzleHeight }
        val need = if (allShort) max(MAX_OUTER_NOZZLE_DIAMETER, print.objectSkirtOffset * 2f) else print.clearanceRadius + print.objectSkirtOffset * 2f
        return max(distance, need + 0.001f)
    }

    /**
     * The layout for arranging [items] (the fixed ones stay where they are) on [bed] with [settings] and [print]'s rules,
     * keeping clear of [keepOuts] (the prime tower's outline: [PrimeTower.arrangeOutline]) on every plate.
     */
    fun layout(
        items: List<ArrangeItem>,
        bed: BedShape,
        settings: ArrangeSettings,
        print: ArrangePrint,
        keepOuts: List<List<Vec2>> = emptyList(),
    ): ArrangeLayout {
        val selected = items.filter { !it.fixed }
        val b = bed.box
        val bedW = b[2] - b[0]
        val bedD = b[3] - b[1]
        val skirt = max(print.skirtDistance, 0f)
        // init_arrange_params, update_arrange_params.
        val shrink0 = (if (print.byObject) BED_SHRINK_SEQ_PRINT else BED_SHRINK) + skirt
        var d = max(0f, settings.distance)
        if (print.byObject) d = sequentialDistance(print, selected.map { it.height }, d)
        val brimMax = selected.maxOfOrNull { it.brim } ?: 0f
        val tree = selected.any { it.tree }
        // 1. a distance set: half of it each; 2. tree supports on the plate: half the widest brim each; 3. each its own brim.
        val wanted = selected.associate { it.id to if (d != 0f) d / 2f else if (tree) brimMax / 2f else it.brim }
        val boxBed = isBox(bed.outline)
        var reach = when {
            print.byObject -> d / 2f
            boxBed -> d / 2f - if (tree) brimMax / 2f else brimMax
            else -> 0f
        }
        reach = max(0f, reach)

        fun bare(item: ArrangeItem): FloatArray {
            val bb = Polygons.bounds(item.footprint)
            return floatArrayOf(bb[2] - bb[0], bb[3] - bb[1])
        }
        val sizes = selected.associate { it.id to bare(it) }
        val plainW = bedW - 2f * skirt
        val plainD = bedD - 2f * skirt
        fun fits(s: FloatArray) = s[0] <= plainW && s[1] <= plainD
        // With turns allowed Orca turns one that doesn't fit as it lies, so none is too big.
        fun placeable(item: ArrangeItem) = settings.rotate || fits(sizes.getValue(item.id))
        val inflation = HashMap<Long, Float>()

        // cap_items: an almost bed-filling item gets less growth so it can be placed (never when printing by object).
        fun capItems(grow: Float): FloatArray {
            val roomW = bedW - 2f * (skirt + SLACK - grow)
            val roomD = bedD - 2f * (skirt + SLACK - grow)
            var largestW = 0f
            var largestD = 0f
            for (item in selected) {
                val s = sizes.getValue(item.id)
                var infl = wanted.getValue(item.id)
                if (!print.byObject && placeable(item) && infl > 0f) {
                    var ratio = 1f
                    if (s[0] + 2f * infl > roomW) ratio = min(ratio, (roomW - s[0]) / (2f * infl))
                    if (s[1] + 2f * infl > roomD) ratio = min(ratio, (roomD - s[1]) / (2f * infl))
                    infl *= max(0f, ratio)
                }
                inflation[item.id] = infl
                if (placeable(item)) {
                    largestW = max(largestW, s[0] + 2f * infl)
                    largestD = max(largestD, s[1] + 2f * infl)
                }
            }
            return floatArrayOf(largestW, largestD)
        }
        var largest = capItems(reach)
        // An item cut to less than the reach could end up off the bed, so the bed doesn't grow.
        if (reach > 0f && selected.any { placeable(it) && inflation.getValue(it.id) + SLACK < reach }) {
            reach = 0f
            largest = capItems(0f)
        }
        // The bed's margin, given back where the largest item needs it (the skirt keeps its room).
        var shrinkX = shrink0
        var shrinkY = shrink0
        if (selected.isNotEmpty()) {
            fun margin(bedSize: Float, item: Float) = max(0f, (bedSize - item + 2f * (reach - SLACK)) / 2f)
            shrinkX = min(shrinkX, max(skirt, margin(bedW, largest[0])))
            shrinkY = min(shrinkY, max(skirt, margin(bedD, largest[1])))
        }
        // The bed grows by the reach, so the items themselves keep the margin.
        val insetX = shrinkX - reach
        val insetY = shrinkY - reach

        // update_unselected_items_inflation: objects that stay keep their own brim (or half the distance); virtual ones
        // (the tower, excluded areas) get the exclusion gap, by object as wide as the bed's margin and a millimetre.
        var exclusion = EXCLUSION_GAP
        if (print.byObject) exclusion = max(exclusion, d / 2f + insetX + 1f)
        for (item in items) if (item.fixed) inflation[item.id] = if (d == 0f) item.brim else d / 2f
        return ArrangeLayout(
            inflation = inflation,
            binInsetX = insetX,
            binInsetY = insetY,
            keepOuts = keepOuts.filter { it.size >= 3 }.map { KeepOut(it, exclusion) },
            excludedInflation = exclusion,
            sequential = if (print.byObject) SequentialRules(print.heightToRod, print.heightToLid) else null,
            distance = d,
        )
    }

    /** Whether the bed fills its bounding box (Arrange.cpp's is_box_bed). */
    private fun isBox(outline: List<Vec2>): Boolean {
        if (outline.size < 3) return false
        val b = Polygons.bounds(outline)
        val boxArea = (b[2] - b[0]) * (b[3] - b[1])
        return boxArea > 0f && 1f - abs(Polygons.area(outline)) / boxArea < 1e-3f
    }
}
