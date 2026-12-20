package dev.skye.orcahandy.core

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class AmsPictureTest {
    private val size = AmsPicture.WIDTH * AmsPicture.HEIGHT
    private fun grey(v: Int) = 0xFF000000.toInt() or (v shl 16) or (v shl 8) or v
    private fun layer(v: Int) = IntArray(size) { grey(v) }

    /** Flat layers: empty 10, black 30, the light of white filament 231 (its own colour, E7), tubes 40, glow 200, bare 50. */
    private val layers = AmsPicture.Layers(layer(10), layer(30), layer(231), layer(40), layer(200), layer(50))
    private val dark = AmsPicture.Layers(layer(10), layer(0), layer(231), layer(0), layer(200), layer(50))

    /** A level's sheet: black spools 60, their light 120 (external ones 70 and 130), each plus its hundreds of grams. */
    private fun sheet(grams: Int) = AmsPicture.Level(
        IntArray(AmsPicture.Level.WIDTH * AmsPicture.Level.HEIGHT) { i ->
            val x = i % AmsPicture.Level.WIDTH
            val y = i / AmsPicture.Level.WIDTH
            grey(
                when {
                    x < 666 -> if (y < 256) 60 else 120
                    x < 844 -> 70
                    else -> 130
                } + grams / 100,
            )
        },
    )

    private val asked = mutableListOf<Int>()
    private fun mix(layers: AmsPicture.Layers, look: AmsLook) = AmsPicture.mix(layers, look) { asked += it; sheet(it) }

    private fun at(x: Int, y: Int) = (y - AmsPicture.TOP) * AmsPicture.WIDTH + (x - AmsPicture.LEFT)
    private fun slotX(i: Int) = (AmsPicture.COLUMN + AmsPicture.PITCH * i).toInt() - 10
    private fun spool(vararg colours: Int) = SpoolLook(colours.toList())
    private fun rgb(p: Int) = p and 0xFFFFFF

    private val slotY = 300
    private val ext = at(1145, 400)
    private val amsTube = at(560, 695)
    private val toolTube = at(704, 730)
    private val extTube = at(900, 695)

    @Test
    fun aSpoolOverNoLightShowsItsOwnColour() {
        // With nothing but the filament's own light, what comes out is the colour that went in: any colour.
        for (colour in listOf(0x000000, 0x0A2989, 0x3C7F5B, 0xFEC600, 0x123456, 0xC12E1F, 0xFFFFFF)) {
            val pixel = mix(dark, AmsLook(null, spool(colour)))[ext]
            for (shift in listOf(16, 8, 0)) {
                val want = (colour shr shift) and 0xFF
                val got = (pixel shr shift) and 0xFF
                assertTrue(kotlin.math.abs(want - got) <= 1, "${colour.toString(16)} came out as ${rgb(pixel).toString(16)}")
            }
        }
    }

    @Test
    fun behindTheLidPaleColoursAreLiftedAndDarkOnesStay() {
        fun inSlot(colour: Int) = mix(dark, AmsLook(List(4) { spool(colour) }, null))[at(slotX(1), slotY)]
        for (colour in listOf(0x000000, 0x161616, 0x0A2989)) {
            for (shift in listOf(16, 8, 0)) assertTrue(kotlin.math.abs(((colour shr shift) and 0xFF) - ((inSlot(colour) shr shift) and 0xFF)) <= 3, colour.toString(16))
        }
        // Light behind the lid is dim (here a quarter of what reaches the white spool of the renders).
        val dim = AmsPicture.Layers(layer(10), layer(0), layer(125), layer(0), layer(0), layer(0))
        val white = mix(dim, AmsLook(List(4) { spool(0xFFFFFF) }, null))[at(slotX(1), slotY)] and 0xFF
        val grey = mix(dim, AmsLook(List(4) { spool(0xBCBCBC) }, null))[at(slotX(1), slotY)] and 0xFF
        assertTrue(white > 170, "white is clearly lighter than the light alone: $white")
        assertTrue(white - grey > 40, "white and light grey are told apart: $white, $grey")
    }

    @Test
    fun anEmptySlotIsTheEmptyPictureAndLeavesItsNeighboursAlone() {
        val p = mix(layers, AmsLook(listOf(spool(0xFF0000), null, spool(0x00FF00), null), null))
        assertEquals(grey(10), p[at(slotX(1), slotY)])
        assertEquals(grey(10), p[at(slotX(3), slotY)])
        assertNotEquals(grey(10), p[at(slotX(0), slotY)])
        assertNotEquals(grey(10), p[at(slotX(2), slotY)])
    }

    @Test
    fun theSlotsMeetWithoutAGapOrAnOverlap() {
        for (i in 0 until 3) assertEquals(AmsPicture.slotPart(i).right, AmsPicture.slotPart(i + 1).left)
        for (part in (0..3).map(AmsPicture::slotPart) + AmsPicture.external + AmsPicture.ams + AmsPicture.externalDrop + AmsPicture.toolTube) {
            assertTrue(part.left >= AmsPicture.LEFT && part.right <= AmsPicture.LEFT + AmsPicture.WIDTH)
            assertTrue(part.top >= AmsPicture.TOP && part.bottom <= AmsPicture.TOP + AmsPicture.HEIGHT)
        }
    }

    @Test
    fun aRollNobodyRecognisedIsBare() {
        val bare = SpoolLook(emptyList())
        val p = mix(layers, AmsLook(listOf(bare, spool(0xFF0000), null, null), bare))
        assertEquals(grey(50), p[at(slotX(0), slotY)])
        assertEquals(grey(50), p[ext])
        assertNotEquals(grey(50), p[at(slotX(1), slotY)])
        assertEquals(grey(10), p[at(slotX(2), slotY)], "an empty slot has no roll at all")
        val picked = mix(layers, AmsLook(null, bare.copy(chosen = true)))
        assertTrue((picked[ext] and 0xFF) > 150, "its rims light up when picked")
    }

    @Test
    fun onlyThePickedSpoolGlows() {
        val plain = mix(layers, AmsLook(List(4) { spool(0x202020) }, spool(0x202020)))
        val picked = mix(layers, AmsLook(List(4) { SpoolLook(listOf(0x202020), chosen = it == 2) }, spool(0x202020)))
        assertTrue((picked[at(slotX(2), slotY)] and 0xFF) > (plain[at(slotX(2), slotY)] and 0xFF) + 50)
        assertEquals(plain[at(slotX(1), slotY)], picked[at(slotX(1), slotY)])
        assertEquals(plain[ext], picked[ext])
    }

    @Test
    fun theFilamentRunsFromItsOwnSpoolToTheToolhead() {
        val spools = List(4) { spool(0xFFFFFF) }
        val fromAms = mix(layers, AmsLook(spools, spool(0xFFFFFF), LoadedLook(0xFF0000, fromExternal = false)))
        assertTrue(red(fromAms[amsTube]) > 200 && red(fromAms[toolTube]) > 200)
        assertEquals(grey(10), fromAms[extTube])
        val fromExternal = mix(layers, AmsLook(spools, spool(0xFFFFFF), LoadedLook(0xFF0000, fromExternal = true)))
        assertTrue(red(fromExternal[extTube]) > 200 && red(fromExternal[toolTube]) > 200)
        assertEquals(grey(10), fromExternal[amsTube])
        // The external tube starts right under its roll: it doesn't take the filament's colour by itself.
        val start = at(1156, 610)
        assertTrue(red(fromExternal[start]) > 200)
        assertEquals(grey(10), fromAms[start])
        val nothing = mix(layers, AmsLook(spools, spool(0xFFFFFF)))
        assertEquals(grey(10), nothing[toolTube])
    }

    @Test
    fun withoutAnAmsOrAnExternalSpoolTheirPlaceIsBare() {
        val noAms = mix(layers, AmsLook(null, spool(0xFFFFFF)))
        assertEquals(AmsPicture.BACKGROUND, noAms[at(slotX(1), 500)])
        assertEquals(AmsPicture.BACKGROUND, noAms[amsTube])
        assertNotEquals(AmsPicture.BACKGROUND, noAms[extTube])
        val noExternal = mix(layers, AmsLook(List(4) { null }, null))
        assertEquals(AmsPicture.BACKGROUND, noExternal[ext])
        assertEquals(AmsPicture.BACKGROUND, noExternal[extTube])
        assertNotEquals(AmsPicture.BACKGROUND, noExternal[amsTube])
    }

    @Test
    fun aMultiColourSpoolShowsItsColoursSideBySide() {
        val colours = listOf(0xFF0000, 0x00FF00, 0x0000FF)
        assertEquals(0xFF0000, AmsPicture.colourAt(colours, 0.02f))
        assertEquals(0x00FF00, AmsPicture.colourAt(colours, 0.5f))
        assertEquals(0x0000FF, AmsPicture.colourAt(colours, 0.98f))
        // Outside the filament it stays the nearest one.
        assertEquals(0xFF0000, AmsPicture.colourAt(colours, -3f))
        assertEquals(0x0000FF, AmsPicture.colourAt(colours, 3f))
        // Where two meet they run into each other.
        val meeting = AmsPicture.colourAt(colours, 1f / 3f)
        assertTrue(red(meeting) in 100..155 && ((meeting shr 8) and 0xFF) in 100..155)
    }

    @Test
    fun theLayersStayAsTheyWere() {
        val before = layers.empty.copyOf()
        mix(layers, AmsLook(List(4) { spool(0xFFFFFF) }, null, LoadedLook(0xFFFFFF, false)))
        assertContentEquals(before, layers.empty)
    }

    @Test
    fun theNearestRenderByGrams() {
        assertEquals(null, AmsPicture.levelOf(null))
        assertEquals(null, AmsPicture.levelOf(1000))
        assertEquals(null, AmsPicture.levelOf(3000))
        assertEquals(null, AmsPicture.levelOf(950))
        assertEquals(900, AmsPicture.levelOf(949))
        // A full 250 g roll has as much on it as a quarter of a 1 kg one.
        assertTrue(AmsPicture.levelOf(250) in listOf(200, 300))
        assertEquals(100, AmsPicture.levelOf(120))
        assertEquals(30, AmsPicture.levelOf(0))
    }

    @Test
    fun aUsedRollComesFromItsOwnRenderAndTheOthersDoNot() {
        val used = SpoolLook(listOf(0x000000), level = 300)
        val p = mix(layers, AmsLook(listOf(used, spool(0x000000), null, null), used))
        assertEquals(grey(63), p[at(slotX(0), slotY)])
        assertEquals(grey(30), p[at(slotX(1), slotY)])
        assertEquals(grey(10), p[at(slotX(2), slotY)])
        assertEquals(grey(73), p[ext])
        assertEquals(setOf(300), asked.toSet())
    }

    @Test
    fun theLessOnARollTheLowerItsFilamentStarts() {
        val tops = (listOf<Int?>(null) + AmsPicture.LEVELS.reversed()).map { AmsPicture.topOf(SpoolLook(listOf(0), level = it)) }
        assertEquals(tops.sorted(), tops)
        assertTrue(tops.first() in 234f..238f && tops.last() < AmsPicture.topOf(SpoolLook(emptyList())))
    }

    private fun red(p: Int) = (p shr 16) and 0xFF
}
