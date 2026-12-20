package dev.skye.orcahandy.core.lan.camera

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RtspAuthTest {
    @Test
    fun rfc2617Section35Example() {
        assertEquals("6629fae49393a05397450978507c4ef1", DigestAuth.response(
                algorithm = "MD5",
                username = "Mufasa",
                realm = "testrealm@host.com",
                password = "Circle Of Life",
                nonce = "dcd98b7102dd2f0e8b11d0f600bfb0c093",
                method = "GET",
                uri = "/dir/index.html",
                qop = "auth",
                nonceCount = "00000001",
                cnonce = "0a4f113b",
            ))
    }

    @Test
    fun rfc7616Section391ExamplesForMd5AndSha256() {
        fun response(algorithm: String) = DigestAuth.response(
            algorithm = algorithm,
            username = "Mufasa",
            realm = "http-auth@example.org",
            password = "Circle of Life",
            nonce = "7ypf/xlj9XXwfDPEoM4URrv/xwf94BcCAzFZH4GiTo0v",
            method = "GET",
            uri = "/dir/index.html",
            qop = "auth",
            nonceCount = "00000001",
            cnonce = "f2/wE4q74E6zIJEtWaHKaf5wv/H5QzzpXusqGemxURZJ",
        )
        assertEquals("8ca523f5e9506fed4657c9700eebdbec", response("MD5"))
        assertEquals("753927fa0e85d155564e2e272a28d1802ca10daf4496794697cf8db5856cb6c1", response("SHA-256"))
    }

    @Test
    fun rfc2069FormAsLive555ChallengesIt() {
        // No qop: response = MD5(HA1:nonce:HA2). Expected value computed independently (Python hashlib).
        assertEquals("73f4bab37653ba0910db8ef6e6b903fd", DigestAuth.response(
                algorithm = "MD5",
                username = "bblp",
                realm = "LIVE555 Streaming Media",
                password = "testcode1",
                nonce = "0123456789abcdef0123456789abcdef",
                method = "DESCRIBE",
                uri = "rtsps://192.0.2.10:322/streaming/live/1",
            ))
    }

    @Test
    fun challengesParseQuotedAndBareValues() {
        val challenge = AuthChallenge.parse(
            """Digest realm="LIVE555 Streaming Media", nonce="a,b\"c", algorithm=MD5, qop="auth,auth-int", stale=TRUE""",
        )!!
        assertEquals("Digest", challenge.scheme)
        assertEquals("LIVE555 Streaming Media", challenge.realm)
        assertEquals("a,b\"c", challenge.nonce)
        assertEquals("MD5", challenge.parameters["algorithm"])
        assertEquals("auth,auth-int", challenge.parameters["qop"])
        assertEquals("TRUE", challenge.parameters["stale"])
        assertFalse(challenge.toString().contains("a,b"))
        assertNull(AuthChallenge.parse(""))
    }

    @Test
    fun live555ChallengeGetsAnRfc2069Answer() {
        val auth = RtspAuthenticator("bblp", "testcode1")
        assertNull(auth.authorization("DESCRIBE", "rtsps://192.0.2.10:322/streaming/live/1"))
        assertTrue(auth.adopt(listOf("""Digest realm="LIVE555 Streaming Media", nonce="0123456789abcdef0123456789abcdef"""")))
        assertEquals("""Digest username="bblp", realm="LIVE555 Streaming Media", nonce="0123456789abcdef0123456789abcdef", """ +
                """uri="rtsps://192.0.2.10:322/streaming/live/1", response="73f4bab37653ba0910db8ef6e6b903fd"""", auth.authorization("DESCRIBE", "rtsps://192.0.2.10:322/streaming/live/1"))
        assertFalse(auth.toString().contains("testcode1"))
    }

    @Test
    fun qopAuthAddsCountAndClientNonce() {
        val auth = RtspAuthenticator("bblp", "testcode1")
        assertTrue(auth.adopt(listOf("""Digest realm="r", nonce="n", qop="auth", opaque="o"""")))
        val first = auth.authorization("PLAY", "rtsps://192.0.2.10:322/streaming/live/1")!!
        val second = auth.authorization("PLAY", "rtsps://192.0.2.10:322/streaming/live/1")!!
        assertTrue(first.contains("qop=auth, nc=00000001"), first)
        assertTrue(second.contains("nc=00000002"), second)
        assertTrue(first.contains("opaque=\"o\""))
        val cnonce = Regex("cnonce=\"([0-9a-f]+)\"").find(first)!!.groupValues[1]
        val expected = DigestAuth.response("MD5", "bblp", "r", "testcode1", "n", "PLAY", "rtsps://192.0.2.10:322/streaming/live/1", "auth", "00000001", cnonce)
        assertTrue(first.contains("response=\"$expected\""))
    }

    @Test
    fun sha256IsPreferredAndUnusableChallengesAreSkipped() {
        val auth = RtspAuthenticator("bblp", "testcode1")
        assertTrue(auth.adopt(
                listOf(
                    """Digest realm="r", nonce="n1", algorithm=MD5""",
                    """Digest realm="r", nonce="n2", algorithm=SHA-512-256""",
                    """Digest realm="r", nonce="n3", algorithm=SHA-256""",
                ),
            ))
        val header = auth.authorization("DESCRIBE", "rtsps://h/x")!!
        assertTrue(header.contains("nonce=\"n3\"") && header.contains("algorithm=SHA-256"), header)

        assertFalse(RtspAuthenticator("u", "p").adopt(listOf("""Digest realm="r", nonce="n", qop="auth-int"""")), "auth-int only cannot be answered")
        assertFalse(RtspAuthenticator("u", "p").adopt(listOf("NTLM", "Negotiate abc")))
    }

    @Test
    fun basicIsUsedOnlyWhenNoDigestIsOffered() {
        val auth = RtspAuthenticator("bblp", "testcode1")
        assertTrue(auth.adopt(listOf("""Basic realm="r"""")))
        assertEquals("Basic YmJscDp0ZXN0Y29kZTE=", auth.authorization("DESCRIBE", "rtsps://h/x"))

        val both = RtspAuthenticator("bblp", "testcode1")
        assertTrue(both.adopt(listOf("""Basic realm="r"""", """Digest realm="r", nonce="n"""")))
        assertTrue(both.authorization("DESCRIBE", "rtsps://h/x")!!.startsWith("Digest "))
    }

    @Test
    fun staleNoncesAreRecognised() {
        val auth = RtspAuthenticator("bblp", "testcode1")
        auth.adopt(listOf("""Digest realm="r", nonce="n", stale=true"""))
        assertTrue(auth.isStale)
        auth.adopt(listOf("""Digest realm="r", nonce="m""""))
        assertFalse(auth.isStale)
    }
}
