package dev.skye.orcahandy.core.lan

import dev.skye.orcahandy.core.JsonValue
import dev.skye.orcahandy.core.StrictJsonParser
import dev.skye.orcahandy.core.log.LogWords
import dev.skye.orcahandy.core.log.logFailure
import dev.skye.orcahandy.core.render
import kotlinx.io.IOException

/**
 * The printer's file service refused or broke off. Messages are user-facing. [result] is the printer's own code
 * when it gave one (see [BambuFileFrames.failure]).
 */
class FileServiceException(message: String, val result: Long? = null) : IOException(message)

/**
 * The printer file service's bytes (BambuFileChannel's protocol, port 6000), for every platform (shared core,
 * 12 Dec): 16-byte little-endian frame headers (payload length, magic, sequence, 0), the login, the JSON
 * requests, and reading the replies. The socket stays in each platform's BambuFileChannel; BambuFileChannelTest
 * runs it against a fake printer, and BambuFileFramesTest checks the bytes on every platform.
 */
object BambuFileFrames {
    const val HEADER_BYTES = 16
    const val MAX_PAYLOAD = 8 * 1024 * 1024

    // Frame magics: byte 6 the subchannel (1 login, 2 control), byte 7 the direction (1 to the printer).
    const val MAGIC_LOGIN = 0x0101013f
    const val MAGIC_LOGIN_ACK = 0x0001013f
    const val MAGIC_CTRL = 0x0102013f
    const val MAGIC_CTRL_REPLY = 0x0002013f

    /**
     * A reply frame's magic: its first byte can hold something else. A P2S sends a file's pieces as 0x1a02013f, and
     * taken for strangers they were all skipped, so no download from it worked.
     */
    fun isReply(magic: Int): Boolean = magic and 0x00FFFFFF == MAGIC_CTRL_REPLY

    private const val MAX_FILES = 500

    // Commands (`cmdtype`, Bambu Studio's PrinterFileSystem.h through the research notes 09.06).
    const val LIST_INFO = 1L
    const val SUB_FILE = 2L
    const val FILE_DEL = 3L
    const val FILE_DOWNLOAD = 4L
    const val FILE_UPLOAD = 5L

    // Reply `result`s (notes 09.05.3): 0 done, 1 more follows, 19 "the file exists" (an upload goes on over it).
    const val RESULT_SUCCESS = 0L
    const val RESULT_CONTINUE = 1L
    const val RESULT_FILE_EXIST = 19L

    /** Upload pieces when the printer names no size: the P2S's own 255 KiB (`chunk_size` 255). */
    const val DEFAULT_UPLOAD_PIECE = 255 * 1024

    /** At most this per upload piece, whatever the printer says (each piece is held in memory). */
    const val MAX_UPLOAD_PIECE = 4 * 1024 * 1024

    fun header(length: Int, magic: Int, sequence: Int): ByteArray {
        val out = ByteArray(HEADER_BYTES)
        intArrayOf(length, magic, sequence, 0).forEachIndexed { n, v -> for (i in 0 until 4) out[n * 4 + i] = (v ushr (8 * i)).toByte() }
        return out
    }

    /** The payload length and magic in a frame header; a length out of range is a [FileServiceException]. */
    fun readHeader(header: ByteArray): Pair<Int, Int> {
        require(header.size >= HEADER_BYTES)
        fun int(at: Int) = (header[at].toInt() and 0xFF) or ((header[at + 1].toInt() and 0xFF) shl 8) or
            ((header[at + 2].toInt() and 0xFF) shl 16) or ((header[at + 3].toInt() and 0xFF) shl 24)
        val length = int(0)
        if (length < 0 || length > MAX_PAYLOAD) throw FileServiceException("The printer sent a frame of $length bytes.")
        return length to int(4)
    }

    /** `bblp` and the access code, 8 bytes each, NUL-padded, in ASCII (anything else as '?', as Java writes it). */
    fun loginPayload(accessCode: String): ByteArray {
        val payload = ByteArray(16)
        ascii("bblp").copyInto(payload, 0)
        val code = ascii(accessCode)
        if (code.size > 8) throw FileServiceException("The access code is longer than 8 characters.")
        code.copyInto(payload, 8)
        return payload
    }

    fun setupJson(peerId: String, clientVersion: String): String =
        """{"sequence":0,"mtype":12291,"req":{"t_av":1,"mtype":12289,"peer_t":3,"pid":"$peerId","ver":"$clientVersion"}}"""

