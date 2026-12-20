package dev.skye.orcahandy.core.camera

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CameraWallTest {
    private val bedCam = CustomCamera("bed", "Bed cam", CameraKind.MJPEG, "http://192.0.2.10:4444/video", printerId = "p2s")
    private val garage = CustomCamera("garage", "Garage", CameraKind.RTSP, "rtsp://192.0.2.11/live", groupId = "g")
    private val config = CameraConfig(groups = listOf(CameraGroup("g", "Shed")), cameras = listOf(bedCam, garage))
    private val printers = listOf("p2s" to "Workshop P2S")

    private fun ids(c: CameraConfig, wall: String = c.currentWall) = c.wallTiles(printers, wall).map { it.entry.id }

    @Test
    fun printersComeFirstUnderTheirOwnNames() {
        val tiles = config.wallTiles(printers)
        assertEquals(listOf("p2s/builtin", "bed", "garage"), tiles.map { it.entry.id })
        assertEquals("Workshop P2S", tiles.first().entry.name)
        assertTrue(tiles.all { it.size == TileSize.MEDIUM && !it.hidden })
    }

    @Test
    fun aWallKeepsItsOrderSizesAndHiddenCameras() {
        val arranged = config
            .withWallOrder(CameraConfig.DEFAULT_WALL, listOf("garage", "p2s/builtin"))
            .withTileSize(CameraConfig.DEFAULT_WALL, "garage", TileSize.LARGE)
            .withTileHidden(CameraConfig.DEFAULT_WALL, "bed", true)
        val tiles = arranged.wallTiles(printers)
        assertEquals(listOf("garage", "p2s/builtin", "bed"), tiles.map { it.entry.id })
        assertEquals(TileSize.LARGE, tiles[0].size)
        assertTrue(tiles[2].hidden)
        // A new camera joins at the end by itself.
        val more = arranged.withCamera(CustomCamera("cam", "Cam", CameraKind.RTSP, "rtsp://192.0.2.12:8554/live", printerId = "p2s"))
        assertEquals("cam", ids(more).last())
    }

    @Test
    fun severalWallsAndTheDefaultStays() {
        val printing = CameraWall("w1", "Printing", hidden = setOf("garage"))
        val two = config.withWall(printing).withCurrentWall("w1")
        assertEquals("w1", two.currentWall)
        assertTrue(two.wallTiles(printers).first { it.entry.id == "garage" }.hidden)
        assertFalse(two.wallTiles(printers, CameraConfig.DEFAULT_WALL).first { it.entry.id == "garage" }.hidden)
        val back = two.withoutWall("w1")
        assertEquals(CameraConfig.DEFAULT_WALL, back.currentWall)
        assertEquals(1, back.walls.size)
        assertEquals(back, back.withoutWall(CameraConfig.DEFAULT_WALL))
        assertEquals(back, back.withCurrentWall("nope"))
    }

    @Test
    fun wallsAreKept() {
        val arranged = config
            .withWall(CameraWall("w1", "Printing", order = listOf("bed"), sizes = mapOf("bed" to TileSize.SMALL), hidden = setOf("garage")))
            .withCurrentWall("w1")
            .withTileSize(CameraConfig.DEFAULT_WALL, "garage", TileSize.LARGE)
        val back = CameraConfigCodec.decode(CameraConfigCodec.encode(arranged))
        assertEquals(arranged.walls, back.walls)
        assertEquals("w1", back.currentWall)
    }

    @Test
    fun aConfigSavedBeforeWallsGetsTheDefaultWall() {
        val old = """{"v":1,"wall_layout":"CARDS","wall_hidden":[],"groups":[],"cameras":[],"printers":[]}"""
        val back = CameraConfigCodec.decode(old)
        assertEquals(listOf(CameraWall(CameraConfig.DEFAULT_WALL, "All cameras")), back.walls)
        assertEquals(CameraConfig.DEFAULT_WALL, back.currentWall)
    }
}
