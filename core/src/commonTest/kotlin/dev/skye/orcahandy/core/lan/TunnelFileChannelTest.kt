package dev.skye.orcahandy.core.lan

import dev.skye.orcahandy.core.Digests
import dev.skye.orcahandy.core.JsonValue
import dev.skye.orcahandy.core.StrictJsonParser
import dev.skye.orcahandy.core.hexString
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** The printer's files through Bambu's tunnel (20 Dec): the home network's requests and answers, another carrier. */
class TunnelFileChannelTest {
    private val video = ByteArray(250_000) { (it * 13 + 5).toByte() }

    /** A printer behind the tunnel: answers each request ([answer]) into the queue [receive] reads. */
    private class FakePrinter(val answer: (cmdtype: Long, seq: Long, req: Map<String, JsonValue>) -> List<ByteArray>) {
        val sent = ArrayList<String>()
        val queue = ArrayDeque<ByteArray>()
        fun send(text: String) {
            sent += text
            val root = (StrictJsonParser.parse(text, maxDepth = 8) as JsonValue.Obj).fields
            check("mtype" !in root) { "the tunnel's requests carry no mtype" }
            val req = (root["req"] as JsonValue.Obj).fields
            queue.addAll(answer(BambuFileFrames.number(root["cmdtype"])!!, BambuFileFrames.number(root["sequence"])!!, req))
        }
        fun receive(timeoutMs: Long): ByteArray? = queue.removeFirstOrNull()
    }

    private fun reply(seq: Long, result: Int, reply: String, bytes: ByteArray = ByteArray(0)): ByteArray =
        """{"result":$result,"sequence":$seq,"reply":$reply}""".encodeToByteArray() + (if (bytes.isEmpty()) ByteArray(0) else "\n\n".encodeToByteArray() + bytes)

    @Test
    fun theTimelapsesAreListedFromEachStorage() {
        val printer = FakePrinter { _, seq, req ->
            val usb = "storage" !in req
            listOf(
                if (usb) reply(seq, 0, """{"file_lists":[{"name":"video_2026-12-19_12-40-48.mp4","path":"/timelapse/video_2026-12-19_12-40-48.mp4","size":4532274,"time":1797770448},{"name":"thumb.jpg","path":"/timelapse/thumb.jpg"}]}""")
                else reply(seq, 2, "{}"),
            )
        }
        val files = TunnelFileChannel(printer::send, printer::receive).listTimelapses()
        assertEquals(listOf("video_2026-12-19_12-40-48.mp4"), files.map { it.name })
        assertEquals(4532274L, files.single().sizeBytes)
        assertEquals(2, printer.sent.size)
        assertTrue(printer.sent.all { it.startsWith("""{"cmdtype":1,""") })
    }

    @Test
    fun theModelsAreListedFromEachStorage() {
        val printer = FakePrinter { _, seq, req ->
            assertEquals("model", (req["type"] as JsonValue.Str).value)
            val emmc = (req["storage"] as? JsonValue.Str)?.value == "emmc"
            listOf(
                if (emmc) reply(seq, 0, """{"file_lists":[{"name":"Cube.3mf","path":"/cache/Cube.3mf","size":120000,"time":1766000000},""" +
                    """{"name":"plate_1.png","path":"/cache/plate_1.png","size":9000,"time":1766050000},""" +
                    """{"name":"Benchy.gcode.3mf","path":"/cache/Benchy.gcode.3mf","size":2500000,"time":1766100000}]}""")
                else reply(seq, 2, "{}"),
            )
        }
        val files = TunnelFileChannel(printer::send, printer::receive).listModels()
        // The USB stick answered with an error and is left out; the picture isn't a model; newest first.
        assertEquals(listOf("Benchy.gcode.3mf", "Cube.3mf"), files.map { it.name })
        assertEquals(2, printer.sent.size)
    }

    @Test
    fun aVideoComesInPiecesAndIsChecked() {
        val md5 = Digests.md5(video).hexString()
        val printer = FakePrinter { cmd, seq, req ->
            assertEquals(BambuFileFrames.FILE_DOWNLOAD, cmd)
            assertEquals("/timelapse/v.mp4", (req["path"] as JsonValue.Str).value)
            val pieces = video.toList().chunked(100_000).map { it.toByteArray() }
            // A late piece of an earlier request first: skipped by its sequence.
            listOf(reply(seq - 1, 1, "{}", byteArrayOf(9, 9))) +
                pieces.dropLast(1).map { reply(seq, 1, """{"total":${video.size}}""", it) } +
                reply(seq, 0, """{"total":${video.size},"file_md5":"$md5"}""", pieces.last())
        }
        val out = ArrayList<Byte>()
        val bytes = TunnelFileChannel(printer::send, printer::receive).download("/timelapse/v.mp4", { out.addAll(it.toList()) })
        assertEquals(video.size.toLong(), bytes)
        assertContentEquals(video, out.toByteArray())
    }

    @Test
    fun aDamagedVideoIsRefused() {
        val printer = FakePrinter { _, seq, _ -> listOf(reply(seq, 0, """{"total":${video.size},"file_md5":"00000000000000000000000000000000"}""", video)) }
        assertFailsWith<FileServiceException> { TunnelFileChannel(printer::send, printer::receive).download("/timelapse/v.mp4", {}) }
    }

    @Test
    fun noAnswerIsAnError() {
        val printer = FakePrinter { _, _, _ -> emptyList() }
        assertFailsWith<FileServiceException> { TunnelFileChannel(printer::send, printer::receive, timeoutMs = 10).listTimelapses() }
    }

    @Test
    fun theRequestHasTheStudioShape() {
        assertEquals(
            """{"cmdtype":4,"sequence":3,"req":{"path":"/timelapse/v.mp4","offset":0}}""",
            TunnelFileChannel.request(BambuFileFrames.FILE_DOWNLOAD, 3, BambuFileFrames.downloadRequest("/timelapse/v.mp4")),
        )
    }
}