    internal fun requestJson(cmdtype: Long, sequence: Int, req: JsonValue.Obj): String =
        """{"mtype":12289,"cmdtype":$cmdtype,"sequence":$sequence,"req":${req.render()}}"""

    /** A reply's JSON fields: the text before a "\n\n" (binary may follow), or null for anything else. */
    internal fun replyFields(payload: ByteArray): Map<String, JsonValue>? {
        val json = payload.decodeToString().substringBefore("\n\n")
        return (runCatching { StrictJsonParser.parse(json, maxDepth = 8) }.logFailure(LogWords.PRINTER, "files: reading a reply's JSON").getOrNull() as? JsonValue.Obj)?.fields
    }

    /** Where the JSON of a reply ends ("\n\n" before its bytes), or -1. */
    fun indexOfBlankLine(payload: ByteArray): Int {
        for (i in 0 until payload.size - 1) if (payload[i] == '\n'.code.toByte() && payload[i + 1] == '\n'.code.toByte()) return i
        return -1
    }

    /**
     * The files in a `LIST_INFO` reply (`reply.file_lists`: name, path, size, time) whose names [accept] takes
     * (models by default); others are skipped.
     */
    internal fun parseList(fields: Map<String, JsonValue>, accept: (name: String) -> Boolean = ::isModel): List<PrinterFile> {
        val reply = (fields["reply"] as? JsonValue.Obj)?.fields ?: return emptyList()
        return (reply["file_lists"] as? JsonValue.Arr)?.items.orEmpty().take(MAX_FILES).mapNotNull { item ->
            val f = (item as? JsonValue.Obj)?.fields ?: return@mapNotNull null
            val name = (f["name"] as? JsonValue.Str)?.value?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val path = (f["path"] as? JsonValue.Str)?.value?.takeIf { it.isNotBlank() } ?: name
            if (!accept(name)) return@mapNotNull null
            PrinterFile(path, name.take(200), number(f["size"])?.takeIf { it >= 0 }, number(f["time"])?.takeIf { it > 0 })
        }
    }

    /** A print file: a .3mf or .gcode. */
    fun isModel(name: String): Boolean = name.endsWith(".3mf", ignoreCase = true) || name.endsWith(".gcode", ignoreCase = true)

    /**
     * A timelapse video in a `type:"timelapse"` list: anything but a picture (a thumbnail, should one be listed).
     * Not by video ending: the notes don't say what the P2S names them (.mp4; older models wrote .avi).
     */
    fun isTimelapse(name: String): Boolean =
        listOf(".jpg", ".jpeg", ".png", ".bmp").none { name.endsWith(it, ignoreCase = true) }

    /** `LIST_INFO` for one kind of file ("model", "timelapse", "video") on [storage]; none means the USB stick. */
    internal fun listRequest(type: String, storage: String?): JsonValue.Obj {
        val req = linkedMapOf<String, JsonValue>(
            "api_version" to JsonValue.Num("2"),
            "notify" to JsonValue.Str("DETAIL"),
            "type" to JsonValue.Str(type),
        )
        storage?.let { req["storage"] = JsonValue.Str(it) }
        return JsonValue.Obj(req)
    }

    /**
     * `FILE_DEL` (3): `{"paths":[...]}`, the full paths as the list gave them. (Studio also has a
     * `{"delete":[names],"storage":...}` form for bare names; not used: every listed file has a path.)
     */
    internal fun deleteRequest(paths: List<String>): JsonValue.Obj =
        JsonValue.Obj(linkedMapOf("paths" to JsonValue.Arr(paths.map { JsonValue.Str(it) })))

    /**
     * `FILE_DOWNLOAD` (4) from the start: `{"path":...,"offset":0}` for a full path ("/..." or "mem:/N"), and
     * `{"file":...,"offset":0}` for a bare name (the list gave no path), as Studio's DownloadFiles chooses.
     */
    internal fun downloadRequest(path: String): JsonValue.Obj {
        val key = if (path.startsWith("/") || path.startsWith("mem:")) "path" else "file"
        return JsonValue.Obj(linkedMapOf(key to JsonValue.Str(path), "offset" to JsonValue.Num("0")))
    }

    /**
     * Where the file's bytes start in one `FILE_DOWNLOAD` reply frame: after the JSON's "\n\n", except in the frame
     * that gives a memory file's parameters (`reply.mem_dl_param_size`: its bytes are metadata, not the file).
     * [payload]'s size when the frame carries none.
     */
    internal fun downloadDataStart(fields: Map<String, JsonValue>, payload: ByteArray, split: Int): Int {
        if (split < 0) return payload.size
        val reply = (fields["reply"] as? JsonValue.Obj)?.fields
        if ((number(reply?.get("mem_dl_param_size")) ?: 0L) > 0L) return payload.size
        return split + 2
    }

