package dev.skye.orcahandy.app.files

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import androidx.core.content.FileProvider
import dev.skye.orcahandy.app.AppContainer
import dev.skye.orcahandy.app.media.TimelapseChoices
import dev.skye.orcahandy.app.slicer.EditFrom
import dev.skye.orcahandy.app.slicer.SliceFiles
import dev.skye.orcahandy.app.slicer.ModelParts
import dev.skye.orcahandy.app.slicer.OpenedSlice
import dev.skye.orcahandy.app.slicer.SliceRecord
import dev.skye.orcahandy.core.slicer.gcode.GcodePreview
import dev.skye.orcahandy.core.stats.coverOf
import dev.skye.orcahandy.core.stats.printedFrom
import dev.skye.orcahandy.app.ui.FileTransfer
import dev.skye.orcahandy.app.ui.PrintSend
import dev.skye.orcahandy.core.JobFile
import dev.skye.orcahandy.core.JobSource
import dev.skye.orcahandy.core.log.LogWords
import dev.skye.orcahandy.core.log.OrcaLog
import dev.skye.orcahandy.core.log.Redact
import dev.skye.orcahandy.core.log.logFailure
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.UUID

/**
 * A print setup opened from Files or the Slicer: [file] as it is on the printer; or [slice] still going there, [file] then the
 * phone's own copy (its plates and colours are read from it) and [send] how far it is.
 */
class PrintSetup(val printerId: String, val file: JobFile, val slice: SliceRecord? = null, val send: MutableStateFlow<PrintSend>? = null)

/**
 * The print setup open now, kept for the app's run rather than by its screen: when Android makes the app's screen anew (a
 * changed system font or language, the app closed in the background), the setup comes back as it was, its send still going.
 */
object PrintSetups {
    val open = MutableStateFlow<PrintSetup?>(null)
}

/**
 * What the Files tab's buttons do: share, save to the
 * phone, delete, send slices to a printer, print a phone slice (sent first), rename on a printer (a copy: the
 * printer can't rename). Anything that goes to or from a printer shows as a [FileTransfer] bar.
 */
