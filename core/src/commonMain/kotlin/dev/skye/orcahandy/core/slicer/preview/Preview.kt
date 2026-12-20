package dev.skye.orcahandy.core.slicer.preview

import kotlin.concurrent.Volatile


/**
 * A sliced plate's moves, read from the engine's `preview.bin`. Move i ends
 * at (xyz[3i], xyz[3i+1], xyz[3i+2]) and starts where move i − 1 ended. [type], [role] and
 * [extruder] (0-based) are one byte per move; [widthOf] and [heightOf] are in mm, 0 for anything
 * but extrusions. 19 bytes a move: a big slice can have five million of them, and at twice that, read in one go, a
 * phone's memory was full and the slice showed no layers at all.
 */
class Preview(
    val layers: List<PreviewLayer>,
    val extruderCount: Int,
    val type: ByteArray,
    val role: ByteArray,
    val extruder: ByteArray,
    val xyz: FloatArray,
    private val width: ShortArray,
    private val height: ShortArray,
    /** The whole print's time in seconds. */
    val totalSeconds: Float,
    /** The arrays may be longer. */
    val moveCount: Int = type.size,
    /** How many lines the slice has, when there were too many and only those on the outside are here; else 0. */
    val outsideOnlyOf: Int = 0,
) {
    constructor(
        layers: List<PreviewLayer>, extruderCount: Int, type: ByteArray, role: ByteArray, extruder: ByteArray,
        @Suppress("UNUSED_PARAMETER") flags: ByteArray, xyz: FloatArray, width: FloatArray, height: FloatArray,
        @Suppress("UNUSED_PARAMETER") feedrate: FloatArray, time: FloatArray,
    ) : this(layers, extruderCount, type, role, extruder, xyz, ShortArray(width.size) { thousandths(width[it]) }, ShortArray(height.size) { thousandths(height[it]) }, time.lastOrNull() ?: 0f)

    fun widthOf(move: Int): Float = (width[move].toInt() and 0xFFFF) / 1000f
    fun heightOf(move: Int): Float = (height[move].toInt() and 0xFFFF) / 1000f

    /** Which moves are lines that can be seen from outside, once that's been worked out ([PreviewPaths.split]). */
    @Volatile internal var seen: BooleanArray? = null

    fun typeOf(move: Int): Int = type[move].toInt() and 0xff
    fun roleOf(move: Int): Int = role[move].toInt() and 0xff
    fun extruderOf(move: Int): Int = extruder[move].toInt() and 0xff
    fun isExtrusion(move: Int): Boolean = typeOf(move) == PreviewMoveTypes.EXTRUDE

    /** The layer holding [move], or -1 when no layer lists it. */
    fun layerOf(move: Int): Int {
        var lo = 0
        var hi = layers.size - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val l = layers[mid]
            when {
                move < l.firstMove -> hi = mid - 1
                move >= l.firstMove + l.moveCount -> lo = mid + 1
                else -> return mid
            }
        }
        return -1
    }

    /** Which roles occur, for the legend: role numbers in [PreviewRoles] order. */
    fun rolesUsed(): List<Int> {
        val seen = BooleanArray(256)
        for (i in 0 until moveCount) if (isExtrusion(i)) seen[roleOf(i)] = true
        return (0 until 256).filter { seen[it] }
    }
}

/** One layer: its height and the moves [firstMove] until [firstMove] + [moveCount]. */
data class PreviewLayer(val z: Float, val firstMove: Int, val moveCount: Int)

class PreviewFormatException(message: String) : Exception(message)

/** Millimetres as they're kept: thousandths, up to 65 mm. */
internal fun thousandths(mm: Float): Short = (mm * 1000f + 0.5f).toInt().coerceIn(0, 0xFFFF).toShort()

/** Move types in `preview.bin`, Orca's GCodeProcessor order. */
object PreviewMoveTypes {
    const val NOOP = 0
    const val RETRACT = 1
    const val UNRETRACT = 2
    const val SEAM = 3
    const val TOOL_CHANGE = 4
    const val COLOUR_CHANGE = 5
    const val PAUSE = 6
    const val CUSTOM = 7
    const val TRAVEL = 8
    const val WIPE = 9
    const val EXTRUDE = 10
    const val COUNT = 11
}

/** Orca's line types and its preview colours (libvgcode's defaults), in `preview.bin` role order. */
object PreviewRoles {
    /** Orca's English names in its legend. */
    val names: List<String> = listOf(
        "Unknown",
        "Inner wall",
        "Outer wall",
        "Overhang wall",
        "Sparse infill",
        "Internal solid infill",
        "Top surface",
        "Ironing",
        "Bridge",
        "Gap infill",
        "Skirt",
        "Support",
        "Support interface",
        "Prime tower",
        "Custom",
        "Bottom surface",
        "Internal bridge",
        "Brim",
        "Support transition",
        "Mixed",
    )

