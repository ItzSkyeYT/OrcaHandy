package dev.skye.orcahandy.cam

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CamLensesTest {
    @Test
    fun aTypicalPhonesThreeLenses() {
        // Main: 6.3 mm on a 9.8 x 7.4 mm sensor (about 22 mm); ultrawide 1.8 mm on 5.6 x 4.2 (about 11 mm);
        // telephoto 7.9 mm on 4.0 x 3.0 (about 68 mm).
        val main = equivalentFocalLength(6.3f, 9.8f, 7.4f)
        val wide = equivalentFocalLength(1.8f, 5.6f, 4.2f)
        val tele = equivalentFocalLength(7.9f, 4.0f, 3.0f)
        assertEquals(22.3f, main, 0.2f)
        assertEquals("1x", lensLabel(relativeZoom(main, main)))
        assertEquals("0.5x", lensLabel(relativeZoom(wide, main)))
        assertEquals("3x", lensLabel(relativeZoom(tele, main)))
        assertEquals("10x", lensLabel(9.8f))
        assertEquals("0.6x", lensLabel(0.6f))
    }

    @Test
    fun theTelephotoInsideTheMainCameraGetsAButton() {
        // A Galaxy S10+'s logical main camera zooms 1x to 10x and holds its main lens (1x) and the telephoto (2x).
        assertTrue(hiddenLensReachable(2f, 1f, 10f))
        assertFalse("its own lens again", hiddenLensReachable(1f, 1f, 10f))
        assertFalse("a near twin of its own lens", hiddenLensReachable(1.3f, 1f, 10f))
        // An ultrawide inside it only when the camera can zoom out that far.
        assertTrue(hiddenLensReachable(0.5f, 0.5f, 10f))
        assertFalse(hiddenLensReachable(0.5f, 1f, 10f))
        assertFalse("beyond the zoom the camera allows", hiddenLensReachable(12f, 1f, 10f))
    }

    @Test
    fun aHotPhoneSendsLess() {
        assertEquals(listOf(1f, 1f, 0.6f, 0.35f, 0.2f, 0.2f, 0.2f), (0..6).map(::bitrateShareFor))
    }
}
