package dev.skye.orcahandy.core.lan

import dev.skye.orcahandy.core.ByteSink
import dev.skye.orcahandy.core.Digests
import dev.skye.orcahandy.core.JsonValue
import dev.skye.orcahandy.core.StrictJsonParser
import dev.skye.orcahandy.core.hexString
import dev.skye.orcahandy.core.log.LogWords
import dev.skye.orcahandy.core.log.OrcaLog
import dev.skye.orcahandy.core.log.logFailure
import dev.skye.orcahandy.core.monotonicNanos
import dev.skye.orcahandy.core.net.ByteConnection
import dev.skye.orcahandy.core.net.ConnectionReader
import kotlinx.io.EOFException
import kotlinx.io.IOException
import kotlin.random.Random

/**
 * BambuFileChannel's shared successor (OrcaHandy on iOS): the printer's file service on TCP 6000
 * (P2S and newer) over a [ByteConnection] so iOS can list, read, download, upload and delete the printer's files
 * too. The same frames and requests ([BambuFileFrames]); see BambuFileChannel for where the facts come from and
 * what is still unsure about each request. Android keeps BambuFileChannel until this one has run against a printer.
 */
class LanFileChannel(private val open: () -> ByteConnection, private val accessCode: String) {
    private var sequence = Random.nextInt(0x7000_0000)

    private class Link(val connection: ByteConnection) {
        val reader = ConnectionReader(connection)
    }

    /** [block] with its time and outcome in the log: what the printer's file service was asked, and how it went. */
    private fun <T> logged(what: String, detail: (T) -> String = { "" }, block: () -> T): T {
        val started = monotonicNanos()
        try {
            val out = block()
            OrcaLog.i(LogWords.PRINTER, "files: $what done in ${(monotonicNanos() - started) / 1_000_000} ms${detail(out)}")
            return out
        } catch (e: Exception) {
            OrcaLog.w(LogWords.PRINTER, "files: $what failed after ${(monotonicNanos() - started) / 1_000_000} ms: ${OrcaLog.describe(e)}")
            throw e
        }
    }

    private inline fun <T> session(block: (Link) -> T): T = open().use { connection ->
        connection.readTimeoutMs = READ_TIMEOUT_MS
        val link = Link(connection)
        login(link)
        setup(link)
        block(link)
    }

    /** The models on the printer (internal storage and USB stick), newest first. */
    fun listModels(storages: List<String?> = listOf("emmc", null)): List<PrinterFile> =
        logged<List<PrinterFile>>("listing models", { ", ${it.size} files" }) { list("model", storages, BambuFileFrames::isModel, "files") }

    /** The printer's own timelapse videos (internal storage and USB stick), newest first; see BambuFileChannel. */
    fun listTimelapses(storages: List<String?> = listOf("internal", null)): List<PrinterFile> =
        logged<List<PrinterFile>>("listing timelapses", { ", ${it.size} files" }) { list("timelapse", storages, BambuFileFrames::isTimelapse, "timelapses") }

    private fun list(type: String, storages: List<String?>, accept: (String) -> Boolean, what: String): List<PrinterFile> = session { link ->
        var answered = 0
        val files = LinkedHashMap<String, PrinterFile>()
        storages.forEachIndexed { index, storage ->
            val reply = request(link, cmdtype = LIST_INFO, sequence = index + 1, req = BambuFileFrames.listRequest(type, storage))
            if (reply.result != 0L) return@forEachIndexed
            answered++
            BambuFileFrames.parseList(reply.fields, accept).forEach { if (it.path !in files) files[it.path] = it }
        }
        if (answered == 0) throw FileServiceException("The printer didn't list its $what.")
        files.values.sortedByDescending { it.modifiedEpochSeconds ?: 0 }
    }

