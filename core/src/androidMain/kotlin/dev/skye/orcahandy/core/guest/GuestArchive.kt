package dev.skye.orcahandy.core.guest

import dev.skye.orcahandy.core.log.OrcaLog
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipInputStream

/**
 * Unpacks the bundled guest files (assets/guest/guest.zip: the x86-64
 * sysroot, plugin-host and OrcaSlicer's public certificates) into app storage.
 */
object GuestArchive {
    /** The file an entry may be written to, or null if it would leave [root]. */
    fun resolve(root: File, name: String): File? {
        if (name.isEmpty() || name.startsWith("/") || name.contains('\\')) return null
        val parts = name.split('/').filter { it.isNotEmpty() && it != "." }
        if (parts.isEmpty() || parts.any { it == ".." }) return null
        return File(root, parts.joinToString("/"))
    }

    /** Returns the number of files written. Throws on any entry that would escape [root]. */
    fun extract(zip: InputStream, root: File, executables: Set<String>): Int {
        var count = 0
        val started = System.nanoTime()
        OrcaLog.i(TAG, "guest files: unpacking into ${root.name}")
        ZipInputStream(zip).use { input ->
            while (true) {
                val entry = input.nextEntry ?: break
                val target = resolve(root, entry.name) ?: run {
                    OrcaLog.e(TAG, "guest files: refused an entry that would leave the folder: ${entry.name}")
                    throw IOException("unsafe entry: ${entry.name}")
                }
                if (entry.isDirectory) {
                    target.mkdirs()
                    continue
                }
                target.parentFile?.mkdirs()
                target.outputStream().use { input.copyTo(it) }
                if (entry.name.trimStart('.', '/') in executables) {
                    target.setExecutable(true, true)
                }
                count++
            }
        }
        OrcaLog.i(TAG, "guest files: unpacked $count files in ${(System.nanoTime() - started) / 1_000_000} ms")
        return count
    }

    private const val TAG = "OrcaGuest"
}
