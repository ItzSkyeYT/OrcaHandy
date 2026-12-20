package dev.skye.orcahandy.app.files

import dev.skye.orcahandy.core.log.logFailure
import android.graphics.Bitmap
import android.util.Log
import dev.skye.orcahandy.core.slicer.scene.MeshPicture
import dev.skye.orcahandy.core.slicer.scene.PicturePart
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * A slice's plate picture (the Files tab): OrcaSlicer draws one with OpenGL when it slices, our
 * engine can't (no screen), so the phone draws the plate's objects ([MeshPicture]) and keeps it next to the
 * slice ([FilePictures.SLICE_PICTURE]), and also puts it in the .gcode.3mf as Metadata/plate_1.png, where
 * the printer's screen and OrcaSlicer look for it.
 */
object SlicePicture {
    private const val TAG = "SlicePicture"
    const val SIZE = 512

    /** Draws [parts] into [dir]/plate.png; its PNG bytes, or null if that failed. */
    fun draw(parts: List<PicturePart>, dir: File): ByteArray? = runCatching {
        if (parts.isEmpty()) return null
        val pixels = MeshPicture.render(parts, SIZE)
        val png = File(dir, FilePictures.SLICE_PICTURE)
        val part = File(dir, png.name + ".part")
        part.outputStream().use { FilePictures.bitmapOf(pixels, SIZE).compress(Bitmap.CompressFormat.PNG, 100, it) }
        part.renameTo(png)
        png.readBytes()
    }.onFailure { Log.w(TAG, "plate picture", it) }.logFailure("OrcaFiles", "drawing the plate's picture").getOrNull()

    /** "#F2754E" or the AMS's "F2754EFF" to 0xFFF2754E; null if it isn't one. */
    fun colourOf(text: String?): Int? {
        val hex = text?.removePrefix("#") ?: return null
        if (hex.length < 6) return null
        val rgb = hex.take(6).toLongOrNull(16) ?: return null
        return (0xFF000000L or rgb).toInt()
    }

    /**
     * Rewrites [file3mf] with Metadata/plate_1.png in it (one plate per file, as the engine writes them), and
     * the plate's thumbnail_file pointing at it if the file names one but left it empty. Written beside it and
     * then moved over it, so a reader never sees half a file.
     */
    fun addTo3mf(file3mf: File, png: ByteArray, plate: Int = 1) {
        val name = "Metadata/plate_$plate.png"
        val temp = File(file3mf.parentFile, file3mf.name + ".part")
        ZipFile(file3mf).use { zip ->
            if (zip.getEntry(name) != null) return
            ZipOutputStream(temp.outputStream().buffered()).use { out ->
                for (entry in zip.entries()) {
                    out.putNextEntry(ZipEntry(entry.name))
                    if (entry.name == "Metadata/model_settings.config") {
                        val text = zip.getInputStream(entry).use { it.readBytes() }.decodeToString()
                        out.write(withThumbnail(text, name).toByteArray())
                    } else {
                        zip.getInputStream(entry).use { it.copyTo(out) }
                    }
                    out.closeEntry()
                }
                out.putNextEntry(ZipEntry(name))
                out.write(png)
                out.closeEntry()
            }
        }
        if (!temp.renameTo(file3mf)) {
            temp.delete()
            error("could not replace ${file3mf.name}")
        }
    }

    /** `<metadata key="thumbnail_file" value=""/>` gets the picture's name; anything else is left as it is. */
    internal fun withThumbnail(config: String, picture: String): String =
        config.replace(Regex("""(key="thumbnail_file"\s+value=")(")"""), "$1$picture$2")
}
