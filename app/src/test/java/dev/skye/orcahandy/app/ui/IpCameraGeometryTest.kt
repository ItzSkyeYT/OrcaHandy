package dev.skye.orcahandy.app.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import dev.skye.orcahandy.app.ui.IpCameraController.Companion.clampView
import dev.skye.orcahandy.app.ui.IpCameraController.Companion.frameOf
import dev.skye.orcahandy.app.ui.IpCameraController.Companion.place
import dev.skye.orcahandy.app.ui.IpCameraController.Companion.viewOf
import dev.skye.orcahandy.app.ui.IpCameraController.View
import dev.skye.orcahandy.core.camera.IpCameraControl.Lens
import org.junit.Assert.assertEquals
import org.junit.Test

class IpCameraGeometryTest {
    // A 4:3 picture fitted in a portrait phone screen, as in fullscreen.
    private val picture = IntSize(1080, 810)
    private val screen = IntSize(1080, 2400)
    private val eps = 1e-3f

    private fun assertView(expected: View, actual: View) {
        assertEquals(expected.u, actual.u, eps)
        assertEquals(expected.v, actual.v, eps)
        assertEquals(expected.m, actual.m, eps)
    }

    @Test
    fun aViewSurvivesBeingPlacedAndReadBackOnEitherLens() {
        val view = View(0.48f, 0.43f, 3.1f)
        for (lens in Lens.entries) {
            val (scale, offset) = place(view, lens, picture)
            assertView(view, viewOf(scale, offset, lens, picture))
        }
    }

    @Test
    fun theMainLensesWholePictureIsItsOwnZoomOfOne() {
        val main = frameOf(Lens.MAIN)
        val whole = View(main.middleX, main.middleY, 1f / main.size)
        val (scale, offset) = place(whole, Lens.MAIN, picture)
        assertEquals(1f, scale, eps)
        assertEquals(0f, offset.x, 0.5f)
        assertEquals(0f, offset.y, 0.5f)
    }

    @Test
    fun bothLensesPutTheSameSpotInTheMiddleOfTheScreen() {
        // The spot of the ultrawide picture under the screen's middle, from each lens's placement.
        val view = View(0.5f, 0.45f, 2.6f)
        for (lens in Lens.entries) {
            val (scale, offset) = place(view, lens, picture)
            val frame = frameOf(lens)
            // The screen's middle in the lens's own picture (fractions), then in the ultrawide's.
            val inLens = Offset(0.5f - offset.x / (picture.width * scale), 0.5f - offset.y / (picture.height * scale))
            assertEquals(view.u, frame.left + inLens.x * frame.size, eps)
            assertEquals(view.v, frame.top + inLens.y * frame.size, eps)
        }
    }

    @Test
    fun aMeasuredGeometryKeepsTheHeldFrameStillAndLinesTheNewLensUpWithIt() {
        // The main lens was shown by the fitted geometry; a switch to the ultrawide measured it elsewhere.
        val fitted = frameOf(Lens.MAIN)
        val measured = IpCameraController.LensFrame(fitted.left + 0.008f, fitted.top - 0.006f, fitted.size * 1.012f)
        val (heldScale, heldOffset) = place(View(0.52f, 0.47f, 3f), Lens.MAIN, picture, fitted)
        // The held main frame stays put on screen; the view behind it is read back with the measurement.
        val view = viewOf(heldScale, heldOffset, Lens.MAIN, picture, measured)
        val (again, againOffset) = place(view, Lens.MAIN, picture, measured)
        assertEquals(heldScale, again, eps)
        assertEquals(heldOffset.x, againOffset.x, 0.5f)
        assertEquals(heldOffset.y, againOffset.y, 0.5f)
        // And the ultrawide placed at that view shows, in the screen's middle, the spot the main frame shows there.
        val (wideScale, wideOffset) = place(view, Lens.ULTRAWIDE, picture, measured)
        val mainMiddle = Offset(0.5f - heldOffset.x / (picture.width * heldScale), 0.5f - heldOffset.y / (picture.height * heldScale))
        val wideMiddle = Offset(0.5f - wideOffset.x / (picture.width * wideScale), 0.5f - wideOffset.y / (picture.height * wideScale))
        assertEquals(measured.left + mainMiddle.x * measured.size, wideMiddle.x, eps)
        assertEquals(measured.top + mainMiddle.y * measured.size, wideMiddle.y, eps)
    }

    @Test
    fun goingToTheMainLensFromTheWholeUltrawideGlidesToTheMainLensesWholePicture() {
        val main = frameOf(Lens.MAIN)
        val target = clampView(View(0.5f, 0.5f, 1f), Lens.MAIN, picture, screen)
        assertEquals(1f / main.size, target.m, eps)
        // A portrait screen is taller than the picture: centred along the height, which it doesn't fill.
        assertEquals(main.middleY, target.v, eps)
        assertEquals(main.middleX, target.u, eps)
    }

    @Test
    fun aViewAlreadyInsideTheMainLensStaysPut() {
        val main = frameOf(Lens.MAIN)
        val inside = View(main.middleX + 0.02f, main.middleY, 4f)
        val wide = IntSize(1080, 810) // a screen the picture fills, so the view can move sideways
        assertView(inside, clampView(inside, Lens.MAIN, picture, wide))
    }

    @Test
    fun theFocusRingLandsWhereATapThereWouldFocus() {
        val scale = 2.6f
        val offset = Offset(-140f, 95f)
        val at = IpCameraController.screenOf(0.31f, 0.62f, scale, offset, picture, screen)
        // The camera view's tap mapping (PrinterCameraView): undo the pan and zoom, then the picture's place.
        val centre = Offset(screen.width / 2f, screen.height / 2f)
        val local = (at - centre - offset) / scale + Offset(picture.width / 2f, picture.height / 2f)
        assertEquals(0.31f, local.x / picture.width, eps)
        assertEquals(0.62f, local.y / picture.height, eps)
    }

    @Test
    fun zoomStopsAtEightTimesTheUltrawide() {
        assertEquals(8f, clampView(View(0.5f, 0.5f, 20f), Lens.ULTRAWIDE, picture, picture).m, eps)
        assertEquals(1f, clampView(View(0.5f, 0.5f, 0.2f), Lens.ULTRAWIDE, picture, picture).m, eps)
    }
}
