package dev.skye.orcahandy.core.guest

import dev.skye.orcahandy.core.JsonValue
import dev.skye.orcahandy.core.StrictJsonParser
import dev.skye.orcahandy.core.log.OrcaLog
import dev.skye.orcahandy.core.log.Redact
import java.io.File
import java.io.IOException
import java.net.URI
import java.security.MessageDigest
import java.util.zip.ZipFile

class PluginPackageException(message: String) : IOException(message)

/**
 * Bambu's official network plugin, fetched the way OrcaSlicer fetches it:
 * ask Bambu's resource API for the current build of one ABI line, download
 * the zip from Bambu's CDN, take `libbambu_networking.so` out unchanged.
 *
 * The app never bundles or redistributes the plugin.
 * Everything here is checking: the offer must be HTTPS from Bambu, of the
 * ABI line plugin-host speaks, and the library must be an x86-64 shared
 * object. A build that was tested here must match its recorded SHA-256.
 */
object PluginPackage {
    /** The plugin ABI plugin-host is written against (native/plugin-host/src/bambu_abi.hpp). */
    const val ABI_LINE = "02.03.00"

    private const val TAG = "OrcaGuest"

    const val LIBRARY = "libbambu_networking.so"

    /** Bambu's camera library, from the same zip (the remote camera). */
    const val CAMERA_LIBRARY = "libBambuSource.so"

    const val MANIFEST_URL =
        "https://api.bambulab.com/v1/iot-service/api/slicer/resource?slicer/plugins/cloud=$ABI_LINE.00"

    private const val RESOURCE_TYPE = "slicer/plugins/cloud"
    private const val MAX_LIBRARY_BYTES = 128L * 1024 * 1024

    /** Builds run end to end on real hardware (G4), by SHA-256. */
    val TESTED: Map<String, String> = mapOf(
        "02.03.00.62" to "a63d5a8cfb44cef56459964393f8e476f1d352860e3f211f0394d8a7fda1ba2e",
    )

    data class Offer(val version: String, val url: String)

    /** Camera libraries checked alongside [TESTED] (C0 in), by SHA-256. */
    val TESTED_CAMERA: Map<String, String> = mapOf(
        "02.03.00.62" to "2cc7c55c4b162d4a7f49f024d3e1b92d8c51545b10575654e6ce90f3f822869c",
    )

    data class Extracted(
        val version: String,
        val sha256: String,
        val bytes: Long,
        val tested: Boolean,
        /** Null when the zip had no camera library (or none was asked for). */
        val cameraSha256: String? = null,
    )

    fun parseManifest(json: String): Offer {
        val root = try {
            StrictJsonParser.parse(json, 16) as? JsonValue.Obj
        } catch (error: Exception) {
            OrcaLog.w(TAG, "plugin offer: Bambu's answer wasn't readable JSON (${error::class.simpleName}, ${json.length} chars)")
            null
        } ?: throw PluginPackageException("Bambu's server sent an answer the app does not understand.")
        val resources = (root.fields["resources"] as? JsonValue.Arr)?.items.orEmpty().filterIsInstance<JsonValue.Obj>()
        val resource = resources.firstOrNull { (it.fields["type"] as? JsonValue.Str)?.value == RESOURCE_TYPE }
            ?: throw PluginPackageException("Bambu's server did not offer the network plugin.")
        val version = (resource.fields["version"] as? JsonValue.Str)?.value.orEmpty()
        if (!Regex("""${Regex.escape(ABI_LINE)}\.\d{1,4}""").matches(version)) {
            OrcaLog.w(TAG, "plugin offer: Bambu offered $version, not the $ABI_LINE line this app runs")
            throw PluginPackageException("Bambu offered plugin $version, which this app version cannot run yet.")
        }
        val url = (resource.fields["url"] as? JsonValue.Str)?.value.orEmpty()
        if (!isBambuDownload(url)) {
            OrcaLog.w(TAG, "plugin offer: $version came from an address that isn't Bambu's (${Redact.path(url)})")
            throw PluginPackageException("Bambu's server offered a download from an unexpected address.")
        }
        OrcaLog.i(TAG, "plugin offer: Bambu offers $version")
        return Offer(version, url)
    }

