package dev.skye.orcahandy.core.lan

import dev.skye.orcahandy.core.JsonValue
import dev.skye.orcahandy.core.StrictJsonParser
import dev.skye.orcahandy.core.hexString
import dev.skye.orcahandy.core.log.LogWords
import dev.skye.orcahandy.core.log.OrcaLog
import dev.skye.orcahandy.core.log.logFailure
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import kotlin.concurrent.withLock

/**
 * The printer's file service on TCP 6000 (P2S and newer: Device -> Files in Bambu Studio): its models and
 * timelapses, read, downloaded, uploaded and deleted. Facts from open-bamboo-networking's research notes
 * (06.04, 09.06; no code taken): implicit TLS (the pinned certificate, CN = serial), then 16-byte
 * little-endian frames (payload length, magic, sequence, 0): a login on subchannel 1 (`bblp` and the access
 * code, 8 bytes each, NUL-padded), a `StartStreamEx` setup and JSON requests on subchannel 2: `LIST_INFO`
 * (`cmdtype` 1), `SUB_FILE` (2), `FILE_DEL` (3), `FILE_DOWNLOAD` (4), `FILE_UPLOAD` (5). Replies match on
 * `cmdtype`; anything else is skipped. Each call is its own TLS session. There is no rename.
 *
 * [line]: the printer's, shared by its channels, so its calls wait for each other (it is said to take several sessions
 * at once, but with pictures being read in the background a P2S stopped answering the list itself) and
 * the next one uses the session the last one left open: opening one took 0.7 of the 0.8 s a small question cost.
 */
