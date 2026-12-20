package dev.skye.orcahandy.camcore

import dev.skye.orcahandy.camcore.remote.Json
import dev.skye.orcahandy.camcore.remote.RemoteControl
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RemoteControlTest {
    private val calls = CopyOnWriteArrayList<String>()
    private val status = CamStatus(true, 1, 40, "0", listOf(CamLens("2", "0.5x", 0.5f, false), CamLens("0", "1x", 1f, true)), 1.5f, -2, false, 1280, 720, 30,
        zoomMin = 1f, zoomMax = 8f, canFocus = true, hasTorch = true)
    private val controls = object : CamControls {
        override fun status() = status
        override fun setLens(id: String) = (id == "0" || id == "2").also { calls += "lens $id" }
        override fun setZoom(ratio: Float) = true.also { calls += "zoom $ratio" }
        override fun setExposure(ev: Int) = (ev in -10..10).also { calls += "exposure $ev" }
        override fun focusAt(x: Float, y: Float) = true.also { calls += "focus $x,$y" }
        override fun refocus() = true.also { calls += "refocus" }
        override fun setTorch(on: Boolean) = true.also { calls += "torch $on" }
        override fun setWhiteBalance(mode: String) = (mode == "auto").also { calls += "wb $mode" }
    }

    private fun ask(request: String, picture: ByteArray? = null): Pair<List<String>, List<ByteArray>> {
        val texts = ArrayList<String>()
        val parts = ArrayList<ByteArray>()
        RemoteControl.handle(request, controls, { picture }, { texts += it }, { parts += it })
        return texts to parts
    }

    @Test
    fun everyControlIsAnsweredWithItsId() {
        assertEquals(listOf("""{"id":1,"ok":true}"""), ask(RemoteControl.request(1, "zoom", "value" to 2.5)).first)
        assertEquals(listOf("""{"id":2,"ok":true}"""), ask(RemoteControl.request(2, "lens", "lens" to "2")).first)
        assertEquals(listOf("""{"id":3,"ok":false}"""), ask(RemoteControl.request(3, "exposure", "value" to 11)).first)
        ask(RemoteControl.request(4, "focus", "x" to 0.5, "y" to 0.25))
        ask(RemoteControl.request(5, "refocus"))
        ask(RemoteControl.request(6, "torch", "on" to true))
        assertEquals(listOf("""{"id":7,"ok":false}"""), ask(RemoteControl.request(7, "wb", "mode" to "purple")).first)
        assertEquals(listOf("zoom 2.5", "lens 2", "exposure 11", "focus 0.5,0.25", "refocus", "torch true", "wb purple"), calls.toList())
        assertEquals(emptyList<String>(), ask("not json").first)
        assertEquals("""{"id":9,"ok":false,"reason":"unknown"}""", ask(RemoteControl.request(9, "format the phone")).first.single())
    }

    @Test
    fun theStatusCrossesWhole() {
        val answer = Json.parse(ask(RemoteControl.request(1, "status")).first.single()) as Map<*, *>
        assertEquals(status, RemoteControl.statusFrom(answer["status"] as Map<*, *>))
    }

    @Test
    fun aSnapshotComesInPartsAndGoesBackTogether() {
        val jpeg = ByteArray(40_000) { (it * 31).toByte() }
        val (texts, parts) = ask(RemoteControl.request(12, "snapshot"), jpeg)
        assertEquals("""{"id":12,"ok":true,"parts":3}""", texts.single())
        assertEquals(3, parts.size)
        val assembler = RemoteControl.Assembler()
        assertNull(assembler.add(parts[2]))
        assertNull(assembler.add(parts[0]))
        val (id, back) = assembler.add(parts[1])!!
        assertEquals(12, id)
        assertArrayEquals(jpeg, back)
        assertEquals("""{"id":13,"ok":false,"reason":"no picture yet"}""", ask(RemoteControl.request(13, "snapshot")).first.single())
    }

    @Test
    fun theCamsHealthGoesThroughTheRemoteLinkToo() {
        val status = CamStatus(true, 1, 40, "0", emptyList(), 1f, 0, false, 1920, 1080, 30, battery = 64, charging = false, falling = true, thermal = 2, quality = 75, qualityReason = "3 viewers")
        val map = dev.skye.orcahandy.camcore.remote.Json.parse(dev.skye.orcahandy.camcore.remote.Json.write(dev.skye.orcahandy.camcore.remote.RemoteControl.statusMap(status))) as Map<*, *>
        assertEquals(status, dev.skye.orcahandy.camcore.remote.RemoteControl.statusFrom(map))
    }

    @Test
    fun aSleepingCameraSaysSoThroughTheRemoteLink() {
        val asleep = CamStatus(false, 0, 90_000, "0", emptyList(), 1f, 0, false, 1920, 1080, 30, sleeping = true)
        val map = dev.skye.orcahandy.camcore.remote.Json.parse(dev.skye.orcahandy.camcore.remote.Json.write(dev.skye.orcahandy.camcore.remote.RemoteControl.statusMap(asleep))) as Map<*, *>
        assertEquals(asleep, dev.skye.orcahandy.camcore.remote.RemoteControl.statusFrom(map))
        // An older Cam says nothing about sleeping: awake.
        val older = map.filterKeys { it != "sleeping" }
        assertEquals(false, dev.skye.orcahandy.camcore.remote.RemoteControl.statusFrom(older)!!.sleeping)
    }

    /** A store with one made print: its status and a 2.5 MB video. */
    private val videoBytes = ByteArray(2_500_000) { (it * 7 + 3).toByte() }
    private val videoFile = java.io.File.createTempFile("cam-video", ".mp4").apply { writeBytes(videoBytes); deleteOnExit() }
    private val store = object : CamTimelapse {
        override fun frame(job: String) = false
        override fun finish(job: String) = true
        override fun status() = listOf(CamTimelapseJob("pw1-0_a", 0, CamTimelapseJob.State.READY, videoBytes.size.toLong(), listOf(CamTimelapseVideo("printer", "printer", videoBytes.size.toLong()))))
        override fun video(job: String): java.io.File? = video(job, null)
        override fun video(job: String, lens: String?): java.io.File? = videoFile.takeIf { job == "pw1-0_a" && (lens == null || lens == "printer") }
        override fun delete(job: String) = true
    }

    private fun get(request: String): Pair<List<String>, List<ByteArray>> {
        val texts = ArrayList<String>()
        val parts = ArrayList<ByteArray>()
        RemoteControl.handle(request, controls, { null }, { texts += it }, { parts += it }, timelapse = store)
        return texts to parts
    }

    @Test
    fun theTimelapsesAnswerAsOverHttp() {
        // Reaching OrcaHandy without being on the same network: the same addresses, over the link.
        val status = Json.parse(get(RemoteControl.request(20, "get", "path" to "/timelapse/status")).first.single()) as Map<*, *>
        assertEquals(true, status["ok"])
        assertEquals(200, (status["status"] as Number).toInt())
        assertEquals(CamTimelapseStore.statusJson(store.status()), status["body"])
        val deleted = Json.parse(get(RemoteControl.request(21, "get", "path" to "/timelapse/delete?job=pw1-0_a")).first.single()) as Map<*, *>
        assertEquals("OK\n", deleted["body"])
        val bad = Json.parse(get(RemoteControl.request(22, "get", "path" to "/timelapse/finish?job=../x")).first.single()) as Map<*, *>
        assertEquals(400, (bad["status"] as Number).toInt())
        // Only the timelapses: nothing else of the Cam's is reached this way.
        assertEquals("""{"id":23,"ok":false,"reason":"not here"}""", get(RemoteControl.request(23, "get", "path" to "/control?torch=on")).first.single())
        val texts = ArrayList<String>()
        RemoteControl.handle(RemoteControl.request(24, "get", "path" to "/timelapse/status"), controls, { null }, { texts += it }, { })
        assertEquals("""{"id":24,"ok":false,"reason":"not here"}""", texts.single())
    }

    @Test
    fun aVideoComesAPieceAtATimeAndGoesBackTogether() {
        val assembler = RemoteControl.Assembler()
        val whole = java.io.ByteArrayOutputStream()
        var offset = 0L
        var id = 30
        while (true) {
            val (texts, parts) = get(RemoteControl.request(id, "get", "path" to "/timelapse/video?job=pw1-0_a&lens=printer", "offset" to offset, "length" to RemoteControl.CHUNK_BYTES))
            val answer = Json.parse(texts.single()) as Map<*, *>
            assertEquals(videoBytes.size.toLong(), (answer["size"] as Number).toLong())
            val count = (answer["parts"] as Number).toInt()
            assertEquals(count, parts.size)
            if (count == 0) break
            var piece: ByteArray? = null
            parts.reversed().forEach { part -> assembler.add(part)?.let { (pieceId, bytes) -> assertEquals(id, pieceId); piece = bytes } }
            whole.write(piece!!)
            offset += piece!!.size
            id++
        }
        assertArrayEquals(videoBytes, whole.toByteArray())
        assertEquals(3 + 30, id) // three pieces of a megabyte at most, then the end
        val past = Json.parse(get(RemoteControl.request(40, "get", "path" to "/timelapse/video?job=pw1-0_a", "offset" to videoBytes.size + 1L)).first.single()) as Map<*, *>
        assertEquals(false, past["ok"])
    }
}
