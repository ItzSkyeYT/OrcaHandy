package dev.skye.orcahandy.core.lan

import dev.skye.orcahandy.core.Digests
import dev.skye.orcahandy.core.JsonValue
import dev.skye.orcahandy.core.StrictJsonParser
import dev.skye.orcahandy.core.hexString
import dev.skye.orcahandy.core.render
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

/** The file service's bytes, worked out by hand; BambuFileChannelTest runs them against a fake printer on Android. */
class BambuFileFramesTest {
    @Test
    fun headersAreLittleEndian() {
        val header = BambuFileFrames.header(0x0102, BambuFileFrames.MAGIC_CTRL, 7)
        assertEquals("02010000" + "3f010201" + "07000000" + "00000000", header.hexString())
        assertEquals(0x0102 to BambuFileFrames.MAGIC_CTRL, BambuFileFrames.readHeader(header))
        assertFailsWith<FileServiceException> { BambuFileFrames.readHeader(BambuFileFrames.header(-1, 0, 0)) }
        assertFailsWith<FileServiceException> { BambuFileFrames.readHeader(BambuFileFrames.header(BambuFileFrames.MAX_PAYLOAD + 1, 0, 0)) }
    }

    @Test
    fun theLogin() {
        assertEquals("62626c70000000003132333435363738", BambuFileFrames.loginPayload("12345678").hexString())
        assertEquals("62626c70000000003f61000000000000", BambuFileFrames.loginPayload("éa").hexString())
        assertFailsWith<FileServiceException> { BambuFileFrames.loginPayload("123456789") }
    }

    @Test
    fun requestsAndReplies() {
        val req = JsonValue.Obj(linkedMapOf("storage" to JsonValue.Str("emmc")))
        val json = BambuFileFrames.requestJson(1, 3, req)
        assertEquals("""{"mtype":12289,"cmdtype":1,"sequence":3,"req":{"storage":"emmc"}}""", json)
        StrictJsonParser.parse(BambuFileFrames.setupJson("abcd1234", "02.03.00.62"), maxDepth = 8)
        val reply = """{"cmdtype":1,"sequence":3,"result":0,"reply":{"file_lists":[""" +
            """{"name":"Boat.gcode.3mf","path":"/Boat.gcode.3mf","size":1200,"time":1765400000},""" +
            """{"name":"notes.txt","path":"/notes.txt"},{"name":"Clip.3mf","size":"300"}]}}"""
        val fields = BambuFileFrames.replyFields((reply + "\n\nbinary\u0000").encodeToByteArray())!!
        assertEquals(3L, BambuFileFrames.number(fields["sequence"]))
        assertEquals(
            listOf(PrinterFile("/Boat.gcode.3mf", "Boat.gcode.3mf", 1200, 1765400000), PrinterFile("Clip.3mf", "Clip.3mf", 300, null)),
            BambuFileFrames.parseList(fields),
        )
        assertNull(BambuFileFrames.replyFields("not json".encodeToByteArray()))
        assertEquals(4, BambuFileFrames.indexOfBlankLine("{}..\n\nxx".encodeToByteArray()))
        assertEquals(-1, BambuFileFrames.indexOfBlankLine("{}\n".encodeToByteArray()))
    }

