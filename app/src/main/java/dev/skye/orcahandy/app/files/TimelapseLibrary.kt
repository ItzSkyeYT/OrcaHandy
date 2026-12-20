package dev.skye.orcahandy.app.files

import dev.skye.orcahandy.core.log.logFailure
import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import dev.skye.orcahandy.app.media.TimelapseChoices
import java.io.File
import java.util.Locale

/**
 * The timelapses OrcaHandy saved, for the Files tab. They're where MediaSaver puts videos:
 * the gallery's Movies/OrcaHandy (Android 10 and up: the app sees its own without a permission), a folder
 * the user picked (Settings), or Android 9's app folder; plus any the timelapse chooser still lists. Clips
 * and snapshots are left out: only names with "timelapse" in them.
 */
internal object TimelapseLibrary {
    private const val TAG = "OrcaFiles"

    fun list(context: Context, pickedFolder: String?, groups: List<TimelapseChoices.Group>): List<Timelapse> {
        val found = LinkedHashMap<String, Timelapse>()
        runCatching { gallery(context) }.logFailure(TAG, "listing the gallery's timelapses").getOrDefault(emptyList()).forEach { found[it.uri] = it }
        if (pickedFolder != null) runCatching { folder(context, Uri.parse(pickedFolder)) }.logFailure(TAG, "listing the picked folder's timelapses").getOrDefault(emptyList()).forEach { found[it.uri] = it }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) runCatching { ownFolder(context) }.logFailure(TAG, "listing the app folder's timelapses").getOrDefault(emptyList()).forEach { found[it.uri] = it }
        // The chooser's names are better ("Benchy · Cam wide" rather than the file's long name).
        val names = groups.flatMap { g -> g.videos.map { v -> v.uri to listOfNotNull(g.jobName, v.label).joinToString(" · ") } }.toMap()
        return found.values.map { t -> names[t.uri]?.takeIf { it.isNotBlank() }?.let { t.copy(name = it) } ?: t.copy(name = tidy(t.name)) }
            .sortedByDescending { it.createdAt }
    }

    /** "OrcaHandy P2S timelapse Cam wide 2026-12-13 10.12.33.mp4" to "P2S timelapse Cam wide". */
    fun tidy(fileName: String): String = fileName
        .removeSuffix(".mp4")
        .removePrefix("OrcaHandy ")
        .replace(Regex("""\s\d{4}-\d{2}-\d{2} \d{2}\.\d{2}\.\d{2}$"""), "")
        .trim()

    private fun isTimelapse(name: String) = name.lowercase(Locale.ROOT).let { it.contains("timelapse") && it.endsWith(".mp4") }

    private fun gallery(context: Context): List<Timelapse> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return emptyList()
        val collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val columns = arrayOf(
            MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.DATE_ADDED,
            MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DURATION,
        )
        val out = ArrayList<Timelapse>()
        context.contentResolver.query(
            collection, columns,
            "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?", arrayOf("${Environment.DIRECTORY_MOVIES}/OrcaHandy%"),
            "${MediaStore.MediaColumns.DATE_ADDED} DESC",
        )?.use { c ->
            while (c.moveToNext()) {
                val name = c.getString(1) ?: continue
                if (!isTimelapse(name)) continue
                out += Timelapse(
                    uri = ContentUris.withAppendedId(collection, c.getLong(0)).toString(),
                    name = name,
                    createdAt = c.getLong(2) * 1000,
                    sizeBytes = c.getLong(3).takeIf { !c.isNull(3) },
                    durationMs = c.getLong(4).takeIf { !c.isNull(4) },
                )
            }
        }
        return out
    }

    private fun folder(context: Context, tree: Uri): List<Timelapse> {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val columns = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED, DocumentsContract.Document.COLUMN_SIZE,
        )
        val out = ArrayList<Timelapse>()
        context.contentResolver.query(children, columns, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val name = c.getString(1) ?: continue
                if (!isTimelapse(name)) continue
                out += Timelapse(
                    uri = DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0)).toString(),
                    name = name,
                    createdAt = c.getLong(2),
                    sizeBytes = c.getLong(3).takeIf { !c.isNull(3) },
                    durationMs = null,
                )
            }
        }
        return out
    }

    private fun ownFolder(context: Context): List<Timelapse> {
        val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_MOVIES), "OrcaHandy")
        return dir.listFiles().orEmpty().filter { it.isFile && isTimelapse(it.name) }.map {
            Timelapse(Uri.fromFile(it).toString(), it.name, it.lastModified(), it.length(), null)
        }
    }
}
