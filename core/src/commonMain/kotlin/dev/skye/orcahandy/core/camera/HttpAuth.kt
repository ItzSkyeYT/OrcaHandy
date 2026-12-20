package dev.skye.orcahandy.core.camera

import dev.skye.orcahandy.core.hex
import dev.skye.orcahandy.core.hexString
import dev.skye.orcahandy.core.lan.camera.AuthChallenge
import dev.skye.orcahandy.core.lan.camera.DigestAuth
import dev.skye.orcahandy.core.secureRandomBytes
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

/**
 * HTTP sign-in: remembers the camera's challenge and signs requests with it.
 * Digest (MD5 or SHA-256, with or without qop) and Basic. Thread-safe.
 */
internal class HttpAuth(private val username: String, private val password: String) {
    private var challenge: AuthChallenge? = null
    private var nonceCount = 0
    private var cnonce = ""
    private val lock = SynchronizedObject()

    fun adopt(headerValues: List<String>): Boolean = synchronized(lock) { adoptLocked(headerValues) }

    fun authorization(method: String, uri: String): String? = synchronized(lock) { authorizationLocked(method, uri) }

    private fun adoptLocked(headerValues: List<String>): Boolean {
        val challenges = headerValues.mapNotNull { AuthChallenge.parse(it) }
        val digest = challenges.firstOrNull {
            it.scheme.equals("Digest", ignoreCase = true) && it.realm != null && it.nonce != null &&
                (it.parameters["algorithm"] ?: "MD5").uppercase().removeSuffix("-SESS") in setOf("MD5", "SHA-256") &&
                (it.parameters["qop"]?.split(',')?.any { q -> q.trim().equals("auth", ignoreCase = true) } ?: true)
        }
        val chosen = digest ?: challenges.firstOrNull { it.scheme.equals("Basic", ignoreCase = true) } ?: return false
        challenge = chosen
        nonceCount = 0
        cnonce = secureRandomBytes(8).hexString()
        return true
    }

    private fun authorizationLocked(method: String, uri: String): String? {
        val c = challenge ?: return null
        if (c.scheme.equals("Basic", ignoreCase = true)) return DigestAuth.basic(username, password)
        val algorithm = c.parameters["algorithm"]
        val qop = if (c.parameters["qop"] != null) "auth" else null
        val nc = if (qop != null) (++nonceCount).hex(8) else null
        val sess = algorithm?.endsWith("-sess", ignoreCase = true) == true
        val needsCnonce = qop != null || sess
        val realm = c.realm.orEmpty()
        val nonce = c.nonce.orEmpty()
        val response = DigestAuth.response(
            algorithm = algorithm ?: "MD5",
            username = username,
            realm = realm,
            password = password,
            nonce = nonce,
            method = method,
            uri = uri,
            qop = qop,
            nonceCount = nc,
            cnonce = if (needsCnonce) cnonce else null,
        )
        fun quote(value: String) = value.replace("\\", "\\\\").replace("\"", "\\\"")
        return buildString {
            append("Digest username=\"").append(quote(username))
            append("\", realm=\"").append(quote(realm))
            append("\", nonce=\"").append(quote(nonce))
            append("\", uri=\"").append(quote(uri))
            append("\", response=\"").append(response).append('"')
            if (algorithm != null) append(", algorithm=").append(algorithm)
            c.parameters["opaque"]?.let { append(", opaque=\"").append(quote(it)).append('"') }
            if (qop != null) append(", qop=").append(qop).append(", nc=").append(nc)
            if (needsCnonce) append(", cnonce=\"").append(cnonce).append('"')
        }
    }

    override fun toString(): String = "HttpAuth(username=$username, password=<redacted>)"
}
