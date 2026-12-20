package dev.skye.orcahandy.core.guest

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SignInTest {
    @Test
    fun loopbackRequestLineIsParsed() {
        val request = SignIn.parseRequestLine(
            "GET /callback?ticket=Ab12_-x&redirect_url=https%3A%2F%2Fbambulab.com%2Fen%2Fdone HTTP/1.1",
        )!!
        assertEquals("/callback", request.path)
        assertEquals("Ab12_-x", request.params["ticket"])
        assertEquals("https://bambulab.com/en/done", request.params["redirect_url"])

        assertEquals(emptyMap<String, String>(), SignIn.parseRequestLine("GET / HTTP/1.1")!!.params)
        assertNull(SignIn.parseRequestLine("POST /x HTTP/1.1"))
        assertNull(SignIn.parseRequestLine("garbage"))
    }

    @Test
    fun onlyBambuHttpsRedirectsAreFollowed() {
        assertTrue(SignIn.isAllowedRedirect("https://bambulab.com/en/sign-in/result"))
        assertTrue(SignIn.isAllowedRedirect("https://eu.bambulab.com/x"))
        assertFalse(SignIn.isAllowedRedirect("http://bambulab.com/x"))
        assertFalse(SignIn.isAllowedRedirect("https://bambulab.com.evil.example/x"))
        assertFalse(SignIn.isAllowedRedirect("https://evilbambulab.com/x"))
        assertFalse(SignIn.isAllowedRedirect("javascript:alert(1)"))
        assertFalse(SignIn.isAllowedRedirect(""))
    }

    @Test
    fun resultIsAppendedToTheRedirect() {
        assertEquals("https://bambulab.com/done?result=success", SignIn.withResult("https://bambulab.com/done", null))
        assertEquals("https://bambulab.com/done?a=1&result=fail&error=token_failed",
            SignIn.withResult("https://bambulab.com/done?a=1", "token_failed"))
    }

    @Test
    fun loopbackPortIsRewrittenInPlainAndEncodedUrls() {
        val url = "https://bambulab.com/api/x?redirect_uri=http%3A%2F%2Flocalhost%3A13618%2Fcb&b=http://127.0.0.1:13618/y"
        assertEquals(
            "https://bambulab.com/api/x?redirect_uri=http%3A%2F%2Flocalhost%3A40001%2Fcb&b=http://127.0.0.1:40001/y",
            SignIn.rewriteLoopbackPort(url, 40001),
        )
        assertEquals(url, SignIn.rewriteLoopbackPort(url, SignIn.DEFAULT_LOOPBACK_PORT))
    }

    @Test
    fun printerSerialsAreRedacted() {
        assertEquals("…0001", SignIn.redact("01P00A123450001"))
        assertEquals("…", SignIn.redact("ab"))
    }
}
