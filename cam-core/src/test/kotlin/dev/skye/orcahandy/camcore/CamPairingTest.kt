package dev.skye.orcahandy.camcore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CamPairingTest {
    private val pairing = Pairing(
        name = "Printer cam & co",
        hosts = listOf("192.0.2.7", "2001:db8::7", "cam-phone.example.test"),
        rtspPort = 8554,
        httpPort = 4444,
        password = CamPairing.newPassword(),
    )

    @Test
    fun aLinkReadsBackTheSame() {
        val link = CamPairing.link(pairing)
        assertTrue(link.startsWith("orcahandy-cam://pair?v=2&"))
        assertEquals(pairing, CamPairing.parse(link))
        // Spaces around a pasted link are fine.
        assertEquals(pairing, CamPairing.parse("  $link\n"))
    }

    @Test
    fun passwordsAreLongTypeableAndDifferent() {
        val passwords = List(50) { CamPairing.newPassword() }
        assertEquals(50, passwords.toSet().size)
        passwords.forEach { password ->
            assertEquals(20, password.length)
            assertTrue(password.none { it in "0O1lI" })
            assertTrue(password.all { it.isLetterOrDigit() })
        }
    }

    @Test
    fun anythingElseIsRefused() {
        val good = CamPairing.link(pairing)
        val bad = listOf(
            "",
            "https://example.test/pair?v=1",
            good.replace("v=2", "v=3"),
            good + "&relay=http%3A%2F%2Fplain.example.test",
            good + "&relay=wss%3A%2F%2Fa%20b.example.test",
            good + "&turn=stun%3Aexample.test",
            good + "&remote=maybe",
            good + "&id=has%20space",
            good.replace("rtsp=8554", "rtsp=70000"),
            good.replace("http=4444", "http=abc"),
            good + "&extra=1",
            good + "&name=second",
            good.replace(Regex("pw=[^&]*"), "pw=short"),
            good.replace(Regex("host=[^&]*"), "host=evil%2Fpath"),
            good.replace(Regex("host=[^&]*"), "host=user%40192.0.2.7"),
            good.replace(Regex("host=[^&]*"), "host=192.0.2.300"),
            good.replace(Regex("name=[^&]*"), "name=line%0Abreak"),
            good.replace(Regex("pw=[^&]*"), "pw=%ZZ"),
        )
        bad.forEach { assertNull("should refuse: $it", CamPairing.parse(it)) }
    }

    @Test
    fun thePasswordNeverShowsInToString() {
        assertFalse(pairing.toString().contains(pairing.password))
    }

    /** Everything remote viewing needs, in one QR code. */
    private val full = pairing.copy(
        id = "cam-7f3a",
        relays = listOf("wss://relay.example.test", "wss://nos.example.test/path"),
        turnUrl = "turn:turn.example.test:3478",
        turnUser = "cam user",
        turnPassword = "turn-secret-123",
        remote = true,
        hosts = listOf("192.0.2.7", "100.64.0.9", "fd7a:115c:a1e0::9", "2001:db8::7", "cam-phone.example.test"),
    )

    @Test
    fun aFullLinkReadsBackTheSame() {
        val link = CamPairing.link(full)
        assertEquals(full, CamPairing.parse(link))
        assertFalse(full.toString().contains("turn-secret-123"))
        // Small enough for an easy scan with every address and the five default relays.
        val typical = full.copy(
            hosts = listOf("192.168.0.123", "100.101.102.103", "fd7a:115c:a1e0::1234:5678", "2001:db8:1f2:3b40:1234:5678:9abc:def0"),
            relays = listOf("wss://relay.damus.io", "wss://nos.lol", "wss://relay.primal.net", "wss://nostr.mom", "wss://offchain.pub"),
            turnUrl = "", turnUser = "", turnPassword = "",
        )
        val typicalLink = CamPairing.link(typical)
        assertTrue("${typicalLink.length} characters", typicalLink.length < 420)
        assertEquals(typical, CamPairing.parse(typicalLink))
        assertEquals(pairing.copy(remote = false), CamPairing.parse(CamPairing.link(pairing.copy(remote = false))))
    }

    @Test
    fun aVersionOneLinkStillReads() {
        val v1 = "orcahandy-cam://pair?v=1&name=Old%20cam&host=192.0.2.7&rtsp=8554&http=4444&pw=ABCDEFGHJKMNPQRSTUVW"
        val read = CamPairing.parse(v1)!!
        assertEquals(listOf("192.0.2.7"), read.hosts)
        assertEquals("Old cam", read.name)
        assertTrue(read.remote)
        assertTrue(read.relays.isEmpty())
        // v1 knew none of the new fields.
        assertNull(CamPairing.parse("$v1&relay=wss%3A%2F%2Frelay.example.test"))
    }
}
