package dev.skye.orcahandy.camcore

import java.io.File
import java.net.InetAddress
import java.net.Socket
import java.nio.file.Files
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CamTimelapseTest {
    private val root: File = Files.createTempDirectory("cam-timelapse").toFile()
    private var now = 1_000_000_000_000L
    private var picture: ByteArray? = byteArrayOf(-1, -40, 1, 2, 3)
    private var free = 10L * 1024 * 1024 * 1024
    private val made = mutableListOf<List<String>>()
    private var videoWorks = true

    /** Runs the video at once, on the caller's thread. */
    private object Inline : AbstractExecutorService() {
        override fun execute(command: Runnable) = command.run()
        override fun shutdown() = Unit
        override fun shutdownNow(): MutableList<Runnable> = mutableListOf()
        override fun isShutdown() = false
        override fun isTerminated() = false
        override fun awaitTermination(timeout: Long, unit: TimeUnit) = true
    }

    private var lens: String? = null
    private var timelapseLenses = emptyList<String>()
    private val askedLenses = mutableListOf<String>()
    private var watched: String? = null

    private val store = CamTimelapseStore(
        root,
        takePicture = { picture },
        lensOfLastPicture = { lens },
        takePictureWith = { id -> askedLenses += id; picture },
        timelapseLenses = { timelapseLenses },
        lensLabel = { id -> mapOf("0" to "normal", "2" to "wide")[id] },
        makeVideo = { frames, out ->
            made += frames.map { it.name }
            if (videoWorks) out.writeBytes(byteArrayOf(0, 0, 0, 24, 'f'.code.toByte()))
            videoWorks
        },
        freeBytes = { free },
        clock = { now },
        worker = Inline,
        watchedLens = { watched },
    )

    @After
    fun cleanUp() {
        root.deleteRecursively()
    }

    @Test
    fun picturesThenVideoThenDelete() {
        assertTrue(store.frame("p2s-1"))
        assertTrue(store.frame("p2s-1"))
        assertTrue(store.frame("p2s-1"))
        assertEquals(listOf(CamTimelapseJob("p2s-1", 3, CamTimelapseJob.State.TAKING)), store.status())
        assertNull(store.video("p2s-1"))

        assertTrue(store.finish("p2s-1"))
        assertEquals(listOf(listOf("frame_00001.jpg", "frame_00002.jpg", "frame_00003.jpg")), made)
        val job = store.status().single()
        assertEquals(CamTimelapseJob.State.READY, job.state)
        assertEquals(0, job.pictures) // the pictures go once the video is made
        assertEquals(5L, job.videoBytes)
        assertEquals(5L, store.video("p2s-1")!!.length())

        // A print that is over takes no more pictures, and finishing again changes nothing.
        assertFalse(store.frame("p2s-1"))
        assertTrue(store.finish("p2s-1"))
        assertEquals(1, made.size)

        assertTrue(store.delete("p2s-1"))
        assertTrue(store.status().isEmpty())
        assertTrue(store.delete("p2s-1")) // already gone is fine
    }

    @Test
    fun oneOrNoPictureMakesNoVideo() {
        assertFalse(store.finish("never-started"))
        assertTrue(store.frame("short"))
        assertTrue(store.finish("short"))
        assertTrue(made.isEmpty())
        assertTrue(store.status().isEmpty())
    }

    @Test
    fun aPrintBeginningUnderAFailedFoldersNameTakesItsPictures() {
        // A start that failed at once left two pictures whose video failed, under "-0", the name of every print without
        // a start time; the four-hour print after it took none.
        assertTrue(store.frame("pw1-0"))
        assertTrue(store.frame("pw1-0"))
        videoWorks = false
        assertTrue(store.finish("pw1-0"))
        assertEquals(CamTimelapseJob.State.FAILED, store.status().single().state)
        // Finished, it went under a name of its own at once: the id is free for the next print.
        assertTrue(store.status().single().id.startsWith("pw1-0_"))

        videoWorks = true
        assertTrue(store.begin("pw1-0"))
        assertTrue(store.frame("pw1-0"))
        val jobs = store.status()
        assertEquals(2, jobs.size)
        assertEquals(CamTimelapseJob("pw1-0", 1, CamTimelapseJob.State.TAKING), jobs.single { it.id == "pw1-0" })
        assertEquals(CamTimelapseJob.State.FAILED, jobs.single { it.id != "pw1-0" }.state)
    }

    @Test
    fun aMadeVideoIsPutAsideNotLost() {
        assertTrue(store.frame("pw1-0"))
        assertTrue(store.frame("pw1-0"))
        assertTrue(store.finish("pw1-0"))
        assertTrue(store.begin("pw1-0"))
        val aside = store.status().single()
        assertTrue(aside.id.startsWith("pw1-0_"))
        assertEquals(CamTimelapseJob.State.READY, aside.state)
        assertEquals(5L, store.video(aside.id)!!.length())
        assertNull(store.video("pw1-0"))
        assertTrue(store.frame("pw1-0"))
    }

    @Test
    fun theSamePrintBeginningAgainKeepsItsPictures() {
        // The Cam started again mid-print: its pictures from minutes ago are this print's.
        now = System.currentTimeMillis()
        assertTrue(store.frame("pw1-0"))
        assertTrue(store.frame("pw1-0"))
        now += 10 * 60 * 1000L
        assertTrue(store.begin("pw1-0"))
        assertTrue(store.frame("pw1-0"))
        assertEquals(listOf(CamTimelapseJob("pw1-0", 3, CamTimelapseJob.State.TAKING)), store.status())
    }

    @Test
    fun aPrintWhoseEndWasMissedIsMadeIntoItsVideoWhenTheNextBegins() {
        now = System.currentTimeMillis()
        assertTrue(store.frame("pw1-0"))
        assertTrue(store.frame("pw1-0"))
        now += 2 * 60 * 60 * 1000L
        assertTrue(store.begin("pw1-0"))
        assertEquals(listOf(listOf("frame_00001.jpg", "frame_00002.jpg")), made)
        assertEquals(CamTimelapseJob.State.READY, store.status().single().state)
        assertTrue(store.frame("pw1-0"))
        assertEquals(2, store.status().size)
        // Nothing to put aside: nothing changes.
        assertTrue(store.begin("never-seen"))
        assertFalse(store.begin("bad name!"))
    }

    @Test
    fun aPrintsNameIsKeptAndListed() {
        assertTrue(store.begin("pw1-0", "Benchy {v2} \"fast\""))
        assertTrue(store.frame("pw1-0"))
        assertTrue(store.frame("pw1-0"))
        val job = store.status().single()
        assertEquals("Benchy {v2} \"fast\"", job.name)
        // In the status: escaped, braces made spaces (an older OrcaHandy reads up to the first "}"), before the videos.
        assertTrue(CamTimelapseStore.statusJson(listOf(job)).contains(""","name":"Benchy  v2  \"fast\"","videos":[]"""))
        // The same print beginning again keeps it; another name means another print, its pictures put aside.
        assertTrue(store.begin("pw1-0", "Benchy {v2} \"fast\""))
        assertEquals(1, store.status().size)
        assertTrue(store.begin("pw1-0", "top"))
        assertEquals(listOf("top", "Benchy {v2} \"fast\""), store.status().map { it.name })
    }

    @Test
    fun aPrintSurelyNewPutsAsideEvenRecentPictures() {
        // The Cam missed the last print's end, and this one's layers started over minutes later.
        now = System.currentTimeMillis()
        assertTrue(store.frame("pw1-0"))
        assertTrue(store.frame("pw1-0"))
        now += 5 * 60 * 1000L
        assertTrue(store.begin("pw1-0", newPrint = true))
        assertEquals(listOf(listOf("frame_00001.jpg", "frame_00002.jpg")), made)
        assertTrue(store.frame("pw1-0"))
        assertEquals(2, store.status().size)
    }

    @Test
    fun picturesCarryTheStoresClock() {
        assertTrue(store.frame("pw1-0"))
        assertEquals(now / 1000, File(root, "pw1-0/frame_00001.jpg").lastModified() / 1000)
    }

    @Test
    fun noPictureNoRoomOrBadNamesAreRefused() {
        picture = null
        assertFalse(store.frame("a"))
        picture = byteArrayOf(1)
        free = CamTimelapseStore.MIN_FREE_BYTES - 1
        assertFalse(store.frame("a"))
        free = CamTimelapseStore.MIN_FREE_BYTES
        assertTrue(store.frame("a"))
        for (bad in listOf("", "../x", "a/b", "a b", "x".repeat(65))) {
            assertFalse(bad, store.frame(bad))
            assertFalse(bad, store.finish(bad))
            assertNull(bad, store.video(bad))
        }
        assertEquals(listOf("a"), root.list()!!.toList())
    }

    @Test
    fun aFailedVideoIsSaidSo() {
        videoWorks = false
        store.frame("f")
        store.frame("f")
        store.finish("f")
        assertEquals(CamTimelapseJob.State.FAILED, store.status().single().state)
        assertNull(store.video("f"))
        assertEquals(0, root.resolve("f").list()!!.count { it.endsWith(".part") })
    }

    @Test
    fun aPrintWhoseEndNeverCameIsMadeAndOldOnesForgotten() {
        store.frame("left")
        store.frame("left")
        File(root, "left").listFiles()!!.forEach { it.setLastModified(now) }
        now += CamTimelapseStore.STALE_MS + 1
        assertEquals(CamTimelapseJob.State.READY, store.status().single().state)
        File(root, "left").let { dir -> (dir.listFiles()!! + dir).forEach { it.setLastModified(now) } }
        now += CamTimelapseStore.FORGET_MS + 1
        assertTrue(store.status().isEmpty())
    }

    @Test
    fun theFirstPictureMakesTheFolder() {
        // The free space of a folder not made yet reads 0, and every picture was refused.
        val fresh = File(root, "not-yet/timelapse")
        val real = CamTimelapseStore(fresh, takePicture = { byteArrayOf(1) }, makeVideo = { _, _ -> false }, worker = Inline)
        assertTrue(real.frame("first"))
        assertTrue(File(fresh, "first/frame_00001.jpg").isFile)
    }

    @Test
    fun aVideoCutShortIsMadeAgainAtStart() {
        store.frame("cut")
        store.frame("cut")
        File(root, "cut/state").writeText("MAKING") // Cam stopped while making it
        assertNull(store.video("cut"))
        store.resumeUnfinished()
        assertEquals(CamTimelapseJob.State.READY, store.status().single().state)
    }

    @Test
    fun overHttpAlwaysWithThePassword() {
        val password = "pair-1234-ABCD-wxyz"
        store.frame("job_1")
        store.frame("job_1")
        store.finish("job_1")
        val server = CamHttpServer(CamAccess(password, open = true), CamHttpServerTest.FakeControls(), port = 0, bind = InetAddress.getLoopbackAddress(), timelapse = store)
        server.use {
            val port = server.start()
            val basic = "Basic " + java.util.Base64.getEncoder().encodeToString("$CAM_USERNAME:$password".toByteArray())
            fun get(target: String, auth: String?): Pair<String, ByteArray> = Socket(InetAddress.getLoopbackAddress(), port).use { socket ->
                socket.soTimeout = 5_000
                socket.getOutputStream().write("GET $target HTTP/1.1\r\nHost: cam\r\n${auth?.let { "Authorization: $it\r\n" }.orEmpty()}\r\n".toByteArray())
                val all = socket.getInputStream().readBytes()
                val split = String(all, Charsets.ISO_8859_1).indexOf("\r\n\r\n")
                String(all, 0, split, Charsets.ISO_8859_1) to all.copyOfRange(split + 4, all.size)
            }
            // Open at home is for watching: the timelapses still need the password.
            assertTrue(get("/timelapse/status", null).first.startsWith("HTTP/1.1 401"))
            val (head, body) = get("/timelapse/status", basic)
            assertTrue(head, head.startsWith("HTTP/1.1 200"))
            // Since 13 Dec each video is listed too (one per lens when the Cam took several).
            assertEquals(
                "{\"jobs\":[{\"id\":\"job_1\",\"pictures\":0,\"state\":\"ready\",\"bytes\":5,\"videos\":[{\"lens\":null,\"label\":null,\"bytes\":5}]}]}",
                String(body),
            )
            val (videoHead, video) = get("/timelapse/video?job=job_1", basic)
            assertTrue(videoHead, videoHead.contains("Content-Type: video/mp4") && videoHead.contains("Content-Length: 5"))
            assertArrayEquals(byteArrayOf(0, 0, 0, 24, 'f'.code.toByte()), video)
            assertTrue(get("/timelapse/video?job=../etc", basic).first.startsWith("HTTP/1.1 400"))
            assertTrue(get("/timelapse/frame?job=job_1", basic).first.startsWith("HTTP/1.1 409"))
            assertTrue(get("/timelapse/frame?job=job_2", basic).first.startsWith("HTTP/1.1 200"))
            assertTrue(get("/timelapse/delete?job=job_1", basic).first.startsWith("HTTP/1.1 200"))
            assertEquals(listOf("job_2"), store.status().map { it.id })
        }
        // Without a store, there are no timelapse pages.
        CamHttpServer(CamAccess(password), CamHttpServerTest.FakeControls(), port = 0, bind = InetAddress.getLoopbackAddress()).use { plain ->
            val port = plain.start()
            Socket(InetAddress.getLoopbackAddress(), port).use { socket ->
                val basic = "Basic " + java.util.Base64.getEncoder().encodeToString("$CAM_USERNAME:$password".toByteArray())
                socket.getOutputStream().write("GET /timelapse/status HTTP/1.1\r\nAuthorization: $basic\r\n\r\n".toByteArray())
                assertTrue(String(socket.getInputStream().readBytes()).startsWith("HTTP/1.1 404"))
            }
        }
    }

    @Test
    fun theVideoKeepsToTheLensMostPicturesWereTakenWith() {
        // One picture with the main lens, then the wide one for the rest of the print.
        lens = "0"
        store.frame("p2s-2")
        lens = "2"
        repeat(3) { store.frame("p2s-2") }
        lens = "0"
        store.frame("p2s-2")
        assertTrue(store.finish("p2s-2"))
        assertEquals(listOf(listOf("frame_00002.jpg", "frame_00003.jpg", "frame_00004.jpg")), made)
    }

    @Test
    fun picturesWithoutALensAllStay() {
        repeat(3) { store.frame("p2s-3") }
        store.finish("p2s-3")
        assertEquals(listOf(listOf("frame_00001.jpg", "frame_00002.jpg", "frame_00003.jpg")), made)
    }

    @Test
    fun aShortPrintsVideoLastsFiveSecondsAndALongOneRunsAtThirty() {
        // Never under 15 a second, which looks choppy (18 Dec); short prints a little longer than at 30 (13 Dec).
        assertEquals(15, CamTimelapseFrames.frameRate(13)) // 0.9 s, not 0.4 s
        assertEquals(15, CamTimelapseFrames.frameRate(2))
        assertEquals(21, CamTimelapseFrames.frameRate(64)) // 3 s; it was 12 a second over 5 s
        assertEquals(30, CamTimelapseFrames.frameRate(106)) // 3.5 s
        assertEquals(30, CamTimelapseFrames.frameRate(423)) // 14 s
    }

    @Test
    fun whileSomeoneWatchesTheirLensStaysAndTheOtherComesEveryTwoMinutes() {
        // A small print, a layer every 5 s: a lens change at each of them made the live picture flip all the time.
        timelapseLenses = listOf("2", "0") // the one watched with first
        watched = "2"
        repeat(25) { assertTrue(store.frames("small-1")); now += 5_000 }
        assertEquals("every layer with the lens watched", 25, askedLenses.count { it == "2" })
        assertEquals("at the start and two minutes later", 2, askedLenses.count { it == "0" })
        // Nobody watching any more: both at every layer again.
        watched = null
        askedLenses.clear()
        repeat(3) { assertTrue(store.frames("small-1")); now += 5_000 }
        assertEquals(listOf("2", "0", "2", "0", "2", "0"), askedLenses)
        // Watched through a lens the timelapse doesn't use: not left either, and that's no failure.
        watched = "0@3.0"
        askedLenses.clear()
        assertTrue(store.frames("small-1"))
        assertEquals(emptyList<String>(), askedLenses)
        now += 120_000
        assertTrue(store.frames("small-1"))
        assertEquals(listOf("2", "0"), askedLenses)
        // Both videos are made, the watched lens's the main one.
        assertTrue(store.finish("small-1"))
        assertEquals(listOf("2", "0"), store.status().single().videos.map { it.lens })
    }

    @Test
    fun withTwoLensesEachMakesItsOwnVideo() {
        // A timelapse from the normal lens and one from the wide one, to pick from.
        timelapseLenses = listOf("0", "2")
        repeat(3) { assertTrue(store.frames("p2s-4")) }
        assertEquals(listOf("0", "2", "0", "2", "0", "2"), askedLenses)
        assertEquals(3, store.status().single().pictures) // three moments, not six pictures

        assertTrue(store.finish("p2s-4"))
        assertEquals(
            listOf(
                listOf("frame_00001.jpg", "frame_00003.jpg", "frame_00005.jpg"),
                listOf("frame_00002.jpg", "frame_00004.jpg", "frame_00006.jpg"),
            ),
            made,
        )
        val job = store.status().single()
        assertEquals(CamTimelapseJob.State.READY, job.state)
        assertEquals(listOf(CamTimelapseVideo("0", "normal", 5), CamTimelapseVideo("2", "wide", 5)), job.videos)
        assertEquals("video.mp4", store.video("p2s-4")!!.name) // older OrcaHandy still gets the main one
        assertEquals("video.mp4", store.video("p2s-4", "0")!!.name)
        assertEquals("video-2.mp4", store.video("p2s-4", "2")!!.name)
        assertNull(store.video("p2s-4", "5"))
        assertTrue(CamTimelapseStore.statusJson(store.status()).contains("\"videos\":[{\"lens\":\"0\",\"label\":\"normal\",\"bytes\":5},{\"lens\":\"2\",\"label\":\"wide\",\"bytes\":5}]"))

        assertTrue(store.delete("p2s-4"))
        assertTrue(store.status().isEmpty())
    }

    /** A Cam with two lenses whose printer filmed the print itself: the printer's video comes through [printerVideo]. */
    private fun camWithPrinter(dir: File, printerVideo: (Long, Long, File) -> String?) = CamTimelapseStore(
        dir,
        takePicture = { picture },
        makeVideo = { _, _ -> error("the lens-aware maker makes them") },
        clock = { now },
        worker = Inline,
        takePictureWith = { picture },
        timelapseLenses = { listOf("0", "2") },
        lensLabel = { id -> mapOf("0" to "normal", "2" to "wide", CamTimelapseStore.PRINTER_LENS to "printer")[id] },
        makeVideoOf = { _, out, _ -> out.writeBytes(byteArrayOf(0, 0, 0, 24, 'f'.code.toByte())); true },
        printerVideo = printerVideo,
    )

    @Test
    fun thePrintersOwnVideoJoinsThePrintsVideos() {
        // The printer's own timelapse: the Cam copies it at home
        // when the print's over, and it's listed with the Cam's own, so the main phone gets it with them, even away.
        val printer = CamTimelapseStore.PRINTER_LENS
        val asked = mutableListOf<Pair<Long, Long>>()
        val cam = camWithPrinter(File(root, "printer-video")) { from, to, out ->
            asked += from to to
            out.writeBytes(ByteArray(9))
            "video_2026-12-19_12-40-48.mp4"
        }
        val start = now
        repeat(2) { assertTrue(cam.frames("p2s-9")); now += 60_000 }
        cam.expectPrinterVideo("p2s-9")
        assertTrue(cam.finish("p2s-9"))
        // From a little before the first picture (the print's start) to its first layer at the latest, not past its end.
        assertEquals(listOf(start - CamTimelapseStore.PRINTER_VIDEO_SLACK_MS to now), asked)
        val job = cam.status().single()
        assertEquals(CamTimelapseJob.State.READY, job.state)
        assertEquals(CamTimelapseVideo(printer, "printer", 9), job.videos.last())
        assertEquals(3, job.videos.size)
        assertEquals("video-printer.mp4", cam.video("p2s-9", printer)!!.name)
        assertEquals("video.mp4", cam.video("p2s-9")!!.name) // the main one stays the Cam's own normal lens
        // Its name on the printer, before the videos in the status (an older OrcaHandy's reading is unchanged).
        assertEquals("video_2026-12-19_12-40-48.mp4", job.printerVideo)
        val json = CamTimelapseStore.statusJson(listOf(job))
        assertTrue(json.indexOf("\"printer_video\":\"video_2026-12-19_12-40-48.mp4\"") in 0 until json.indexOf("\"videos\""))
    }

    @Test
    fun aLongPrintLooksForThePrintersVideoNearItsStartOnly() {
        val asked = mutableListOf<Pair<Long, Long>>()
        val cam = camWithPrinter(File(root, "printer-video-long")) { from, to, _ -> asked += from to to; null }
        val start = now
        assertTrue(cam.frames("p2s-10"))
        now += 5 * 60 * 60_000L // five hours on
        assertTrue(cam.frames("p2s-10"))
        cam.expectPrinterVideo("p2s-10")
        assertTrue(cam.finish("p2s-10"))
        assertEquals(listOf(start - CamTimelapseStore.PRINTER_VIDEO_SLACK_MS to start + CamTimelapseStore.PRINTER_VIDEO_WARM_UP_MS), asked)
        // None came: the Cam's own videos are ready all the same.
        assertEquals(listOf("0", "2"), cam.status().single().videos.map { it.lens })
    }

    @Test
    fun aCancelledPrintsVideoIsNeverTheNextOnes() {
        // Print A stopped two minutes after its first layer, print B started a minute later. B's window
        // opens 5 minutes before its first picture, where A's short video began: it starts after A's end instead.
        val asked = mutableListOf<Pair<Long, Long>>()
        val cam = camWithPrinter(File(root, "printer-video-cancelled")) { from, to, _ -> asked += from to to; null }
        assertTrue(cam.frames("p2s-12")); now += 60_000; assertTrue(cam.frames("p2s-12"))
        now += 120_000
        cam.expectPrinterVideo("p2s-12")
        val endOfA = now
        assertTrue(cam.finish("p2s-12"))
        now += 60_000
        val startOfB = now
        assertTrue(cam.frames("p2s-13")); now += 60_000; assertTrue(cam.frames("p2s-13"))
        cam.expectPrinterVideo("p2s-13")
        assertTrue(cam.finish("p2s-13"))
        assertEquals(endOfA + 1, asked.last().first)
        assertTrue(asked.last().first > startOfB - CamTimelapseStore.PRINTER_VIDEO_SLACK_MS)
    }

    @Test
    fun noPrinterVideoIsLookedForWhenThePrinterDidntFilm() {
        val cam = camWithPrinter(File(root, "printer-video-none")) { _, _, _ -> error("not asked: the print's timelapse was off") }
        repeat(2) { assertTrue(cam.frames("p2s-11")) }
        assertTrue(cam.finish("p2s-11"))
        assertEquals(2, cam.status().single().videos.size)
    }

    @Test
    fun aPhoneWithOneLensTakesOnePicture() {
        timelapseLenses = listOf("0")
        lens = "0"
        repeat(2) { assertTrue(store.frames("p2s-5")) }
        assertTrue(askedLenses.isEmpty())
        store.finish("p2s-5")
        assertEquals(listOf(CamTimelapseVideo("0", "normal", 5)), store.status().single().videos)
    }

    @Test
    fun aLensWhosePictureFailedStillLeavesTheOther() {
        timelapseLenses = listOf("0", "2")
        repeat(3) { store.frames("p2s-6") }
        // The wide lens's pictures came too few for a video: the normal one's is made all the same.
        val dir = File(root, "p2s-6")
        File(dir, "frame_00004.jpg").delete()
        File(dir, "frame_00006.jpg").delete()
        store.finish("p2s-6")
        assertEquals(listOf(CamTimelapseVideo("0", "normal", 5)), store.status().single().videos)
    }

    @Test
    fun hiddenLensIdsSurviveAsTheyAre() {
        // A telephoto inside the main camera is "0@3.0" (a zoom of it): its video is asked for by that id.
        timelapseLenses = listOf("0", "0@3.0")
        repeat(2) { store.frames("p2s-7") }
        store.finish("p2s-7")
        assertEquals(listOf("0", "0@3.0"), store.status().single().videos.map { it.lens })
        assertTrue(store.video("p2s-7", "0@3.0")!!.isFile)
    }

    @Test
    fun aVideoLeftUnderTheSharedIdIsMovedAsideAtTheNextFinish() {
        // A folder a Cam before 17 Dec made into a video under "-0": the next finish moves it aside, never leaves it there.
        val left = File(root, "pw1-0").apply { mkdirs() }
        File(left, "frame_00001.jpg").writeBytes(byteArrayOf(1))
        File(left, "video.mp4").writeBytes(ByteArray(5))
        File(left, "state").writeText("READY")
        assertTrue(store.finish("pw1-0"))
        assertTrue(store.status().none { it.id == "pw1-0" })
        assertTrue(store.status().single().id.startsWith("pw1-0_"))
    }

    @Test
    fun aVideoBeingMadeUnderTheSharedIdIsLeftWhereItIs() {
        val making = File(root, "pw1-0").apply { mkdirs() }
        File(making, "state").writeText("MAKING")
        assertTrue(store.finish("pw1-0"))
        assertTrue(File(root, "pw1-0/state").isFile)
    }

    @Test
    fun aPrintFurtherOnAfterALongGapIsTheSameOneAndOneBackNearZeroIsNot() {
        // The Cam restarted 40 minutes into a pause: "Benchy" at 41 %, its last picture at 40 %.
        now = System.currentTimeMillis()
        assertTrue(store.begin("pw1-0", "Benchy", percent = 38))
        assertTrue(store.frame("pw1-0"))
        store.progress("pw1-0", 40)
        assertTrue(store.frame("pw1-0"))
        now += 40 * 60 * 1000L
        assertTrue(store.begin("pw1-0", "Benchy", percent = 41))
        assertEquals("the same print goes on in its folder", listOf(CamTimelapseJob("pw1-0", 2, CamTimelapseJob.State.TAKING)), store.status().map { it.copy(name = null) })
        // Its end missed, then Benchy printed again: back near 0 %, the old pictures are another print's.
        now += 40 * 60 * 1000L
        assertTrue(store.begin("pw1-0", "Benchy", percent = 1))
        assertEquals(2, store.status().size)
    }
}