    @Test
    fun fileOperationRequests() {
        // The shapes of the research notes (06.04, 09.06), field order included.
        assertEquals(
            """{"mtype":12289,"cmdtype":3,"sequence":1,"req":{"paths":["/cache/B.3mf","/x.gcode"]}}""",
            BambuFileFrames.requestJson(BambuFileFrames.FILE_DEL, 1, BambuFileFrames.deleteRequest(listOf("/cache/B.3mf", "/x.gcode"))),
        )
        assertEquals("""{"path":"/timelapse/a.mp4","offset":0}""", BambuFileFrames.downloadRequest("/timelapse/a.mp4").render())
        assertEquals("""{"path":"mem:/26","offset":0}""", BambuFileFrames.downloadRequest("mem:/26").render())
        assertEquals("""{"file":"Boat.3mf","offset":0}""", BambuFileFrames.downloadRequest("Boat.3mf").render())
        assertEquals(
            """{"type":"model","storage":"emmc","path":"skadis_spool-Body.gcode.3mf","total":2625211}""",
            BambuFileFrames.uploadStartRequest("emmc", "skadis_spool-Body.gcode.3mf", 2625211).render(),
        )
        assertEquals("""{"frag_id":0,"offset":0,"size":261120}""", BambuFileFrames.uploadPieceRequest(0, 0, 261120, null).render())
        assertEquals(
            """{"frag_id":10,"offset":2611200,"size":14011,"file_md5":"abc123ef"}""",
            BambuFileFrames.uploadPieceRequest(10, 2611200, 14011, "ABC123EF").render(),
        )
        assertEquals(
            """{"api_version":2,"notify":"DETAIL","type":"timelapse","storage":"internal"}""",
            BambuFileFrames.listRequest("timelapse", "internal").render(),
        )
        assertEquals("""{"api_version":2,"notify":"DETAIL","type":"model"}""", BambuFileFrames.listRequest("model", null).render())
        // A piece's payload: its JSON, a blank line, its bytes (only the first [count] of the buffer).
        val piece = BambuFileFrames.withBytes("{}", byteArrayOf(1, 2, 3, 4), count = 3)
        assertEquals("7b7d0a0a010203", piece.hexString())
        assertEquals(2, BambuFileFrames.indexOfBlankLine(piece))
    }

    @Test
    fun uploadStartAnswers() {
        fun fields(json: String) = BambuFileFrames.replyFields(json.encodeToByteArray())!!
        val p2s = fields("""{"cmdtype":5,"mtype":12289,"result":1,"sequence":4,"reply":{"chunk_size":255,"offset":0}}""")
        assertEquals(261_120, BambuFileFrames.uploadPieceBytes(p2s))
        assertEquals(0L, BambuFileFrames.uploadStartOffset(p2s, 2_625_211))
        // No size named: the P2S's; an absurd one is capped.
        assertEquals(BambuFileFrames.DEFAULT_UPLOAD_PIECE, BambuFileFrames.uploadPieceBytes(fields("""{"cmdtype":5,"result":19,"sequence":1}""")))
        assertEquals(BambuFileFrames.MAX_UPLOAD_PIECE, BambuFileFrames.uploadPieceBytes(fields("""{"reply":{"chunk_size":999999999}}""")))
        // A resume offset inside the file is taken; one outside it is not.
        assertEquals(4096L, BambuFileFrames.uploadStartOffset(fields("""{"reply":{"offset":4096}}"""), 10_000))
        assertEquals(0L, BambuFileFrames.uploadStartOffset(fields("""{"reply":{"offset":10000}}"""), 10_000))
    }

