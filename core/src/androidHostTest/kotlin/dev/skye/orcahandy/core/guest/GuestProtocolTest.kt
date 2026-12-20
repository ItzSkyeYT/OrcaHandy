package dev.skye.orcahandy.core.guest

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.Inet6Address
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class GuestProtocolTest {
    @Test
    fun mediaFramesAreToldApartFromMessages() {
        val out = ByteArrayOutputStream()
        PluginHostFrames.write(out, """{"event":"camera_started"}""".toByteArray())
        // As plugin-host writes them: bit 31 set, kind 1, flags 1, pts 33333 us, then the sample.
        val sample = byteArrayOf(0, 0, 0, 1, 0x65, 0x11)
        val length = (10 + sample.size) or Int.MIN_VALUE
        out.write(byteArrayOf((length ushr 24).toByte(), (length ushr 16).toByte(), (length ushr 8).toByte(), length.toByte()))
        out.write(byteArrayOf(1, 1, 0, 0, 0, 0, 0, 0, 0x82.toByte(), 0x35))
        out.write(sample)
        val input = ByteArrayInputStream(out.toByteArray())

        val message = PluginHostFrames.readAny(input) as PluginHostFrames.Frame.Message
        assertEquals("""{"event":"camera_started"}""", String(message.json))
        val media = PluginHostFrames.readAny(input) as PluginHostFrames.Frame.Media
        assertEquals(1, media.kind)
        assertEquals(true, media.isKeyFrame)
        assertEquals(33_333L, media.presentationTimeUs)
        assertArrayEquals(sample, media.data)
        assertNull(PluginHostFrames.readAny(input))
    }

    @Test
    fun framesRoundTrip() {
        val out = ByteArrayOutputStream()
        PluginHostFrames.write(out, """{"op":"hello"}""".toByteArray())
        PluginHostFrames.write(out, ByteArray(0))
        val bytes = out.toByteArray()
        assertArrayEquals(byteArrayOf(0, 0, 0, 14), bytes.copyOfRange(0, 4))

        val input = ByteArrayInputStream(bytes)
        assertEquals("""{"op":"hello"}""", String(PluginHostFrames.read(input)!!))
        assertEquals(0, PluginHostFrames.read(input)!!.size)
        assertNull("clean end of stream", PluginHostFrames.read(input))
    }

    @Test
    fun truncatedAndOversizedFramesAreErrors() {
        assertThrows(IOException::class.java) {
            PluginHostFrames.read(ByteArrayInputStream(byteArrayOf(0, 0)))
        }
        assertThrows(IOException::class.java) {
            PluginHostFrames.read(ByteArrayInputStream(byteArrayOf(0, 0, 0, 5, 'a'.code.toByte())))
        }
        assertThrows(IOException::class.java) {
            PluginHostFrames.read(ByteArrayInputStream(byteArrayOf(0, 0x20, 0, 0)))
        }
        assertThrows(IllegalArgumentException::class.java) {
            PluginHostFrames.write(ByteArrayOutputStream(), ByteArray(PluginHostFrames.MAX_FRAME + 1))
        }
    }

    @Test
    fun dnsAnswersAreDedupedPlainAndCapped() {
        val v4 = InetAddress.getByAddress("api.example", byteArrayOf(104, 18, 35, 41))
        val v6 = Inet6Address.getByAddress(
            "api.example",
            byteArrayOf(0x2a, 0x10, 0x50, 0xc0.toByte(), 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0xad.toByte(), 1),
            3,
        )
        // Formatted from the raw bytes, so the JVM and Android agree; the
        // scope id is dropped. plugin-host parses both forms with inet_pton.
        val answer = DnsAnswers.addresses(listOf(v4, v6, v4))
        assertEquals(listOf("104.18.35.41", "2a10:50c0:0:0:0:0:0:ad01"), answer)

        val many = (1..40).map { InetAddress.getByAddress(byteArrayOf(10, 0, 0, it.toByte())) }
        assertEquals(DnsAnswers.MAX_ADDRESSES, DnsAnswers.addresses(many).size)
    }

    @Test
    fun archiveEntriesCannotEscapeTheirFolder() {
        val root = File("/data/user/0/app/files/guest")
        assertEquals(File(root, "sysroot/usr/lib/libc.so.6"), GuestArchive.resolve(root, "sysroot/usr/lib/libc.so.6"))
        assertEquals(File(root, "plugin-host"), GuestArchive.resolve(root, "./plugin-host"))
        assertNull(GuestArchive.resolve(root, "../evil"))
        assertNull(GuestArchive.resolve(root, "sysroot/../../evil"))
        assertNull(GuestArchive.resolve(root, "/etc/passwd"))
        assertNull(GuestArchive.resolve(root, ""))
    }

    @Test
    fun archiveExtractsFilesAndRefusesEscapes() {
        val zipped = ByteArrayOutputStream().also { bytes ->
            java.util.zip.ZipOutputStream(bytes).use { zip ->
                for ((name, body) in listOf("sysroot/etc/hosts" to "127.0.0.1 localhost\n", "plugin-host" to "ELF")) {
                    zip.putNextEntry(java.util.zip.ZipEntry(name))
                    zip.write(body.toByteArray())
                    zip.closeEntry()
                }
            }
        }.toByteArray()
        val root = createTempDir()
        try {
            val count = GuestArchive.extract(ByteArrayInputStream(zipped), root, executables = setOf("plugin-host"))
            assertEquals(2, count)
            assertEquals("127.0.0.1 localhost\n", File(root, "sysroot/etc/hosts").readText())
            assertEquals(true, File(root, "plugin-host").canExecute())

            val evil = ByteArrayOutputStream().also { bytes ->
                java.util.zip.ZipOutputStream(bytes).use { zip ->
                    zip.putNextEntry(java.util.zip.ZipEntry("../escape"))
                    zip.write(1)
                    zip.closeEntry()
                }
            }.toByteArray()
            assertThrows(IOException::class.java) {
                GuestArchive.extract(ByteArrayInputStream(evil), root, executables = emptySet())
            }
        } finally {
            root.deleteRecursively()
        }
    }

    private fun createTempDir(): File =
        java.nio.file.Files.createTempDirectory("guest-archive-test").toFile()
}
