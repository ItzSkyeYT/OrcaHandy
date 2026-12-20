package dev.skye.orcahandy.camcore

import java.awt.Color
import java.awt.Font
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import javax.imageio.ImageIO
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Not a test: with CAM_DEMO=<seconds> in the environment, serves Cam's web page on 127.0.0.1:4444
 * (open access) with moving test pictures, to look at it in a browser. Skipped otherwise.
 */
class CamHttpServerDemo {
    @Test
    fun serveThePage() {
        val seconds = System.getenv("CAM_DEMO")?.toIntOrNull()
        assumeTrue(seconds != null)
        var lens = "0"
        var zoom = 1f
        var exposure = 0
        var torch = false
        val controls = object : CamControls {
            override fun status() = CamStatus(true, 1, 30, lens, listOf(CamLens("2", "0.5x", 0.5f, false), CamLens("0", "1x", 1f, true), CamLens("3", "3x", 3f, true)), zoom, exposure, torch, 1280, 720, 10)
            override fun setLens(id: String) = (id in setOf("0", "2", "3")).also { if (it) lens = id }
            override fun setZoom(ratio: Float) = true.also { zoom = ratio }
            override fun setExposure(ev: Int) = true.also { exposure = ev }
            override fun focusAt(x: Float, y: Float) = true
            override fun refocus() = true
            override fun setTorch(on: Boolean) = true.also { torch = on }
            override fun setWhiteBalance(mode: String) = true
        }
        CamHttpServer(CamAccess("demo-password-1234", open = true), controls, port = 4444, bind = InetAddress.getLoopbackAddress()).use { server ->
            server.start()
            val end = System.currentTimeMillis() + seconds!! * 1_000L
            var n = 0
            while (System.currentTimeMillis() < end) {
                val image = BufferedImage(1280, 720, BufferedImage.TYPE_INT_RGB)
                image.createGraphics().apply {
                    val shade = (128 + exposure * 10).coerceIn(0, 255)
                    color = Color(shade / 3, shade / 2, shade)
                    fillRect(0, 0, 1280, 720)
                    color = Color.ORANGE
                    fillOval(100 + (n * 15) % 1000, 300, 120, 120)
                    color = Color.WHITE
                    font = Font(Font.SANS_SERIF, Font.BOLD, 48)
                    drawString("Cam demo  lens $lens  zoom ${"%.1f".format(zoom)}  EV $exposure  frame $n", 60, 100)
                    dispose()
                }
                val out = ByteArrayOutputStream()
                ImageIO.write(image, "jpg", out)
                server.publishJpeg(out.toByteArray(), n * 100_000L)
                n++
                Thread.sleep(100)
            }
        }
    }
}
