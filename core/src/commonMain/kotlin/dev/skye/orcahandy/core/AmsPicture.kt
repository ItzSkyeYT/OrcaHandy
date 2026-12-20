package dev.skye.orcahandy.core

import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sqrt

/** A spool in the AMS picture: its filament's colour (several on a multi-colour spool), and whether it is picked. */
data class SpoolLook(
    /** 0xRRGGBB, any colour at all; empty for a roll nobody has recognised, drawn without filament on it. */
    val colours: List<Int>,
    val chosen: Boolean = false,
    /** How much filament is on it, one of [AmsPicture.LEVELS] ([AmsPicture.levelOf]); null for a full roll. */
    val level: Int? = null,
)

/** What the AMS picture has to show. */
data class AmsLook(
    /** The four slots, left to right, null where no spool sits; null altogether when there is no AMS. */
    val slots: List<SpoolLook?>?,
    /** The external spool; null when the printer has none. */
    val external: SpoolLook?,
    /** The filament in the tubes down to the toolhead; null when nothing is loaded. */
    val loaded: LoadedLook? = null,
)

data class LoadedLook(val colour: Int, val fromExternal: Boolean)

/**
 * The 3D AMS (our own Blender model, tools/ams-render), lit for any filament colour.
 *
 * Light adds up: a lit spool is what it looks like in black (gloss, rims, the lid in front) plus, per channel, its
 * colour times the light a white one sends back. So the scene was rendered once empty, once with black and once
 * with white filament, and the phone adds them up for the colours it has. That is exact enough to pass for a render
 * of that very colour, and needs no list of colours: a custom one works like Bambu's own.
 *
 * Every layer is [WIDTH] x [HEIGHT] pixels, one per unit of the AMS card's scene (1360 x 990), its top left corner
 * at ([LEFT], [TOP]) there; 0xAARRGGBB, sRGB; everything outside them is the card's own [BACKGROUND].
 */
object AmsPicture {
    const val LEFT = 70
    const val TOP = 165
    const val WIDTH = 1180
    const val HEIGHT = 595
    const val BACKGROUND: Int = 0xFF0B0B0B.toInt()

    /** Slot i's column and the next one's distance, and the external spool's column. */
    const val COLUMN = 210f
    const val PITCH = 163.3f
    const val EXTERNAL_COLUMN = 1155.5f

    /** A filament whose colour isn't known. */
    const val UNKNOWN = 0x5E5E5E

    /** How much light the "white" spool of the renders sends back (its linear albedo). */
    private const val WHITE = 0.7991f

    /** See [lift]. */
    private const val LIFT = 0.8f

    class Layers(
        /** The whole picture, the AMS's slots empty, the external spool black, the tubes empty. */
        val empty: IntArray,
        /** Every spool black, its loose end leading to the feeder (the external one's to its tube). */
        val black: IntArray,
        /** What white filament adds to black, in the spools and in the filled tubes. */
        val light: IntArray,
        /** The tubes with black filament in them. */
        val tubes: IntArray,
        /** What a picked spool's lit rims add. */
        val glow: IntArray,
        /** Every spool bare: its discs and core, no filament. */
        val bare: IntArray,
    ) {
        init {
            for (layer in listOf(empty, black, light, tubes, glow, bare)) require(layer.size == WIDTH * HEIGHT) { "An AMS layer of the wrong size" }
        }
    }

    /**
     * The rolls part used: rendered at each of these grams of filament, besides the full one ([FULL_GRAMS]). By grams,
     * not by percent: a full 250 g roll has as much on it as a 1 kg one with a quarter left.
     */
    val LEVELS: List<Int> = listOf(30, 100, 200, 300, 400, 500, 600, 700, 800, 900)
    const val FULL_GRAMS = 1000

    /** The render nearest to [grams] of filament; null for a full roll, or when nobody knows. */
    fun levelOf(grams: Int?): Int? = if (grams == null || grams >= (LEVELS.last() + FULL_GRAMS) / 2) null else LEVELS.minBy { abs(it - grams) }

    /** How far from the axle [grams] of filament reach, in mm: what's on a roll is an area, not a height. */
    private fun radius(grams: Int) = sqrt(CORE * CORE + grams.coerceIn(0, FULL_GRAMS) / FULL_GRAMS.toFloat() * (FULL * FULL - CORE * CORE))
    private const val CORE = 40f
    private const val FULL = 75f