    @Test
    fun downloadFrames() {
        fun frame(json: String, bytes: String) = (json + "\n\n" + bytes).encodeToByteArray()
        // A memory file's first frame: 12 bytes of parameters, not the file.
        val params = frame("""{"cmdtype":4,"result":1,"sequence":1,"reply":{"mem_dl_param_size":12,"total":73320,"size":0}}""", "abcdefghijkl")
        val paramsFields = BambuFileFrames.replyHead(params, BambuFileFrames.indexOfBlankLine(params))!!
        assertEquals(params.size, BambuFileFrames.downloadDataStart(paramsFields, params, BambuFileFrames.indexOfBlankLine(params)))
        assertEquals(73320L, BambuFileFrames.downloadTotal(paramsFields))
        val piece = frame("""{"cmdtype":4,"result":1,"sequence":1,"reply":{"frag_id":0,"offset":0,"size":4,"total":4}}""", "\u0000\n\nx")
        val split = BambuFileFrames.indexOfBlankLine(piece)
        val pieceFields = BambuFileFrames.replyHead(piece, split)!!
        assertEquals("000a0a78", piece.copyOfRange(BambuFileFrames.downloadDataStart(pieceFields, piece, split), piece.size).hexString())
        // The end: its total and MD5 must match what came.
        val md5 = Digests.md5("data".encodeToByteArray()).hexString()
        fun end(reply: String) = BambuFileFrames.replyFields("""{"cmdtype":4,"result":0,"sequence":1,"reply":$reply}""".encodeToByteArray())!!
        BambuFileFrames.checkDownloadEnd(end("""{"total":4,"file_md5":"${md5.uppercase()}"}"""), 4, md5)
        BambuFileFrames.checkDownloadEnd(end("{}"), 4, md5)
        assertFailsWith<FileServiceException> { BambuFileFrames.checkDownloadEnd(end("""{"total":5}"""), 4, md5) }
        assertFailsWith<FileServiceException> { BambuFileFrames.checkDownloadEnd(end("""{"file_md5":"00"}"""), 4, md5) }
    }

    @Test
    fun timelapsesAndFailures() {
        val reply = """{"cmdtype":1,"sequence":1,"result":0,"reply":{"file_lists":[""" +
            """{"name":"video_2026-12-13_10-00-00.mp4","path":"/timelapse/video_2026-12-13_10-00-00.mp4","size":5000000,"time":1765620000},""" +
            """{"name":"video_2026-12-13_10-00-00.jpg","path":"/timelapse/thumbnail/video_2026-12-13_10-00-00.jpg"}]}}"""
        val fields = BambuFileFrames.replyFields(reply.encodeToByteArray())!!
        assertEquals(listOf("video_2026-12-13_10-00-00.mp4"), BambuFileFrames.parseList(fields, BambuFileFrames::isTimelapse).map { it.name })
        assertEquals(emptyList<PrinterFile>(), BambuFileFrames.parseList(fields))
        val full = BambuFileFrames.failure(20, "upload it")
        assertEquals(20L, full.result)
        assertEquals("Couldn't upload it: there isn't enough space on the printer (result 20).", full.message)
        assertEquals("Couldn't delete it: the file isn't on the printer (result 10).", BambuFileFrames.failure(10, "delete it").message)
        assertEquals("Couldn't upload it: the printer refused (result 77).", BambuFileFrames.failure(77, "upload it").message)
        assertNull(BambuFileFrames.failure(null, "x").result)
    }

    @Test
    fun anAnswerNeedntRepeatBothNumbers() {
        fun fields(json: String) = BambuFileFrames.replyFields(json.encodeToByteArray())!!
        for (answer in listOf(
            """{"cmdtype":4,"sequence":1,"result":1}""",
            """{"cmdtype":4,"result":0,"reply":{}}""", """{"sequence":1,"result":1}""",
        )) assertTrue(BambuFileFrames.answers(fields(answer), 4, 1), answer)
        // Notices, answers to something else, and the setup's own.
        for (other in listOf("""{"cmdtype":256,"result":0}""", """{"cmdtype":4,"sequence":9,"result":1}""", """{"cmdtype":1,"sequence":1,"result":0}""", """{"mtype":12291,"sequence":0}""")) {
            assertTrue(!BambuFileFrames.answers(fields(other), 4, 1), other)
        }
    }

    @Test
    fun aFramesShapeForTheLogHasNoTexts() {
        val payload = "{\"cmdtype\":4,\"result\":10,\"reply\":{\"path\":\"/cache/secret gift.3mf\"}}\n\nbytes".encodeToByteArray()
        val shape = BambuFileFrames.shape(0x0102013f, payload)
        assertTrue("cmdtype 4" in shape && "result 10" in shape && "path" in shape, shape)
        assertTrue("gift" !in shape, shape)
        assertTrue("no JSON" in BambuFileFrames.shape(1, byteArrayOf(1, 2, 3)))
    }
}
