package dev.skye.orcahandy.core.slicer.gcode

import dev.skye.orcahandy.core.slicer.scene.FilamentWish
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class GcodeSolidTest {
    private class Printer {
        val text = StringBuilder()
        fun say(line: String) = apply { text.append(line).append('\n') }
        fun layer(n: Int, height: Float = 0.2f) = say("; CHANGE_LAYER").say("; Z_HEIGHT: ${height * n}").say("; LAYER_HEIGHT: $height").say("G1 Z${height * n} F9000")
        fun loop(points: List<Pair<Float, Float>>, type: String = "Outer wall", width: Float = 0.42f, gap: Boolean = true) = apply {
            say("G1 X${points[0].first} Y${points[0].second} F30000").say("; FEATURE: $type").say("; LINE_WIDTH: $width").say("G1 F3000")
            val all = points.drop(1) + points[0]
            all.forEachIndexed { i, (x, y) ->
                // The seam: the last line stops a little short.
                val (fx, fy) = points.last()
                val short = if (i == all.size - 1 && gap) 1 - 0.1f / kotlin.math.hypot(x - fx, y - fy) else 1f
                say(if (short == 1f) "G1 X$x Y$y E.5" else "G1 X${fx + (x - fx) * short} Y${fy + (y - fy) * short} E.5")
            }
        }
        fun square(half: Float, type: String = "Outer wall") = loop(listOf(-half to -half, half to -half, half to half, -half to half).map { (x, y) -> 100 + x to 100 + y }, type)
        fun circle(radius: Float, type: String = "Outer wall", cx: Float = 100f) =
            loop(List(48) { i -> (cx + radius * cos(-2 * PI * i / 48)).toFloat() to (100 + radius * sin(-2 * PI * i / 48)).toFloat() }, type)
        fun solid() = GcodeSolid().also { s -> GcodeMoves(s).let { m -> text.lines().forEach(m::line) } }.build()
    }

    @Test
    fun aBoxWithAHoleComesBackAsOneCleanBlock() {
        val p = Printer().say("M83").say("G90").say("; elefant_foot_compensation = 0.15").say("; FEATURE: Custom").say("G1 X10 Y10 E5")
        for (n in 1..50) {
            p.layer(n)
            // The first layer is drawn in by the slicer; inner walls don't count.
            p.square(if (n == 1) 9.64f else 9.79f).circle(if (n == 1) 5.36f else 5.21f).square(9.4f, "Inner wall")
        }
        val part = p.solid().single()
        val box = part.mesh.bounds
        assertEquals(20f, box.max.x - box.min.x, 0.02f)
        assertEquals(20f, box.max.y - box.min.y, 0.02f)
        assertEquals(0f, box.min.z, 0.001f)
        assertEquals(10f, box.max.z, 0.001f)
        assertEquals(10 * (400 - PI.toFloat() * 25), part.mesh.volume, 25f)
        // One block: 52 corners round the sides, twice, and the two flat ends.
        assertTrue(part.mesh.triangleCount < 250, "${part.mesh.triangleCount} triangles")
    }

    @Test
    fun aSlopeComesBackSmooth() {
        // A pyramid with its top off, cut halfway up each layer as a slicer does: 20 mm wide at the bottom, 10 at the top.
        val p = Printer().say("M83").say("G90")
        for (n in 1..50) p.layer(n).square(10f - (n - 0.5f) * 0.1f - 0.21f)
        val mesh = p.solid().single().mesh
        assertEquals(10f / 3 * (400 + 100 + 200), mesh.volume, 12f)
        assertTrue(mesh.triangleCount < 80, "${mesh.triangleCount} triangles")
    }

    @Test
    fun aRoundTopIsCurvedAndALedgeIsFlat() {
        val p = Printer().say("M83").say("G90")
        // A post on a wide foot, then half a ball.
        for (n in 1..10) p.layer(n).circle(12f - 0.21f)
        for (n in 11..40) p.layer(n).circle(8f - 0.21f)
        for (n in 1..38) p.layer(40 + n).circle(kotlin.math.sqrt(64 - (n - 0.5f) * (n - 0.5f) * 0.04f) - 0.21f)
        val mesh = p.solid().single().mesh
        val round = 48 / (2 * PI) * sin(2 * PI / 48) // the circles here have 48 corners
        val expected = round * PI * (144 * 2 + 64 * 6 + 2 * 512 / 3.0)
        assertEquals(expected.toFloat(), mesh.volume, 25f)
        // The foot's top is one flat face: nothing of the mesh hangs between 2 mm and the post.
        val heights = (0 until mesh.positions.size / 3).map { mesh.positions[it * 3 + 2] to kotlin.math.hypot(mesh.positions[it * 3] - 100, mesh.positions[it * 3 + 1] - 100) }
        assertTrue(heights.none { (z, r) -> r in 8.3f..11.7f && z > 0.01f })
        assertTrue(heights.all { (z, r) -> r < 8.3f || z <= 2.001f })
    }

    @Test
    fun eachThingOfThePlateComesBackByItsName() {
        val p = Printer().say("M83").say("G90")
        for (n in 1..5) {
            p.layer(n)
            // OrcaSlicer closes the number after it has opened the next name.
            p.say("; printing object knob.stl id:0 copy 0").say("; start printing object, unique label id: 45").circle(5f)
            p.say("; stop printing object knob.stl id:0 copy 0").say("; printing object lid.stl id:1 copy 0").say("; stop printing object, unique label id: 45")
            p.say("; start printing object, unique label id: 56").circle(8f, cx = 130f).say("; stop printing object lid.stl id:1 copy 0")
        }
        val parts = p.solid()
        assertEquals(listOf("knob.stl id:0 copy 0", "lid.stl id:1 copy 0"), parts.map { it.name })
        assertEquals(10.42f, parts[0].mesh.bounds.size.x, 0.03f)
        assertEquals(16.42f, parts[1].mesh.bounds.size.x, 0.03f)
        // Bambu Studio only has the numbers.
        val q = Printer().say("M83").say("G90").layer(1).say("; start printing object, unique label id: 45").circle(5f).say("; stop printing object, unique label id: 45")
        assertEquals("#45", q.layer(2).solid().single().name)
    }

    @Test
    fun aSlantedSeamThatRunsOverItsBeginningIsStillOneRing() {
        val p = Printer().say("M83").say("G90")
        for (n in 1..5) {
            val z = n * 0.2f
            p.layer(n).say("G1 X95 Y90 Z${z - 0.2f} F30000").say("; FEATURE: Outer wall").say("; LINE_WIDTH: 0.42")
            // Climbs to its layer over the first 8 mm, goes round, and over the same 8 mm again.
            for (k in 1..8) p.say("G1 X${95 + k} Y90 Z${z - 0.2f + k * 0.025f} E.1")
            p.say("G1 X110 Y90 E1").say("G1 X110 Y110 E1").say("G1 X90 Y110 E1").say("G1 X90 Y90 E1").say("G1 X95 Y90 E1")
            for (k in 1..8) p.say("G1 X${95 + k} Y90 E.05")
        }
        val mesh = p.solid().single().mesh
        assertEquals(20.42f, mesh.bounds.size.x, 0.02f)
        assertEquals(20.42f * 20.42f, mesh.volume, 4f)
    }

    @Test
    fun aVaseIsSolidAgain() {
        val p = Printer().say("; spiral_mode = 1").say("M83").say("G90").layer(1).circle(10f)
        p.say("G1 X110 Y100 Z0.2 F30000").say("; FEATURE: Outer wall").say("; LINE_WIDTH: 0.42")
        for (n in 2..30) {
            p.say("; CHANGE_LAYER").say("; LAYER_HEIGHT: 0.2")
            for (k in 1..48) p.say("G1 X${100 + 10 * cos(2 * PI * k / 48)} Y${100 + 10 * sin(2 * PI * k / 48)} Z${0.2 * (n - 1) + 0.2 * k / 48} E.1")
        }
        val mesh = p.solid().single().mesh
        assertEquals((PI * 10.21 * 10.21 * 6).toFloat(), mesh.volume, 25f)
    }

    @Test
    fun aCircleOfOneArcStaysRound() {
        val p = Printer().say("M83").say("G90")
        for (n in 1..3) p.layer(n).say("G1 X149.79 Y100 F30000").say("; FEATURE: Outer wall").say("; LINE_WIDTH: 0.42").say("G3 X50.21 Y100 I-49.79 J0 E3").say("G3 X149.79 Y100 I49.79 J0 E3")
        val mesh = p.solid().single().mesh
        assertEquals((PI * 2500 * 0.6).toFloat(), mesh.volume, 3f)
    }

    @Test
    fun curasLayersMeetThoughItOnlySaysTheirHeightOnce() {
        val p = Printer().say(";Layer height: 0.3").say("M83").say("G90")
        for (n in 1..10) {
            p.say(";LAYER:${n - 1}").say("G1 X90.4 Y90.4 Z${n * 0.3f} F9000").say(";TYPE:WALL-OUTER")
            // 0.8 mm wide: 0.8 x 0.3 x 19.2 mm of it is 1.916 mm of filament.
            for ((x, y) in listOf(109.6f to 90.4f, 109.6f to 109.6f, 90.4f to 109.6f, 90.4f to 90.4f)) p.say("G1 X$x Y$y E1.916")
        }
        val mesh = p.solid().single().mesh
        assertEquals(1200f, mesh.volume, 3f)
        assertTrue(mesh.triangleCount <= 12, "${mesh.triangleCount} triangles")
    }

    @Test
    fun aPrintOnARaftStartsWhereItDoes() {
        val p = Printer().say("M83").say("G90")
        for (n in 1..5) p.layer(n).square(12f, "Support")
        for (n in 6..15) p.layer(n).square(9.79f)
        val box = p.solid().single().mesh.bounds
        assertEquals(1f, box.min.z, 0.001f)
        assertEquals(2f, box.size.z, 0.001f)
    }

    @Test
    fun aTriangleThatClosesExactlyIsThere() {
        val p = Printer().say("M83").say("G90")
        for (n in 1..5) p.layer(n).loop(listOf(90f to 90f, 110f to 90f, 100f to 110f), gap = false)
        assertTrue(p.solid().single().mesh.volume > 200f)
    }

    @Test
    fun eachThingKnowsItsFilament() {
        // As Bambu Studio writes it: the first filament is only said to be used, the next ones are changed to.
        val p = Printer().say("; filament: 2,3").say("; filament_colour = #0A2989;#FFFFFF;#C12E1F;#000000").say("; filament_type = PLA;PLA;PETG;PETG").say("M83").say("G90")
        p.layer(1).say("; printing object rear.stl id:0 copy 0").circle(5f).say("; stop printing object rear.stl id:0 copy 0")
        p.say("M620 S2A").say("T2").say("; printing object front.stl id:1 copy 0").circle(8f, cx = 130f).say("; stop printing object front.stl id:1 copy 0")
        assertEquals(listOf(FilamentWish("PLA", "#FFFFFF"), FilamentWish("PETG", "#C12E1F")), p.say("T65535").layer(2).solid().map { it.filament })
        assertEquals(null, Printer().say("M83").say("G90").layer(1).circle(5f).solid().single().filament)
    }

    @Test
    fun threeWallsOverAirAreOneEdge() {
        val p = Printer().say("; wall_loops = 3").say("M83").say("G90")
        for (n in 1..4) p.layer(n).square(9.79f)
        // A wide cap on the post, with a hole in it: every one of its walls runs over air.
        p.layer(5)
        for (k in 0..2) p.square(19.79f - k * 0.4f, "Overhang wall")
        for (k in 2 downTo 0) p.circle(4.21f + k * 0.4f, "Overhang wall")
        for (n in 6..8) p.layer(n).square(19.79f).circle(4.21f)
        val parts = p.solid().single().mesh
        // The post, and the cap from its first layer on (a hundredth of a millimetre into the post).
        assertEquals((0.8f * 400 + 0.81f * (1600 - PI * 16)).toFloat(), parts.volume, 4f)
    }

    @Test
    fun aRowOfSmallSpikesStaysARow() {
        // Four cones side by side, printed in another order on every layer, all about the same size.
        val p = Printer().say("M83").say("G90")
        for (n in 1..20) {
            p.layer(n)
            for (k in listOf(0, 1, 2, 3).let { if (n % 2 == 0) it.reversed() else it }) p.circle(2.6f - n * 0.1f + k * 0.0001f * (n % 3 - 1), cx = 100f + k * 5.5f)
        }
        val mesh = p.solid().single().mesh
        val each = (1..20).sumOf { n -> PI * (2.81 - n * 0.1) * (2.81 - n * 0.1) * 0.2 } * 0.997
        assertEquals((each * 4).toFloat(), mesh.volume, 4f)
        // Nothing between them: every corner belongs to a cone.
        assertTrue((0 until mesh.positions.size / 3).all { i -> (0..3).any { k -> kotlin.math.hypot(mesh.positions[i * 3] - 100 - k * 5.5f, mesh.positions[i * 3 + 1] - 100) < 2.9f } })
    }

    @Test
    fun aBigDomeIsNotFlattened() {
        val p = Printer().say("M83").say("G90")
        for (n in 1..200) p.layer(n).circle(kotlin.math.sqrt(2500 - (n - 0.5f) * (n - 0.5f) * 0.04f) - 0.21f)
        val mesh = p.solid().single().mesh
        // Halfway between any two heights it has corners at, its side is still where the ball is.
        val rim = (0 until mesh.positions.size / 3).map { mesh.positions[it * 3 + 2] to kotlin.math.hypot(mesh.positions[it * 3] - 100, mesh.positions[it * 3 + 1] - 100) }
            .groupBy({ (it.first * 100).toInt() }, { it.second }).map { (z, r) -> z / 100f to r.max() }.sortedBy { it.first }
        for ((a, b) in rim.zipWithNext()) {
            if (a.first < 0.15f || b.first > 39.8f) continue
            val z = (a.first + b.first) / 2
            assertEquals(kotlin.math.sqrt(2500 - z * z), (a.second + b.second) / 2, 0.06f, "at $z mm")
        }
    }

    @Test
    fun aThinWallOfOneLineIsKept() {
        val p = Printer().say("M83").say("G90")
        for (n in 1..5) p.layer(n).say("G1 X90 Y100 F30000").say("; FEATURE: Outer wall").say("; LINE_WIDTH: 0.5").say("G1 X110 Y100 E1").say("G1 X110 Y101 F30000")
        val box = p.solid().single().mesh.bounds
        assertEquals(20.5f, box.max.x - box.min.x, 0.02f)
        assertEquals(0.5f, box.max.y - box.min.y, 0.02f)
    }

    @Test
    fun wallsOverAirAreToldFromTheInnerOnesBesideThem() {
        val p = Printer().say("M83").say("G90")
        for (n in 1..4) p.layer(n).square(9.79f)
        // A ledge: both its walls run over air, and the file calls both "Overhang wall".
        p.layer(5).square(14.79f, "Overhang wall").square(14.37f, "Overhang wall")
        val mesh = p.solid().single().mesh
        assertEquals(30f, mesh.bounds.size.x, 0.02f)
        assertTrue(abs(mesh.volume - (0.8f * 400 + 0.2f * 900)) < 15f, "${mesh.volume}")
    }
}
