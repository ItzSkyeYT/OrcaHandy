package dev.skye.orcahandy.app.report

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import dev.skye.orcahandy.app.AppContainer
import dev.skye.orcahandy.app.LogFiles
import dev.skye.orcahandy.app.LogKeeper
import dev.skye.orcahandy.core.log.OrcaLog
import dev.skye.orcahandy.core.log.Redact
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Report a problem's ways out: to the clipboard (the report with the end of the log), as a file through the share
 * sheet, or saved to Downloads (both with every kept line). Nothing is sent anywhere by the app itself: the file goes
 * where the user sends it.
 */
object ReportFiles {
    private const val TAG = "OrcaReport"
    const val FOLDER = "reports"
    private const val KEPT_MS = 24L * 60 * 60 * 1000

    /**
     * A report put together: everything above the log, and the log files that go under it, listed again each time
     * they're read: the keeper may set the current file aside meanwhile, and a list made earlier would then miss
     * exactly the newest lines.
     */
    class Made(val top: String, private val listFiles: () -> List<File>, val atMs: Long) {
        val logFiles: List<File> get() = listFiles()
        val logBytes: Long get() = logFiles.sumOf { it.length() }
    }

    /** "OrcaHandy-report-2026-12-17-1420.txt": the day and minute, in the phone's time. */
    fun name(atMs: Long): String = "OrcaHandy-report-" + SimpleDateFormat("yyyy-MM-dd-HHmm", Locale.ROOT).format(Date(atMs)) + ".txt"

    /** Reads the settings and the state now. Off the main thread. */
    suspend fun make(context: Context, container: AppContainer, words: String?): Made = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val top = ProblemReport.top(ReportFacts.head(context, now), words, ReportFacts.sections(context, container))
        val app = context.applicationContext
        Made(top, { LogKeeper.files(app) }, now)
    }

    /** The text for the clipboard: the whole top, and as much of the log's end as fits ([ProblemReport.fitted]). */
    suspend fun copyText(made: Made): String = withContext(Dispatchers.IO) {
        ProblemReport.fitted(made.top, recentLines(made.logFiles, COPY_READ_BYTES))
    }

    /** The newest lines of [files], about [bytes] of them, oldest first. */
    private fun recentLines(files: List<File>, bytes: Long): List<String> {
        val chosen = ArrayDeque<File>()
        var total = 0L
        for (file in files.asReversed()) {
            if (total >= bytes) break
            chosen.addFirst(file)
            total += file.length()
        }
        return chosen.flatMap { runCatching { it.readLines() }.getOrDefault(emptyList()) }
    }

    private const val COPY_READ_BYTES = 3L * 1024 * 1024

    /** The whole report into [out]: the top, then every kept line, oldest first, redacted once more. */
    fun write(made: Made, out: OutputStream) {
        val writer = out.bufferedWriter(Charsets.UTF_8)
        writer.write(made.top)
        writer.write("\n\n")
        val files = made.logFiles
        val from = files.firstOrNull()?.let(LogFiles::firstLineMs)?.let(::minute)
        writer.write(ProblemReport.logHeading(files.size, files.sumOf { it.length() }, from, minute(made.atMs)))
        for (file in files) {
            runCatching {
                file.bufferedReader().useLines { lines -> lines.forEach { writer.write("\n"); writer.write(Redact.text(it)) } }
            }.onFailure { writer.write("\n(${file.name} couldn't be read: ${it.javaClass.simpleName})") }
        }
        writer.write("\n")
        writer.flush()
    }

    private fun minute(ms: Long) = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT).format(Date(ms))

    /** To the clipboard. Android 13 and later say "Copied" themselves. */
    fun copy(context: Context, text: String) {
        context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("OrcaHandy report", text))
        OrcaLog.i(TAG, "report copied (${text.length} characters)")
    }

    /** Writes the report to a file of its own and opens the share sheet for it. True when the sheet opened. */
    suspend fun share(context: Context, made: Made): Boolean = runCatching {
        val file = withContext(Dispatchers.IO) {
            val folder = File(context.cacheDir, FOLDER)
            folder.listFiles()?.filter { made.atMs - it.lastModified() > KEPT_MS }?.forEach { it.deleteRecursively() }
            // A folder of its own each time: a second report in the same minute keeps its name and never writes over
            // one an app is still reading.
            val own = File(folder, made.atMs.toString()).apply { mkdirs() }
            File(own, name(made.atMs)).also { f -> f.outputStream().use { write(made, it) } }
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "OrcaHandy report")
            clipData = ClipData.newRawUri(file.name, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(send, "Share the report").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        OrcaLog.i(TAG, "report shared as a file (${file.length()} bytes)")
    }.onFailure { OrcaLog.failed(TAG, "sharing the report as a file", it) }.isSuccess

    /** Android 9 asks for the storage permission before writing to Downloads. */
    fun needsPermission(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
            androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.WRITE_EXTERNAL_STORAGE) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED

    /** Into Download/. Returns the file's name; throws when it couldn't be written. */
    suspend fun saveToDownloads(context: Context, made: Made): String = withContext(Dispatchers.IO) {
        val name = name(made.atMs)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val resolver = context.contentResolver
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                    put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val item = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: throw IOException("Downloads refused it")
                try {
                    resolver.openOutputStream(item)?.use { write(made, it) } ?: throw IOException("couldn't open it")
                    resolver.update(item, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
                } catch (e: Exception) {
                    runCatching { resolver.delete(item, null, null) }
                    throw e
                }
            } else {
                @Suppress("DEPRECATION")
                val folder = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                if (!folder.isDirectory && !folder.mkdirs()) throw IOException("no Download folder")
                File(folder, name).outputStream().use { write(made, it) }
            }
            OrcaLog.i(TAG, "report saved to Downloads as $name (${made.top.length} + ${made.logBytes} bytes)")
            name
        } catch (e: Exception) {
            OrcaLog.failed(TAG, "saving the report to Downloads", e, OrcaLog.Level.ERROR)
            throw e
        }
    }
}