class FilesController(
    context: Context,
    private val container: AppContainer,
    /** A short note at the bottom of the screen. */
    private val message: (String) -> Unit,
    /** A printer's files changed: read them again. */
    private val reloadPrinter: (String) -> Unit,
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _transfers = MutableStateFlow<List<FileTransfer>>(emptyList())
    val transfers: StateFlow<List<FileTransfer>> = _transfers.asStateFlow()

    private val _timelapses = MutableStateFlow<List<Timelapse>>(emptyList())
    val timelapses: StateFlow<List<Timelapse>> = _timelapses.asStateFlow()

    /** The printers' own timelapse videos (the P2S keeps one per print on its storage), by printer id. */
    private val _printerVideos = MutableStateFlow<Map<String, List<JobFile>>>(emptyMap())
    val printerVideos: StateFlow<Map<String, List<JobFile>>> = _printerVideos.asStateFlow()

    private val printerFiles = container.printerFiles
    val pictures = FilePictures(appContext, printerFiles, ::coverOf, ::filmOf)

    private fun filmOf(item: FileItem.OnPrinter): FileItem.OnPrinter? {
        val videos = container.filesMemory.list(item.printer, PrinterFilesMemory.VIDEOS).orEmpty()
        return container.prints.local.value.filter { it.printerId == item.printer && printedFrom(it.jobName, item.file.name) }
            .firstNotNullOfOrNull { print -> PrinterVideos.of(print.startedAtEpochMs, print.endedAtEpochMs, videos.map { it.name }) }
            ?.let { name -> FileItem.OnPrinter(item.printer, item.printerName, videos.first { it.name == name }) }
    }

    private fun coverOf(item: FileItem.OnPrinter): ByteArray? {
        val url = container.prints.fromCloud.value.coverOf(item.file.name) ?: return null
        val connection = java.net.URL(url).openConnection() as java.net.HttpURLConnection
        val began = System.currentTimeMillis()
        return try {
            connection.connectTimeout = 10_000
            connection.readTimeout = 10_000
            val code = connection.responseCode
            if (code != 200 || connection.contentLength > 8_000_000) {
                OrcaLog.w(TAG, "GET ${Redact.path(url)}: $code in ${System.currentTimeMillis() - began} ms, ${connection.contentLength} bytes announced: cover left out")
                null
            } else connection.inputStream.use { it.readBytes() }.also {
                OrcaLog.i(TAG, "GET ${Redact.path(url)}: $code in ${System.currentTimeMillis() - began} ms, ${it.size} bytes (cover of ${item.file.name})")
            }
        } catch (e: Exception) {
            OrcaLog.failed(TAG, "GET ${Redact.path(url)} (cover, ${System.currentTimeMillis() - began} ms)", e)
            throw e
        } finally {
            connection.disconnect()
        }
    }

    /** A printer's own timelapse, fetched once, then [then] with its address to play it. */
    fun play(item: FileItem.OnPrinter, then: (String) -> Unit) {
        scope.launch {
            val uri = withTransfer("Reading ${item.title} from ${item.printerName}", total = item.file.sizeBytes) { progress ->
                provided(printerFiles.copy(item, progress)).toString()
            }
            if (uri == null) { OrcaLog.w(TAG, "play: couldn't read ${item.title} from ${item.printerName}"); message("Couldn't read ${item.title} from ${item.printerName}${reason()}") } else withContext(Dispatchers.Main) { then(uri) }
        }
    }

    // --- Into the Slicer -----------------------------------------------------------------------

    /** Whether the phone has [item] already, from when it was opened or played before. */
    fun isHere(item: FileItem.OnPrinter): Boolean = printerFiles.isHere(item)

    /** A sliced file on a printer in the Slicer's layer view: fetched once, then read here. */
    fun openInSlicer(item: FileItem.OnPrinter) {
        container.slicer.openSliced(OpenedSlice(key = item.key, name = item.title)) { opened ->
            // Its plate is read from pieces over the home network; away from home (or a printer reached through the
            // account) the whole file comes first, through Bambu's tunnel, and is read here.
            val plate = runCatching { printerFiles.peek(item) }.getOrElse { pieces ->
                OrcaLog.i(TAG, "open in the Slicer: pieces not readable (${OrcaLog.describe(pieces)}), fetching the whole file")
                printerFiles.copy(item)
                printerFiles.peek(item)
            }.plate
            var moves = GcodePreview()
            OrcaLog.i(TAG, "open in the Slicer: ${item.title} on ${item.printerName} (${item.file.sizeBytes?.let(LogWords::size) ?: "size unknown"})")
            if (!printerFiles.gcode(item, plate?.index ?: 1) { GcodePreview().also { moves = it } }) {
                OrcaLog.w(TAG, "open in the Slicer: no sliced plate in ${item.title}")
                error("There's no sliced plate in this file.")
            }
            val copy = printerFiles.copied(item)
            opened.copy(
                printSeconds = plate?.predictionSeconds, grams = plate?.weightGrams,
                filament = plate?.filaments.orEmpty().map { it.type }.distinct().joinToString(", ").takeIf { it.isNotEmpty() },
                preview = moves.build(plate?.predictionSeconds),
                edit = if (copy?.let(ModelParts::hasModel) == true) EditFrom.MODEL else EditFrom.LAYERS,
                design = copy?.let(ModelParts::design),
            )
        }
    }

    /** The 3D model inside a file on a printer, onto the Slicer's plate (and into Files > Models). */
    fun editModelOf(item: FileItem.OnPrinter) {
        container.slicer.whileEditing {
            OrcaLog.i(TAG, "model out of ${item.title} on ${item.printerName} (${item.file.sizeBytes?.let(LogWords::size) ?: "size unknown"}) to the plate")
            runCatching { container.slicer.openModel(item.title + ".3mf", from = "${item.key}:${item.file.sizeBytes}") { file -> SliceFiles.as3mf(printerFiles.copy(item), file) } }
                .logFailure(TAG, "reading the model of ${item.title} from ${item.printerName}", OrcaLog.Level.ERROR)
                .onFailure { message("Couldn't read the model of ${item.title} from ${item.printerName}") }
        }
    }

    /** Makes the pictures still missing while the tab is open, so they're there when you scroll to them. */
    suspend fun fillPictures(items: List<FileItem>) = pictures.fill(items)

    fun refreshTimelapses() {
        scope.launch {
            val began = System.currentTimeMillis()
            val list = TimelapseLibrary.list(appContext, container.settings.cameraSettings.value.mediaFolder, TimelapseChoices.groups.value)
            OrcaLog.i(TAG, "timelapses on the phone: ${list.size} in ${System.currentTimeMillis() - began} ms")
            _timelapses.value = list
        }
    }

    /** What each file on a printer takes to print, by [PrinterFilesMemory.keyOf]. */
    val facts: StateFlow<Map<String, FileFacts>> = container.filesMemory.facts

    fun rememberPrints(printerId: String, listed: List<JobFile>) {
        scope.launch { container.filesMemory.remember(printerId, PrinterFilesMemory.PRINTS, listed) }
    }

    /** A printer's print files: what it [listed] now, else what it held last time; null when that was never read. */
    fun printerPrints(printerId: String, listed: List<JobFile>?): List<JobFile>? =
        listed ?: container.filesMemory.list(printerId, PrinterFilesMemory.PRINTS)

    fun printerVideosOf(printerId: String, listed: List<JobFile>?): List<JobFile> =
        listed ?: container.filesMemory.list(printerId, PrinterFilesMemory.VIDEOS).orEmpty()

    fun refreshPrinterVideos(printerId: String) {
        scope.launch {
            val files = runCatching { container.printerTimelapses(printerId) }.logFailure(TAG, "listing the timelapses on printer ${Redact.serial(printerId)}").getOrNull() ?: return@launch
            OrcaLog.i(TAG, "printer ${Redact.serial(printerId)}: ${files.size} timelapse(s) listed")
            val jobs = files.map { JobFile(it.path, it.name, it.sizeBytes, JobSource.PRINTER_STORAGE) }
            container.filesMemory.remember(printerId, PrinterFilesMemory.VIDEOS, jobs)
            _printerVideos.update { it + (printerId to jobs) }
        }
    }

    // --- Sharing and saving ----------------------------------------------------------------

    /** Shares [items] (files on a printer are read to the phone first) through [launch] (an activity's startActivity). */
    fun share(items: List<FileItem>, launch: (Intent) -> Unit) {
        scope.launch {
            val uris = ArrayList<Uri>()
            for (item in items) {
                val uri = runCatching { shareUri(item) }.onFailure { Log.w(TAG, "share ${item.title}", it) }.logFailure(TAG, "preparing ${item.title} to share").getOrNull()
                if (uri == null) message("Couldn't share ${item.title}") else uris += uri
            }
            if (uris.isEmpty()) return@launch
            val send = if (uris.size == 1) {
                Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0])
            } else {
                Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            }
            send.setType(if (items.all { it is FileItem.Video }) "video/mp4" else "application/octet-stream")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            val title = if (items.size == 1) items[0].title else "${items.size} files"
            OrcaLog.i(TAG, "share: ${items.joinToString(", ") { it.title }.take(200)} (${uris.size} of ${items.size} ready)")
            withContext(Dispatchers.Main) { runCatching { launch(Intent.createChooser(send, title)) }.logFailure(TAG, "opening the share sheet") }
        }
    }

    private suspend fun shareUri(item: FileItem): Uri? = when (item) {
        is FileItem.Slice -> provided(File(item.record.file3mf))
        is FileItem.Model -> provided(File(item.model.path))
        is FileItem.Video -> Uri.parse(item.timelapse.uri)
        is FileItem.OnPrinter -> {
            val dir = File(appContext.cacheDir, "share").apply { mkdirs() }
            val file = File(dir, item.file.name)
            if (download(item, file)) provided(file) else null
        }
    }

    private fun provided(file: File): Uri = FileProvider.getUriForFile(appContext, "${appContext.packageName}.files", file)

    /** Copies models, and files on a printer, into Download/OrcaHandy (slices go through the slicer's own folder). */
    fun saveToPhone(items: List<FileItem>) {
        scope.launch {
            var saved = 0
            for (item in items) {
                val ok = runCatching {
                    when (item) {
                        is FileItem.Model -> {
                            val source = File(item.model.path)
                            toDownloads(source.name) { out -> source.inputStream().use { it.copyTo(out) } }
                        }
                        is FileItem.OnPrinter -> {
                            val temp = File(appContext.cacheDir, "download-${UUID.randomUUID()}")
                            try {
                                if (!download(item, temp)) throw IOException("couldn't read it from ${item.printerName}")
                                toDownloads(item.file.name) { out -> temp.inputStream().use { it.copyTo(out) } }
                            } finally {
                                temp.delete()
                            }
                        }
                        is FileItem.Video -> Unit // already in the gallery
                        is FileItem.Slice -> Unit // the caller saves slices
                    }
                }.onFailure { Log.w(TAG, "save ${item.title}", it) }.logFailure(TAG, "saving ${item.title} to Download/OrcaHandy").isSuccess
                if (ok) saved++ else message("Couldn't save ${item.title}")
            }
            val copied = items.count { it is FileItem.Model || it is FileItem.OnPrinter }
            OrcaLog.i(TAG, "save to the phone: $saved of ${items.size} done")
            if (copied > 0 && saved > 0) message(if (copied == 1) "Saved in Download/OrcaHandy" else "$saved saved in Download/OrcaHandy")
            if (items.any { it is FileItem.Video }) message("Timelapses are already in your gallery (Movies/OrcaHandy)")
        }
    }

    private fun toDownloads(name: String, write: (OutputStream) -> Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = appContext.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/OrcaHandy")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: throw IOException("Downloads refused the file")
            try {
                resolver.openOutputStream(uri)?.use(write) ?: throw IOException("couldn't open the file")
                resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            } catch (e: Exception) {
                OrcaLog.failed(TAG, "writing $name to Downloads", e)
                resolver.delete(uri, null, null)
                throw e
            }
        } else {
            val dir = File(appContext.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "OrcaHandy").apply { mkdirs() }
            File(dir, name).outputStream().use(write)
        }
    }

    // --- Deleting ------------------------------------------------------------------------------

    /** Deletes [items] (already confirmed). Slices go through [forgetSlice]. */
    fun delete(items: List<FileItem>, forgetSlice: (SliceRecord) -> Unit) {
        items.filterIsInstance<FileItem.Slice>().forEach { forgetSlice(it.record) }
        scope.launch {
            var failed = 0
            for (item in items) {
                val ok = when (item) {
                    is FileItem.Slice -> true
                    is FileItem.Model -> container.slicer.forgetModel(item.model).also {
                        if (!it) message("${item.title} is in the Slicer. Kept.")
                    }
                    is FileItem.Video -> container.media.delete(Uri.parse(item.timelapse.uri))
                    is FileItem.OnPrinter -> withTransfer("Deleting ${item.title} from ${item.printerName}") {
                        container.deletePrinterFile(item.printer, item.file.id)
                    } == true
                }
                OrcaLog.i(TAG, "delete ${item.title} (${item.javaClass.simpleName}${if (item is FileItem.OnPrinter) " on ${item.printerName}" else ""}): " + if (ok) "done" else "not deleted")
                if (ok) pictures.forget(item) else if (item !is FileItem.Model) failed++
            }
            if (failed > 0) message((if (failed == 1) "One file couldn't be deleted" else "$failed files couldn't be deleted") + reason())
            if (items.any { it is FileItem.Video }) refreshTimelapses()
            items.filterIsInstance<FileItem.OnPrinter>().map { it.printer }.distinct().forEach { reloadPrinter(it); refreshPrinterVideos(it) }
        }
    }

    // --- To and from a printer -----------------------------------------------------------------

    /** Sends [slices] to [printerId]'s storage, to print later from its screen or from here. */
    fun send(slices: List<SliceRecord>, printerId: String, printerName: String) {
        scope.launch {
            var sent = 0
            for (record in slices) if (upload(record, printerId, printerName) != null) sent++
            OrcaLog.i(TAG, "send to printer ${Redact.serial(printerId)}: $sent of ${slices.size} slices sent")
            if (sent > 0) {
                message(if (slices.size == 1) "${slices[0].modelName} is on $printerName" else "$sent of ${slices.size} slices are on $printerName")
                reloadPrinter(printerId)
            }
        }
    }

    /**
     * Sends [record] to [printerId] for its print setup, which is open meanwhile on the phone's own copy (opened only once
     * the file had gone, the wait looked like nothing was happening): [state] follows the send and ends
     * with the file as it is on the printer, or [PrintSend.Failed].
     */
    fun sendForPrint(record: SliceRecord, printerId: String, printerName: String, state: MutableStateFlow<PrintSend>) {
        // Out of the phone's reach (away from home, or never set up on this network): nothing is sent now; the print
        // setup reads the phone's own file, and Print uploads it through Bambu Cloud.
        val id = dev.skye.orcahandy.core.PrinterId(printerId)
        fun viaCloud() = container.repository.snapshot().statuses[id]?.viaCloud == true
        fun fromPhone() {
            val local = File(record.file3mf)
            OrcaLog.i(TAG, "print setup for ${record.modelName}: printer ${Redact.serial(printerId)} out of reach (${if (container.lanPrinter(printerId) == null) "no home address" else "via cloud"}), the phone's file is used")
            if (!local.isFile) {
                state.value = PrintSend.Failed
                return message("${record.modelName}'s file is gone. Slice it again.")
            }
            dev.skye.orcahandy.app.makerworld.SentForPrint.remember(printerId, local.path, local)
            Log.i("OrcaPrint", "print setup: ${record.fileName} goes up through Bambu Cloud at Start")
            state.value = PrintSend.Ready(JobFile(local.path, record.fileName, local.length(), JobSource.PHONE))
        }
        // Only on the account: ready at once, nothing to wait for.
        if (container.lanPrinter(printerId) == null) return fromPhone()
        state.value = if (viaCloud()) PrintSend.Looking else PrintSend.Sending(0f)
        scope.launch {
            // Shown "via cloud" for a moment at home (just after the app starts, a Wi-Fi blip): give the local
            // network a few seconds to come back before the file takes the long way through Bambu Cloud.
            if (viaCloud()) {
                withTransfer("Looking for $printerName on this network") {
                    val until = System.currentTimeMillis() + LAN_GRACE_MS
                    while (viaCloud() && System.currentTimeMillis() < until) kotlinx.coroutines.delay(500)
                }
            }
            if (container.lanPrinter(printerId) == null || viaCloud()) return@launch fromPhone()
            state.value = PrintSend.Sending(0f)
            val path = upload(record, printerId, printerName) { part -> state.value = PrintSend.Sending(part) }
            Log.i("OrcaPrint", "print setup: ${record.fileName} ${if (path != null) "sent to the printer" else "not sent"}")
            if (path == null) {
                state.value = PrintSend.Failed
                return@launch
            }
            reloadPrinter(printerId)
            // Which phone file it was, for when the print starts (For you learns from MakerWorld models you print).
            dev.skye.orcahandy.app.makerworld.SentForPrint.remember(printerId, path, File(record.file3mf))
            state.value = PrintSend.Ready(JobFile(path, File(path).name, File(record.file3mf).length(), JobSource.PRINTER_STORAGE))
        }
    }

    /** "Renames" a file on a printer: reads it, sends it back under [newName], then deletes the old one. */
    fun rename(item: FileItem.OnPrinter, newName: String) {
        scope.launch {
            val temp = File(appContext.cacheDir, "rename-${UUID.randomUUID()}")
            try {
                OrcaLog.i(TAG, "rename ${item.title} to $newName on ${item.printerName}")
                if (!download(item, temp)) {
                    message("Couldn't read ${item.title} from ${item.printerName}${reason()}")
                    return@launch
                }
                val path = withTransfer("Renaming ${item.title} on ${item.printerName}", total = temp.length()) { progress ->
                    container.uploadToPrinter(item.printer, newName, temp, progress)
                }
                if (path == null) {
                    message("Couldn't rename ${item.title}: the copy didn't reach ${item.printerName}${reason()}")
                    return@launch
                }
                if (!container.deletePrinterFile(item.printer, item.file.id)) {
                    OrcaLog.w(TAG, "rename: copied as $newName, but couldn't delete the old ${item.title} on ${item.printerName}")
                    message("Copied as $newName, but couldn't delete the old one")
                }
                pictures.forget(item)
                reloadPrinter(item.printer)
            } finally {
                temp.delete()
            }
        }
    }

    /** [seen]: how far it is, 0 to 1, as the Files tab's bar moves. */
    private suspend fun upload(record: SliceRecord, printerId: String, printerName: String, seen: (Float) -> Unit = {}): String? {
        val file = File(record.file3mf)
        if (!file.isFile) {
            OrcaLog.w(TAG, "send: ${record.modelName}'s file is gone")
            message("${record.modelName}'s file is gone. Slice it again.")
            return null
        }
        val path = withTransfer("Sending ${record.modelName} to $printerName", total = file.length(), seen = seen) { progress ->
            container.uploadToPrinter(printerId, record.fileName, file, progress)
        }
        if (path == null) { OrcaLog.w(TAG, "send: ${record.modelName} didn't reach $printerName${reason()}"); message("Couldn't send ${record.modelName} to $printerName${reason()}") }
        return path
    }

    private suspend fun download(item: FileItem.OnPrinter, into: File): Boolean =
        withTransfer("Reading ${item.title} from ${item.printerName}", total = item.file.sizeBytes) { progress ->
            printerFiles.copy(item, progress).copyTo(into, overwrite = true)
            true
        } == true

    /** Runs [work] with a bar at the top of the tab; [total] bytes makes it a progress bar, also told to [seen]. */
    private suspend fun <T> withTransfer(text: String, total: Long? = null, seen: (Float) -> Unit = {}, work: suspend ((Long) -> Unit) -> T): T? {
        lastProblem = null
        val id = UUID.randomUUID().toString()
        val began = System.currentTimeMillis()
        OrcaLog.i(TAG, "start: $text" + (total?.let { " (${LogWords.size(it)})" } ?: ""))
        _transfers.update { it + FileTransfer(id, text, if (total != null) 0f else null) }
        var last = 0f
        val progress: (Long) -> Unit = { done ->
            if (total != null && total > 0) {
                val p = (done.toFloat() / total).coerceIn(0f, 1f)
                if (p - last >= 0.01f || p == 1f) {
                    last = p
                    _transfers.update { list -> list.map { if (it.id == id) it.copy(progress = p) else it } }
                    seen(p)
                }
            }
        }
        return try {
            withContext(Dispatchers.IO) { work(progress) }.also { OrcaLog.i(TAG, "done: $text in ${System.currentTimeMillis() - began} ms") }
        } catch (e: Exception) {
            Log.w(TAG, text.substringBefore(' '), e)
            OrcaLog.failed(TAG, "$text (${System.currentTimeMillis() - began} ms)", e)
            lastProblem = if (e is dev.skye.orcahandy.core.lan.FileServiceException || e is PrinterFileFetch.NotNow) e.message else "The printer didn't answer."
            null
        } finally {
            _transfers.update { list -> list.filterNot { it.id == id } }
        }
    }

    /** ": <the printer's reason>" for the last printer file call that failed, or nothing. */
    private fun reason(): String = (lastProblem ?: container.printerFileError)?.let { ": $it" } ?: ""

    @Volatile private var lastProblem: String? = null

    private companion object {
        /** How long "Set up a print…" waits for a home printer shown via the cloud to come back on the local network. */
        const val LAN_GRACE_MS = 6_000L
        const val TAG = "OrcaFiles"
    }
}
