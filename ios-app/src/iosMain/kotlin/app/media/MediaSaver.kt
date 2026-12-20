// iOS version of MediaSaver.kt: snapshots and clips go to the app's Documents folder (shown in the Files app under
// OrcaHandy), until saving to Photos is wired. (OrcaHandy on iOS.)
package dev.skye.orcahandy.app.media

import android.content.Context
import java.io.File
import java.io.OutputStream
import platform.Foundation.NSHomeDirectory

class MediaSaver(@Suppress("UNUSED_PARAMETER") context: Context) {
    enum class Kind(val mime: String, val extension: String) {
        PICTURE("image/jpeg", "jpg"),
        VIDEO("video/mp4", "mp4"),
    }

    private val folder = File(NSHomeDirectory() + "/Documents").also { it.mkdirs() }

    fun fileName(printerName: String, kind: Kind, what: String? = null): String {
        val stamp = dev.skye.orcahandy.core.epochMillisNow() / 1000
        val name = printerName.filter { it.isLetterOrDigit() || it == ' ' || it == '-' }.trim().ifEmpty { "printer" }
        return listOfNotNull(name, what, stamp.toString()).joinToString(" ") + "." + kind.extension
    }

    /** Writes [name] into Documents; returns where it went. */
    fun save(name: String, @Suppress("UNUSED_PARAMETER") kind: Kind, write: (OutputStream) -> Unit): String {
        val out = OutputStream.toBytes()
        write(out)
        val file = File(folder, name)
        file.writeBytes(out.bytes())
        return file.path
    }

    fun saveFile(name: String, kind: Kind, source: File): String = save(name, kind) { it.write(source.readBytes()) }
}
