package dev.skye.orcahandy.core.guest

import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginPackageTest {
    private val dir: File = Files.createTempDirectory("plugin-package").toFile()

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    // The shape api.bambulab.com answered with on 2026-12-06 (URL path shortened).
    private val manifest = """{"message":"success","code":null,"error":null,"resources":[
        |{"type":"slicer/plugins/cloud","version":"02.03.00.62","description":"","force_update":false,
        |"url":"https://public-cdn.bblmw.com/upgrade/studio/plugins/02.03.00.62/x/linux_02.03.00.62.zip"}]}""".trimMargin()

    @Test
    fun theManifestOffersOneHttpsDownloadOfOurAbiLine() {
        val offer = PluginPackage.parseManifest(manifest)
        assertEquals("02.03.00.62", offer.version)
        assertTrue(offer.url.startsWith("https://public-cdn.bblmw.com/"))
        assertTrue(PluginPackage.MANIFEST_URL.endsWith("slicer/plugins/cloud=02.03.00.00"))
    }

    @Test
    fun manifestsWeCannotTrustAreRefused() {
        fun refused(json: String) = assertThrows(PluginPackageException::class.java) { PluginPackage.parseManifest(json) }
        refused("""{"message":"success","resources":[]}""")
        refused("not json")
        refused(manifest.replace("https://public-cdn.bblmw.com", "http://public-cdn.bblmw.com"))
        refused(manifest.replace("public-cdn.bblmw.com", "bblmw.com.example.net"))
        refused(manifest.replace("\"02.03.00.62\"", "\"02.04.00.10\"")) // another ABI line
        refused(manifest.replace("slicer/plugins/cloud", "slicer/plugins/other"))
    }

    @Test
    fun theLibraryIsTakenFromTheZipAndChecked() {
        val zip = zipOf("bambu_plugin/libbambu_networking.so" to elf(machine = 0x3E), "libBambuSource.so" to elf(0x3E))
        val out = File(dir, "out.so")
        val extracted = PluginPackage.extract(zip, out, PluginPackage.Offer("02.03.00.99", "https://x.bblmw.com/a.zip"))
        assertTrue(out.isFile)
        assertEquals(out.length(), extracted.bytes)
        assertEquals(64, extracted.sha256.length)
        assertFalse("an untested build of the same line is allowed but flagged", extracted.tested)
    }

    @Test
    fun theCameraLibraryComesOutOfTheSameZip() {
        val zip = zipOf("libbambu_networking.so" to elf(0x3E), "libBambuSource.so" to elf(0x3E))
        val plugin = File(dir, "plugin.so")
        val camera = File(dir, "camera.so")
        val extracted = PluginPackage.extract(zip, plugin, PluginPackage.Offer("02.03.00.99", "https://x.bblmw.com/a.zip"), camera)
        assertTrue(camera.isFile)
        assertEquals(64, extracted.cameraSha256?.length)

        // No camera library in the zip: the plugin still works, there is just no remote camera.
        val bare = zipOf("libbambu_networking.so" to elf(0x3E))
        val noCamera = File(dir, "none.so")
        assertEquals(null, PluginPackage.extract(bare, plugin, PluginPackage.Offer("02.03.00.99", "https://x.bblmw.com/a.zip"), noCamera).cameraSha256)
        assertFalse(noCamera.exists())

        // A wrong camera library (not x86-64) refuses the whole download.
        val wrong = zipOf("libbambu_networking.so" to elf(0x3E), "libBambuSource.so" to elf(0xB7))
        assertThrows(PluginPackageException::class.java) {
            PluginPackage.extract(wrong, plugin, PluginPackage.Offer("02.03.00.99", "https://x.bblmw.com/a.zip"), camera)
        }
        assertFalse(plugin.exists() || camera.exists())
    }

    @Test
    fun wrongContentsAreRefused() {
        val out = File(dir, "out.so")
        val offer = PluginPackage.Offer("02.03.00.99", "https://x.bblmw.com/a.zip")
        fun refused(zip: File) = assertThrows(PluginPackageException::class.java) { PluginPackage.extract(zip, out, offer) }
        refused(zipOf("readme.txt" to "hello".toByteArray()))
        refused(zipOf("libbambu_networking.so" to elf(machine = 0xB7))) // arm64: not what qemu-x86_64 runs
        refused(zipOf("libbambu_networking.so" to "not an elf at all, just text".toByteArray()))
        // A version we tested must be exactly the build we tested.
        assertThrows(PluginPackageException::class.java) {
            PluginPackage.extract(
                zipOf("libbambu_networking.so" to elf(0x3E)),
                out,
                PluginPackage.Offer("02.03.00.62", "https://x.bblmw.com/a.zip"),
            )
        }
        assertFalse("nothing is left behind after a refusal", out.exists())
    }

    @Test
    fun elfHeaderCheck() {
        assertTrue(PluginPackage.isX8664SharedObject(elf(0x3E)))
        assertFalse(PluginPackage.isX8664SharedObject(elf(0xB7)))
        assertFalse(PluginPackage.isX8664SharedObject(ByteArray(10)))
    }

    /** A minimal 64-bit little-endian ELF header of type ET_DYN for [machine]. */
    private fun elf(machine: Int): ByteArray = ByteArray(64).also { b ->
        b[0] = 0x7F; b[1] = 'E'.code.toByte(); b[2] = 'L'.code.toByte(); b[3] = 'F'.code.toByte()
        b[4] = 2 // ELFCLASS64
        b[5] = 1 // little endian
        b[6] = 1 // EV_CURRENT
        b[16] = 3 // ET_DYN
        b[18] = (machine and 0xFF).toByte()
        b[19] = (machine shr 8).toByte()
    }

    private fun zipOf(vararg entries: Pair<String, ByteArray>): File {
        val file = File.createTempFile("plugin", ".zip", dir)
        ZipOutputStream(file.outputStream()).use { zip ->
            entries.forEach { (name, bytes) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return file
    }
}
