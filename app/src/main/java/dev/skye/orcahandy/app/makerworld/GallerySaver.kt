package dev.skye.orcahandy.app.makerworld

import dev.skye.orcahandy.core.log.OrcaLog
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.IOException

/**
 * A picture from MakerWorld (someone's comment, a model's) into the phone's Gallery, Pictures/OrcaHandy, as
 * it came: the picture host's own bytes, so a GIF stays a GIF. Android 10 and later need no permission for it; Android 9
 * needs the storage permission, asked by the screen first ([needsPermission]).
 */
object GallerySaver {
    /** What the bytes are, by their first bytes, not by the address: its type and the file name's ending. Null: not a picture. */
    fun kindOf(bytes: ByteArray): Pair<String, String>? {
        fun at(i: Int) = bytes.getOrNull(i)?.toInt()?.and(0xff) ?: -1
        fun text(from: Int, s: String) = s.indices.all { at(from + it) == s[it].code }
        return when {
            at(0) == 0xFF && at(1) == 0xD8 && at(2) == 0xFF -> "image/jpeg" to "jpg"
            at(0) == 0x89 && text(1, "PNG") -> "image/png" to "png"
            text(0, "GIF8") -> "image/gif" to "gif"
            text(0, "RIFF") && text(8, "WEBP") -> "image/webp" to "webp"
            text(4, "ftyp") && (text(8, "heic") || text(8, "heix") || text(8, "mif1") || text(8, "msf1")) -> "image/heic" to "heic"
            text(4, "ftyp") && text(8, "avif") -> "image/avif" to "avif"
            else -> null
        }
    }

    /**
     * The file's name: "MakerWorld " and the picture's own name from its address (without any of the address's query), with
     * the ending its bytes call for; a name made of the time when the address has none.
     */
    fun nameFor(url: String, extension: String, nowMs: Long): String {
        // The address's path only (not its host), its last part.
        val path = url.substringBefore('?').substringBefore('#').substringAfter("://").substringAfter('/', "")
        val last = path.trimEnd('/').substringAfterLast('/')
        val stem = last.substringBeforeLast('.').replace(Regex("""[^A-Za-z0-9._-]"""), "_").trim('_', '.').take(60)
        return "MakerWorld " + stem.ifEmpty { "picture $nowMs" } + "." + extension
    }

    /** Android 9 asks for the storage permission before writing to the Gallery. */
    fun needsPermission(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
            androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.WRITE_EXTERNAL_STORAGE) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED

    /** Writes [bytes] to Pictures/OrcaHandy; where it went. Throws when it couldn't (not a picture, no room, no permission). */
    fun save(context: Context, bytes: ByteArray, url: String): Uri {
        val (mime, extension) = kindOf(bytes) ?: throw IOException("not a picture")
        val name = nameFor(url, extension, System.currentTimeMillis())
        val resolver = context.contentResolver
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/OrcaHandy")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val item = resolver.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
                ?: throw IOException("the Gallery refused it")
            try {
                resolver.openOutputStream(item)?.use { it.write(bytes) } ?: throw IOException("couldn't open it")
                resolver.update(item, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
                return item
            } catch (e: Exception) {
                OrcaLog.failed("OrcaMakerWorld", "saving $name to the Gallery", e)
                resolver.delete(item, null, null)
                throw e
            }
        }
        // Android 9: the shared Pictures folder (with the permission), then the Gallery is told about it.
        @Suppress("DEPRECATION")
        val folder = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "OrcaHandy")
        if (!folder.isDirectory && !folder.mkdirs()) throw IOException("no Pictures folder")
        var file = File(folder, name)
        var n = 1
        while (file.exists()) file = File(folder, name.substringBeforeLast('.') + " ($n)." + extension).also { n++ }
        file.writeBytes(bytes)
        android.media.MediaScannerConnection.scanFile(context, arrayOf(file.path), arrayOf(mime), null)
        return Uri.fromFile(file)
    }
}