    /** HTTPS on Bambu's own domains only. */
    fun isBambuDownload(url: String): Boolean {
        val uri = runCatching { URI(url) }
            .onFailure { OrcaLog.w(TAG, "plugin offer: an address that isn't a valid URI (${it::class.simpleName}, ${url.length} chars)") }
            .getOrNull() ?: return false
        val host = uri.host?.lowercase() ?: return false
        if (uri.scheme != "https" || uri.userInfo != null) return false
        return listOf("bblmw.com", "bambulab.com").any { host == it || host.endsWith(".$it") }
    }

    /**
     * Copies the plugin library out of [zip] into [target] and checks it, and
     * Bambu's camera library (libBambuSource.so, from the same zip) into
     * [cameraTarget] when the zip has one. On any refusal both are removed.
     */
    fun extract(zip: File, target: File, offer: Offer, cameraTarget: File? = null): Extracted {
        val started = System.nanoTime()
        try {
            ZipFile(zip).use { archive ->
                val plugin = copyLibrary(archive, LIBRARY, target)
                    ?: throw PluginPackageException("The download did not contain Bambu's network plugin.")
                val expected = TESTED[offer.version]
                if (expected != null && expected != plugin.first) {
                    throw PluginPackageException("The downloaded plugin ${offer.version} differs from the tested build.")
                }
                val camera = cameraTarget?.let { copyLibrary(archive, CAMERA_LIBRARY, it) }
                val expectedCamera = TESTED_CAMERA[offer.version]
                if (camera != null && expectedCamera != null && expectedCamera != camera.first) {
                    throw PluginPackageException("The downloaded camera library ${offer.version} differs from the tested build.")
                }
                OrcaLog.i(
                    TAG,
                    "plugin package: ${offer.version} unpacked in ${(System.nanoTime() - started) / 1_000_000} ms, ${plugin.second} bytes, " +
                        "sha256 ${plugin.first.take(12)}, ${if (expected != null) "matches the tested build" else "not a tested build"}, camera library ${if (camera != null) "taken" else "none"}",
                )
                return Extracted(offer.version, plugin.first, plugin.second, tested = expected != null, cameraSha256 = camera?.first)
            }
        } catch (error: Exception) {
            OrcaLog.w(TAG, "plugin package: ${offer.version} refused, files removed: ${OrcaLog.describe(error)}")
            target.delete()
            cameraTarget?.delete()
            throw error as? PluginPackageException ?: PluginPackageException("The plugin download could not be read.")
        }
    }

    /** Copies one library out unchanged; returns its SHA-256 and size, or null when the zip lacks it. */
    private fun copyLibrary(archive: ZipFile, name: String, target: File): Pair<String, Long>? {
        val entry = archive.entries().asSequence().firstOrNull { !it.isDirectory && it.name.substringAfterLast('/') == name }
            ?: return null
        val digest = MessageDigest.getInstance("SHA-256")
        var bytes = 0L
        target.parentFile?.mkdirs()
        archive.getInputStream(entry).use { input ->
            target.outputStream().use { output ->
                val buffer = ByteArray(1 shl 16)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    bytes += n
                    if (bytes > MAX_LIBRARY_BYTES) throw PluginPackageException("A library in the download is far too large.")
                    digest.update(buffer, 0, n)
                    output.write(buffer, 0, n)
                }
            }
        }
        val header = ByteArray(64)
        val headerBytes = target.inputStream().use { input ->
            var read = 0
            while (read < header.size) {
                val n = input.read(header, read, header.size - read)
                if (n < 0) break
                read += n
            }
            read
        }
        if (headerBytes < 20 || !isX8664SharedObject(header)) throw PluginPackageException("The download is not the x86-64 Linux plugin.")
        return digest.digest().joinToString("") { "%02x".format(it) } to bytes
    }

    /** ELF, 64-bit, little-endian, shared object (ET_DYN), x86-64 (EM_X86_64 = 62). */
    fun isX8664SharedObject(header: ByteArray): Boolean {
        if (header.size < 20) return false
        val magic = header[0] == 0x7F.toByte() && header[1] == 'E'.code.toByte() &&
            header[2] == 'L'.code.toByte() && header[3] == 'F'.code.toByte()
        val type = (header[16].toInt() and 0xFF) or ((header[17].toInt() and 0xFF) shl 8)
        val machine = (header[18].toInt() and 0xFF) or ((header[19].toInt() and 0xFF) shl 8)
        return magic && header[4] == 2.toByte() && header[5] == 1.toByte() && type == 3 && machine == 62
    }
}