    /** Deletes [paths] (full paths, as listed): `FILE_DEL`; 0 or 1 is done, anything else a [FileServiceException]. */
    fun deleteFiles(paths: List<String>) {
        require(paths.isNotEmpty() && paths.size <= MAX_DELETE) { "1 to $MAX_DELETE paths" }
        logged<Unit>("deleting ${paths.joinToString(", ") { "\"$it\"" }}") {
            session { link ->
                val reply = request(link, cmdtype = FILE_DEL, sequence = 1, req = BambuFileFrames.deleteRequest(paths))
                if (reply.result != RESULT_SUCCESS && reply.result != CONTINUE) throw BambuFileFrames.failure(reply.result, "delete it")
            }
        }
    }

    /** Downloads the file at [path] to [sink] as it comes (`FILE_DOWNLOAD`), at most [maxBytes]. Returns how many bytes came. */
    fun download(path: String, sink: (ByteArray) -> Unit, maxBytes: Long = MAX_DOWNLOAD_BYTES): Long =
        logged<Long>("downloading \"$path\"", { ", $it bytes" }) { downloadFile(path, sink, maxBytes) }

    private fun downloadFile(path: String, sink: (ByteArray) -> Unit, maxBytes: Long): Long = session { link ->
        val seq = 1
        writeFrame(link, BambuFileFrames.MAGIC_CTRL, BambuFileFrames.requestJson(FILE_DOWNLOAD, seq, BambuFileFrames.downloadRequest(path)).encodeToByteArray())
        val md5 = Digests.Md5()
        var written = 0L
        var skipped = 0
        var result: Long? = CONTINUE
        var last: Map<String, JsonValue> = emptyMap()
        while (result == CONTINUE) {
            val (magic, payload) = readFrame(link)
            val split = if (BambuFileFrames.isReply(magic)) BambuFileFrames.indexOfBlankLine(payload) else -1
            val fields = if (BambuFileFrames.isReply(magic)) BambuFileFrames.replyHead(payload, split) else null
            if (fields == null || !BambuFileFrames.answers(fields, FILE_DOWNLOAD, seq)) {
                if (++skipped > MAX_SKIPPED) throw FileServiceException("The printer didn't answer the download.")
                continue
            }
            BambuFileFrames.downloadTotal(fields)?.let { if (it > maxBytes) throw FileServiceException("The file is bigger than ${maxBytes / 1_000_000} MB.") }
            val start = BambuFileFrames.downloadDataStart(fields, payload, split)
            if (start < payload.size) {
                written += payload.size - start
                if (written > maxBytes) throw FileServiceException("The printer sent more than ${maxBytes / 1_000_000} MB.")
                md5.update(payload, start, payload.size - start)
                sink(payload.copyOfRange(start, payload.size))
            }
            result = BambuFileFrames.number(fields["result"])
            last = fields
        }
        if (result != RESULT_SUCCESS) throw BambuFileFrames.failure(result, "download it")
        BambuFileFrames.checkDownloadEnd(last, written, md5.digest().hexString())
        written
    }

    /**
     * Uploads [total] bytes as [path] on [storage], in pieces sent back to back (`FILE_UPLOAD`; see
     * BambuFileChannel.upload for the steps). [read] fills a buffer like an input stream's read (-1 at the end).
     */
    fun upload(
        path: String,
        storage: String = "emmc",
        total: Long,
        read: (buffer: ByteArray, offset: Int, length: Int) -> Int,
        onProgress: (Long) -> Unit = {},
    ) {
        require(total > 0) { "nothing to upload" }
        require(path.isNotBlank()) { "no name" }
        OrcaLog.i(LogWords.PRINTER, "files: uploading \"$path\" to $storage, ${LogWords.size(total)}")
        logged<Unit>("uploading \"$path\" ($total bytes)") { uploadNow(path, storage, total, read, onProgress) }
    }

    private fun uploadNow(
        path: String,
        storage: String,
        total: Long,
        read: (buffer: ByteArray, offset: Int, length: Int) -> Int,
        onProgress: (Long) -> Unit,
    ) {
        session { link ->
            val seq = 1
            val start = request(link, cmdtype = FILE_UPLOAD, sequence = seq, req = BambuFileFrames.uploadStartRequest(storage, path, total))
            if (start.result != CONTINUE && start.result != RESULT_FILE_EXIST) throw BambuFileFrames.failure(start.result, "upload it")
            val pieceBytes = BambuFileFrames.uploadPieceBytes(start.fields)
            val buffer = ByteArray(pieceBytes)
            val md5 = Digests.Md5()
            var offset = 0L
            val from = BambuFileFrames.uploadStartOffset(start.fields, total)
            while (offset < from) {
                val n = minOf(pieceBytes.toLong(), from - offset).toInt()
                fill(read, buffer, n, md5)
                offset += n
            }
            var fragId = 0
            while (offset < total) {
                val size = minOf(pieceBytes.toLong(), total - offset).toInt()
                fill(read, buffer, size, md5)
                val lastPiece = offset + size >= total
                val req = BambuFileFrames.uploadPieceRequest(fragId, offset, size, if (lastPiece) md5.digest().hexString() else null)
                try {
                    writeFrame(link, BambuFileFrames.MAGIC_CTRL, BambuFileFrames.withBytes(BambuFileFrames.requestJson(FILE_UPLOAD, seq, req), buffer, size))
                } catch (broken: IOException) {
                    val why = runCatching {
                        link.connection.readTimeoutMs = BROKEN_UPLOAD_WAIT_MS
                        awaitReply(link, FILE_UPLOAD, seq)
                    }.logFailure(LogWords.PRINTER, "files: reading why the upload of \"$path\" broke").getOrNull()
                    throw why?.let { BambuFileFrames.failure(it.result, "upload it") } ?: broken
                }
                offset += size
                fragId++
                onProgress(offset)
            }
            link.connection.readTimeoutMs = UPLOAD_END_TIMEOUT_MS
            val done = awaitReply(link, FILE_UPLOAD, seq)
            if (done.result != RESULT_SUCCESS && done.result != RESULT_FILE_EXIST) throw BambuFileFrames.failure(done.result, "upload it")
        }
    }

    /** Exactly [count] bytes from [read] into [buffer], into the [md5] too; a source that ends sooner is an error. */
    private fun fill(read: (ByteArray, Int, Int) -> Int, buffer: ByteArray, count: Int, md5: Digests.Md5) {
        var done = 0
        while (done < count) {
            val n = read(buffer, done, count - done)
            if (n < 0) throw FileServiceException("The file ended before its size.")
            done += n
        }
        md5.update(buffer, 0, count)
    }

    /** Pieces of a model file ("<path>#<inner path>"), as Bambu Studio's file browser reads them. */
    fun subFiles(path: String, inner: List<String>): Map<String, ByteArray> =
        logged<Map<String, ByteArray>>("reading ${inner.size} piece(s) of \"$path\"", { ", ${it.size} came (${it.values.sumOf { bytes -> bytes.size }} bytes)" }) {
            val parts = LinkedHashMap<String, ByteSink>()
            receive(path, inner, MAX_SUB_FILE_BYTES) { name, data -> parts.getOrPut(name) { ByteSink() }.write(data) }
            parts.mapValues { it.value.toByteArray() }
        }

    /** One piece streamed to [sink] as it comes (a plate's G-code), at most [maxBytes]. Returns how many bytes came. */
    fun subFileTo(path: String, inner: String, sink: (ByteArray) -> Unit, maxBytes: Long = MAX_STREAMED_BYTES): Long =
        logged<Long>("streaming \"$inner\" of \"$path\"", { ", $it bytes" }) {
            var written = 0L
            receive(path, listOf(inner), maxBytes) { name, data ->
                if (name == inner) {
                    sink(data)
                    written += data.size
                }
            }
            written
        }

    private fun receive(path: String, inner: List<String>, maxBytes: Long, sink: (inner: String, data: ByteArray) -> Unit) = session { link ->
        require(inner.isNotEmpty() && inner.size <= MAX_SUB_FILES) { "1 to $MAX_SUB_FILES inner paths" }
        val req = JsonValue.Obj(
            linkedMapOf(
                "paths" to JsonValue.Arr(inner.map { JsonValue.Str("$path#$it") }),
                "zip" to JsonValue.Bool(false),
            ),
        )
        val seq = 1
        writeFrame(link, BambuFileFrames.MAGIC_CTRL, BambuFileFrames.requestJson(SUB_FILE, seq, req).encodeToByteArray())
        var total = 0L
        var skipped = 0
        while (true) {
            val (magic, payload) = readFrame(link)
            if (!BambuFileFrames.isReply(magic)) {
                if (++skipped > MAX_SKIPPED) throw FileServiceException("The printer didn't answer the file request.")
                continue
            }
            val split = BambuFileFrames.indexOfBlankLine(payload)
            val head = payload.decodeToString(0, if (split < 0) payload.size else split)
            val fields = (runCatching { StrictJsonParser.parse(head, maxDepth = 8) }.logFailure(LogWords.PRINTER, "files: reading a reply's JSON").getOrNull() as? JsonValue.Obj)?.fields
            if (fields == null || !BambuFileFrames.answers(fields, SUB_FILE, seq)) {
                if (++skipped > MAX_SKIPPED) throw FileServiceException("The printer didn't answer the file request.")
                continue
            }
            val result = BambuFileFrames.number(fields["result"]) ?: -1
            val reply = (fields["reply"] as? JsonValue.Obj)?.fields
            val replyPath = (reply?.get("path") as? JsonValue.Str)?.value
            if (replyPath != null && split >= 0) {
                val data = payload.copyOfRange(split + 2, payload.size)
                total += data.size
                if (total > maxBytes) throw FileServiceException("The printer sent more than ${maxBytes / 1_000_000} MB.")
                if (data.isNotEmpty()) sink(replyPath.substringAfter('#'), data)
            }
            if (result != CONTINUE) break
        }
    }

    private class Reply(val fields: Map<String, JsonValue>, val result: Long?)

    private fun login(link: Link) {
        writeFrame(link, BambuFileFrames.MAGIC_LOGIN, BambuFileFrames.loginPayload(accessCode))
        val (magic, _) = readFrame(link)
        if (magic != BambuFileFrames.MAGIC_LOGIN_ACK) throw FileServiceException("The printer refused the file service login.")
    }

    private fun setup(link: Link) {
        val id = (1..8).map { ID_CHARS[Random.nextInt(ID_CHARS.length)] }.joinToString("")
        writeFrame(link, BambuFileFrames.MAGIC_CTRL, BambuFileFrames.setupJson(id, CLIENT_VERSION).encodeToByteArray())
        repeat(MAX_SKIPPED) {
            val fields = readJson(link) ?: return@repeat
            if (BambuFileFrames.number(fields["mtype"]) == SETUP_MTYPE) {
                val result = BambuFileFrames.number(fields["result"])
                if (result != null && result != 0L) throw FileServiceException("The printer refused the file service (result $result).")
                return
            }
        }
        throw FileServiceException("The printer didn't answer the file service setup.")
    }

    private fun request(link: Link, cmdtype: Long, sequence: Int, req: JsonValue.Obj): Reply {
        writeFrame(link, BambuFileFrames.MAGIC_CTRL, BambuFileFrames.requestJson(cmdtype, sequence, req).encodeToByteArray())
        return awaitReply(link, cmdtype, sequence)
    }

    private fun awaitReply(link: Link, cmdtype: Long, sequence: Int): Reply {
        repeat(MAX_SKIPPED) {
            val fields = readJson(link) ?: return@repeat
            if (BambuFileFrames.number(fields["cmdtype"]) == cmdtype && BambuFileFrames.number(fields["sequence"]) == sequence.toLong()) {
                return Reply(fields, BambuFileFrames.number(fields["result"]))
            }
        }
        throw FileServiceException("The printer didn't answer the file request.")
    }

    private fun writeFrame(link: Link, magic: Int, payload: ByteArray) {
        link.connection.write(BambuFileFrames.header(payload.size, magic, sequence++))
        if (payload.isNotEmpty()) link.connection.write(payload)
        link.connection.flush()
    }

    private fun readFrame(link: Link): Pair<Int, ByteArray> {
        val header = ByteArray(16)
        try {
            link.reader.readFully(header)
        } catch (closed: EOFException) {
            throw FileServiceException("The printer closed the file service.")
        }
        val (length, magic) = BambuFileFrames.readHeader(header)
        val payload = ByteArray(length)
        link.reader.readFully(payload)
        return magic to payload
    }

    private fun readJson(link: Link): Map<String, JsonValue>? {
        val (magic, payload) = readFrame(link)
        if (!BambuFileFrames.isReply(magic)) return null
        return BambuFileFrames.replyFields(payload)
    }

    companion object {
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
        private const val MAX_SUB_FILES = 16
        private const val MAX_SUB_FILE_BYTES = 6_000_000L
        private const val MAX_STREAMED_BYTES = 200_000_000L
        private const val MAX_DELETE = 64
        private const val MAX_DOWNLOAD_BYTES = 2_000_000_000L
        private const val UPLOAD_END_TIMEOUT_MS = 120_000
        private const val BROKEN_UPLOAD_WAIT_MS = 2_000
        private const val SETUP_MTYPE = 12291L
        private const val CLIENT_VERSION = "02.03.00.62"
        private const val ID_CHARS = "abcdefghijklmnopqrstuvwxyz0123456789"
    }
}
