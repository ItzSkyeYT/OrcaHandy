package dev.skye.orcahandy.core.lan

import dev.skye.orcahandy.core.Digests
import dev.skye.orcahandy.core.JsonValue
import dev.skye.orcahandy.core.hexString
import dev.skye.orcahandy.core.log.LogWords
import dev.skye.orcahandy.core.log.OrcaLog
import dev.skye.orcahandy.core.monotonicNanos
import dev.skye.orcahandy.core.render

/**
 * The printer's file service through Bambu's tunnel, away from home, so the printer's own timelapse reaches OrcaHandy
 * without being on the same network (for a printer with no Cam to bring it). The same requests and
 * answers as at home ([LanFileChannel], [BambuFileFrames]), carried by Bambu's camera library in the plugin host instead
 * of TCP 6000, as Bambu Studio's PrinterFileSystem does: a request is `{"cmdtype","sequence","req"}`, an answer its JSON
 * (`result`, `sequence`, `reply`), then "\n\n" and any file bytes.
 *
 * [send] passes one request's text on; [receive] waits up to its time for the next answer's bytes, null when none came.
 * One request at a time: answers to an earlier one (a late piece) are skipped by their sequence.
 */
class TunnelFileChannel(
    private val send: (String) -> Unit,
    private val receive: (timeoutMs: Long) -> ByteArray?,
    private val timeoutMs: Long = ANSWER_TIMEOUT_MS,
    /** False once the tunnel has ended (the live view took the printer, or it broke): nothing more comes through it. */
    val isOpen: () -> Boolean = { true },
) {
    private var sequence = 0

    private class Answer(val fields: Map<String, JsonValue>, val payload: ByteArray, val split: Int) {
        val result: Long? get() = BambuFileFrames.number(fields["result"])
    }

    /** The printer's own timelapse videos (internal storage and USB stick), newest first. */
    fun listTimelapses(storages: List<String?> = listOf("internal", null)): List<PrinterFile> =
        logged("listing timelapses", { ", ${it.size} files" }) { list("timelapse", storages, BambuFileFrames::isTimelapse, "timelapses") }

    /** The models on the printer (its internal storage and the USB stick), newest first, as on the home network. */
    fun listModels(storages: List<String?> = listOf("emmc", null)): List<PrinterFile> =
        logged("listing models", { ", ${it.size} files" }) { list("model", storages, BambuFileFrames::isModel, "files") }

    /** `LIST_INFO` of [type] on each of [storages]; one that answers with an error is left out, none answering is an error. */
    private fun list(type: String, storages: List<String?>, accept: (String) -> Boolean, what: String): List<PrinterFile> {
        var answered = 0
        val files = LinkedHashMap<String, PrinterFile>()
        for (storage in storages) {
            val seq = ++sequence
            send(request(BambuFileFrames.LIST_INFO, seq, BambuFileFrames.listRequest(type, storage)))
            val answer = next(BambuFileFrames.LIST_INFO, seq)
            if (answer.result != BambuFileFrames.RESULT_SUCCESS) continue
            answered++
            BambuFileFrames.parseList(answer.fields, accept).forEach { if (it.path !in files) files[it.path] = it }
        }
        if (answered == 0) throw FileServiceException("The printer didn't list its $what.")
        return files.values.sortedByDescending { it.modifiedEpochSeconds ?: 0 }
    }

    /** Downloads the file at [path] to [sink] as it comes (`FILE_DOWNLOAD`), at most [maxBytes]. Returns how many bytes came. */
    fun download(path: String, sink: (ByteArray) -> Unit, maxBytes: Long = MAX_DOWNLOAD_BYTES): Long = logged("downloading \"$path\"", { ", $it bytes" }) {
        val seq = ++sequence
        send(request(BambuFileFrames.FILE_DOWNLOAD, seq, BambuFileFrames.downloadRequest(path)))
        val md5 = Digests.Md5()
        var written = 0L
        var result: Long? = BambuFileFrames.RESULT_CONTINUE
        var last: Map<String, JsonValue> = emptyMap()
        while (result == BambuFileFrames.RESULT_CONTINUE) {
            val answer = next(BambuFileFrames.FILE_DOWNLOAD, seq)
            BambuFileFrames.downloadTotal(answer.fields)?.let { if (it > maxBytes) throw FileServiceException("The file is bigger than ${maxBytes / 1_000_000} MB.") }
            val start = BambuFileFrames.downloadDataStart(answer.fields, answer.payload, answer.split)
            if (start < answer.payload.size) {
                written += answer.payload.size - start
                if (written > maxBytes) throw FileServiceException("The printer sent more than ${maxBytes / 1_000_000} MB.")
                md5.update(answer.payload, start, answer.payload.size - start)
                sink(answer.payload.copyOfRange(start, answer.payload.size))
            }
            result = answer.result
            last = answer.fields
        }
        if (result != BambuFileFrames.RESULT_SUCCESS) throw BambuFileFrames.failure(result, "download it")
        BambuFileFrames.checkDownloadEnd(last, written, md5.digest().hexString())
        written
    }

    /** The next answer to request [seq]; others (an earlier request's late pieces, notices) are skipped. */
    private fun next(cmdtype: Long, seq: Int): Answer {
        var skipped = 0
        while (true) {
            val payload = receive(timeoutMs) ?: throw FileServiceException("The printer didn't answer through Bambu Cloud.")
            val split = BambuFileFrames.indexOfBlankLine(payload)
            val fields = BambuFileFrames.replyHead(payload, split)
            if (fields != null && "result" in fields && BambuFileFrames.answers(fields, cmdtype, seq)) return Answer(fields, payload, split)
            if (++skipped > MAX_SKIPPED) throw FileServiceException("The printer's answers didn't match the request.")
        }
    }

    private fun <T> logged(what: String, detail: (T) -> String, block: () -> T): T {
        val started = monotonicNanos()
        try {
            val out = block()
            OrcaLog.i(LogWords.PRINTER, "files (Bambu Cloud): $what done in ${(monotonicNanos() - started) / 1_000_000} ms${detail(out)}")
            return out
        } catch (e: Exception) {
            OrcaLog.w(LogWords.PRINTER, "files (Bambu Cloud): $what failed after ${(monotonicNanos() - started) / 1_000_000} ms: ${OrcaLog.describe(e)}")
            throw e
        }
    }

    companion object {
        /** PrinterFileSystem's own shape: no `mtype` (that's the home network's framing). */
        internal fun request(cmdtype: Long, sequence: Int, req: JsonValue.Obj): String =
            """{"cmdtype":$cmdtype,"sequence":$sequence,"req":${req.render()}}"""

        /** An answer, or a download's next piece, through the cloud: slower than at home. */
        const val ANSWER_TIMEOUT_MS = 30_000L
        private const val MAX_SKIPPED = 64
        const val MAX_DOWNLOAD_BYTES = 2_000_000_000L
    }
}