    /** 0xFFRRGGBB, one per role. */
    val colours: IntArray = intArrayOf(
        rgb(230, 179, 179),
        rgb(255, 230, 77),
        rgb(255, 125, 56),
        rgb(31, 31, 255),
        rgb(176, 48, 41),
        rgb(150, 84, 204),
        rgb(240, 64, 64),
        rgb(255, 140, 105),
        rgb(77, 128, 186),
        rgb(255, 255, 255),
        rgb(0, 135, 110),
        rgb(0, 255, 0),
        rgb(0, 128, 0),
        rgb(179, 227, 171),
        rgb(94, 209, 148),
        rgb(102, 92, 199),
        rgb(77, 128, 186),
        rgb(0, 59, 110),
        rgb(0, 64, 0),
        rgb(128, 128, 128),
    )

    const val COUNT = 20

    const val TRAVEL_COLOUR: Int = 0xFF38489B.toInt() // 56 72 155
    const val WIPE_COLOUR: Int = 0xFFFFFF00.toInt() // 255 255 0
    const val RETRACT_COLOUR: Int = 0xFFCD22D6.toInt() // 205 34 214
    const val UNRETRACT_COLOUR: Int = 0xFF49ADCF.toInt() // 73 173 207
    const val SEAM_COLOUR: Int = 0xFFE6E6E6.toInt() // 230 230 230
    const val TOOL_CHANGE_COLOUR: Int = 0xFFC1BE63.toInt() // 193 190 99
    const val COLOUR_CHANGE_COLOUR: Int = 0xFFDA948B.toInt() // 218 148 139
    const val PAUSE_COLOUR: Int = 0xFF52F083.toInt() // 82 240 131
    const val CUSTOM_GCODE_COLOUR: Int = 0xFFE2D243.toInt() // 226 210 67

    /** Orca's legend names for those: Travel, Wipe, Retract, Unretract, Seams, Filament changes. */
    const val TRAVEL_NAME = "Travel"
    const val WIPE_NAME = "Wipe"
    const val RETRACT_NAME = "Retract"
    const val UNRETRACT_NAME = "Unretract"
    const val SEAMS_NAME = "Seams"
    const val TOOL_CHANGE_NAME = "Filament changes"

    private fun rgb(r: Int, g: Int, b: Int): Int = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
}

object PreviewReader {
    private const val MAGIC = 0x5650484F // "OHPV" read little endian
    private const val VERSION = 1
    private const val HEADER = 32
    private const val LAYER = 12
    private const val MOVE = 32

    /** All of it at once: for small ones. */
    fun read(bytes: ByteArray): Preview {
        var at = 0
        return read(bytes.size.toLong(), Int.MAX_VALUE) { into, from, most ->
            val n = minOf(most, bytes.size - at)
            bytes.copyInto(into, from, at, at + n)
            at += n
            if (n == 0) -1 else n
        }
    }

