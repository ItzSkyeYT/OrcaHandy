package dev.skye.orcahandy.app.cloud

import android.content.Context
import dev.skye.orcahandy.core.guest.PluginPackage
import dev.skye.orcahandy.core.guest.PluginPackageException
import dev.skye.orcahandy.core.log.OrcaLog
import dev.skye.orcahandy.core.log.Redact
import dev.skye.orcahandy.core.log.logFailure
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.UUID

/**
 * Bambu's network plugin on this phone: downloaded from Bambu on first use,
 * kept in app storage, never bundled and never changed.
 *
 * The app's own requests say who they are: `OrcaHandy/<version>`, never
 * BambuStudio. Only the plugin itself, once running, speaks as Bambu's
 * software, because it is.
 */
class PluginStore(context: Context, private val appVersion: String) {
    private val root = File(context.filesDir, "bambu-plugin")
    private val cache = File(context.cacheDir, "bambu-plugin-download")
    private val record = File(root, "installed.properties")

    data class Installed(
        val version: String,
        val library: File,
        val sha256: String,
        /** Bambu's camera library from the same download, when it had one (the remote camera). */
        val cameraLibrary: File? = null,
    )

    /** Cheap check (no hashing) for screens: has the plugin been downloaded? */
    fun isPresent(): Boolean = record.isFile

    /** The verified plugin, or null when it has to be downloaded (first use, or the copy was damaged). */
    fun installed(): Installed? {
        if (!record.isFile) return null
        val props = runCatching { record.readLines().associate { it.substringBefore('=') to it.substringAfter('=') } }
            .logFailure(TAG, "plugin: reading what is installed").getOrNull() ?: return null
        val version = props["version"] ?: return null
        val sha256 = props["sha256"] ?: return null
        val library = File(root, "$version/${PluginPackage.LIBRARY}")
        if (!library.isFile || sha256Of(library) != sha256) {
            OrcaLog.w(TAG, "plugin: the installed $version is ${if (library.isFile) "damaged (its SHA-256 differs)" else "missing"}, it will be downloaded again")
            return null
        }
        // Installs from before the camera came along fetch the download once more.
        val cameraSha = props["camera_sha256"] ?: run {
            OrcaLog.i(TAG, "plugin: the install predates the camera library, downloading again")
            return null
        }
        val camera = File(root, "$version/${PluginPackage.CAMERA_LIBRARY}")
        val cameraOk = cameraSha != "none" && camera.isFile && sha256Of(camera) == cameraSha
        if (cameraSha != "none" && !cameraOk) {
            OrcaLog.w(TAG, "plugin: the camera library of $version is missing or damaged, downloading again")
            return null
        }
        return Installed(version, library, sha256, camera.takeIf { cameraOk })
    }

    /**
     * Fetches the current build from Bambu. Blocking; [progress] gets bytes
     * so far and the total (or -1 when unknown).
     */
    fun download(progress: (Long, Long) -> Unit): Installed {
        val started = System.currentTimeMillis()
        val offer = PluginPackage.parseManifest(fetchManifest())
        cache.mkdirs()
        val zip = File(cache, "${UUID.randomUUID()}.zip")
        try {
            fetchTo(offer.url, zip, progress)
            val target = File(root, "${offer.version}/${PluginPackage.LIBRARY}")
            val camera = File(root, "${offer.version}/${PluginPackage.CAMERA_LIBRARY}")
            val extracted = PluginPackage.extract(zip, target, offer, camera)
            // Older builds go; only the plugin in use is kept.
            root.listFiles()?.filter { it.isDirectory && it.name != offer.version }?.forEach { it.deleteRecursively() }
            record.writeText(
                "version=${extracted.version}\nsha256=${extracted.sha256}\ntested=${extracted.tested}\n" +
                    "camera_sha256=${extracted.cameraSha256 ?: "none"}\n",
            )
            OrcaLog.i(TAG, "plugin: ${extracted.version} installed, ${System.currentTimeMillis() - started} ms in all")
            return Installed(extracted.version, target, extracted.sha256, camera.takeIf { extracted.cameraSha256 != null })
        } catch (error: Exception) {
            OrcaLog.w(TAG, "plugin: download failed after ${System.currentTimeMillis() - started} ms: ${OrcaLog.describe(error)}")
            throw error
        } finally {
            zip.delete()
        }
    }

