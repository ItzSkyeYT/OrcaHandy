package dev.skye.orcahandy.core.slicer.gcode

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Reads G-code line by line into moves, for a picture of it ([GcodeShape]) and for the Slicer's layer view
 * ([GcodePreview]). A long file is never in memory at once. Knows the comments of OrcaSlicer, Bambu Studio,
 * PrusaSlicer and Cura; line types are numbered as in PreviewRoles.
 */
class GcodeMoves(private val sink: Sink) {
    interface Sink {
        /** From where the last one ended to [x], [y], [z]. [role] is [UNLABELLED] before the file names any line type. */
        fun move(x: Float, y: Float, z: Float, extrudes: Boolean, role: Int, width: Float, height: Float, feedrate: Float, tool: Int)

        /** The file's first line type: what came before was the machine's own start (its purge line). */
        fun firstLabel() = Unit

        /** The slicer says a new layer begins. */
        fun layer() = Unit

        /** What follows prints the plate's thing called [name] (a name, or Bambu's number for it); null once it's done. */
        fun thing(name: String?) = Unit

        /** One of the slicer's settings, as the file lists them. */
        fun setting(name: String, value: String) = Unit

        /** Another filament from here on, from 0. A print's first one is loaded by the machine's own start, unsaid. */
        fun changesTo(filament: Int) = Unit

        /** How far the straight pieces an arc is cut into may run from it (mm); 0 for a few pieces whatever its size. */
        val arcError: Float get() = 0f
    }

    private var role = UNLABELLED
    private var x = 0f; private var y = 0f; private var z = 0f; private var e = 0f
    private var feedrate = 0f
    private var tool = 0
    private var relative = false
    private var relativeE = false
    private var height = 0.2f
    private var width = 0.42f
    /** Cura doesn't say how wide a line is: worked out from what it pushes. */
    private var widthSaid = false

    fun line(raw: String) {
        var i = 0
        while (i < raw.length && raw[i] == ' ') i++
        if (i >= raw.length) return
        when (raw[i]) {
            ';' -> comment(raw, i + 1)
            'G' -> when (number(raw, i + 1)) {
                0f, 1f -> move(raw, i, 0)
                2f -> move(raw, i, -1)
                3f -> move(raw, i, 1)
                90f -> relative = false
                91f -> relative = true
                92f -> {
                    x = word(raw, i, 'X') ?: x; y = word(raw, i, 'Y') ?: y
                    z = word(raw, i, 'Z') ?: z; e = word(raw, i, 'E') ?: e
                }
            }
            'M' -> when (number(raw, i + 1)) {
                82f -> relativeE = false
                83f -> relativeE = true
            }
            // T255 and T1000 on a Bambu printer aren't filaments.
            'T' -> number(raw, i + 1)?.toInt()?.takeIf { it in 0..31 }?.let {
                tool = it
                sink.changesTo(it)
            }
        }
    }

    private fun comment(raw: String, from: Int) {
        val text = raw.substring(from).trim()
        if (text == "CHANGE_LAYER" || text == "LAYER_CHANGE" || text.startsWith("LAYER:")) return sink.layer()
        if (thing(text)) return
        val colon = text.indexOf(':')
        if (colon <= 0) {
            val equals = text.indexOf(" = ")
            if (equals in 1..60) sink.setting(text.substring(0, equals), text.substring(equals + 3))
            return
        }
        val value = text.substring(colon + 1).trim()
        when (text.substring(0, colon)) {
            "TYPE", "FEATURE" -> {
                if (role == UNLABELLED) sink.firstLabel()
                role = roleOf(value)
            }
            // Bambu Studio and OrcaSlicer: the filaments the plate uses, from 1.
            "filament" -> sink.setting("filament", value)
            // The last one is Cura's, once for the whole file.
            "HEIGHT", "LAYER_HEIGHT", "Layer height" -> value.toFloatOrNull()?.takeIf { it > 0.01f && it < 2f }?.let { height = it }
            "WIDTH", "LINE_WIDTH" -> value.toFloatOrNull()?.takeIf { it > 0.05f && it < 5f }?.let { width = it; widthSaid = true }
        }
    }

    private var thing: String? = null

    /**
     * Which of the plate's things is being printed. Bambu Studio numbers them, OrcaSlicer names them and gives the number
     * too, and closes the number after it has opened the next name: then the name counts.
     */
    private fun thing(text: String): Boolean {
        val name = when {
            text.startsWith(NUMBERED) -> "#" + text.substring(NUMBERED.length).trim()
            text.startsWith("stop $PRINTING") || text.startsWith("stop printing object, ") -> null
            text.startsWith(PRINTING) -> text.substring(PRINTING.length).trim()
            else -> return false
        }
        val numbers = "printing object, unique label id" in text
        val named = thing != null && thing?.startsWith("#") == false
        if (numbers && named) return true
        if (thing != name) {
            thing = name
            sink.thing(name)
        }
        return true
    }