    /** The whole file's size the printer announces in a `FILE_DOWNLOAD` reply (`reply.total`), if it does. */
    internal fun downloadTotal(fields: Map<String, JsonValue>): Long? =
        number((fields["reply"] as? JsonValue.Obj)?.fields?.get("total"))?.takeIf { it >= 0 }

    /**
     * The last `FILE_DOWNLOAD` frame (result 0) against what came: its `total` and `file_md5` (lower-case hex), when
     * it gives them, must match [received] bytes and their MD5 [md5Hex]. A mismatch is a [FileServiceException].
     */
    internal fun checkDownloadEnd(fields: Map<String, JsonValue>, received: Long, md5Hex: String) {
        val reply = (fields["reply"] as? JsonValue.Obj)?.fields ?: return
        val total = number(reply["total"])
        if (total != null && total != received) throw FileServiceException("The file came cut off ($received of $total bytes).")
        val md5 = (reply["file_md5"] as? JsonValue.Str)?.value?.trim()?.lowercase()
        if (!md5.isNullOrEmpty() && md5 != md5Hex.lowercase()) throw FileServiceException("The file came damaged (its checksum doesn't match).")
    }

    /**
     * `FILE_UPLOAD` (5), its start: `{"type":"model","storage":...,"path":<name>,"total":<bytes>}`, no bytes. The
     * printer answers 1 (go on) or 19 (a file of that name exists: go on, it is overwritten), with `reply.chunk_size`
     * in KiB and `reply.offset` (where to start; always 0 in the notes).
     */
    internal fun uploadStartRequest(storage: String, name: String, total: Long): JsonValue.Obj = JsonValue.Obj(
        linkedMapOf(
            "type" to JsonValue.Str("model"),
            "storage" to JsonValue.Str(storage),
            "path" to JsonValue.Str(name),
            "total" to JsonValue.Num(total.toString()),
        ),
    )

    /** One upload piece's JSON: `{"frag_id","offset","size"}`, and the whole file's MD5 on the last piece only. */
    internal fun uploadPieceRequest(fragId: Int, offset: Long, size: Int, fileMd5: String?): JsonValue.Obj {
        val req = linkedMapOf<String, JsonValue>(
            "frag_id" to JsonValue.Num(fragId.toString()),
            "offset" to JsonValue.Num(offset.toString()),
            "size" to JsonValue.Num(size.toString()),
        )
        fileMd5?.let { req["file_md5"] = JsonValue.Str(it.lowercase()) }
        return JsonValue.Obj(req)
    }

    /** The size of each upload piece from the start's answer (`reply.chunk_size`, KiB), within reason. */
    internal fun uploadPieceBytes(startFields: Map<String, JsonValue>): Int {
        val kib = number((startFields["reply"] as? JsonValue.Obj)?.fields?.get("chunk_size"))
        if (kib == null || kib <= 0) return DEFAULT_UPLOAD_PIECE
        return (kib * 1024).coerceAtMost(MAX_UPLOAD_PIECE.toLong()).toInt()
    }

    /** Where the upload starts from the start's answer (`reply.offset`): 0 unless the printer has a part already. */
    internal fun uploadStartOffset(startFields: Map<String, JsonValue>, total: Long): Long {
        val offset = number((startFields["reply"] as? JsonValue.Obj)?.fields?.get("offset")) ?: 0L
        return if (offset in 0 until total) offset else 0L
    }

    /** A payload of [json], "\n\n" and the first [count] bytes of [data] (an upload piece). */
    fun withBytes(json: String, data: ByteArray, count: Int = data.size): ByteArray {
        val head = json.encodeToByteArray()
        val out = ByteArray(head.size + 2 + count)
        head.copyInto(out)
        out[head.size] = '\n'.code.toByte()
        out[head.size + 1] = '\n'.code.toByte()
        data.copyInto(out, head.size + 2, 0, count)
        return out
    }

    /**
     * Whether a frame's JSON answers request [sequence], a [cmdtype]: neither number may be another's, but one can be
     * missing. Notices (0x100 and up) and late answers to an earlier request aren't it.
     */
    internal fun answers(fields: Map<String, JsonValue>, cmdtype: Long, sequence: Int): Boolean {
        val command = number(fields["cmdtype"])
        val of = number(fields["sequence"])
        return (command == null || command == cmdtype) && (of == null || of == sequence.toLong()) && ("result" in fields || "reply" in fields)
    }