    /** Where a spool's filament starts, seen from above (the bare core's top for a roll without any), in scene units. */
    fun topOf(look: SpoolLook): Float = 381.5f - 1.942f * (if (look.colours.isEmpty()) CORE else radius(look.level ?: FULL_GRAMS))

    /**
     * One of [LEVELS]' renders, [WIDTH] x [HEIGHT] pixels: only the parts that change with it, side by side. The four
     * slots with black filament and, under them, what white adds; then the external spool likewise, side by side.
     */
    class Level(val pixels: IntArray) {
        init {
            require(pixels.size == WIDTH * HEIGHT) { "An AMS level of the wrong size" }
        }

        internal val slotsBlack = sheet(slots, 0, 0)
        internal val slotsLight = sheet(slots, 0, 256)
        internal val externalBlack = sheet(external, 666, 0)
        internal val externalLight = sheet(external, 844, 0)

        private fun sheet(part: Part, x: Int, y: Int) = Sheet(pixels, WIDTH, (y - part.top) * WIDTH + x - part.left)

        companion object {
            const val WIDTH = 1022
            const val HEIGHT = 512
        }
    }

    /** Pixels to read by scene position: the one for (x, y) is at [origin] + y * [stride] + x. */
    internal class Sheet(val pixels: IntArray, val stride: Int, val origin: Int)

    private fun scene(layer: IntArray) = Sheet(layer, WIDTH, -TOP * WIDTH - LEFT)

    /** A part of the scene, in scene units, the right and bottom edges not included. */
    internal class Part(val left: Int, val top: Int, val right: Int, val bottom: Int)

    /** The spools show above the AMS's front edge, and the filament's end through the window right under it. */
    internal fun slotPart(i: Int) = Part(
        if (i == 0) 124 else slotEdge(i - 1),
        170,
        if (i == 3) 790 else slotEdge(i),
        426,
    )

    /** Half way between spool i and the next. */
    private fun slotEdge(i: Int) = (COLUMN + PITCH * i + 77.5f).toInt()

    internal val slots = Part(124, 170, 790, 426)
    internal val ams = Part(LEFT, TOP, 842, 640)
    internal val external = Part(1070, 180, 1248, 606)
    internal val amsTube = Part(448, 626, 682, 714)
    internal val toolTube = Part(690, 709, 720, TOP + HEIGHT)
    /** The external spool's tube: down from its open end just under the roll, then along to the coupler. */
    internal val externalDrop = Part(1146, 606, 1168, 714)
    internal val externalBus = Part(727, 676, 1146, 714)

    /** The filament's left edge and width, from its spool's column. */
    private const val FILAMENT_LEFT = -68.5f
    private const val FILAMENT_WIDTH = 116f

    private val toLinear = FloatArray(256) { i ->
        val v = i / 255f
        if (v <= 0.04045f) v / 12.92f else ((v + 0.055f) / 1.055f).pow(2.4f)
    }
    private const val STEPS = 8192
    private val toSrgb = IntArray(STEPS + 1) { i ->
        val v = i / STEPS.toFloat()
        ((if (v <= 0.0031308f) v * 12.92f else 1.055f * v.pow(1f / 2.4f) - 0.055f) * 255f + 0.5f).toInt().coerceIn(0, 255)
    }

    private fun srgb(linear: Float): Int = toSrgb[(linear * STEPS + 0.5f).toInt().coerceIn(0, STEPS)]

    /** The picture for [look], [WIDTH] x [HEIGHT], 0xAARRGGBB; [level] gives the render for one of [LEVELS]. */
    fun mix(layers: Layers, look: AmsLook, level: (Int) -> Level): IntArray {
        val out = layers.empty.copyOf()
        if (look.slots == null) {
            blank(out, ams)
            blank(out, amsTube)
        }
        if (look.external == null) {
            blank(out, external)
            blank(out, externalDrop)
            blank(out, externalBus)
        }
        look.slots?.take(4)?.forEachIndexed { i, spool -> if (spool != null) spool(out, layers, spool.level?.let(level), slotPart(i), COLUMN + PITCH * i, spool, behindLid = true) }
        look.external?.let { spool(out, layers, it.level?.let(level), external, EXTERNAL_COLUMN, it, behindLid = false) }
        look.loaded?.let { loaded ->
            val parts = when {
                loaded.fromExternal && look.external != null -> listOf(externalDrop, externalBus, toolTube)
                !loaded.fromExternal && look.slots != null -> listOf(amsTube, toolTube)
                else -> listOf(toolTube)
            }
            for (part in parts) add(out, scene(layers.tubes), scene(layers.light), null, part, behindLid = false) { loaded.colour }
        }
        return out
    }