class BambuFileChannel(
    private val openSocket: () -> Socket,
    private val accessCode: String,
    private val line: Line = Line(),
) {
    private val random = SecureRandom()
    private var sequence = random.nextInt(0x7000_0000)

    /** An open session; [next] numbers its requests. */
    private class Link(val socket: Socket, val input: DataInputStream, val output: OutputStream) {
        private var requests = 0
        fun next(): Int = ++requests

        /** Something of the answer came: asking again could give it twice. */
        var answered = false

        /** An answer was given up on and may still come: not to be mixed with the next one's. */
        var spoiled = false
    }

    /** One printer's way in: one caller at a time, first come first served, and the session kept open a moment. */
    class Line(private val keepMs: Long = 0) {
        internal val turn = java.util.concurrent.locks.ReentrantLock(true)
        private var kept: Any? = null
        private var keptSocket: Socket? = null
        private var closing: java.util.concurrent.ScheduledFuture<*>? = null

        internal fun take(): Any? {
            closing?.cancel(false)
            return kept.also { kept = null; keptSocket = null }
        }

        internal fun leave(link: Any, socket: Socket) {
            if (keepMs <= 0) return runCatching { socket.close() }.let { }
            kept = link
            keptSocket = socket
            closing = closer.schedule({ turn.withLock { if (kept === link) { kept = null; keptSocket = null; runCatching { socket.close() } } } }, keepMs, java.util.concurrent.TimeUnit.MILLISECONDS)
        }

        private companion object {
            val closer: java.util.concurrent.ScheduledExecutorService =
                java.util.concurrent.Executors.newSingleThreadScheduledExecutor { Thread(it, "printer-files-closer").apply { isDaemon = true } }
        }
    }

    private fun leave(link: Link) {
        // An upload's end waits longer; the next question shouldn't.
        if (link.spoiled || runCatching { link.socket.soTimeout = READ_TIMEOUT_MS }.isFailure) runCatching { link.socket.close() }
        else line.leave(link, link.socket)
    }

    /** [block] with its time and outcome in the log: what the printer's file service was asked, and how it went. */
    private fun <T> logged(what: String, detail: (T) -> String = { "" }, block: () -> T): T {
        val started = System.nanoTime()
        try {
            val out = block()
            OrcaLog.i(LogWords.PRINTER, "files: $what done in ${(System.nanoTime() - started) / 1_000_000} ms${detail(out)}")
            return out
        } catch (e: Exception) {
            OrcaLog.w(LogWords.PRINTER, "files: $what failed after ${(System.nanoTime() - started) / 1_000_000} ms: ${OrcaLog.describe(e)}")
            throw e
        }
    }

    private fun open(): Link {
        val started = System.nanoTime()
        val socket = try {
            openSocket()
        } catch (e: Exception) {
            OrcaLog.w(LogWords.PRINTER, "files: connecting to the file service failed after ${(System.nanoTime() - started) / 1_000_000} ms: ${OrcaLog.describe(e)}")
            throw e
        }
        try {
            socket.soTimeout = READ_TIMEOUT_MS
            val link = Link(socket, DataInputStream(socket.getInputStream().buffered()), socket.getOutputStream())
            login(link.input, link.output)
            setup(link.input, link.output)
            OrcaLog.d(LogWords.PRINTER, "files: session opened in ${(System.nanoTime() - started) / 1_000_000} ms")
            return link
        } catch (e: Exception) {
            OrcaLog.w(LogWords.PRINTER, "files: login or setup failed after ${(System.nanoTime() - started) / 1_000_000} ms: ${OrcaLog.describe(e)}")
            runCatching { socket.close() }
            throw e
        }
    }

    /**
     * [block] on the session left open, or a new one. A question ([again]) that fails on the one left open, which the
     * printer may have closed meanwhile, is asked once more on a new one; what changes something isn't.
     */
    private fun <T> session(again: Boolean = true, block: (Link) -> T): T = line.turn.withLock {
        val left = line.take() as Link?
        if (left != null && !again) runCatching { left.socket.close() }
        if (left != null && again) {
            try {
                left.answered = false
                return block(left).also { leave(left) }
            } catch (e: IOException) {
                OrcaLog.i(LogWords.PRINTER, "files: the session left open failed (${OrcaLog.describe(e)})${if (left.answered || e is FileServiceException && e.result != null) ", not asking again" else ", asking again on a new one"}")
                runCatching { left.socket.close() }
                if (left.answered || e is FileServiceException && e.result != null) throw e
            }
        }
        val link = open()
        try {
            block(link).also { leave(link) }
        } catch (e: Exception) {
            runCatching { link.socket.close() }
            throw e
        }
    }

    /**
     * The models on the printer: its internal storage (where Send to Printer puts them) and the USB stick,
     * newest first. A storage that answers with an error is left out; none answering is an error.
     */
    fun listModels(storages: List<String?> = listOf("emmc", null)): List<PrinterFile> =
        logged<List<PrinterFile>>("listing models", { ", ${it.size} files" }) { list("model", storages, BambuFileFrames::isModel, "files") }

    /**
     * The printer's own timelapse videos (`LIST_INFO` with `type:"timelapse"`), newest first: by default its
     * internal storage (`storage:"internal"`, Studio's Internal tab, notes 09.06.1) and the USB stick (no
     * storage, Studio's External tab). Unsure until tried on the P2S: whether it calls its internal storage
     * "internal" here (models use "emmc"); a storage that answers with an error is just left out.
     */
    fun listTimelapses(storages: List<String?> = listOf("internal", null)): List<PrinterFile> =
        logged<List<PrinterFile>>("listing timelapses", { ", ${it.size} files" }) { list("timelapse", storages, BambuFileFrames::isTimelapse, "timelapses") }

    private fun list(type: String, storages: List<String?>, accept: (String) -> Boolean, what: String): List<PrinterFile> = session { link ->
        var answered = 0
        val files = LinkedHashMap<String, PrinterFile>()
        storages.forEachIndexed { index, storage ->
            val reply = request(link.input, link.output, cmdtype = LIST_INFO, sequence = link.next(), req = BambuFileFrames.listRequest(type, storage))
            if (reply.result != 0L) return@forEachIndexed
            answered++
            BambuFileFrames.parseList(reply.fields, accept).forEach { files.putIfAbsent(it.path, it) }
        }
        if (answered == 0) throw FileServiceException("The printer didn't list its $what.")
        files.values.sortedByDescending { it.modifiedEpochSeconds ?: 0 }
    }

    /**
     * Deletes [paths] (full paths, as the list gives them) on the printer: `FILE_DEL` (3) with `{"paths":[...]}`.
     * Its answer 0 is done; 1 (CONTINUE) counts as done too, as the research tools take it (unclear whether a
     * multi-file delete answers once per file: only the first answer is read). Anything else is a
     * [FileServiceException] with the printer's code. The notes warn of firmware deleting the wrong file when
     * a `storage` is added, so none is sent.
     */
    fun deleteFiles(paths: List<String>) {
        require(paths.isNotEmpty() && paths.size <= MAX_DELETE) { "1 to $MAX_DELETE paths" }
        logged<Unit>("deleting ${paths.joinToString(", ") { "\"$it\"" }}") { session(again = false) { link -> deleteOn(link, paths) } }
    }

    private fun deleteOn(link: Link, paths: List<String>) {
        val reply = request(link.input, link.output, cmdtype = FILE_DEL, sequence = link.next(), req = BambuFileFrames.deleteRequest(paths))
        if (reply.result != RESULT_SUCCESS && reply.result != CONTINUE) throw BambuFileFrames.failure(reply.result, "delete it")
    }

    /**
     * Downloads the file at [path] into [out] as it comes (`FILE_DOWNLOAD`, 4: `{"path":...,"offset":0}`), at
     * most [maxBytes]; returns how many bytes came. The printer answers with frames of one sequence, each its
     * JSON, "\n\n" and a piece (20 KiB in the notes), result 1 while more follow and 0 with the last; a memory
     * file's first frame carries 12 bytes of parameters (`mem_dl_param_size`), not the file. The last frame's
     * `total` and `file_md5`, when given, are checked. Only seen in the notes for a preview ("mem:/26"); the
     * notes' own tools refuse model files under "/userdata/model/" (P2S internal cache) as not downloadable.
     * On an error, what was written is incomplete.
     */
    fun download(path: String, out: OutputStream, maxBytes: Long = MAX_DOWNLOAD_BYTES): Long =
        logged<Long>("downloading \"$path\"", { ", $it bytes" }) { downloadFile(path, out, maxBytes) }

    private fun downloadFile(path: String, out: OutputStream, maxBytes: Long): Long = session { link ->
        val seq = link.next()
        writeFrame(link.output, MAGIC_CTRL, BambuFileFrames.requestJson(FILE_DOWNLOAD, seq, BambuFileFrames.downloadRequest(path)).encodeToByteArray())
        val md5 = MessageDigest.getInstance("MD5")
        var written = 0L
        var skipped = 0
        var result: Long? = CONTINUE
        var last: Map<String, JsonValue> = emptyMap()
        while (result == CONTINUE) {
            val (magic, payload) = readFrame(link.input)
            val split = if (BambuFileFrames.isReply(magic)) indexOfBlankLine(payload) else -1
            val fields = if (BambuFileFrames.isReply(magic)) BambuFileFrames.replyHead(payload, split) else null
            if (fields == null || !BambuFileFrames.answers(fields, FILE_DOWNLOAD, seq)) {
                if (skipped < 3) note("download: skipped ${BambuFileFrames.shape(magic, payload)}")
                if (++skipped > MAX_SKIPPED) throw FileServiceException("The printer didn't answer the download.")
                continue
            }
            link.answered = true
            BambuFileFrames.downloadTotal(fields)?.let { if (it > maxBytes) throw FileServiceException("The file is bigger than ${maxBytes / 1_000_000} MB.") }
            val start = BambuFileFrames.downloadDataStart(fields, payload, split)
            val count = payload.size - start
            if (count > 0) {
                written += count
                if (written > maxBytes) throw FileServiceException("The printer sent more than ${maxBytes / 1_000_000} MB.")
                out.write(payload, start, count)
                md5.update(payload, start, count)
            }
            result = number(fields["result"])
            last = fields
        }
        if (result != RESULT_SUCCESS) {
            note("download: ended after $written bytes with result $result")
            throw BambuFileFrames.failure(result, "download it")
        }
        BambuFileFrames.checkDownloadEnd(last, written, md5.digest().hexString())
        written
    }

    /**
     * Uploads [total] bytes from [source] as [path] on [storage] ("emmc": the internal storage, Studio's Send to
     * Printer > Cache; "udisk": the USB stick), as the notes (06.04) saw Send to Printer do it on a P2S, all on
     * one sequence:
     *  1. the start, `{"type":"model","storage","path":<name>,"total"}`, and its answer: 1 (go on) or 19 (that
     *     name exists: go on, it is overwritten; no delete first), with the piece size (`chunk_size`, KiB:
     *     255 on the P2S) and a start `offset` (0 in the notes; another is taken as the printer holding that
     *     much already, and the rest is sent);
     *  2. every piece back to back, `{"frag_id","offset","size"}` + "\n\n" + its bytes, the last with the whole
     *     file's lower-case MD5 (`file_md5`), never waiting for an answer between pieces (the P2S breaks off
     *     with -9203 when a client does);
     *  3. one answer for the whole file: 0 done (19 taken as done too).
     * [path] is the wire's `path`, which the notes' only example fills with just the file's name
     * ("Boat.gcode.3mf", no folder); where it then lists is for the caller to look up. [onProgress] gets the
     * bytes sent so far after each piece.
     */
    fun upload(path: String, storage: String = "emmc", source: InputStream, total: Long, onProgress: (Long) -> Unit = {}) {
        require(total > 0) { "nothing to upload" }
        require(path.isNotBlank()) { "no name" }
        OrcaLog.i(LogWords.PRINTER, "files: uploading \"$path\" to $storage, ${LogWords.size(total)}")
        logged<Unit>("uploading \"$path\" ($total bytes)") { session(again = false) { link -> uploadOn(link, path, storage, source, total, onProgress) } }
    }

    private fun uploadOn(link: Link, path: String, storage: String, source: InputStream, total: Long, onProgress: (Long) -> Unit) {
        val seq = link.next()
        val start = request(link.input, link.output, cmdtype = FILE_UPLOAD, sequence = seq, req = BambuFileFrames.uploadStartRequest(storage, path, total))
        if (start.result != CONTINUE && start.result != RESULT_FILE_EXIST) throw BambuFileFrames.failure(start.result, "upload it")
        val pieceBytes = BambuFileFrames.uploadPieceBytes(start.fields)
        val buffer = ByteArray(pieceBytes)
        val md5 = MessageDigest.getInstance("MD5")
        // Bytes the printer says it has already still count in the whole file's MD5.
        var offset = 0L
        val from = BambuFileFrames.uploadStartOffset(start.fields, total)
        while (offset < from) {
            val n = minOf(pieceBytes.toLong(), from - offset).toInt()
            readFully(source, buffer, n)
            md5.update(buffer, 0, n)
            offset += n
        }
        var fragId = 0
        while (offset < total) {
            val size = minOf(pieceBytes.toLong(), total - offset).toInt()
            readFully(source, buffer, size)
            md5.update(buffer, 0, size)
            val last = offset + size >= total
            val json = BambuFileFrames.requestJson(FILE_UPLOAD, seq, BambuFileFrames.uploadPieceRequest(fragId, offset, size, if (last) md5.digest().hexString() else null))
            try {
                writeFrame(link.output, MAGIC_CTRL, BambuFileFrames.withBytes(json, buffer, size))
            } catch (broken: IOException) {
                // The printer stopped taking pieces: its reason, if it said one before closing.
                val why = runCatching {
                    link.socket.soTimeout = BROKEN_UPLOAD_WAIT_MS
                    awaitReply(link.input, FILE_UPLOAD, seq)
                }.logFailure(LogWords.PRINTER, "files: reading why the upload of \"$path\" broke").getOrNull()
                throw why?.let { BambuFileFrames.failure(it.result, "upload it") } ?: broken
            }
            offset += size
            fragId++
            onProgress(offset)
        }
        // The printer checks and stores the whole file before it answers.
        link.socket.soTimeout = UPLOAD_END_TIMEOUT_MS
        val done = awaitReply(link.input, FILE_UPLOAD, seq)
        if (done.result != RESULT_SUCCESS && done.result != RESULT_FILE_EXIST) throw BambuFileFrames.failure(done.result, "upload it")
    }

    /** Exactly [count] bytes of [source] into [buffer]; a source that ends sooner is an error. */
    private fun readFully(source: InputStream, buffer: ByteArray, count: Int) {
        var done = 0
        while (done < count) {
            val n = source.read(buffer, done, count - done)
            if (n < 0) throw FileServiceException("The file ended before its size.")
            done += n
        }
    }

    /**
     * Pieces of a model file on the printer, the way Bambu Studio's file browser reads them without
     * downloading the file: `SUB_FILE` (cmdtype 2) with "<path>#<inner path>" for each (no zip). The
     * printer answers each with its path, size and bytes, result 1 while more follow and 0 at the end.
     * Inner paths it doesn't have are simply missing from the map.
     */
    fun subFiles(path: String, inner: List<String>): Map<String, ByteArray> =
        logged<Map<String, ByteArray>>("reading ${inner.size} piece(s) of \"$path\"", { ", ${it.size} came (${it.values.sumOf { bytes -> bytes.size }} bytes)" }) { piecesOf(path, inner) }

    private fun piecesOf(path: String, inner: List<String>): Map<String, ByteArray> {
        // Files in the printer's own history refuse the usual way of asking; Studio has two others.
        for (form in AskForm.entries) {
            val parts = LinkedHashMap<String, java.io.ByteArrayOutputStream>()
            val result = receive(path, inner, MAX_SUB_FILE_BYTES, form) { name, data -> parts.getOrPut(name) { java.io.ByteArrayOutputStream() }.write(data) }
            if (form != AskForm.PLAIN) note("pieces, asked $form: result $result, ${parts.size} came, ${parts.values.sumOf { it.size() }} bytes")
            if (result == RESULT_NOT_UNDERSTOOD && parts.isEmpty()) continue
            // Busy, timed out, no storage: not the same as a file without that piece.
            if (parts.isEmpty() && result in NOT_NOW) throw BambuFileFrames.failure(result, "read it")
            return if (form == AskForm.ZIPPED) unzipped(parts.values) else parts.mapValues { it.value.toByteArray() }
        }
        return emptyMap()
    }

    /** The ways Bambu Studio asks for pieces of a file: each as it is, the same without saying so, or all in one zip. */
    private enum class AskForm(val zip: Boolean?) { PLAIN(false), BARE(null), ZIPPED(true) }

    private fun unzipped(zips: Collection<java.io.ByteArrayOutputStream>): Map<String, ByteArray> = buildMap {
        for (bytes in zips) java.util.zip.ZipInputStream(bytes.toByteArray().inputStream()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                put(entry.name, zip.readBytes())
            }
        }
    }

    /**
     * #14: one piece of a file ([inner], the plate's G-code: "Metadata/plate_1.gcode") streamed into [out] as it
     * comes, for pieces too big to hold (tens of MB), at most [maxBytes]. Returns how many bytes came.
     */
    fun subFileTo(path: String, inner: String, out: java.io.OutputStream, maxBytes: Long = MAX_STREAMED_BYTES): Long =
        logged<Long>("streaming \"$inner\" of \"$path\"", { ", $it bytes" }) {
            var written = 0L
            receive(path, listOf(inner), maxBytes) { name, data ->
                if (name == inner) {
                    out.write(data)
                    written += data.size
                }
            }
            written
        }

    /** Gives the printer's last result (0: all came). */
    private fun receive(path: String, inner: List<String>, maxBytes: Long, form: AskForm = AskForm.PLAIN, sink: (inner: String, data: ByteArray) -> Unit): Long = session { link ->
        require(inner.isNotEmpty() && inner.size <= MAX_SUB_FILES) { "1 to $MAX_SUB_FILES inner paths" }
        receiveOn(link, path, inner, maxBytes, form, sink)
    }

    private fun receiveOn(link: Link, path: String, inner: List<String>, maxBytes: Long, form: AskForm, sink: (inner: String, data: ByteArray) -> Unit): Long {
        val input = link.input
        val output = link.output
        val req = JsonValue.Obj(
            buildMap {
                put("paths", JsonValue.Arr(inner.map { JsonValue.Str("$path#$it") }))
                form.zip?.let { put("zip", JsonValue.Bool(it)) }
            },
        )
        val seq = link.next()
        writeFrame(output, MAGIC_CTRL, BambuFileFrames.requestJson(SUB_FILE, seq, req).encodeToByteArray())
        var total = 0L
        var skipped = 0
        var answered = 0
        while (true) {
            val (magic, payload) = try {
                readFrame(input)
            } catch (silent: java.net.SocketTimeoutException) {
                // Pieces the file hasn't got can go unanswered: what came before stands.
                note("pieces: silence after $answered answers and $total bytes")
                link.spoiled = true
                if (answered > 0) return CONTINUE
                throw silent
            }
            if (!BambuFileFrames.isReply(magic)) {
                if (++skipped > MAX_SKIPPED) throw FileServiceException("The printer didn't answer the file request.")
                continue
            }
            val split = indexOfBlankLine(payload)
            val head = payload.decodeToString(0, if (split < 0) payload.size else split)
            val fields = (runCatching { StrictJsonParser.parse(head, maxDepth = 8) }.logFailure(LogWords.PRINTER, "files: reading a reply's JSON").getOrNull() as? JsonValue.Obj)?.fields
            if (fields == null || !BambuFileFrames.answers(fields, SUB_FILE, seq)) {
                if (skipped < 3) note("pieces: skipped ${BambuFileFrames.shape(magic, payload)}")
                if (++skipped > MAX_SKIPPED) throw FileServiceException("The printer didn't answer the file request.")
                continue
            }
            answered++
            link.answered = true
            val result = number(fields["result"]) ?: -1
            if (result != CONTINUE && result != 0L) note("pieces: ${inner.size} asked, ended with ${BambuFileFrames.shape(magic, payload)}")
            val reply = (fields["reply"] as? JsonValue.Obj)?.fields
            val replyPath = (reply?.get("path") as? JsonValue.Str)?.value
            if (replyPath != null && split >= 0) {
                val data = payload.copyOfRange(split + 2, payload.size)
                total += data.size
                if (total > maxBytes) throw FileServiceException("The printer sent more than ${maxBytes / 1_000_000} MB.")
                if (data.isNotEmpty()) sink(replyPath.substringAfter('#'), data)
            }
            // Done, or an error for the whole request (the file isn't there, say): what came so far stands.
            if (result != CONTINUE) return result
        }
    }

    /** Where the JSON of a reply ends ("\n\n" before its bytes), or -1. */
    private fun indexOfBlankLine(payload: ByteArray): Int = BambuFileFrames.indexOfBlankLine(payload)

    private class Reply(val fields: Map<String, JsonValue>, val result: Long?)

    private fun login(input: DataInputStream, output: OutputStream) {
        writeFrame(output, MAGIC_LOGIN, BambuFileFrames.loginPayload(accessCode))
        val (magic, _) = readFrame(input)
        if (magic != MAGIC_LOGIN_ACK) throw FileServiceException("The printer refused the file service login.")
    }

    private fun setup(input: DataInputStream, output: OutputStream) {
        val id = (1..8).map { ID_CHARS[random.nextInt(ID_CHARS.length)] }.joinToString("")
        writeFrame(output, MAGIC_CTRL, BambuFileFrames.setupJson(id, CLIENT_VERSION).encodeToByteArray())
        // The setup's short answer ({"mtype":12291,...,"result":0}); a refusal ends here.
        repeat(MAX_SKIPPED) {
            val fields = readJson(input) ?: return@repeat
            if (number(fields["mtype"]) == SETUP_MTYPE) {
                val result = number(fields["result"])
                if (result != null && result != 0L) throw FileServiceException("The printer refused the file service (result $result).")
                return
            }
        }
        throw FileServiceException("The printer didn't answer the file service setup.")
    }

    private fun request(input: DataInputStream, output: OutputStream, cmdtype: Long, sequence: Int, req: JsonValue.Obj): Reply {
        writeFrame(output, MAGIC_CTRL, BambuFileFrames.requestJson(cmdtype, sequence, req).encodeToByteArray())
        return awaitReply(input, cmdtype, sequence)
    }

    /** The next answer to [cmdtype] on [sequence]; other frames (left from before, notices) are skipped. */
    private fun awaitReply(input: DataInputStream, cmdtype: Long, sequence: Int): Reply {
        repeat(MAX_SKIPPED) {
            val fields = readJson(input) ?: return@repeat
            if (number(fields["cmdtype"]) == cmdtype && number(fields["sequence"]) == sequence.toLong()) {
                return Reply(fields, number(fields["result"]))
            }
        }
        throw FileServiceException("The printer didn't answer the file request.")
    }

    private fun writeFrame(output: OutputStream, magic: Int, payload: ByteArray) {
        output.write(BambuFileFrames.header(payload.size, magic, sequence++))
        if (payload.isNotEmpty()) output.write(payload)
        output.flush()
    }

    /** One frame: its magic and payload. */
    private fun readFrame(input: DataInputStream): Pair<Int, ByteArray> {
        val header = ByteArray(16)
        try {
            input.readFully(header)
        } catch (closed: EOFException) {
            throw FileServiceException("The printer closed the file service.")
        }
        val (length, magic) = BambuFileFrames.readHeader(header)
        val payload = ByteArray(length)
        input.readFully(payload)
        return magic to payload
    }

    /** The JSON of the next reply frame (before a "\n\n" and binary, if any), or null for one that isn't. */
    private fun readJson(input: DataInputStream): Map<String, JsonValue>? {
        val (magic, payload) = readFrame(input)
        if (!BambuFileFrames.isReply(magic)) return null
        return BambuFileFrames.replyFields(payload)
    }

    companion object {
        /** For the app's log: what the printer's service did that wasn't expected. Numbers only, no file names. */
        @Volatile var note: (String) -> Unit = { OrcaLog.i(LogWords.PRINTER, "files: $it") }

        /** One entry per model; see [BambuFileFrames.distinctCopies]. */
        fun distinctCopies(files: List<PrinterFile>): List<PrinterFile> = BambuFileFrames.distinctCopies(files)

        const val PORT = 6000
        private const val READ_TIMEOUT_MS = 10_000
        private const val MAX_SKIPPED = 16
        private const val LIST_INFO = BambuFileFrames.LIST_INFO
        private const val SUB_FILE = BambuFileFrames.SUB_FILE
        private const val FILE_DEL = BambuFileFrames.FILE_DEL
        private const val FILE_DOWNLOAD = BambuFileFrames.FILE_DOWNLOAD
        private const val FILE_UPLOAD = BambuFileFrames.FILE_UPLOAD
        private const val RESULT_SUCCESS = BambuFileFrames.RESULT_SUCCESS
        private const val CONTINUE = BambuFileFrames.RESULT_CONTINUE
        private const val RESULT_FILE_EXIST = BambuFileFrames.RESULT_FILE_EXIST
        /** ERROR_PIPE, _CANCEL, _RES_BUSY, _TIME_OUT, STORAGE_UNAVAILABLE. */
        private val NOT_NOW = setOf(3L, 4L, 5L, 6L, 17L)

        /** ERROR_JSON: the printer takes no such request for this file. */
        private const val RESULT_NOT_UNDERSTOOD = 2L
        private const val MAX_SUB_FILES = 16
        private const val MAX_SUB_FILE_BYTES = 6_000_000L
        private const val MAX_DELETE = 64

        /** A plate's G-code: a long print's runs to tens of MB. */
        private const val MAX_STREAMED_BYTES = 200_000_000L

        /** A whole file: a long print's timelapse can run to hundreds of MB. */
        private const val MAX_DOWNLOAD_BYTES = 2_000_000_000L

        /** The answer after a whole upload: the printer checks and stores the file first (the notes' tools wait 180 s). */
        private const val UPLOAD_END_TIMEOUT_MS = 120_000

        /** For the printer's reason once an upload's connection broke. */
        private const val BROKEN_UPLOAD_WAIT_MS = 2_000
        private const val SETUP_MTYPE = 12291L
        private const val CLIENT_VERSION = "02.03.00.62"
        private const val ID_CHARS = "abcdefghijklmnopqrstuvwxyz0123456789"

        // The frames themselves are shared (BambuFileFrames); these names stay for the tests' fake printer.
        internal const val MAGIC_LOGIN = BambuFileFrames.MAGIC_LOGIN
        internal const val MAGIC_LOGIN_ACK = BambuFileFrames.MAGIC_LOGIN_ACK
        internal const val MAGIC_CTRL = BambuFileFrames.MAGIC_CTRL
        internal const val MAGIC_CTRL_REPLY = BambuFileFrames.MAGIC_CTRL_REPLY

        internal fun parseList(fields: Map<String, JsonValue>): List<PrinterFile> = BambuFileFrames.parseList(fields)

        private fun number(value: JsonValue?): Long? = BambuFileFrames.number(value)
    }
}
