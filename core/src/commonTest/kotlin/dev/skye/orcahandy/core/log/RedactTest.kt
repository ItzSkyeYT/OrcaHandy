package dev.skye.orcahandy.core.log

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What must never reach OrcaHandy's log or a report, and what must stay readable there. */
class RedactTest {
    private fun out(text: String) = Redact.text(text)

    private fun assertGone(secret: String, text: String) {
        val redacted = out(text)
        assertFalse(secret in redacted, "\"$secret\" is still in: $redacted")
    }

    @Test
    fun accessCodesAndPasswordsGo() {
        assertGone("12345678", """{"access_code":"12345678","host":"192.0.2.10"}""")
        assertGone("12345678", "LanPrinterConfig(id=abc, name=Workshop P2S, host=192.0.2.10, serial=01P09C470100042, accessCode=12345678)")
        assertGone("hunter2", """{"account":"x","password":"hunter2"}""")
        assertGone("hunter2", "turn relay user=me&password=hunter2&x=1")
        assertGone("s3cret", "'passwd': 's3cret'")
        assertEquals("""{"access_code":"[hidden]","host":"192.0.2.10"}""", out("""{"access_code":"12345678","host":"192.0.2.10"}"""))
    }

    @Test
    fun tokensCookiesAndHeadersGo() {
        assertGone("abcDEF123456", """{"token":"abcDEF123456","expires_in":7776000}""")
        assertGone("abcDEF123456", """{"accessToken":"abcDEF123456"}""")
        assertGone("r3fr3shT0ken", """{"refresh_token":"r3fr3shT0ken"}""")
        assertGone("abcdefghijklmnop", "Authorization: Bearer abcdefghijklmnop")
        assertGone("abcdefghijklmnop", "sent with bearer abcdefghijklmnop to the API")
        assertGone("session=xyz", "Cookie: token=abc; session=xyz")
        assertGone("xyz", "Set-Cookie: mw_session=xyz; Path=/; HttpOnly")
        val jwt = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjM0NTY3ODkwIn0.dozjgNryP4J3jVmNHl0w5N_XgL0n3I9PlFUP0THsR8U"
        assertGone(jwt, "ticket came: $jwt")
    }

    @Test
    fun signedAddressesKeepTheirPathOnly() {
        val signed = "https://bucket.oss-cn.aliyuncs.com/models/a.3mf?Expires=1734400000&OSSAccessKeyId=LTAIabc&Signature=zz%2Byy%3D&security-token=CAIS99"
        val redacted = out(signed)
        assertFalse("LTAIabc" in redacted, redacted)
        assertFalse("zz%2Byy%3D" in redacted, redacted)
        assertFalse("CAIS99" in redacted, redacted)
        assertTrue("https://bucket.oss-cn.aliyuncs.com/models/a.3mf" in redacted, redacted)
        assertEquals("https://bucket.oss-cn.aliyuncs.com/models/a.3mf", Redact.path(signed))
        val amazon = "https://s3.amazonaws.com/x/y.png?X-Amz-Credential=AKIA%2F&X-Amz-Signature=abcdef0123&X-Amz-Expires=300"
        assertGone("AKIA", amazon)
        assertGone("abcdef0123", amazon)
        assertTrue("X-Amz-Expires=300" in out(amazon))
    }

    @Test
    fun thePasswordInsideAnAddressGoes() {
        assertEquals(
            "rtsps://bblp:[hidden]@192.0.2.10:322/streaming/live/1",
            out("rtsps://bblp:12345678@192.0.2.10:322/streaming/live/1"),
        )
        assertGone("pw", "http://admin:pw@10.0.0.5/snapshot.jpg")
    }

    @Test
    fun emailAddressesGo() {
        assertEquals("signed in as [email]", out("signed in as someone.else+bambu@example.net"))
        assertGone("someone@example.org", """{"account":"someone@example.org"}""")
    }

    @Test
    fun wholeSerialsInIdsAndTopicsGo() {
        assertEquals("printer bambu-cloud:…6789 connected", out("printer bambu-cloud:01P00A123456789 connected"))
        assertEquals("subscribed to device/…6789/report", out("subscribed to device/01P00A123456789/report"))
        assertEquals("…6789", Redact.serial("01P00A123456789"))
        assertEquals("none", Redact.serial(null))
    }

    @Test
    fun whatHelpsStaysReadable() {
        val lines = listOf(
            "storage print: plugin answered -3010: Bambu Cloud refused the print (code -3010)",
            "camera_start: refused code=-1 reason=\"busy\"",
            "local session: opening",
            "LAN start: Workshop P2S …6789, file \"/cache/cube.3mf\", QoS 1, sending exactly: {\"print\":{\"command\":\"project_file\",\"use_ams\":true," +
                "\"ams_mapping\":[0,-1,4],\"ams_mapping2\":[{\"ams_id\":0,\"slot_id\":0}]}}",
            "HMS 0700_2000_0002_0001 (SERIOUS, AMS): AMS A slot 1 filament has run out",
            "changed: layer_height=0.28, sparse_infill_density=40%",
            "filament 1: \"Bambu PLA Basic @BBL P2S\" #FFFFFF, slot A1 PLA Basic Gradient",
            "GET makerworld.com/api/v1/design-service/design/12345?designId=12345: 200 in 312 ms",
            "MQTT connecting to 192.0.2.10:8883 (after 0 failure(s))",
            "access code set, certificate pin none",
        )
        lines.forEach { assertEquals(it, out(it)) }
    }

    @Test
    fun redactingTwiceChangesNothingMore() {
        val text = """{"token":"abc"} rtsps://bblp:1234@h/x someone@example.com bambu-cloud:01P00A123456789 Cookie: a=b"""
        assertEquals(out(text), out(out(text)))
    }

    @Test
    fun presenceNeverSaysTheValue() {
        assertEquals("set", Redact.presence("12345678"))
        assertEquals("none", Redact.presence(""))
        assertEquals("none", Redact.presence(null))
    }

    @Test
    fun secretHeadersByNameAndRelayPasswords() {
        // X- headers named like secrets, and TURN's user:password with no slashes.
        assertEquals("X-Amz-Security-Token: ${Redact.HIDDEN}", Redact.text("X-Amz-Security-Token: FQoGZXIvYXdzEBYaDHk3"))
        assertEquals("X-Auth-Token: ${Redact.HIDDEN}", Redact.text("X-Auth-Token: abcdef123456"))
        assertEquals("x-oss-credential: ${Redact.HIDDEN}", Redact.text("x-oss-credential: LTAI5t/20261217/cn"))
        // Ordinary X- headers and words stay readable.
        assertEquals("X-BBL-Client-Name: OrcaHandy", Redact.text("X-BBL-Client-Name: OrcaHandy"))
        assertEquals("[cam] session #2: still no picture", Redact.text("[cam] session #2: still no picture"))
        assertEquals("turn:user:${Redact.HIDDEN}@relay.example:3478", Redact.text("turn:user:hunter2secret@relay.example:3478"))
        assertEquals("rtsp://user:${Redact.HIDDEN}@192.168.1.60:8554/live", Redact.text("rtsp://user:pw1234@192.168.1.60:8554/live"))
        // A relay address as logged: host and path only.
        assertEquals("turn:relay.example:3478", Redact.path("turn:relay.example:3478?transport=tcp&credential=abc"))
    }
}
