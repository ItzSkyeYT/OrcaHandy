package dev.skye.orcahandy.app.ui

import dev.skye.orcahandy.core.camera.CameraKind
import dev.skye.orcahandy.core.camera.CustomCamera
import org.junit.Assert.assertEquals
import org.junit.Test

class CameraDeckTest {
    private fun camera(name: String): CameraSource =
        CameraSource.Custom(CustomCamera(id = name, name = name, kind = CameraKind.RTSP, url = "rtsp://camera.invalid/$name"))

    private fun page(name: String, source: CameraSource?) = CameraPage(name, name, null, source, if (source == null) "not here" else null)

    private val a = camera("a")
    private val b = camera("b")
    private val c = camera("c")
    private val d = camera("d")

    @Test
    fun keepsTheCameraOnScreenAndItsNeighbours() {
        val pages = listOf(page("a", a), page("b", b), page("c", c), page("d", d))
        assertEquals(listOf(b, c, a), keptCameraSources(pages, 1))
    }

    @Test
    fun theLastPageAlsoKeepsTheFirstForTheFullscreenSwitch() {
        val pages = listOf(page("a", a), page("b", b), page("c", c), page("d", d))
        // The pager has nothing after d, but the fullscreen switch goes round to a.
        assertEquals(listOf(d, c, a), keptCameraSources(pages, 3))
    }

    @Test
    fun neverMoreThanThree() {
        // The next page has no camera, so the switch's next one would be a fourth.
        val pages = listOf(page("a", a), page("b", b), page("none", null), page("c", c), page("d", d))
        assertEquals(listOf(b, a, c), keptCameraSources(pages, 1))
    }

    @Test
    fun aPageWithoutACameraKeepsOnlyTheCameraNextToIt() {
        // b is two pages away, and the switch from here goes to a.
        val pages = listOf(page("none", null), page("a", a), page("b", b))
        assertEquals(listOf(a), keptCameraSources(pages, 0))
    }

    @Test
    fun twoCamerasAreBothKeptOnce() {
        val pages = listOf(page("a", a), page("b", b))
        assertEquals(listOf(a, b), keptCameraSources(pages, 0))
        assertEquals(listOf(b, a), keptCameraSources(pages, 1))
    }

    @Test
    fun anEmptyDeckKeepsNothing() {
        assertEquals(emptyList<CameraSource>(), keptCameraSources(emptyList(), 0))
    }
}