    /** A frame's shape for the log when it isn't what was expected: its numbers and names of fields, never their texts. */
    internal fun shape(magic: Int, payload: ByteArray): String {
        val split = indexOfBlankLine(payload)
        val fields = replyHead(payload, split) ?: return "magic 0x${magic.toString(16)}, ${payload.size} bytes, no JSON"
        val numbers = listOf("mtype", "cmdtype", "sequence", "result").mapNotNull { k -> number(fields[k])?.let { "$k $it" } }
        return "magic 0x${magic.toString(16)}, ${payload.size} bytes, ${numbers.joinToString()}, has ${fields.keys.sorted()}" +
            ((fields["reply"] as? JsonValue.Obj)?.let { r -> ", reply has ${r.fields.keys.sorted()}" } ?: "")
    }

    /** The JSON fields of a reply payload, read only up to its "\n\n" ([split], or -1 for none). */
    internal fun replyHead(payload: ByteArray, split: Int): Map<String, JsonValue>? {
        val head = payload.decodeToString(0, if (split < 0) payload.size else split)
        return (runCatching { StrictJsonParser.parse(head, maxDepth = 8) }.logFailure(LogWords.PRINTER, "files: reading a reply's JSON").getOrNull() as? JsonValue.Obj)?.fields
    }

    /** The printer's [result] for [what] as a user-facing [FileServiceException], with the code for the log. */
    fun failure(result: Long?, what: String): FileServiceException {
        val why = when (result) {
            null -> "the printer gave no reason"
            2L -> "the printer didn't understand the request"
            3L, 25L -> "the printer's file service broke off"
            4L -> "the printer cancelled it"
            5L -> "the printer is busy"
            6L -> "the printer timed out"
            10L -> "the file isn't on the printer"
            11L -> "the printer refused the file name"
            12L -> "the printer refused the file's size"
            13L, 14L -> "the printer couldn't read the file"
            15L, 23L -> "the file arrived damaged (its checksum didn't match)"
            16L -> "the printer doesn't take that kind of file"
            17L -> "the printer's storage isn't available"
            18L -> "the printer doesn't know this request"
            19L -> "a file of that name is already there"
            20L -> "there isn't enough space on the printer"
            21L, 22L -> "the printer couldn't write the file"
            24L -> "the printer couldn't rename the file"
            // The P2S's answer to an upload whose pieces waited for answers (notes 06.04).
            -9203L -> "the printer broke off the transfer"
            else -> "the printer refused"
        }
        return FileServiceException("Couldn't $what: $why${result?.let { " (result $it)" } ?: ""}.", result)
    }

    /**
     * One entry per model: the same print is often on the printer several times (Bambu Studio leaves
     * "/<name>.gcode.3mf", a print through the cloud or MakerWorld "/cache/<name>.3mf"). Copies with the
     * same name, whatever their folder and ending, show as the newest. [files] newest first, as
     * BambuFileChannel.listModels gives them.
     */
    fun distinctCopies(files: List<PrinterFile>): List<PrinterFile> =
        // Same name and about the same size (a re-slice with other settings stays apart).
        files.sortedByDescending { it.modifiedEpochSeconds ?: 0 }.distinctBy { modelName(it.name.substringAfterLast('/')) to it.sizeBytes?.let { s -> (s + 32_768) / 65_536 } }

    private fun modelName(file: String): String =
        file.lowercase().removeSuffix(".3mf").removeSuffix(".gcode").replace('_', ' ').replace(Regex("\\s+"), " ").trim()

    internal fun number(value: JsonValue?): Long? = when (value) {
        is JsonValue.Num -> value.asLongOrNull() ?: value.literal.toDoubleOrNull()?.toLong()
        is JsonValue.Str -> value.value.trim().toLongOrNull()
        else -> null
    }

    /** Java's US_ASCII encoder: ASCII as is, any other character (a surrogate pair counting as one) as '?'. */
    private fun ascii(text: String): ByteArray {
        val out = ArrayList<Byte>(text.length)
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c.isHighSurrogate() && i + 1 < text.length && text[i + 1].isLowSurrogate()) i++
            out += if (c.code < 0x80) c.code.toByte() else '?'.code.toByte()
            i++
        }
        return out.toByteArray()
    }
}