    /**
     * A file of [size] bytes, a piece at a time: [more] puts up to so many bytes into the array from there on and says how
     * many, or -1 at the end. Of one with over [most] moves only the lines on the outside are kept ([Preview.outsideOnlyOf]).
     */
    fun read(size: Long, most: Int, more: (into: ByteArray, from: Int, most: Int) -> Int): Preview {
        if (size < HEADER) throw PreviewFormatException("The preview is too short ($size bytes) to be a preview file")
        val piece = ByteArray(MOVE * 2048)
        /** The next [n] bytes at the front of [piece]. */
        fun next(n: Int) {
            var have = 0
            while (have < n) {
                val got = more(piece, have, n - have)
                if (got <= 0) throw PreviewFormatException("The preview ends too soon")
                have += got
            }
        }
        val bb = LittleEndian(piece)
        next(HEADER)
        if (bb.getInt(0) != MAGIC) throw PreviewFormatException("This isn't a preview file (it doesn't start with OHPV)")
        val version = bb.getInt(4)
        if (version != VERSION) throw PreviewFormatException("Preview version $version isn't supported (this app reads version $VERSION)")
        val moveCount = bb.getInt(8).toLong() and 0xffffffffL
        val layerCount = bb.getInt(12).toLong() and 0xffffffffL
        val extruderCount = bb.getInt(16).toLong() and 0xffffffffL
        val expected = HEADER + layerCount * LAYER + moveCount * MOVE
        if (expected != size) {
            throw PreviewFormatException(
                "The preview's size doesn't match its header: $moveCount moves and $layerCount layers need $expected bytes, the file has $size",
            )
        }
        if (extruderCount > 255) throw PreviewFormatException("The preview says it has $extruderCount extruders")
        val layers = ArrayList<PreviewLayer>(layerCount.toInt())
        for (i in 0 until layerCount.toInt()) {
            next(LAYER)
            val z = bb.getFloat(0)
            val first = bb.getInt(4).toLong() and 0xffffffffL
            val count = bb.getInt(8).toLong() and 0xffffffffL
            if (first + count > moveCount) {
                throw PreviewFormatException("Layer ${i + 1} lists moves past the end ($first + $count of $moveCount)")
            }
            if (!z.isFinite()) throw PreviewFormatException("Layer ${i + 1} has no proper height")
            layers.add(PreviewLayer(z, first.toInt(), count.toInt()))
        }
        val moves = moveCount.toInt()
        val outsideOnly = moves > most
        val room = if (outsideOnly) most else moves
        val type = ByteArray(room)
        val role = ByteArray(room)
        val extruder = ByteArray(room)
        val xyz = FloatArray(room * 3)
        val width = ShortArray(room)
        val height = ShortArray(room)
        var seconds = 0f
        var n = 0
        var lines = 0
        // Where each move was before the ones inside were left out: a layer's place in the shorter list.
        val starts = IntArray(layers.size)
        var layer = 0
        var gap = false
        var px = 0f; var py = 0f; var pz = 0f
        fun put(t: Int, r: Int, e: Byte, x: Float, y: Float, z: Float, w: Short, h: Short) {
            if (n == room) throw PreviewFormatException("The preview has too many lines for this phone ($moveCount)")
            type[n] = t.toByte(); role[n] = r.toByte(); extruder[n] = e
            xyz[n * 3] = x; xyz[n * 3 + 1] = y; xyz[n * 3 + 2] = z
            width[n] = w; height[n] = h
            n++
        }
        var i = 0
        while (i < moves) {
            val here = minOf(2048, moves - i)
            next(here * MOVE)
            for (k in 0 until here) {
                val off = k * MOVE
                val t = piece[off].toInt() and 0xff
                val r = piece[off + 1].toInt() and 0xff
                if (t >= PreviewMoveTypes.COUNT) throw PreviewFormatException("Move ${i + k + 1} has an unknown type $t")
                if (r >= PreviewRoles.COUNT) throw PreviewFormatException("Move ${i + k + 1} has an unknown line type $r")
                while (layer < layers.size && layers[layer].firstMove <= i + k) starts[layer++] = n
                val x = bb.getFloat(off + 4)
                val y = bb.getFloat(off + 8)
                val z = bb.getFloat(off + 12)
                if (t == PreviewMoveTypes.EXTRUDE) lines++
                if (outsideOnly && (t != PreviewMoveTypes.EXTRUDE || r == 1 || r == 4 || r == 5 || r == 9 || r == 16)) {
                    gap = true
                } else {
                    // A line starts where the move before it ended: that point stays when the move itself is left out.
                    if (gap) put(PreviewMoveTypes.NOOP, 0, 0, px, py, pz, 0, 0)
                    gap = false
                    put(t, r, piece[off + 2], x, y, z, thousandths(bb.getFloat(off + 16)), thousandths(bb.getFloat(off + 20)))
                }
                px = x; py = y; pz = z
                seconds = bb.getFloat(off + 28)
            }
            i += here
        }
        while (layer < layers.size) starts[layer++] = n
        val kept = if (!outsideOnly) layers else layers.mapIndexed { l, it -> PreviewLayer(it.z, starts[l], (if (l < layers.lastIndex) starts[l + 1] else n) - starts[l]) }
        return Preview(kept, extruderCount.toInt(), type, role, extruder, xyz, width, height, seconds, n, if (outsideOnly) lines else 0)
    }
}

/** ByteBuffer.getInt/getFloat in little-endian order, by hand (shared core, 12 Dec). */
private class LittleEndian(private val b: ByteArray) {
    fun getInt(at: Int): Int {
        if (at < 0 || at + 4 > b.size) throw IndexOutOfBoundsException("$at")
        return (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8) or
            ((b[at + 2].toInt() and 0xFF) shl 16) or ((b[at + 3].toInt() and 0xFF) shl 24)
    }
    fun getFloat(at: Int): Float = Float.fromBits(getInt(at))
    fun get(at: Int): Byte {
        if (at < 0 || at >= b.size) throw IndexOutOfBoundsException("$at")
        return b[at]
    }
}
