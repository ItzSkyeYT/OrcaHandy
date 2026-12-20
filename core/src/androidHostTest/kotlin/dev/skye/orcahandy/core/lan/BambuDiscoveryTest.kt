package dev.skye.orcahandy.core.lan

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BambuDiscoveryTest {
    private val notify = "NOTIFY * HTTP/1.1\r\n" +
        "HOST: 239.255.255.250:1900\r\n" +
        "Server: UPnP/1.0\r\n" +
        "Location: 192.0.2.40\r\n" +
        "NT: urn:bambulab-com:device:3dprinter:1\r\n" +
        "USN: 01p00a000000001\r\n" +
        "Cache-Control: max-age=1800\r\n" +
        "DevModel.bambu.com: N7\r\n" +
        "DevName.bambu.com: Workshop P2S\r\n" +
        "DevSignal.bambu.com: -44\r\n" +
        "DevConnect.bambu.com: cloud\r\n" +
        "DevBind.bambu.com: occupied\r\n\r\n"

    @Test
    fun aBambuAnnouncementIsRead() {
        assertEquals(FoundPrinter("01P00A000000001", "192.0.2.40", "Workshop P2S", "N7", "cloud"), BambuDiscovery.parse(notify))
    }

    @Test
    fun anythingElseIsLeftAlone() {
        assertNull(BambuDiscovery.parse("M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\n\r\n"))
        assertNull(BambuDiscovery.parse(notify.replace("bambulab-com", "example-com")))
        assertNull(BambuDiscovery.parse(notify.replace("USN: 01p00a000000001", "USN: ../../etc")))
        // A bad Location falls back to who sent it; with neither, nothing.
        assertEquals("192.0.2.41", BambuDiscovery.parse(notify.replace("Location: 192.0.2.40", "Location: evil.example.test"), "192.0.2.41")?.host)
        assertNull(BambuDiscovery.parse(notify.replace("Location: 192.0.2.40", "Location: 999.1.1.1")))
    }

    @Test
    fun anAnnouncementOnTheNetworkIsHeard() {
        val heard = LinkedBlockingQueue<FoundPrinter>()
        // A free port of its own: 2021 itself may be taken (OrcaSlicer, another test run).
        val port = DatagramSocket().use { it.localPort }
        BambuDiscovery.listen(listOf(port)) { heard.put(it) }.use {
            Thread.sleep(300)
            DatagramSocket().use { socket ->
                val bytes = notify.toByteArray()
                repeat(3) {
                    socket.send(DatagramPacket(bytes, bytes.size, InetAddress.getLoopbackAddress(), port))
                    Thread.sleep(100)
                }
            }
            assertEquals("01P00A000000001", heard.poll(5, TimeUnit.SECONDS)?.serial)
        }
    }
}
