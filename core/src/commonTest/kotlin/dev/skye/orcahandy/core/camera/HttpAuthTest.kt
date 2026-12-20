package dev.skye.orcahandy.core.camera

import dev.skye.orcahandy.core.lan.camera.DigestAuth
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Camera sign-in on every platform: the RFCs' own worked examples, then HttpAuth's headers. */
class HttpAuthTest {
    @Test
    fun theRfcExamples() {
        // RFC 2617, section 3.5.
        assertEquals(
            "6629fae49393a05397450978507c4ef1",
            DigestAuth.response("MD5", "Mufasa", "testrealm@host.com", "Circle Of Life", "dcd98b7102dd2f0e8b11d0f600bfb0c093",
                "GET", "/dir/index.html", "auth", "00000001", "0a4f113b"),
        )
        // RFC 7616, section 3.9.1, both algorithms.
        val nonce = "7ypf/xlj9XXwfDPEoM4URrv/xwf94BcCAzFZH4GiTo0v"
        val cnonce = "f2/wE4q74E6zIJEtWaHKaf5wv/H5QzzpXusqGemxURZJ"
        assertEquals(
            "8ca523f5e9506fed4657c9700eebdbec",
            DigestAuth.response("MD5", "Mufasa", "http-auth@example.org", "Circle of Life", nonce, "GET", "/dir/index.html", "auth", "00000001", cnonce),
        )
        assertEquals(
            "753927fa0e85d155564e2e272a28d1802ca10daf4496794697cf8db5856cb6c1",
            DigestAuth.response("SHA-256", "Mufasa", "http-auth@example.org", "Circle of Life", nonce, "GET", "/dir/index.html", "auth", "00000001", cnonce),
        )
    }

    @Test
    fun headersFromAChallenge() {
        val auth = HttpAuth("admin", "s3cret")
        assertNull(auth.authorization("GET", "/snapshot.jpg"))
        assertTrue(auth.adopt(listOf("""Digest realm="cam", nonce="abc", qop="auth", algorithm=SHA-256""", "Basic realm=\"cam\"")))
        val first = auth.authorization("GET", "/snapshot.jpg")!!
        assertTrue(first.startsWith("Digest username=\"admin\", realm=\"cam\", nonce=\"abc\", uri=\"/snapshot.jpg\", response=\""), first)
        assertTrue(", algorithm=SHA-256, qop=auth, nc=00000001, cnonce=\"" in first, first)
        assertTrue(", nc=00000002," in auth.authorization("GET", "/snapshot.jpg")!!)
        assertFalse("s3cret" in first)
        assertFalse("s3cret" in auth.toString())
        val basic = HttpAuth("admin", "s3cret")
        assertTrue(basic.adopt(listOf("Basic realm=\"cam\"")))
        assertEquals("Basic YWRtaW46czNjcmV0", basic.authorization("GET", "/"))
        assertFalse(HttpAuth("a", "b").adopt(listOf("Bearer realm=\"x\"")))
    }
}
