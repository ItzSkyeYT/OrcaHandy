package dev.skye.orcahandy.core.lan

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** BambuDiscoveryTest's announcements, read on every platform (BambuDiscoveryTest also listens on Android). */
class BambuAnnouncementsTest {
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
        assertEquals(FoundPrinter("01P00A000000001", "192.0.2.40", "Workshop P2S", "N7", "cloud"), BambuAnnouncements.parse(notify))
    }

    @Test
    fun anythingElseIsLeftAlone() {
        assertNull(BambuAnnouncements.parse("M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\n\r\n"))
        assertNull(BambuAnnouncements.parse(notify.replace("bambulab-com", "example-com")))
        assertNull(BambuAnnouncements.parse(notify.replace("USN: 01p00a000000001", "USN: ../../etc")))
        // A bad Location falls back to who sent it; with neither, nothing.
        assertEquals("192.0.2.41", BambuAnnouncements.parse(notify.replace("Location: 192.0.2.40", "Location: evil.example.test"), "192.0.2.41")?.host)
        assertNull(BambuAnnouncements.parse(notify.replace("Location: 192.0.2.40", "Location: 999.1.1.1")))
        assertNull(BambuAnnouncements.parse(notify.replace("DevName.bambu.com: Workshop P2S", "DevName.bambu.com: a\u0007b"))?.name)
    }
}
