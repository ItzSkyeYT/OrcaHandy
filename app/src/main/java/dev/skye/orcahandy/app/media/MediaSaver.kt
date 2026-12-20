package dev.skye.orcahandy.app.media

import dev.skye.orcahandy.core.log.OrcaLog
import dev.skye.orcahandy.core.log.logFailure
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Saves snapshots, clips and timelapses where the user wants them: the
 * gallery (Pictures/OrcaHandy and Movies/OrcaHandy) by default, or a folder
 * they picked with the system's folder picker (a USB stick included).
 */
class MediaSaver(context: Context, private val pickedFolder: () -> String?) {
    private companion object {
        const val TAG = "OrcaMedia"
    }

    private val context = context.applicationContext

    enum class Kind(val mime: String, val extension: String, val galleryDirectory: String) {
        PICTURE("image/jpeg", "jpg", Environment.DIRECTORY_PICTURES),
        VIDEO("video/mp4", "mp4", Environment.DIRECTORY_MOVIES),
    }

    /** "OrcaHandy P2S 2026-12-06 18.40.12.jpg" (no serials or addresses in names). */
    fun fileName(printerName: String, kind: Kind, what: String? = null): String {
        val stamp = SimpleDateFormat("yyyy-MM-dd HH.mm.ss", Locale.ROOT).format(Date())
        val safeName = printerName.replace(Regex("""[\\/:*?"<>|\n\r\t]"""), " ").trim().take(40).ifEmpty { "Printer" }
        return listOfNotNull("OrcaHandy", safeName, what, stamp).joinToString(" ") + "." + kind.extension
    }

    /** Writes through [write]; returns where it went. */
    fun save(name: String, kind: Kind, write: (OutputStream) -> Unit): Uri {
        val started = System.currentTimeMillis()
        var bytes = 0L
        val counting: (OutputStream) -> Unit = { out ->
            write(object : java.io.FilterOutputStream(out) {
                override fun write(b: Int) {
                    out.write(b)
                    bytes++
                }

                override fun write(b: ByteArray, off: Int, len: Int) {
                    out.write(b, off, len)
                    bytes += len
                }
            })
        }
        val folder = pickedFolder()
        if (folder != null) {
            val tree = runCatching { Uri.parse(folder) }.logFailure(TAG, "saving: reading the picked folder").getOrNull()
            val folderName = tree?.let { runCatching { DocumentsContract.getTreeDocumentId(it).substringAfterLast(':').substringAfterLast('/') }.getOrNull() } ?: "the picked folder"
            runCatching { return saveToFolder(Uri.parse(folder), name, kind, counting).also { OrcaLog.i(TAG, "saved ${kind.extension} to folder \"$folderName\": $bytes bytes in ${System.currentTimeMillis() - started} ms") } }
                .logFailure(TAG, "saving ${kind.extension} to folder \"$folderName\" (falling back to the gallery)")
            // The picked folder went away (stick removed, access withdrawn): fall back to the gallery.
            bytes = 0L
        }
        return try {
            saveToGallery(name, kind, counting).also { OrcaLog.i(TAG, "saved ${kind.extension} to the gallery: $bytes bytes in ${System.currentTimeMillis() - started} ms") }
        } catch (error: Exception) {
            OrcaLog.failed(TAG, "saving ${kind.extension} to the gallery", error, OrcaLog.Level.ERROR)
            throw error
        }
    }

    fun saveFile(name: String, kind: Kind, source: File): Uri = save(name, kind) { out -> source.inputStream().use { it.copyTo(out) } }

    /**
     * Deletes something saved here (a timelapse not kept): from the gallery, a picked folder, or
     * Android 9's own folder. False when it couldn't be (the gallery refuses one saved by an earlier install).
     */
    fun delete(uri: Uri): Boolean = runCatching {
        when (uri.scheme) {
            "file" -> uri.path?.let { File(it).delete() } ?: false
            else -> if (DocumentsContract.isDocumentUri(context, uri) && uri.authority != MediaStore.AUTHORITY) {
                DocumentsContract.deleteDocument(context.contentResolver, uri)
            } else {
                context.contentResolver.delete(uri, null, null) > 0
            }
        }
    }.logFailure(TAG, "deleting a saved file").getOrDefault(false)

    /** Whether something saved here is still there (the user may have deleted it in the gallery). */
    fun exists(uri: Uri): Boolean = runCatching {
        when (uri.scheme) {
            "file" -> uri.path?.let { File(it).isFile } ?: false
            else -> context.contentResolver.openFileDescriptor(uri, "r")?.use { true } ?: false
        }
    }.logFailure(TAG, "checking a saved file is still there").getOrDefault(false)

    private fun saveToFolder(tree: Uri, name: String, kind: Kind, write: (OutputStream) -> Unit): Uri {
        val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val target = DocumentsContract.createDocument(context.contentResolver, parent, kind.mime, name)
            ?: throw IOException("could not create the file")
        context.contentResolver.openOutputStream(target)?.use(write) ?: throw IOException("could not open the file")
        return target
    }

    private fun saveToGallery(name: String, kind: Kind, write: (OutputStream) -> Unit): Uri {
        val resolver = context.contentResolver
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val collection = when (kind) {
                Kind.PICTURE -> MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                Kind.VIDEO -> MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            }
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, kind.mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, "${kind.galleryDirectory}/OrcaHandy")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val item = resolver.insert(collection, values) ?: throw IOException("the gallery refused the file")
            try {
                resolver.openOutputStream(item)?.use(write) ?: throw IOException("could not open the file")
                resolver.update(item, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
                return item
            } catch (error: Exception) {
                resolver.delete(item, null, null)
                throw error
            }
        }
        // Android 9: the app's own folder needs no permission (visible through a file manager).
        val directory = File(context.getExternalFilesDir(kind.galleryDirectory), "OrcaHandy").apply { mkdirs() }
        val file = File(directory, name)
        file.outputStream().use(write)
        return Uri.fromFile(file)
    }
}
