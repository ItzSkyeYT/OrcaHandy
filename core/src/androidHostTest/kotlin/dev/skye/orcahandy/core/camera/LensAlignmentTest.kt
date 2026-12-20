package dev.skye.orcahandy.core.camera

import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class LensAlignmentTest {
    private val width = 480
    private val height = 360

    /** A scene with shapes and texture everywhere, as a continuous function of (u, v) in 0..1. */
    private class Scene(seed: Int) {
        private val random = Random(seed)
        private val blobs = List(90) { floatArrayOf(random.nextFloat(), random.nextFloat(), 0.01f + random.nextFloat() * 0.05f, random.nextFloat() * 120f - 60f) }
        private val waves = List(6) { floatArrayOf(4f + random.nextFloat() * 30f, 4f + random.nextFloat() * 30f, random.nextFloat() * 6f, 8f + random.nextFloat() * 14f) }

        fun at(u: Float, v: Float): Float {
            var value = 110f
            for (b in blobs) {
                val du = u - b[0]
                val dv = v - b[1]
                val d2 = (du * du + dv * dv) / (b[2] * b[2])
                value += b[3] * exp(-d2 * d2).toFloat()
            }
            for (w in waves) value += w[3] * sin(2 * PI * (w[0] * u + w[1] * v) + w[2]).toFloat()
            return value
        }
    }

    private fun wideOf(scene: Scene) = GrayImage(width, height, FloatArray(width * height) { i ->
        scene.at((i % width + 0.5f) / width, (i / width + 0.5f) / height)
    })

    /** What the narrow lens sees: [frame] of the scene, brighter and with a different curve, plus noise. */
    private fun narrowOf(scene: Scene, frame: LensAlignment.Frame, seed: Int = 7): GrayImage {
        val random = Random(seed)
        return GrayImage(width, height, FloatArray(width * height) { i ->
            val u = frame.left + frame.size * (i % width + 0.5f) / width
            val v = frame.top + frame.size * (i / width + 0.5f) / height
            val base = scene.at(u, v).coerceIn(0f, 255f) / 255f
            255f * base.toDouble().pow(0.7).toFloat() * 0.9f + 12f + (random.nextFloat() - 0.5f) * 6f
        })
    }

    // A phone's fitted geometry and a nearby "true" one, as at another bed depth.
    private val fitted = LensAlignment.Frame(0.2568f, 0.2195f, 0.4930f)
    private val actual = LensAlignment.Frame(0.2642f, 0.2111f, 0.5010f)

    @Test
    fun findsWhereTheNarrowLensReallyIs() {
        val scene = Scene(1)
        val result = LensAlignment.locate(wideOf(scene), narrowOf(scene, actual), fitted)
        assertNotNull(result)
        result!!
        assertEquals(actual.left, result.frame.left, 0.002f)
        assertEquals(actual.top, result.frame.top, 0.002f)
        assertEquals(actual.size, result.frame.size, 0.003f)
    }

    @Test
    fun theFittedPlaceIsFoundWhenItIsRight() {
        val scene = Scene(2)
        val result = LensAlignment.locate(wideOf(scene), narrowOf(scene, fitted), fitted)!!
        assertEquals(fitted.left, result.frame.left, 0.002f)
        assertEquals(fitted.top, result.frame.top, 0.002f)
        assertEquals(fitted.size, result.frame.size, 0.003f)
    }

    @Test
    fun oneMatchIsQuick() {
        val scene = Scene(5)
        val wide = wideOf(scene)
        val narrow = narrowOf(scene, actual)
        repeat(3) { LensAlignment.locate(wide, narrow, fitted) } // warm up the JIT
        val start = System.nanoTime()
        repeat(5) { LensAlignment.locate(wide, narrow, fitted) }
        val ms = (System.nanoTime() - start) / 5 / 1_000_000
        println("LensAlignment.locate: $ms ms per match")
        // Generous for a test machine: on the phone it runs while the new lens's first frames come in.
        org.junit.Assert.assertTrue("took $ms ms", ms < 400)
    }

    @Test
    fun aDarkFlatSceneGivesNoAnswer() {
        val dark = GrayImage(width, height, FloatArray(width * height) { 1f + (it % 3) * 0.1f })
        assertNull(LensAlignment.locate(dark, dark, fitted))
    }

    @Test
    fun twoDifferentScenesDoNotMatch() {
        assertNull(LensAlignment.locate(wideOf(Scene(3)), narrowOf(Scene(4), actual), fitted))
    }
}
