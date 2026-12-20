package dev.skye.orcahandy.core.slicer.scene

import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * OrcaSlicer's prime (purge) tower before slicing: how big it is, its brim, where it goes and when there is one. A port of
 * OrcaSlicer 2.5.3's estimate (src/libslic3r/GCode/WipeTowerEstimate.cpp and the sizing helpers in WipeTower.cpp), its
 * placement on the plate (slic3r/GUI/PartPlate.cpp: set_default_wipe_tower_pos_for_plate, estimate_wipe_tower_polygon,
 * WipeTowerEstimate.cpp's nearest_clear_wipe_tower_anchor) and GLCanvas3D's rule for showing it. Orca's plate shows this
 * estimate, its arrange keeps clear of it, and Print::validate checks a slice against the same numbers, so the engine and
 * the plate agree on it. The tower that gets printed is planned from the real tool changes and is at most this big.
 *
 * Not ported: two-nozzle printers (H2D's nozzle-change ramming), mixed-colour filament slots, single-extruder
 * multi-material flushes and Type2's cone wall (Bambu printers can't have one).
 */
object PrimeTower {
    /** WipeTower::min_depth_per_height: the least depth that keeps a tower of a height standing. */
    private val MIN_DEPTH_PER_HEIGHT = listOf(5f to 5f, 100f to 20f, 250f to 40f, 350f to 60f)

    /** wrapping_wipe_tower_depth (WipeTower.cpp): a Type1 tower printed only for wrapping detection. */
    const val WRAPPING_DEPTH = 10f

    /** WIPE_TOWER_MARGIN (libslic3r.h): how far inside the plate a tower and its brim must stay. */
    const val MARGIN = 1f

    /** WIPE_TOWER_AUTO_MARGIN (libslic3r.h): the room Orca leaves when it places a tower itself. */
    const val AUTO_MARGIN = 15f

    /** WIPE_TOWER_DEFAULT_X_POS, _Y_POS (PartPlate.cpp): a new plate's tower, before it's kept on the plate. */
    const val DEFAULT_X = 165f
    const val DEFAULT_Y = 250f

    /** I3_WIPE_TOWER_DEFAULT_X_POS (PartPlate.cpp), for bed slingers. */
    const val I3_DEFAULT_X = 0f

    /** Width_To_Nozzle_Ratio (WipeTower.cpp): a tower line is 1.25 nozzles wide. */
    private const val WIDTH_TO_NOZZLE = 1.25f

    /** libslic3r's EPSILON. */
    private const val EPSILON = 1e-4f

    /** How far off the plate a saved tower may be before Orca places it again ("tol", estimate_wipe_tower_polygon). */
    private const val TOLERANCE = 5f

    /** Orca's two tower planners: Bambu printers always get Type1 (resolve_wipe_tower_type). */
    enum class Planner { TYPE1, TYPE2 }

    /** wipe_tower_wall_type: "rectangle", "cone", "rib" (Orca's default, squared with diagonal ribs). */
    enum class Wall { RECTANGLE, CONE, RIB }

    /**
     * The settings the estimate reads, with OrcaSlicer's own defaults (PrintConfig.cpp) for what a preset doesn't set.
     * [width] is prime_tower_width (the P2S presets: 35), [brimWidth] prime_tower_brim_width (-1: by height), and so on.
     */
    data class Settings(
        val planner: Planner = Planner.TYPE1,
        val enabled: Boolean = true,
        val width: Float = 60f,
        val brimWidth: Float = 3f,
        val primeVolume: Float = 45f,
        /** prime_tower_infill_gap, %: Type1's spacing of its purge lines. */
        val infillGap: Float = 150f,
        /** wipe_tower_extra_spacing, %: Type2's. */
        val extraSpacing: Float = 100f,
        val wall: Wall = Wall.RIB,
        val ribWidth: Float = 8f,
        val extraRibLength: Float = 0f,
        val nozzleDiameter: Float = 0.4f,
        val firstLayerHeight: Float = 0.2f,
        /** timelapse_type smooth: a tower even with one filament. */
        val smoothTimelapse: Boolean = false,
        /** enable_wrapping_detection: the same. */
        val wrappingDetection: Boolean = false,
        /** prime_volume_mode "Saving": every filament primes 15 mm³. */
        val savingPrimeVolume: Boolean = false,
        /** wipe_tower_filament, 1-based; 0: none of its own. */
        val towerFilament: Int = 0,
    )

    /** One filament the tower primes (Type1 plans one purge per filament). */
    data class Filament(
        /** filament_prime_volume, mm³ (the Bambu presets: 45, some 30). */
        val primeVolume: Float = 45f,
        /** filament_adhesiveness_category (PLA 100, PETG 300…): one purge block per category. */
        val category: Int = 0,
        val diameter: Float = 1.75f,
    )

    /**
     * The tower before slicing: [width] × [depth] (equal for a rib wall, which squares it), [height] (the tallest object)
     * and the brim as printed, [brim] mm round it. No tower: depth 0.
     */
    data class Footprint(val width: Float, val depth: Float, val height: Float, val brim: Float) {
        val exists: Boolean get() = depth > 0f && width > 0f
    }

    /** WipeTower::get_limit_depth_by_height. */
    fun limitDepthByHeight(height: Float): Float {
        val table = MIN_DEPTH_PER_HEIGHT
        for (i in table.indices) {
            val (h, d) = table[i]
            if (h >= height) return d
            val next = table.getOrNull(i + 1) ?: return d
            if (next.first > height) return d + (height - h) / (next.first - h) * (next.second - d)
        }
        return table.last().second
    }

    /** WipeTower::get_auto_brim_by_height: a brim of "-1" (auto). */
    fun autoBrimByHeight(height: Float): Float = if (height < 100f) height / 100f * 8f else 8f

    /**
     * WipeTower::estimate_brim_real_width: the brim is laid in whole loops, one line spacing apart; Type1 reports half a
     * spacing more.
     */
    fun brimRealWidth(brimWidth: Float, nozzleDiameter: Float, firstLayerHeight: Float, type2: Boolean): Float {
        if (brimWidth <= 0f) return brimWidth
        val spacing = nozzleDiameter * WIDTH_TO_NOZZLE - firstLayerHeight * (1f - (PI / 4).toFloat())
        if (spacing <= EPSILON) return brimWidth
        val loops = ((brimWidth + spacing / 2f) / spacing).toInt()
        return loops * spacing + if (type2) 0f else spacing / 2f
    }

    /**
     * WipeTower::estimate_tower_blocks_depth: the depth of Type1's purge stack at [width]: each filament's prime volume in
     * whole lines at the block's infill gap, one block per adhesiveness category sized by its worst layer (a layer purges
     * into at most n - 1 filaments), stacked behind one perimeter width.
     */
    fun blocksDepth(purges: List<Filament>, width: Float, layerHeight: Float, nozzleDiameter: Float, extraSpacing: Float): Float {
        if (purges.isEmpty() || layerHeight < EPSILON || nozzleDiameter < EPSILON) return 0f
        val pw = nozzleDiameter * WIDTH_TO_NOZZLE
        val lineWidth = width - 2f * pw
        if (lineWidth <= EPSILON) return 0f
        val lineArea = layerHeight * (pw - layerHeight * (1f - (PI / 4).toFloat()))
        val gap = pw + (extraSpacing - 1f) * pw
        class Block(var depth: Float = 0f, var minPurge: Float = 0f, var filaments: Int = 0)
        // Orca keeps them in a std::map by category; only their sum counts here.
        val blocks = LinkedHashMap<Int, Block>()
        for (purge in purges) {
            val block = blocks.getOrPut(purge.category) { Block() }
            val purgeDepth = ceil(purge.primeVolume / lineArea / lineWidth) * gap
            block.minPurge = if (block.filaments == 0) purgeDepth else min(block.minPurge, purgeDepth)
            block.depth += purgeDepth
            block.filaments++
        }
        var depth = pw // plan_tower_new starts the first block one perimeter width in
        for (block in blocks.values) depth += if (block.filaments == purges.size) block.depth - block.minPurge else block.depth
        return depth
    }

    /**
     * WipeTower::rib_footprint_side: the square round a rib-wall tower's first layer (brim not counted): the body plus the
     * ribs that run its diagonals, lengthened to the height's minimum depth when the body is shallower.
     */
    fun ribFootprintSide(width: Float, depth: Float, ribWidth: Float, extraRibLength: Float, maxHeight: Float): Float {
        if (width < EPSILON || depth < EPSILON) return 0f
        val diagonal = sqrt(width * width + depth * depth)
        var ribLength = diagonal
        val limit = limitDepthByHeight(maxHeight)
        if (depth + EPSILON < limit) ribLength = max(ribLength, limit * SQRT2)
        ribLength = max(diagonal, ribLength + extraRibLength)
        val ribW = min(ribWidth, min(width, depth) / 2f)
        val perSide = ((ribLength - diagonal) / 2f + ribW / 2f) / SQRT2
        return max(width, depth) + 2f * perSide
    }

    /** WipeTower::estimate_rib_tower_bbox_side: Type1 squares the tower from its depth at [width], then plans it again square. */
    fun ribTowerSide(
        purges: List<Filament>, width: Float, layerHeight: Float, nozzleDiameter: Float, extraSpacing: Float,
        ribWidth: Float, extraRibLength: Float, maxHeight: Float,
    ): Float {
        if (purges.isEmpty() || width < EPSILON || layerHeight < EPSILON || nozzleDiameter < EPSILON) return 0f
        val pw = nozzleDiameter * WIDTH_TO_NOZZLE
        val square = alignCeil(sqrt(blocksDepth(purges, width, layerHeight, nozzleDiameter, extraSpacing) * width), pw)
        val depth = blocksDepth(purges, square, layerHeight, nozzleDiameter, extraSpacing)
        return ribFootprintSide(square, depth, ribWidth, extraRibLength, maxHeight)
    }

    private fun alignCeil(value: Float, base: Float): Float = ceil(value / base) * base

    /**
     * estimate_wipe_tower_footprint (WipeTowerEstimate.cpp) for a plate printing [filaments] (each one the tower primes,
     * in the plate's order), at its thinnest [layerHeight], its tallest object [maxHeight] high.
     */
    fun footprint(settings: Settings, filaments: List<Filament>, layerHeight: Float, maxHeight: Float): Footprint {
        val none = Footprint(0f, 0f, maxHeight, 0f)
        val count = filaments.size
        if (count == 0 || layerHeight < EPSILON) return none
        // Both planners size every layer, so the tower fits its thinnest: the first one when it's thinner.
        var lh = layerHeight
        if (settings.firstLayerHeight > EPSILON) lh = min(lh, settings.firstLayerHeight)
        val type1 = settings.planner == Planner.TYPE1
        val extraSpacing = (if (type1) settings.infillGap else settings.extraSpacing) / 100f
        val nozzle = settings.nozzleDiameter.takeIf { it > 0f } ?: 0.4f
        val needTower = settings.smoothTimelapse || settings.wrappingDetection
        // One filament makes no tool change: only timelapse or wrapping detection print a tower then.
        if (count < 2 && !needTower) return none
        val purgeCount = if (count > 1) count - 1 else 0
        val volume = settings.primeVolume * purgeCount
        val purges = if (type1 && count > 1) {
            filaments.map { f -> f.copy(primeVolume = if (settings.savingPrimeVolume) 15f else f.primeVolume) }
        } else emptyList()
        val minDepth = limitDepthByHeight(maxHeight)
        val pw = nozzle * WIDTH_TO_NOZZLE
        // With nothing to purge, Type1 sizes for wrapping detection or the stability minimum.
        val idleDepth = if (type1 && settings.wrappingDetection && !settings.smoothTimelapse) WRAPPING_DEPTH else minDepth
        val width: Float
        val depth: Float
        if (settings.wall == Wall.RIB) {
            val side = if (purges.isNotEmpty()) {
                ribTowerSide(purges, settings.width, lh, nozzle, extraSpacing, settings.ribWidth, settings.extraRibLength, maxHeight)
            } else {
                val hasPurge = !type1 && volume > EPSILON
                val square = if (hasPurge) sqrt(volume / lh * extraSpacing) else idleDepth
                ribFootprintSide(square, square, settings.ribWidth, settings.extraRibLength, maxHeight)
            }
            width = side
            depth = side
        } else {
            depth = if (type1) {
                if (purges.isEmpty()) idleDepth else max(minDepth + pw, blocksDepth(purges, settings.width, lh, nozzle, extraSpacing))
            } else {
                max(minDepth, volume / (lh * settings.width) * extraSpacing)
            }
            width = settings.width
        }
        var brim = settings.brimWidth
        if (brim < 0f) brim = autoBrimByHeight(maxHeight)
        val firstLayer = if (settings.firstLayerHeight > EPSILON) settings.firstLayerHeight else lh
        brim = brimRealWidth(brim, nozzle, firstLayer, type2 = !type1)
        return Footprint(width, depth, maxHeight, brim)
    }

    /**
     * Whether the plate shows (and prints) a tower, as GLCanvas3D::reload_scene decides it: prime tower on, and printing by
     * object only with a single object on the plate; the footprint then says whether its filaments need one.
     */
    fun shown(settings: Settings, byObject: Boolean, printableObjects: Int, footprint: Footprint): Boolean =
        settings.enabled && printableObjects > 0 && !(byObject && printableObjects != 1) && footprint.exists

    /**
     * Where a new plate's tower goes (set_default_wipe_tower_pos_for_plate, a rectangular bed of [bedWidth] × [bedDepth]
     * from 0): Orca's corner, kept [AUTO_MARGIN] and the brim inside the plate. [i3]: a bed slinger's corner.
     */
    fun defaultPosition(bedWidth: Float, bedDepth: Float, footprint: Footprint, i3: Boolean = false): Vec2 {
        var x = if (i3) I3_DEFAULT_X else DEFAULT_X
        var y = DEFAULT_Y
        val margin = AUTO_MARGIN + footprint.brim
        if (x + margin + footprint.width > bedWidth) x = bedWidth - footprint.width - margin
        else if (x < margin) x = margin
        if (y + margin + footprint.depth > bedDepth) y = bedDepth - footprint.depth - margin
        else if (y < margin) y = margin
        // move_box_inside_polygon: the body at least the margin inside, where the plate has the room.
        x = clampLoose(x, margin, bedWidth - footprint.width - margin)
        y = clampLoose(y, margin, bedDepth - footprint.depth - margin)
        return Vec2(x, y)
    }

    private fun clampLoose(v: Float, lo: Float, hi: Float): Float = if (lo > hi) (lo + hi) / 2f else v.coerceIn(lo, hi)

    /** Where a tower ends up and whether Orca had to move it. */
    data class Placed(val position: Vec2, val moved: Boolean = false, val overObjects: Boolean = false)

    /**
     * estimate_wipe_tower_polygon's clamp: a [saved] place within [TOLERANCE] of the plate stays (pulled onto it, the brim
     * [MARGIN] inside); one further out is placed again with [AUTO_MARGIN], and then, if the tower would land on an object
     * ([obstacles]: each object's outline grown by its brim and [MARGIN], as wipe_tower_obstacles makes them), in the clear
     * spot nearest where it was.
     */
    fun place(saved: Vec2, bedWidth: Float, bedDepth: Float, footprint: Footprint, obstacles: List<List<Vec2>> = emptyList()): Placed {
        val w = footprint.width
        val d = footprint.depth
        val brim = footprint.brim
        val margin = MARGIN + brim
        val xHi = max(margin, bedWidth - w - margin)
        val yHi = max(margin, bedDepth - d - margin)
        val marginC = AUTO_MARGIN + brim
        var xLoC = marginC
        var xHiC = bedWidth - w - marginC
        if (xLoC > xHiC) { xLoC = margin; xHiC = xHi }
        var yLoC = marginC
        var yHiC = bedDepth - d - marginC
        if (yLoC > yHiC) { yLoC = margin; yHiC = yHi }
        val replaceX = saved.x < margin - TOLERANCE || saved.x > xHi + TOLERANCE
        val replaceY = saved.y < margin - TOLERANCE || saved.y > yHi + TOLERANCE
        var x = if (replaceX) saved.x.coerceIn(xLoC, xHiC) else saved.x.coerceIn(margin, xHi)
        var y = if (replaceY) saved.y.coerceIn(yLoC, yHiC) else saved.y.coerceIn(margin, yHi)
        if (!replaceX && !replaceY) return Placed(Vec2(x, y))
        val tower = listOf(Vec2(-brim, -brim), Vec2(w + brim, -brim), Vec2(w + brim, d + brim), Vec2(-brim, d + brim))
        val hulls = obstacles.filter { it.size >= 3 }.map { Obstacle(Polygons.convexHull(it)) }
        if (clearAt(Vec2(x, y), tower, hulls)) return Placed(Vec2(x, y), moved = true)
        val clear = nearestClear(xLoC, yLoC, xHiC, yHiC, tower, hulls, saved) ?: nearestClear(margin, margin, xHi, yHi, tower, hulls, saved)
        if (clear != null) { x = clear.x; y = clear.y }
        return Placed(Vec2(x, y), moved = true, overObjects = clear == null)
    }

    /**
     * The spot nearest [at] where the tower and its brim touch none of the [obstacles], kept [MARGIN] inside the plate;
     * null when there's none. For a file's tower that would stand on its parts: a Bambu Studio project lays its parts
     * round Bambu's narrow tower, and Orca's is square.
     */
    fun clearNear(at: Vec2, bedWidth: Float, bedDepth: Float, footprint: Footprint, obstacles: List<List<Vec2>>): Vec2? {
        val w = footprint.width
        val d = footprint.depth
        val brim = footprint.brim
        val margin = MARGIN + brim
        val tower = listOf(Vec2(-brim, -brim), Vec2(w + brim, -brim), Vec2(w + brim, d + brim), Vec2(-brim, d + brim))
        val hulls = obstacles.filter { it.size >= 3 }.map { Obstacle(Polygons.convexHull(it)) }
        return nearestClear(margin, margin, max(margin, bedWidth - w - margin), max(margin, bedDepth - d - margin), tower, hulls, at)
    }

    /** Where a dragged tower stops: Selection's clamp keeps it and its brim [MARGIN] inside the plate. */
    fun dragClamp(at: Vec2, bedWidth: Float, bedDepth: Float, footprint: Footprint): Vec2 {
        val margin = MARGIN + footprint.brim
        return Vec2(
            clampLoose(at.x, margin, bedWidth - footprint.width - margin),
            clampLoose(at.y, margin, bedDepth - footprint.depth - margin),
        )
    }

    /** An object's outline for the tower's search, with its box: most spots tried are clear of it by the box alone. */
    private class Obstacle(val hull: List<Vec2>) {
        val minX = hull.minOf { it.x }
        val maxX = hull.maxOf { it.x }
        val minY = hull.minOf { it.y }
        val maxY = hull.maxOf { it.y }
    }

    private fun clearAt(at: Vec2, tower: List<Vec2>, hulls: List<Obstacle>): Boolean {
        // The tower's edges run along the axes, so its box apart from an outline's is a gap the full test finds as well.
        val x0 = at.x + tower.minOf { it.x }
        val x1 = at.x + tower.maxOf { it.x }
        val y0 = at.y + tower.minOf { it.y }
        val y1 = at.y + tower.maxOf { it.y }
        var moved: List<Vec2>? = null
        return hulls.none { o ->
            if (o.minX > x1 || o.maxX < x0 || o.minY > y1 || o.maxY < y0) false
            else Polygons.convexGap(moved ?: Polygons.translate(tower, at).also { moved = it }, o.hull) <= 0f
        }
    }

    /**
     * nearest_clear_wipe_tower_anchor: of the places in the box ([x0], [y0])–([x1], [y1]), the one nearest [target] where
     * the tower touches no obstacle. Looked for on a 1 mm grid (and the box's own edges), nearest first.
     */
    private fun nearestClear(x0: Float, y0: Float, x1: Float, y1: Float, tower: List<Vec2>, hulls: List<Obstacle>, target: Vec2): Vec2? {
        if (x0 > x1 + EPSILON || y0 > y1 + EPSILON) return null
        val xs = steps(x0, x1)
        val ys = steps(y0, y1)
        val tx = target.x.coerceIn(x0, x1)
        val ty = target.y.coerceIn(y0, y1)
        val order = ArrayList<Long>(xs.size * ys.size)
        for (i in xs.indices) for (j in ys.indices) {
            val dx = xs[i] - target.x
            val dy = ys[j] - target.y
            val dist = (dx * dx + dy * dy)
            order += (dist.toRawBits().toLong() shl 32) or (i.toLong() shl 16) or j.toLong()
        }
        order.sort()
        if (clearAt(Vec2(tx, ty), tower, hulls)) return Vec2(tx, ty)
        for (key in order) {
            val p = Vec2(xs[((key ushr 16) and 0xffff).toInt()], ys[(key and 0xffff).toInt()])
            if (clearAt(p, tower, hulls)) return p
        }
        return null
    }

    private fun steps(lo: Float, hi: Float): FloatArray {
        val n = max(1, ceil(hi - lo).toInt())
        return FloatArray(n + 1) { k -> if (k == n) hi else lo + k }
    }

    /**
     * The tower as Orca's arrange keeps clear of one already on the plate (GLCanvas3D::get_wipe_tower_info): its shape
     * with the brim, grown by the brim setting twice more (Orca adds prime_tower_brim_width to the box two times over), at
     * [position]. [brimSetting] is prime_tower_brim_width as set (-1: by height).
     */
    fun arrangeOutline(position: Vec2, footprint: Footprint, brimSetting: Float): List<Vec2> {
        val raw = if (brimSetting < 0f) autoBrimByHeight(footprint.height) else brimSetting
        val grow = max(footprint.brim, 0f) + 2f * raw
        val x0 = position.x - grow
        val y0 = position.y - grow
        val x1 = position.x + footprint.width + grow
        val y1 = position.y + footprint.depth + grow
        return listOf(Vec2(x0, y0), Vec2(x1, y0), Vec2(x1, y1), Vec2(x0, y1))
    }

    /**
     * Which of the [objects] (each a name and its outline on the plate) the tower's body at [position] overlaps: what
     * OrcaSlicer's Print::validate warns about before slicing ("Prime tower is too close to others, and collisions may be
     * caused."; layered_print_cleareance_valid compares the body, brim left out, with each object's outline).
     */
    fun overlapping(position: Vec2, footprint: Footprint, objects: List<Pair<String, List<Vec2>>>): List<String> {
        if (!footprint.exists) return emptyList()
        val x1 = position.x + footprint.width
        val y1 = position.y + footprint.depth
        val body = listOf(Vec2(position.x, position.y), Vec2(x1, position.y), Vec2(x1, y1), Vec2(position.x, y1))
        return objects.filter { (_, outline) -> outline.size >= 3 && Polygons.convexGap(body, Polygons.convexHull(outline)) < 0f }
            .map { it.first }.distinct()
    }

    /** The tower body's box on the plate, at [position]. */
    fun body(position: Vec2, footprint: Footprint): Box3 =
        Box3(Vec3(position.x, position.y, 0f), Vec3(position.x + footprint.width, position.y + footprint.depth, max(footprint.height, 0.1f)))

    private val SQRT2 = sqrt(2f)
}