    private fun fetchManifest(): String {
        val connection = open(PluginPackage.MANIFEST_URL)
        connection.setRequestProperty("Accept", "application/json")
        connection.setRequestProperty("X-BBL-Client-Name", "OrcaHandy")
        connection.setRequestProperty("X-BBL-Client-Version", appVersion)
        // The plugin build for the platform it runs on: x86-64 Linux, under the emulator.
        connection.setRequestProperty("X-BBL-OS-Type", "linux")
        val started = System.currentTimeMillis()
        try {
            val code = connection.responseCode
            OrcaLog.i(TAG, "plugin: GET ${Redact.path(PluginPackage.MANIFEST_URL)} answered $code in ${System.currentTimeMillis() - started} ms")
            if (code != 200) {
                throw PluginPackageException("Bambu's server answered $code. Try again in a moment.")
            }
            val body = connection.inputStream.use { it.readBytes(MAX_MANIFEST_BYTES) }
            return String(body, Charsets.UTF_8)
        } finally {
            connection.disconnect()
        }
    }

    private fun fetchTo(url: String, target: File, progress: (Long, Long) -> Unit) {
        val connection = open(url)
        val started = System.currentTimeMillis()
        try {
            val code = connection.responseCode
            OrcaLog.i(TAG, "plugin: GET ${Redact.path(url)} answered $code in ${System.currentTimeMillis() - started} ms")
            if (code != 200) {
                throw PluginPackageException("The plugin download failed ($code). Try again in a moment.")
            }
            val total = connection.contentLengthLong
            if (total > MAX_ZIP_BYTES) throw PluginPackageException("The plugin download is far larger than expected.")
            var done = 0L
            connection.inputStream.use { input ->
                target.outputStream().use { output ->
                    val buffer = ByteArray(1 shl 16)
                    var lastReport = 0L
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        done += n
                        if (done > MAX_ZIP_BYTES) throw PluginPackageException("The plugin download is far larger than expected.")
                        output.write(buffer, 0, n)
                        if (done - lastReport >= 256 * 1024) {
                            lastReport = done
                            progress(done, total)
                        }
                    }
                }
            }
            progress(done, total)
            OrcaLog.i(TAG, "plugin: downloaded ${dev.skye.orcahandy.core.log.LogWords.size(done)} in ${System.currentTimeMillis() - started} ms")
        } finally {
            connection.disconnect()
        }
    }

    private fun open(url: String): HttpURLConnection {
        if (!PluginPackage.isBambuDownload(url) && url != PluginPackage.MANIFEST_URL) {
            throw PluginPackageException("Refusing to download from an unexpected address.")
        }
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.instanceFollowRedirects = false // a redirect could leave Bambu's domains
        connection.connectTimeout = 15_000
        connection.readTimeout = 30_000
        connection.setRequestProperty("User-Agent", "OrcaHandy/$appVersion")
        return connection
    }

    private fun java.io.InputStream.readBytes(limit: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8 * 1024)
        while (true) {
            val n = read(buffer)
            if (n < 0) break
            out.write(buffer, 0, n)
            if (out.size() > limit) throw IOException("answer too large")
        }
        return out.toByteArray()
    }

    private companion object {
        const val TAG = "OrcaCloud"
        const val MAX_MANIFEST_BYTES = 256 * 1024
        const val MAX_ZIP_BYTES = 256L * 1024 * 1024

        fun sha256Of(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(1 shl 16)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    digest.update(buffer, 0, n)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