    private fun spool(out: IntArray, layers: Layers, level: Level?, part: Part, column: Float, look: SpoolLook, behindLid: Boolean) {
        val glow = scene(layers.glow).takeIf { look.chosen }
        if (look.colours.isEmpty()) return add(out, scene(layers.bare), scene(layers.light), glow, part, behindLid) { 0 }
        val black = if (level == null) scene(layers.black) else if (behindLid) level.slotsBlack else level.externalBlack
        val light = if (level == null) scene(layers.light) else if (behindLid) level.slotsLight else level.externalLight
        val across = IntArray(part.right - part.left) { x -> colourAt(look.colours, (part.left + x + 0.5f - column - FILAMENT_LEFT) / FILAMENT_WIDTH) }
        add(out, black, light, glow, part, behindLid) { x -> across[x - part.left] }
    }

    /** The colour at [t], 0 to 1 across the filament: side by side on a multi-colour spool, running into each other. */
    internal fun colourAt(colours: List<Int>, t: Float): Int {
        if (colours.size == 1) return colours[0]
        val p = (t.coerceIn(0f, 1f) * colours.size).coerceAtMost(colours.size - 0.001f)
        val i = p.toInt()
        val edge = if (p - i < 0.5f) i else i + 1
        val d = p - edge
        if (edge == 0 || edge == colours.size || abs(d) >= SOFT) return colours[i]
        val f = (d + SOFT) / (2 * SOFT)
        val a = colours[edge - 1]
        val b = colours[edge]
        fun part(shift: Int) = (((a shr shift) and 0xFF) * (1 - f) + ((b shr shift) and 0xFF) * f + 0.5f).toInt() shl shift
        return part(16) or part(8) or part(0)
    }

    private const val SOFT = 0.12f

    /**
     * How much brighter a filament of this (linear) colour is drawn behind the smoky lid. As rendered, the lid takes so
     * much that white looked grey and yellow olive, and one could be taken for the other; so pale colours are lifted,
     * and dark ones stay as they were rendered.
     */
    private fun lift(r: Float, g: Float, b: Float) = 1f + LIFT * (0.2126f * r + 0.7152f * g + 0.0722f * b)

    private inline fun add(out: IntArray, base: Sheet, light: Sheet, glow: Sheet?, part: Part, behindLid: Boolean, colourAt: (Int) -> Int) {
        for (x in part.left until part.right) {
            val colour = colourAt(x)
            val red0 = toLinear[(colour shr 16) and 0xFF]
            val green0 = toLinear[(colour shr 8) and 0xFF]
            val blue0 = toLinear[colour and 0xFF]
            val gain = (if (behindLid) lift(red0, green0, blue0) else 1f) / WHITE
            val r = red0 * gain
            val g = green0 * gain
            val b = blue0 * gain
            var at = (part.top - TOP) * WIDTH + (x - LEFT)
            for (y in part.top until part.bottom) {
                val k = base.pixels[base.origin + y * base.stride + x]
                val d = light.pixels[light.origin + y * light.stride + x]
                val shine = if (glow == null) 0 else glow.pixels[glow.origin + y * glow.stride + x]
                val red = toLinear[(k shr 16) and 0xFF] + r * toLinear[(d shr 16) and 0xFF] + toLinear[(shine shr 16) and 0xFF]
                val green = toLinear[(k shr 8) and 0xFF] + g * toLinear[(d shr 8) and 0xFF] + toLinear[(shine shr 8) and 0xFF]
                val blue = toLinear[k and 0xFF] + b * toLinear[d and 0xFF] + toLinear[shine and 0xFF]
                out[at] = (0xFF shl 24) or (srgb(red) shl 16) or (srgb(green) shl 8) or srgb(blue)
                at += WIDTH
            }
        }
    }

    private fun blank(out: IntArray, part: Part) {
        for (y in part.top until part.bottom) {
            val row = (y - TOP) * WIDTH - LEFT
            out.fill(BACKGROUND, row + part.left, row + part.right)
        }
    }
}