    /** G0 to G3: [turn] 0 for a straight one, 1 and −1 for an arc against and with the clock. */
    private fun move(raw: String, at: Int, turn: Int) {
        val toX = word(raw, at, 'X'); val toY = word(raw, at, 'Y'); val toZ = word(raw, at, 'Z'); val toE = word(raw, at, 'E')
        word(raw, at, 'F')?.takeIf { it > 0f }?.let { feedrate = it / 60f }
        val x0 = x; val y0 = y; val z0 = z
        if (toX != null) x = if (relative) x + toX else toX
        if (toY != null) y = if (relative) y + toY else toY
        if (toZ != null) z = if (relative) z + toZ else toZ
        val pushed = when {
            toE == null -> 0f
            relativeE || relative -> toE
            else -> (toE - e).also { e = toE }
        }
        val extrudes = pushed > 0f && (turn != 0 || x != x0 || y != y0)
        if (turn == 0) {
            if (extrudes && !widthSaid) guessWidth(pushed, sqrt((x - x0) * (x - x0) + (y - y0) * (y - y0)))
            if (x != x0 || y != y0 || z != z0) step(x, y, z, extrudes)
            return
        }
        val cx = x0 + (word(raw, at, 'I') ?: 0f); val cy = y0 + (word(raw, at, 'J') ?: 0f)
        val radius = sqrt((x0 - cx) * (x0 - cx) + (y0 - cy) * (y0 - cy))
        if (radius < 1e-3f) return step(x, y, z, extrudes)
        val start = atan2(y0 - cy, x0 - cx)
        var sweep = atan2(y - cy, x - cx) - start
        if (turn > 0 && sweep <= 1e-5f) sweep += (2 * PI).toFloat()
        if (turn < 0 && sweep >= -1e-5f) sweep -= (2 * PI).toFloat()
        if (extrudes && !widthSaid) guessWidth(pushed, radius * abs(sweep))
        val pieces = if (sink.arcError <= 0f) ceil(abs(sweep) / 0.35f).toInt().coerceIn(1, 24)
        else ceil(abs(sweep) / (2 * acos(1 - (sink.arcError / radius).coerceAtMost(1f)))).toInt().coerceIn(1, 360)
        for (k in 1 until pieces) {
            val a = start + sweep * k / pieces
            step(cx + radius * cos(a), cy + radius * sin(a), z0 + (z - z0) * k / pieces, extrudes)
        }
        step(x, y, z, extrudes)
    }

    /** From 1.75 mm filament, over a line long enough to tell. */
    private fun guessWidth(pushed: Float, length: Float) {
        if (length > 0.5f) (pushed * 2.405f / (length * height)).takeIf { it in 0.15f..2f }?.let { width = it }
    }

    private fun step(x: Float, y: Float, z: Float, extrudes: Boolean) =
        sink.move(x, y, z, extrudes, role, if (extrudes) width else 0f, if (extrudes) height else 0f, feedrate, tool)

    companion object {
        private const val NUMBERED = "start printing object, unique label id:"
        private const val PRINTING = "printing object "
        const val UNLABELLED = -1
        const val OUTER_WALL = 2
        const val OVERHANG_WALL = 3
        const val TOP_SURFACE = 6
        const val IRONING = 7
        const val CUSTOM = 14

        /** A slicer's name for a line type as its PreviewRoles number; 0 for one nobody here knows. */
        fun roleOf(name: String): Int = when (name.lowercase()) {
            "inner wall", "perimeter", "wall-inner" -> 1
            "outer wall", "external perimeter", "wall-outer" -> OUTER_WALL
            "overhang wall", "overhang perimeter" -> OVERHANG_WALL
            "sparse infill", "internal infill", "fill" -> 4
            "internal solid infill", "solid infill", "floating vertical shell" -> 5
            "top surface", "top solid infill", "skin" -> TOP_SURFACE
            "ironing" -> IRONING
            "bridge", "bridge infill" -> 8
            "gap infill", "gap fill" -> 9
            "skirt", "skirt/brim" -> 10
            "support", "support material" -> 11
            "support interface", "support material interface", "support-interface" -> 12
            "prime tower", "wipe tower", "prime-tower" -> 13
            "custom" -> CUSTOM
            "bottom surface" -> 15
            "internal bridge", "internal bridge infill" -> 16
            "brim" -> 17
            "support transition" -> 18
            "multiple", "mixed" -> 19
            else -> 0
        }

        /** The number after [letter] on a G-code line, up to its comment. */
        internal fun word(s: String, from: Int, letter: Char): Float? {
            var i = from + 1
            while (i < s.length) {
                val c = s[i]
                if (c == ';') return null
                if (c == letter) return number(s, i + 1)
                i++
            }
            return null
        }

        internal fun number(s: String, from: Int): Float? {
            var i = from
            val negative = i < s.length && s[i] == '-'
            if (i < s.length && (s[i] == '-' || s[i] == '+')) i++
            var whole = 0.0
            var digits = 0
            while (i < s.length && s[i] in '0'..'9') { whole = whole * 10 + (s[i] - '0'); i++; digits++ }
            if (i < s.length && s[i] == '.') {
                i++
                var part = 0.1
                while (i < s.length && s[i] in '0'..'9') { whole += (s[i] - '0') * part; part /= 10; i++; digits++ }
            }
            return if (digits == 0) null else (if (negative) -whole else whole).toFloat()
        }
    }
}

/** G-code that comes in pieces (from a printer, a zip) to [GcodeMoves] as whole lines. */
class GcodeBytes(private val moves: GcodeMoves) {
    private val text = StringBuilder()

    fun write(bytes: ByteArray, from: Int = 0, count: Int = bytes.size - from) {
        for (i in from until from + count) {
            val c = bytes[i].toInt() and 0xFF
            if (c == '\n'.code) flush() else if (text.length < MAX_LINE) text.append(c.toChar())
        }
    }

    /** The last line, when the file doesn't end with a new one. */
    fun flush() {
        if (text.isNotEmpty()) moves.line(text.toString().trimEnd('\r'))
        text.clear()
    }

    private companion object {
        /** A picture in a comment, the settings at the end: never a move. */
        const val MAX_LINE = 400
    }
}
