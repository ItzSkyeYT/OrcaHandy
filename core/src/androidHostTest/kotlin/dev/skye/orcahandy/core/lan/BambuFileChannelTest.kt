package dev.skye.orcahandy.core.lan

import dev.skye.orcahandy.core.net.SocketConnection
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** A pretend port-6000 service (plain TCP here; TLS is PrinterTls's, tested elsewhere). */
class BambuFileChannelTest {
    private class FakeService(private val code: String, private val answers: (String) -> String?) : AutoCloseable {
        val server = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
        val seen = mutableListOf<String>()
        private val thread = Thread {
            runCatching {
                server.accept().use { socket ->
                    val input = DataInputStream(socket.getInputStream())
                    val output = socket.getOutputStream()
                    fun frame(magic: Int, payload: ByteArray) {
                        output.write(ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN).putInt(payload.size).putInt(magic).putInt(7).putInt(0).array())
                        output.write(payload)
                        output.flush()
                    }
                    while (true) {
                        val header = ByteArray(16).also { input.readFully(it) }
                        val b = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
                        val length = b.int
                        val magic = b.int
                        val payload = ByteArray(length).also { input.readFully(it) }
                        if (magic == BambuFileChannel.MAGIC_LOGIN) {
                            val user = String(payload, 0, 8).trimEnd('\u0000')
                            val pass = String(payload, 8, 8).trimEnd('\u0000')
                            if (user != "bblp" || pass != code) return@use
                            frame(BambuFileChannel.MAGIC_LOGIN_ACK, ByteArray(4))
                        } else {
                            val text = String(payload)
                            seen += text
                            answers(text)?.let { frame(BambuFileChannel.MAGIC_CTRL_REPLY, it.toByteArray()) }
                        }
                    }
                }
            }
        }.apply { isDaemon = true; start() }

        fun channel(accessCode: String = code) =
            BambuFileChannel({ Socket(InetAddress.getLoopbackAddress(), server.localPort) }, accessCode)

        override fun close() {
            server.close()
            thread.join(2_000)
        }
    }

    private fun printer(text: String): String? = when {
        "\"mtype\":12291" in text -> """{"mtype":12291,"sequence":0,"result":0,"reply":{}}"""
        "\"storage\":\"emmc\"" in text ->
            """{"cmdtype":1,"mtype":12289,"sequence":1,"result":0,"reply":{"file_lists":[""" +
                """{"name":"Benchy.gcode.3mf","path":"/cache/Benchy.gcode.3mf","size":2625211,"time":1765300000},""" +
                """{"name":"timelapse.mp4","path":"/timelapse/x.mp4","size":10,"time":1}]}}""" + "\n\n" + "binary-tail"
        "\"cmdtype\":1" in text ->
            """{"cmdtype":1,"mtype":12289,"sequence":2,"result":0,"reply":{"file_lists":[{"name":"Clips.3mf","path":"/usb/Clips.3mf","size":1000,"time":1765400000}]}}"""
        else -> null
    }

    @Test
    fun piecesOfAFileComeInPartsUntilTheLast() {
        val answers = ArrayDeque(
            listOf(
                """{"cmdtype":2,"sequence":1,"result":1,"reply":{"path":"/cache/B.3mf#Metadata/slice_info.config","size":5}}""" + "\n\n" + "<conf",
                """{"cmdtype":2,"sequence":1,"result":1,"reply":{"path":"/cache/B.3mf#Metadata/slice_info.config","size":4}}""" + "\n\n" + "ig/>",
                """{"cmdtype":2,"sequence":1,"result":0,"reply":{"path":"/cache/B.3mf#Metadata/plate_1.png","size":3}}""" + "\n\n" + "PNG",
            ),
        )
        // Several frames for one request: a service that answers a SUB_FILE with all three.
        val service = MultiAnswerService("testcod1", answers)
        service.use {
            val parts = it.channel().subFiles("/cache/B.3mf", listOf("Metadata/slice_info.config", "Metadata/plate_1.png"))
            assertEquals("<config/>", String(parts.getValue("Metadata/slice_info.config")))
            assertEquals("PNG", String(parts.getValue("Metadata/plate_1.png")))
            assertTrue(it.seen.any { "\"cmdtype\":2" in it && "/cache/B.3mf#Metadata/slice_info.config" in it && "\"zip\":false" in it })
        }
    }

    @Test
    fun aPlatesGcodeIsStreamedAndCapped() {
        // #14: the plate's G-code comes in pieces straight into a stream, never all in memory.
        fun answers() = ArrayDeque(
            listOf(
                """{"cmdtype":2,"sequence":1,"result":1,"reply":{"path":"/cache/B.3mf#Metadata/plate_1.gcode","size":9}}""" + "\n\n" + "; CHANGE_",
                """{"cmdtype":2,"sequence":1,"result":0,"reply":{"path":"/cache/B.3mf#Metadata/plate_1.gcode","size":10}}""" + "\n\n" + "LAYER\nG1 E1",
            ),
        )
        MultiAnswerService("testcod1", answers()).use {
            val out = java.io.ByteArrayOutputStream()
            assertEquals(20L, it.channel().subFileTo("/cache/B.3mf", "Metadata/plate_1.gcode", out))
            assertEquals("; CHANGE_LAYER\nG1 E1", out.toString())
        }
        MultiAnswerService("testcod1", answers()).use {
            val error = runCatching { it.channel().subFileTo("/cache/B.3mf", "Metadata/plate_1.gcode", java.io.ByteArrayOutputStream(), maxBytes = 12) }.exceptionOrNull()
            assertTrue(error is FileServiceException)
        }
    }

    /** Takes sessions one after the other and answers each piece asked for with the request's own number. */
    private class CountingService(private val perSession: Int) : AutoCloseable {
        val server = ServerSocket(0, 4, InetAddress.getLoopbackAddress())
        @Volatile var sessions = 0
        @Volatile var asked = 0
        private val thread = Thread {
            runCatching {
                while (true) server.accept().use { socket ->
                    sessions++
                    runCatching {
                        val input = DataInputStream(socket.getInputStream())
                        val output = socket.getOutputStream()
                        fun frame(magic: Int, payload: ByteArray) {
                            output.write(ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN).putInt(payload.size).putInt(magic).putInt(7).putInt(0).array() + payload)
                            output.flush()
                        }
                        var here = 0
                        while (true) {
                            val b = ByteBuffer.wrap(ByteArray(16).also { input.readFully(it) }).order(ByteOrder.LITTLE_ENDIAN)
                            val length = b.int
                            val magic = b.int
                            val text = String(ByteArray(length).also { input.readFully(it) })
                            when {
                                magic == BambuFileChannel.MAGIC_LOGIN -> frame(BambuFileChannel.MAGIC_LOGIN_ACK, ByteArray(4))
                                "\"mtype\":12291" in text -> frame(BambuFileChannel.MAGIC_CTRL_REPLY, """{"mtype":12291,"sequence":0,"result":0}""".toByteArray())
                                else -> {
                                    if (here++ >= perSession) break // hangs up, as a printer that had enough
                                    asked++
                                    val n = Regex("\"sequence\":(\\d+)").find(text)!!.groupValues[1]
                                    frame(BambuFileChannel.MAGIC_CTRL_REPLY, """{"cmdtype":2,"sequence":$n,"result":0,"reply":{"path":"/a#x","size":2}}""".toByteArray() + "\n\n$n!".toByteArray())
                                }
                            }
                        }
                    }
                }
            }
        }.apply { isDaemon = true; start() }

        override fun close() { server.close(); thread.join(2_000) }
    }

    @Test
    fun oneSessionAnswersManyQuestions() = CountingService(perSession = 3).use { service ->
        val line = BambuFileChannel.Line(keepMs = 5_000)
        // A channel is made for every call, as the app does; they share the printer's line.
        fun ask() = String(BambuFileChannel({ Socket(InetAddress.getLoopbackAddress(), service.server.localPort) }, "testcod1", line).subFiles("/a", listOf("x")).getValue("x"))
        assertEquals(listOf("1!", "2!", "3!"), List(3) { ask() })
        assertEquals(1, service.sessions)
        // The printer hung up meanwhile: asked again on a new one, and nobody notices.
        assertEquals("1!", ask())
        assertEquals(2, service.sessions)
        assertEquals(4, service.asked)
    }

    /** Answers the setup, then every SUB_FILE request with all of [answers], one frame each. */
    private class MultiAnswerService(private val code: String, private val answers: ArrayDeque<String>) : AutoCloseable {
        val server = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
        val seen = java.util.concurrent.CopyOnWriteArrayList<String>()
        private val thread = Thread {
            runCatching {
                server.accept().use { socket ->
                    val input = DataInputStream(socket.getInputStream())
                    val output = socket.getOutputStream()
                    fun frame(magic: Int, payload: ByteArray) {
                        output.write(ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN).putInt(payload.size).putInt(magic).putInt(7).putInt(0).array())
                        output.write(payload)
                        output.flush()
                    }
                    while (true) {
                        val header = ByteArray(16).also { input.readFully(it) }
                        val b = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
                        val length = b.int
                        val magic = b.int
                        val payload = ByteArray(length).also { input.readFully(it) }
                        if (magic == BambuFileChannel.MAGIC_LOGIN) {
                            frame(BambuFileChannel.MAGIC_LOGIN_ACK, ByteArray(4))
                            continue
                        }
                        val text = String(payload)
                        seen += text
                        if ("\"mtype\":12291" in text && "cmdtype" !in text) {
                            frame(BambuFileChannel.MAGIC_CTRL_REPLY, """{"mtype":12291,"sequence":0,"result":0,"reply":{}}""".toByteArray())
                        } else if ("\"cmdtype\":2" in text) {
                            while (answers.isNotEmpty()) frame(BambuFileChannel.MAGIC_CTRL_REPLY, answers.removeFirst().toByteArray())
                        }
                    }
                }
            }
        }.apply { isDaemon = true; start() }

        fun channel() = BambuFileChannel({ Socket(InetAddress.getLoopbackAddress(), server.localPort) }, code)

        override fun close() {
            server.close()
            thread.join(2_000)
        }
    }

    @Test
    fun theModelsAreListedNewestFirstFromBothStorages() {
        FakeService("testcod1", ::printer).use { service ->
            val files = service.channel().listModels()
            assertEquals(listOf("Clips.3mf", "Benchy.gcode.3mf"), files.map { it.name })
            assertEquals(2625211L, files[1].sizeBytes)
            assertEquals("/cache/Benchy.gcode.3mf", files[1].path)
            assertTrue(service.seen.any { "\"type\":\"model\"" in it && "\"api_version\":2" in it })
        }
    }

    @Test
    fun aWrongAccessCodeOrNoAnswerIsAnError() {
        FakeService("testcod1", ::printer).use { service ->
            assertThrows(FileServiceException::class.java) { service.channel("wrongcod").listModels() }
        }
        FakeService("testcod1") { text -> if ("12291" in text) """{"mtype":12291,"sequence":0,"result":0}""" else """{"cmdtype":1,"mtype":12289,"sequence":${if ("emmc" in text) 1 else 2},"result":-1}""" }.use { service ->
            assertThrows(FileServiceException::class.java) { service.channel().listModels() }
        }
    }

    /**
     * A pretend file service for uploads, downloads, deletes and timelapse lists: every request after the setup
     * goes to [handle] as its JSON and the bytes after its blank line, and [handle] answers with [reply]. Takes
     * one connection after another.
     */
    private class OpsService(private val handle: OpsService.(json: String, bytes: ByteArray) -> Unit) : AutoCloseable {
        val server = ServerSocket(0, 4, InetAddress.getLoopbackAddress())
        val requests = CopyOnWriteArrayList<Pair<String, ByteArray>>()
        private var output: java.io.OutputStream? = null

        fun reply(json: String, bytes: ByteArray? = null) {
            // With bytes, the first byte of the magic is set too, as a P2S sends them (0x1a02013f).
            val magic = BambuFileChannel.MAGIC_CTRL_REPLY or if (bytes == null) 0 else 0x1a000000
            frame(magic, if (bytes == null) json.toByteArray() else json.toByteArray() + "\n\n".toByteArray() + bytes)
        }

        private fun frame(magic: Int, payload: ByteArray) {
            val out = output!!
            out.write(ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN).putInt(payload.size).putInt(magic).putInt(7).putInt(0).array())
            out.write(payload)
            out.flush()
        }

        private val thread = Thread {
            runCatching {
                while (!server.isClosed) {
                    server.accept().use { socket ->
                        val input = DataInputStream(socket.getInputStream())
                        output = socket.getOutputStream()
                        runCatching {
                            while (true) {
                                val header = ByteArray(16).also { input.readFully(it) }
                                val b = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
                                val length = b.int
                                val magic = b.int
                                val payload = ByteArray(length).also { input.readFully(it) }
                                if (magic == BambuFileChannel.MAGIC_LOGIN) {
                                    frame(BambuFileChannel.MAGIC_LOGIN_ACK, ByteArray(4))
                                    continue
                                }
                                val split = BambuFileFrames.indexOfBlankLine(payload)
                                val json = String(payload, 0, if (split < 0) payload.size else split)
                                val bytes = if (split < 0) ByteArray(0) else payload.copyOfRange(split + 2, payload.size)
                                if ("\"mtype\":12291" in json && "cmdtype" !in json) {
                                    frame(BambuFileChannel.MAGIC_CTRL_REPLY, """{"mtype":12291,"sequence":0,"result":0,"reply":{}}""".toByteArray())
                                    continue
                                }
                                requests += json to bytes
                                handle(json, bytes)
                            }
                        }
                    }
                }
            }
        }.apply { isDaemon = true; start() }

        override fun close() {
            server.close()
            thread.join(2_000)
        }
    }

    /** The file operations, on Android's channel or on the shared one (over a plain socket here). */
    private interface Ops {
        fun upload(path: String, data: ByteArray, onProgress: (Long) -> Unit = {})
        fun download(path: String): ByteArray
        fun delete(paths: List<String>)
        fun timelapses(): List<PrinterFile>
    }

    private fun androidOps(port: Int) = object : Ops {
        val channel = BambuFileChannel({ Socket(InetAddress.getLoopbackAddress(), port) }, "testcod1")
        override fun upload(path: String, data: ByteArray, onProgress: (Long) -> Unit) =
            channel.upload(path, "emmc", ByteArrayInputStream(data), data.size.toLong(), onProgress)
        override fun download(path: String): ByteArray {
            val out = ByteArrayOutputStream()
            val count = channel.download(path, out)
            assertEquals(out.size().toLong(), count)
            return out.toByteArray()
        }
        override fun delete(paths: List<String>) = channel.deleteFiles(paths)
        override fun timelapses() = channel.listTimelapses()
    }

    private fun sharedOps(port: Int) = object : Ops {
        val channel = LanFileChannel({ SocketConnection(Socket(InetAddress.getLoopbackAddress(), port)) }, "testcod1")
        override fun upload(path: String, data: ByteArray, onProgress: (Long) -> Unit) {
            val input = ByteArrayInputStream(data)
            channel.upload(path, "emmc", data.size.toLong(), { buffer, offset, length -> input.read(buffer, offset, length) }, onProgress)
        }
        override fun download(path: String): ByteArray {
            val out = ByteArrayOutputStream()
            val count = channel.download(path, { out.write(it) })
            assertEquals(out.size().toLong(), count)
            return out.toByteArray()
        }
        override fun delete(paths: List<String>) = channel.deleteFiles(paths)
        override fun timelapses() = channel.listTimelapses()
    }

    /** [test] against each channel, each with its own pretend service. */
    private fun onBothChannels(handle: OpsService.(json: String, bytes: ByteArray) -> Unit, test: (Ops, OpsService) -> Unit) {
        for (make in listOf(::androidOps, ::sharedOps)) {
            OpsService(handle).use { service -> test(make(service.server.localPort), service) }
        }
    }

    private fun md5Hex(bytes: ByteArray) = MessageDigest.getInstance("MD5").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun field(json: String, name: String): String? = Regex("\"$name\":(\"[^\"]*\"|-?\\d+)").find(json)?.groupValues?.get(1)?.trim('"')

    @Test
    fun anUploadSendsEveryPieceBeforeTheOneAnswer() {
        val data = kotlin.random.Random(6000).nextBytes(2500)
        onBothChannels({ json, _ ->
            when {
                // 1 KiB pieces: three for 2500 bytes. No answer to a piece but the last (as on the P2S).
                "\"total\"" in json -> reply("""{"cmdtype":5,"mtype":12289,"result":1,"sequence":1,"reply":{"chunk_size":1,"offset":0}}""")
                "\"file_md5\"" in json -> reply("""{"cmdtype":5,"mtype":12289,"result":0,"sequence":1}""")
            }
        }) { ops, service ->
            val progress = mutableListOf<Long>()
            ops.upload("Boat.gcode.3mf", data) { progress += it }
            val (start, _) = service.requests[0]
            assertTrue(start, "\"cmdtype\":5" in start && "\"type\":\"model\"" in start && "\"storage\":\"emmc\"" in start)
            assertTrue(start, "\"path\":\"Boat.gcode.3mf\"" in start && "\"total\":2500" in start)
            val pieces = service.requests.drop(1)
            assertEquals(listOf("0", "1", "2"), pieces.map { field(it.first, "frag_id") })
            assertEquals(listOf("0", "1024", "2048"), pieces.map { field(it.first, "offset") })
            assertEquals(listOf("1024", "1024", "452"), pieces.map { field(it.first, "size") })
            assertTrue(pieces.all { "\"sequence\":1" in it.first })
            assertEquals(listOf(null, null, md5Hex(data)), pieces.map { field(it.first, "file_md5") })
            assertArrayEquals(data, pieces.fold(ByteArray(0)) { all, piece -> all + piece.second })
            assertEquals(listOf(1024L, 2048L, 2500L), progress)
        }
    }

    @Test
    fun anUploadOverAFileOfTheSameNameGoesOnInOnePiece() {
        val data = "G1 X10\n".repeat(400).toByteArray()
        onBothChannels({ json, _ ->
            when {
                // 19: the name exists, go on; no piece size named: the P2S's 255 KiB, so one piece.
                "\"total\"" in json -> reply("""{"cmdtype":5,"mtype":12289,"result":19,"sequence":1}""")
                "\"file_md5\"" in json -> reply("""{"cmdtype":5,"mtype":12289,"result":0,"sequence":1}""")
            }
        }) { ops, service ->
            ops.upload("Boat.gcode.3mf", data)
            assertEquals(2, service.requests.size)
            assertFalse(service.requests.any { "\"cmdtype\":3" in it.first })
            assertArrayEquals(data, service.requests[1].second)
        }
    }

    @Test
    fun anUploadThePrinterRefusesSaysWhy() {
        onBothChannels({ json, _ ->
            if ("\"total\"" in json) reply("""{"cmdtype":5,"mtype":12289,"result":20,"sequence":1}""")
        }) { ops, service ->
            val error = runCatching { ops.upload("Big.gcode.3mf", ByteArray(5000)) }.exceptionOrNull()
            assertTrue("$error", error is FileServiceException && error.result == 20L && "space" in error.message!!)
            assertEquals(1, service.requests.size)
        }
        // A refusal after the pieces (the P2S's -9203 when a client waits between pieces).
        onBothChannels({ json, _ ->
            when {
                "\"total\"" in json -> reply("""{"cmdtype":5,"mtype":12289,"result":1,"sequence":1,"reply":{"chunk_size":1}}""")
                "\"frag_id\":0" in json -> reply("""{"cmdtype":5,"mtype":12289,"result":-9203,"sequence":1}""")
            }
        }) { ops, _ ->
            val error = runCatching { ops.upload("Boat.gcode.3mf", ByteArray(3000)) }.exceptionOrNull()
            assertTrue("$error", error is FileServiceException && error.result == -9203L)
        }
    }

    @Test
    fun aDownloadSkipsTheParametersAndChecksTheFile() {
        val data = kotlin.random.Random(4).nextBytes(50_000)
        onBothChannels({ json, _ ->
            if ("\"cmdtype\":4" !in json) return@onBothChannels
            reply("""{"cmdtype":4,"mtype":12289,"result":1,"sequence":1,"reply":{"mem_dl_param_size":12,"total":50000,"size":0}}""", ByteArray(12) { 7 })
            // Something left from before, to be skipped.
            reply("""{"cmdtype":1,"mtype":12289,"result":0,"sequence":9,"reply":{}}""")
            for (at in 0 until 50_000 step 20_480) {
                val end = minOf(at + 20_480, 50_000)
                val last = end == 50_000
                val tail = if (last) ""","file_md5":"${md5Hex(data)}"""" else ""
                reply("""{"cmdtype":4,"mtype":12289,"result":${if (last) 0 else 1},"sequence":1,"reply":{"offset":$at,"size":${end - at},"total":50000$tail}}""", data.copyOfRange(at, end))
            }
        }) { ops, service ->
            assertArrayEquals(data, ops.download("/timelapse/video_1.mp4"))
            val request = service.requests.single().first
            assertTrue(request, "\"cmdtype\":4" in request && "\"path\":\"/timelapse/video_1.mp4\"" in request && "\"offset\":0" in request)
        }
    }

    @Test
    fun aDamagedOrMissingDownloadIsAnError() {
        onBothChannels({ json, _ ->
            if ("\"cmdtype\":4" in json) reply("""{"cmdtype":4,"result":0,"sequence":1,"reply":{"total":4,"file_md5":"00000000000000000000000000000000"}}""", "data".toByteArray())
        }) { ops, _ ->
            assertThrows(FileServiceException::class.java) { ops.download("/a.mp4") }
        }
        onBothChannels({ json, _ ->
            if ("\"cmdtype\":4" in json) reply("""{"cmdtype":4,"result":10,"sequence":1}""")
        }) { ops, _ ->
            val error = runCatching { ops.download("/gone.mp4") }.exceptionOrNull()
            assertTrue("$error", error is FileServiceException && error.result == 10L)
        }
    }

    @Test
    fun aDeleteSendsThePathsAndSaysWhyItFailed() {
        onBothChannels({ json, _ ->
            if ("\"cmdtype\":3" !in json) return@onBothChannels
            reply("""{"cmdtype":3,"mtype":12289,"result":${if ("/gone.3mf" in json) 10 else 0},"sequence":1}""")
        }) { ops, service ->
            ops.delete(listOf("/cache/Boat.gcode.3mf"))
            assertTrue(service.requests[0].first, "\"req\":{\"paths\":[\"/cache/Boat.gcode.3mf\"]}" in service.requests[0].first)
            val error = runCatching { ops.delete(listOf("/gone.3mf")) }.exceptionOrNull()
            assertTrue("$error", error is FileServiceException && error.result == 10L)
        }
    }

    @Test
    fun timelapsesAreListedFromBothStoragesNewestFirst() {
        onBothChannels({ json, _ ->
            val seq = field(json, "sequence")
            when {
                "\"storage\":\"internal\"" in json -> reply(
                    """{"cmdtype":1,"mtype":12289,"result":0,"sequence":$seq,"reply":{"file_lists":[""" +
                        """{"name":"video_a.mp4","path":"/timelapse/video_a.mp4","size":9000000,"time":1765500000},""" +
                        """{"name":"video_a.jpg","path":"/timelapse/thumbnail/video_a.jpg","size":3000,"time":1765500000}]}}""",
                )
                "\"type\":\"timelapse\"" in json -> reply(
                    """{"cmdtype":1,"mtype":12289,"result":0,"sequence":$seq,"reply":{"file_lists":[{"name":"video_b.mp4","path":"/usb/timelapse/video_b.mp4","time":1765600000}]}}""",
                )
            }
        }) { ops, service ->
            assertEquals(listOf("/usb/timelapse/video_b.mp4", "/timelapse/video_a.mp4"), ops.timelapses().map { it.path })
            assertEquals(2, service.requests.count { "\"type\":\"timelapse\"" in it.first })
        }
    }
}
