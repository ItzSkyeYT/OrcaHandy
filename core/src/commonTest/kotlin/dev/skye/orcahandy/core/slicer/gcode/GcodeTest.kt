package dev.skye.orcahandy.core.slicer.gcode

import dev.skye.orcahandy.core.slicer.preview.PreviewMoveTypes
import dev.skye.orcahandy.core.slicer.preview.PreviewRoles
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class GcodeTest {
    /** Two layers of a 20 mm square, as OrcaSlicer writes them, after a purge line at the bed's edge. */
    private val orca = buildString {
        appendLine("M83 ; relative E")
        appendLine("G90")
        appendLine("G1 X0 Y250 Z0.3 F6000")
        appendLine("G1 X200 E10 F1200")
        for ((n, z) in listOf(0.2f, 0.4f).withIndex()) {
            appendLine(";LAYER_CHANGE")
            appendLine(";Z:$z")
            appendLine(";HEIGHT:0.2")
            appendLine("G1 X100 Y100 F12000")
            appendLine("G1 Z$z")
            appendLine(";TYPE:Outer wall")
            appendLine(";WIDTH:0.42")
            appendLine("G1 F3000")
            appendLine("G1 X120 Y100 E.6")
            appendLine("G1 X120 Y120 E.6")
            appendLine("G1 X100 Y120 E.6")
            appendLine("G1 X100 Y100 E.6")
            if (n == 1) {
                appendLine(";TYPE:Top surface")
                appendLine("G1 X101 Y101")
                appendLine("G1 X119 Y101 E.5")
            }
            appendLine("G1 E-.8 F1800")
        }
    }

    private fun shape(text: String, walls: Int = 150_000) = GcodeShape(maxWalls = walls).also { s -> GcodeMoves(s).let { m -> text.lines().forEach(m::line) } }

    @Test
    fun theShapeIsTheOuterWallsAndTopsWithoutThePurgeLine() {
        val mesh = shape(orca).toMesh()
        assertEquals((8 + 1) * 2, mesh.triangleCount)
        val b = mesh.bounds
        assertEquals(100f, b.min.x, 0.01f); assertEquals(120f, b.max.x, 0.01f)
        assertEquals(120f, b.max.y, 0.01f)
        assertEquals(0f, b.min.z, 0.001f); assertEquals(0.4f, b.max.z, 0.001f)
    }

    @Test
    fun bambusCommentsAndAbsoluteExtrusionAreReadToo() {
        val text = """
            M82
            G90
            G92 E0
            ; CHANGE_LAYER
            ; LAYER_HEIGHT: 0.28
            G1 X10 Y10 Z0.28
            ; FEATURE: Outer wall
            G1X30Y10E1.5
            G1 X30 Y30 E1.5 ; no more E: a travel
            ; FEATURE: Sparse infill
            G1 X10 Y30 E2.5
        """.trimIndent()
        val mesh = shape(text).toMesh()
        assertEquals(2, mesh.triangleCount)
        assertEquals(0.28f, mesh.bounds.max.z, 0.001f)
        assertEquals(30f, mesh.bounds.max.x, 0.001f)
    }

    @Test
    fun arcsFollowTheirCircle() {
        // A quarter circle against the clock, around (0, 0), from (10, 0) to (0, 10).
        val mesh = shape("M83\nG1 X10 Y0 Z0.2\n;TYPE:Outer wall\nG3 X0 Y10 I-10 J0 E1").toMesh()
        assertTrue(mesh.triangleCount >= 8)
        for (i in 0 until mesh.positions.size / 3) {
            val x = mesh.positions[i * 3]; val y = mesh.positions[i * 3 + 1]
            assertTrue(abs(x * x + y * y - 100f) < 0.5f, "($x, $y) is off the circle")
            assertTrue(x > -0.01f && y > -0.01f)
        }
        // The same ends with the clock: the long way round.
        val long = shape("M83\nG1 X10 Y0 Z0.2\n;TYPE:Outer wall\nG2 X0 Y10 I-10 J0 E1").toMesh()
        assertEquals(-10f, long.bounds.min.x, 0.2f)
    }

    @Test
    fun aLongPrintKeepsFewerTallerWalls() {
        val text = buildString {
            appendLine("M83")
            appendLine(";TYPE:Outer wall")
            for (layer in 1..1000) {
                appendLine("G1 X0 Y0 Z${layer * 0.2f}")
                repeat(10) { appendLine("G1 X${it + 1} Y${it % 2} E.1") }
            }
        }
        val mesh = shape(text, walls = 2_000).toMesh()
        assertTrue(mesh.triangleCount in 1_000..4_000, "${mesh.triangleCount}")
        assertTrue(mesh.bounds.max.z > 198f)
        // No gaps: each kept layer's wall reaches down to the one below it.
        val tops = (0 until mesh.triangleCount step 2).map { mesh.positions[it * 9 + 8] }.distinct().sorted()
        val bottoms = (0 until mesh.triangleCount step 2).map { mesh.positions[it * 9 + 2] }.distinct().sorted()
        tops.dropLast(1).zip(bottoms.drop(1)).forEach { (top, bottom) -> assertEquals(top, bottom, 0.01f) }
    }

    @Test
    fun theLayerViewHasLayersTypesAndTheSlicersTime() {
        val p = GcodePreview().also { s -> GcodeMoves(s).let { m -> orca.lines().forEach(m::line) } }.build(printSeconds = 600)
        assertEquals(listOf(0.2f, 0.4f), p.layers.map { it.z })
        assertEquals(0, p.layers[0].firstMove)
        assertEquals(p.moveCount, p.layers.sumOf { it.moveCount })
        assertEquals(p.layers[1].firstMove, p.layers[0].moveCount)
        assertEquals(600f, p.totalSeconds, 0.5f)
        assertEquals(setOf("Outer wall", "Top surface", "Custom"), p.rolesUsed().map { PreviewRoles.names[it] }.toSet())
        val wall = (0 until p.moveCount).first { p.isExtrusion(it) && p.roleOf(it) == GcodeMoves.OUTER_WALL }
        assertEquals(0.42f, p.widthOf(wall)); assertEquals(0.2f, p.heightOf(wall))
        assertEquals(120f, p.xyz[wall * 3])
        assertTrue((0 until p.moveCount).any { p.typeOf(it) == PreviewMoveTypes.TRAVEL })
    }

    @Test
    fun withoutLayerCommentsTheHeightTells() {
        val text = "M83\nG1 X0 Y0 Z0.2\nG1 X10 E1\nG1 Z0.6\nG1 X0 Y5\nG1 Z0.4\nG1 X10 E1\nG1 X0 Y0\nG1 X5 E1"
        val p = GcodePreview().also { s -> GcodeMoves(s).let { m -> text.lines().forEach(m::line) } }.build()
        assertEquals(listOf(0.2f, 0.4f), p.layers.map { it.z })
        assertEquals(p.moveCount, p.layers.sumOf { it.moveCount })
    }

    @Test
    fun tooManyMovesIsSaidNotRunOutOfMemory() {
        val s = GcodePreview(maxMoves = 20_000)
        assertFailsWith<GcodeTooLongException> { repeat(20_001) { s.move(it.toFloat(), 0f, 0f, false, 0, 0f, 0f, 1f, 0) } }
    }

    @Test
    fun piecesOfAFileBecomeWholeLines() {
        val whole = shape(orca).toMesh().positions.toList()
        val s = GcodeShape()
        val bytes = GcodeBytes(GcodeMoves(s))
        orca.replace("\n", "\r\n").encodeToByteArray().toList().chunked(7).forEach { bytes.write(it.toByteArray()) }
        bytes.flush()
        assertEquals(whole, s.toMesh().positions.toList())
    }

    @Test
    fun everyLineTypeOrcaWritesIsKnown() {
        for (name in PreviewRoles.names.drop(1)) assertEquals(name, PreviewRoles.names[GcodeMoves.roleOf(name)])
        assertEquals(0, GcodeMoves.roleOf("Something new"))
    }
}
