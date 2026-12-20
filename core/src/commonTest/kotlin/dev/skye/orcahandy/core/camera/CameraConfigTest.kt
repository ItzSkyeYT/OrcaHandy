package dev.skye.orcahandy.core.camera

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CameraConfigTest {
    private fun cam(id: String, group: String? = null, printer: String? = null, kind: CameraKind = CameraKind.RTSP) =
        CustomCamera(id, "Camera $id", kind, "rtsp://192.0.2.10/$id", groupId = group, printerId = printer)

    private val sample = CameraConfig(
        groups = listOf(CameraGroup("g1", "Room"), CameraGroup("g2", "Garden")),
        cameras = listOf(cam("a", printer = "p1"), cam("b", printer = "p1"), cam("c", group = "g1"), cam("d", group = "g2"), cam("e", group = "g1")),
        printers = mapOf("p1" to PrinterCameraPrefs("p1", groupIds = listOf("g2", "g1"), defaultCameraId = "c")),
    )

    @Test
    fun theDeckIsBuiltInThenOwnThenGroupsInGroupOrder() {
        val deck = sample.deckFor("p1")
        assertEquals(listOf("builtin", "a", "b", "c", "e", "d"), deck.entries.map { it.id })
        // Groups follow the groups' own order (Room, then Garden), not the order they were ticked.
        assertEquals(listOf(null, null, null, "Room", "Room", "Garden"), deck.entries.map { it.groupName })
        assertEquals(3, deck.startIndex)
    }

    @Test
    fun aPrinterWithNothingSetUpHasOnlyItsOwnCamera() {
        val deck = sample.deckFor("p9")
        assertEquals(listOf("builtin"), deck.entries.map { it.id })
        assertEquals(0, deck.startIndex)
    }

    @Test
    fun aDefaultThatIsNoLongerThereFallsBackToTheBuiltInCamera() {
        val config = sample.withPrinterPrefs(PrinterCameraPrefs("p1", groupIds = listOf("g2"), defaultCameraId = "c"))
        assertEquals(0, config.deckFor("p1").startIndex)
    }

    @Test
    fun aCustomCameraCanBeTheDefault() {
        val config = sample.withPrinterPrefs(PrinterCameraPrefs("p1", defaultCameraId = "b"))
        val deck = config.deckFor("p1")
        assertEquals("b", deck.entries[deck.startIndex].id)
    }

    @Test
    fun deletingAGroupDeletesItsCamerasAndForgetsThemEverywhere() {
        val next = sample.withoutGroup("g1")
        assertEquals(listOf("g2"), next.groups.map { it.id })
        assertEquals(listOf("a", "b", "d"), next.cameras.map { it.id })
        assertEquals(listOf("g2"), next.prefsFor("p1").groupIds)
        assertNull(next.prefsFor("p1").defaultCameraId)
    }

    @Test
    fun removingAPrinterTakesItsOwnCamerasButLeavesSharedGroups() {
        val next = sample.withWallSectionShown(CameraConfig.sectionKey(printer = "p1"), shown = false).withoutPrinter("p1")
        assertEquals(listOf("c", "d", "e"), next.cameras.map { it.id })
        assertFalse("p1" in next.printers)
        assertTrue(next.wallHidden.isEmpty())
        assertEquals(2, next.groups.size)
    }

    @Test
    fun undoingARemovalPutsBackOnlyThatPrintersCamerasAndKeepsLaterChanges() {
        val before = sample.withWallSectionShown(CameraConfig.sectionKey(printer = "p1"), shown = false)
        // Removed, then another camera deleted meanwhile: the undo brings p1's back and keeps "d" gone.
        val later = before.withoutPrinter("p1").withoutCamera("d")
        val undone = later.withPrinterRestored("p1", before)
        assertEquals(setOf("a", "b", "c", "e"), undone.cameras.map { it.id }.toSet())
        assertEquals(before.prefsFor("p1"), undone.prefsFor("p1"))
        assertTrue(CameraConfig.sectionKey(printer = "p1") in undone.wallHidden)
    }

    @Test
    fun deletingACameraResetsADefaultThatPointedAtIt() {
        val next = sample.withoutCamera("c")
        assertNull(next.prefsFor("p1").defaultCameraId)
        assertFalse(next.cameras.any { it.id == "c" })
    }

    @Test
    fun groupsAndCamerasMoveWithinTheirOwnList() {
        assertEquals(listOf("g2", "g1"), sample.movedGroup("g1", +1).groups.map { it.id })
        assertEquals(listOf("g1", "g2"), sample.movedGroup("g1", -1).groups.map { it.id })
        val moved = sample.movedCamera("e", -1)
        // Only the two cameras of group g1 swap; the others stay put.
        assertEquals(listOf("a", "b", "e", "d", "c"), moved.cameras.map { it.id })
        assertEquals(listOf("b", "a"), sample.movedCamera("a", +1).camerasOfPrinter("p1").map { it.id })
    }

    @Test
    fun renamingAGroupKeepsItsPlace() {
        val renamed = sample.withGroup(CameraGroup("g1", "Living room"))
        assertEquals(listOf("Living room", "Garden"), renamed.groups.map { it.name })
    }

    @Test
    fun theWallListsGroupsThenPrintersAndSkipsWhatIsHidden() {
        val printers = listOf("p1" to "Printer one", "p2" to "Printer two")
        val all = sample.wallSections(printers)
        assertEquals(listOf("Room", "Garden", "Printer one", "Printer two"), all.map { it.title })
        assertEquals(listOf("p1/builtin", "a", "b"), all[2].entries.map { it.id })
        assertEquals(listOf("c", "e"), all[0].entries.map { it.id })

        val some = sample.withWallSectionShown(CameraConfig.sectionKey(group = "g2"), false)
            .withWallSectionShown(CameraConfig.sectionKey(printer = "p2"), false)
            .wallSections(printers)
        assertEquals(listOf("Room", "Printer one"), some.map { it.title })
    }

    @Test
    fun anEmptyGroupDoesNotAppearOnTheWall() {
        val config = sample.copy(groups = sample.groups + CameraGroup("g3", "Empty"))
        assertFalse(config.wallSections(emptyList()).any { it.title == "Empty" })
    }

    @Test
    fun theCodecKeepsEverythingIncludingSecrets() {
        val config = sample.copy(
            cameras = sample.cameras + CustomCamera(
                id = "z", name = "Door", kind = CameraKind.HLS, url = "https://cam.example/live.m3u8",
                username = "viewer", password = "pa\"ss\\word", trustSelfSigned = true, groupId = "g2",
            ),
            wallLayout = WallLayout.TILES,
            wallHidden = setOf("printer:p2"),
        )
        val back = CameraConfigCodec.decode(CameraConfigCodec.encode(config))
        assertEquals(config, back)
        assertEquals("pa\"ss\\word", back.camera("z")?.password)
    }

    @Test
    fun anEmptyConfigRoundTrips() {
        assertEquals(CameraConfig(), CameraConfigCodec.decode(CameraConfigCodec.encode(CameraConfig())))
    }

    @Test
    fun anUnknownVersionIsRefused() {
        kotlin.test.assertFailsWith<Exception> { CameraConfigCodec.decode("""{"v":2}""") }
    }

    @Test
    fun theTextFormNeverShowsSecrets() {
        val text = CustomCamera("x", "Door", CameraKind.RTSP, "rtsp://192.0.2.10/token123", password = "hunter2").toString()
        assertFalse(text.contains("hunter2"))
        assertFalse(text.contains("token123"))
        assertFalse(text.contains("192.0.2.10"))
    }

    @Test
    fun onlyRtspCamerasCanRecord() {
        assertTrue(cam("a").canRecord)
        assertFalse(cam("a", kind = CameraKind.MJPEG).canRecord)
        assertFalse(cam("a", kind = CameraKind.HLS).canRecord)
        assertFalse(cam("a", kind = CameraKind.SNAPSHOT).canRecord)
    }

    @Test
    fun aCamsPairingCodeIsKeptAndOldRecordsReadWithout() {
        val paired = cam("cam").copy(pairing = "orcahandy-cam://pair?v=2&name=Cam&host=192.0.2.7&rtsp=8554&http=4444&pw=ABCDEFGHJKMNPQRSTUVW")
        val config = CameraConfig(cameras = listOf(paired, cam("plain")))
        val read = CameraConfigCodec.decode(CameraConfigCodec.encode(config))
        assertEquals(paired.pairing, read.cameras.first { it.id == "cam" }.pairing)
        assertEquals("", read.cameras.first { it.id == "plain" }.pairing)
        // A camera without a code writes no field, so records stay as they were.
        assertFalse(CameraConfigCodec.encode(CameraConfig(cameras = listOf(cam("plain")))).contains("pairing"))
        assertFalse(paired.toString().contains("ABCDEFGH"))
    }

    @Test
    fun motionAlertsAreKeptPerCamAndOffByDefault() {
        val watched = cam("cam").copy(pairing = "orcahandy-cam://pair?v=2&name=Cam&host=192.0.2.7&pw=ABCDEFGHJKMNPQRSTUVW", motionAlerts = true)
        val read = CameraConfigCodec.decode(CameraConfigCodec.encode(CameraConfig(cameras = listOf(watched, cam("plain")))))
        assertTrue(read.cameras.first { it.id == "cam" }.motionAlerts)
        assertFalse(read.cameras.first { it.id == "plain" }.motionAlerts)
        assertFalse(CameraConfigCodec.encode(CameraConfig(cameras = listOf(cam("plain")))).contains("motion_alerts"))
    }

    @Test
    fun theAlertsTimesAreKeptAndAlwaysByDefault() {
        val times = AlertSchedule(listOf(AlertSchedule.Time(setOf(1, 2), 9 * 60, 17 * 60), AlertSchedule.Time(setOf(6), 22 * 60, 7 * 60)))
        val read = CameraConfigCodec.decode(CameraConfigCodec.encode(CameraConfig(cameras = listOf(cam("timed").copy(motionAlerts = true, motionSchedule = times), cam("plain").copy(motionAlerts = true)))))
        assertEquals(times, read.cameras.first { it.id == "timed" }.motionSchedule)
        assertEquals(null, read.cameras.first { it.id == "plain" }.motionSchedule)
    }

    @Test
    fun motionSensitivityIsKeptAndNormalByDefault() {
        val keen = cam("keen").copy(motionAlerts = true, motionSensitivity = "high")
        val read = CameraConfigCodec.decode(CameraConfigCodec.encode(CameraConfig(cameras = listOf(keen, cam("plain")))))
        assertEquals("high", read.cameras.first { it.id == "keen" }.motionSensitivity)
        assertEquals("normal", read.cameras.first { it.id == "plain" }.motionSensitivity)
        assertFalse(CameraConfigCodec.encode(CameraConfig(cameras = listOf(cam("plain")))).contains("motion_sensitivity"))
    }

    @Test
    fun timelapsesComeFromALinkedCamByDefaultAndFromOtherCamerasWhenSwitchedOn() {
        // A Cam linked to a printer is on unless switched off; other cameras off unless switched on.
        val linkedCam = cam("cam", printer = "p1")
        assertTrue(linkedCam.usedForTimelapses(isCam = true))
        assertFalse(linkedCam.copy(useForTimelapses = false).usedForTimelapses(isCam = true))
        assertFalse(cam("ip", printer = "p1").usedForTimelapses(isCam = false))
        assertTrue(cam("ip", printer = "p1").copy(useForTimelapses = true).usedForTimelapses(isCam = false))
        // A shared group's camera, or an HLS stream, never makes one.
        assertFalse(cam("room", group = "g1").copy(useForTimelapses = true).usedForTimelapses(isCam = false))
        assertFalse(cam("hls", printer = "p1", kind = CameraKind.HLS).copy(useForTimelapses = true).usedForTimelapses(isCam = false))

        val read = CameraConfigCodec.decode(
            CameraConfigCodec.encode(CameraConfig(cameras = listOf(linkedCam.copy(useForTimelapses = false), cam("ip", printer = "p1").copy(useForTimelapses = true), cam("plain")))),
        )
        assertEquals(false, read.cameras.first { it.id == "cam" }.useForTimelapses)
        assertEquals(true, read.cameras.first { it.id == "ip" }.useForTimelapses)
        assertNull(read.cameras.first { it.id == "plain" }.useForTimelapses)
        assertFalse(CameraConfigCodec.encode(CameraConfig(cameras = listOf(cam("plain")))).contains("timelapse"))
    }

    @Test
    fun scanningTheSameCamAgainUpdatesItInsteadOfAddingASecond() {
        val old = CustomCamera("spare", "Spare phone", CameraKind.RTSP, "rtsp://192.0.2.7:8554/live", "orcahandy", "ABCDEFGHJKMNPQRSTUVW", printerId = "p1")
        val config = CameraConfig(cameras = listOf(old))
        val rescanned = old.copy(id = "new-id", name = "Printer cam", url = "rtsp://192.0.2.8:8554/live", printerId = null, pairing = "orcahandy-cam://pair?v=2&...")
        val after = config.withCamera(rescanned)
        assertEquals(1, after.cameras.size)
        val kept = after.cameras.single()
        assertEquals("spare", kept.id)
        assertEquals("Spare phone", kept.name)
        assertEquals("p1", kept.printerId)
        assertEquals("rtsp://192.0.2.8:8554/live", kept.url)
        assertEquals(rescanned.pairing, kept.pairing)
        // Without a Cam code (any other camera with the same login) it is a new camera, as before.
        assertEquals(2, config.withCamera(rescanned.copy(pairing = "")).cameras.size)
    }

    @Test
    fun theTurnRelayIsKeptAndNeverPrinted() {
        val config = CameraConfig(turnRelay = TurnRelay("turn:turn.example.test:3478", "me", "turn-secret-9"))
        assertEquals(config.turnRelay, CameraConfigCodec.decode(CameraConfigCodec.encode(config)).turnRelay)
        assertNull(CameraConfigCodec.decode(CameraConfigCodec.encode(CameraConfig())).turnRelay)
        assertFalse(config.turnRelay.toString().contains("turn-secret-9"))
    }
}
