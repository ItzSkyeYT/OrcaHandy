package dev.skye.orcahandy.core.slicer.gcode

import dev.skye.orcahandy.core.slicer.preview.Preview
import dev.skye.orcahandy.core.slicer.preview.PreviewLayer
import dev.skye.orcahandy.core.slicer.preview.PreviewMoveTypes
import dev.skye.orcahandy.core.slicer.preview.thousandths
import kotlin.math.sqrt

/** A sliced file with more moves than a phone can hold and draw. */
class GcodeTooLongException : Exception("This print has too many moves to show on a phone.")

/**
 * A G-code file as the Slicer's layer view needs it, for files this phone didn't slice (every file opens in the
 * Slicer): the same [Preview] the engine writes after a slice.
 */
class GcodePreview(private val maxMoves: Int = 6_000_000) : GcodeMoves.Sink {
    private var type = ByteArray(START)
    private var role = ByteArray(START)
    private var extruder = ByteArray(START)
    private var xyz = FloatArray(START * 3)
    private var width = ShortArray(START)
    private var height = ShortArray(START)
    private var count = 0
    private var tools = 0
    private var px = 0f; private var py = 0f; private var pz = 0f
    private var seconds = 0.0
    private val layers = ArrayList<PreviewLayer>()
    private var layerFirst = 0
    private var layerZ = Float.NaN
    /** The file says where its layers begin; without that, a new height of the nozzle while printing does. */
    private var says = false

    override fun layer() {
        if (!says) {
            // Whatever was taken for layers before was the machine's start.
            says = true
            layers.clear()
            layerFirst = 0
            layerZ = Float.NaN
            return
        }
        endLayer()
    }

    private fun endLayer() {
        if (count > layerFirst && !layerZ.isNaN()) {
            layers += PreviewLayer(layerZ, layerFirst, count - layerFirst)
            layerFirst = count
        }
        layerZ = Float.NaN
    }

    /** Round enough for the screen, without a long file's arcs filling the memory. */
    override val arcError: Float get() = 0.05f

    override fun move(x: Float, y: Float, z: Float, extrudes: Boolean, role: Int, width: Float, height: Float, feedrate: Float, tool: Int) {
        if (extrudes && role != GcodeMoves.CUSTOM && role != GcodeMoves.UNLABELLED || extrudes && !says) {
            if (!says && !layerZ.isNaN() && z > layerZ + 0.01f) endLayer()
            if (layerZ.isNaN()) layerZ = z
        }
        if (count == type.size) grow()
        val i = count++
        type[i] = (if (extrudes) PreviewMoveTypes.EXTRUDE else PreviewMoveTypes.TRAVEL).toByte()
        this.role[i] = (if (role == GcodeMoves.UNLABELLED) GcodeMoves.CUSTOM else role).toByte()
        extruder[i] = tool.toByte()
        if (extrudes) tools = maxOf(tools, tool + 1)
        xyz[i * 3] = x; xyz[i * 3 + 1] = y; xyz[i * 3 + 2] = z
        this.width[i] = thousandths(width); this.height[i] = thousandths(height)
        val dx = x - px; val dy = y - py; val dz = z - pz
        if (feedrate > 0f) seconds += sqrt(dx * dx + dy * dy + dz * dz) / feedrate
        px = x; py = y; pz = z
    }

    private fun grow() {
        if (count >= maxMoves) throw GcodeTooLongException()
        val size = minOf(count * 2, maxMoves)
        type = type.copyOf(size); role = role.copyOf(size); extruder = extruder.copyOf(size)
        xyz = xyz.copyOf(size * 3)
        width = width.copyOf(size); height = height.copyOf(size)
    }

    /** [printSeconds]: the slicer's own estimate, which knows about speeding up and slowing down, rather than ours. */
    fun build(printSeconds: Long? = null): Preview {
        endLayer()
        // Moves after the last layer (the machine's end) belong to it.
        if (layers.isNotEmpty() && layerFirst < count) {
            val last = layers.removeAt(layers.size - 1)
            layers += last.copy(moveCount = count - last.firstMove)
        }
        // The arrays as they are, room at their ends and all: copied to size, a long file was in the memory twice.
        return Preview(
            layers, maxOf(tools, 1), type, role, extruder, xyz, width, height,
            printSeconds?.takeIf { it > 0 }?.toFloat() ?: seconds.toFloat(), moveCount = count,
        )
    }

    private companion object {
        const val START = 16_384
    }
}
