package dev.skye.orcahandy.app.ui

import java.io.File
import java.net.InetAddress
import java.net.Socket
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CamApkServerTest {
    private fun get(port: Int, path: String): Pair<String, ByteArray> =
        Socket(InetAddress.getLoopbackAddress(), port).use { socket ->
            socket.soTimeout = 5_000
            socket.getOutputStream().write("GET $path HTTP/1.1\r\nHost: phone\r\n\r\n".toByteArray())
            val all = socket.getInputStream().readBytes()
            val split = String(all, Charsets.ISO_8859_1).indexOf("\r\n\r\n")
            String(all, 0, split, Charsets.ISO_8859_1) to all.copyOfRange(split + 4, all.size)
        }

    @Test
    fun onlyTheSecretLinkGetsTheApk() {
        val apk = File.createTempFile("cam", ".apk").apply { writeBytes(ByteArray(70_000) { (it % 251).toByte() }) }
        CamApkServer(apk).use { server ->
            server.start()
            val (head, body) = get(server.port, "/${server.token}/OrcaHandy-Cam.apk")
            assertTrue(head, head.startsWith("HTTP/1.1 200"))
            assertTrue(head.contains("application/vnd.android.package-archive"))
            assertArrayEquals(apk.readBytes(), body)
            assertTrue(get(server.port, "/OrcaHandy-Cam.apk").first.startsWith("HTTP/1.1 404"))
            assertTrue(get(server.port, "/wrongtoken/OrcaHandy-Cam.apk").first.startsWith("HTTP/1.1 404"))
        }
        apk.delete()
    }
}
