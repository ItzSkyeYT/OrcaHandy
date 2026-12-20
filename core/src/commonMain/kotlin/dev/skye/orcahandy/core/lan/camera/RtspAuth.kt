@file:OptIn(kotlin.io.encoding.ExperimentalEncodingApi::class)

package dev.skye.orcahandy.core.lan.camera

import dev.skye.orcahandy.core.Digests
import dev.skye.orcahandy.core.hex
import dev.skye.orcahandy.core.hexString
import dev.skye.orcahandy.core.secureRandomBytes
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlin.io.encoding.Base64

/** One `WWW-Authenticate` challenge: the scheme and its parameters (keys lower-cased, values unquoted). */
class AuthChallenge(val scheme: String, val parameters: Map<String, String>) {
    val realm: String? get() = parameters["realm"]
    val nonce: String? get() = parameters["nonce"]

    /** Never prints the nonce or opaque value. */
    override fun toString(): String = "AuthChallenge($scheme, realm=$realm)"

    companion object {
        /**
         * Parses one header value such as `Digest realm="LIVE555 Streaming Media", nonce="abc"`.
         * Returns null when it is not a challenge.
         */
        fun parse(header: String): AuthChallenge? {
            val text = header.trim()
            val scheme = text.substringBefore(' ').trim()
            if (scheme.isEmpty() || !scheme.all { it.isLetterOrDigit() || it == '-' || it == '_' }) return null
            val parameters = HashMap<String, String>()
            var at = scheme.length
            while (at < text.length) {
                while (at < text.length && (text[at] == ' ' || text[at] == ',' || text[at] == '\t')) at++
                val keyStart = at
                while (at < text.length && text[at] != '=' && text[at] != ',' && text[at] != ' ') at++
                val key = text.substring(keyStart, at).lowercase()
                while (at < text.length && text[at] == ' ') at++
                if (at >= text.length || text[at] != '=') {
                    // A bare token (token68 or junk): skip it.
                    continue
                }
                at++ // '='
                while (at < text.length && text[at] == ' ') at++
                val value = StringBuilder()
                if (at < text.length && text[at] == '"') {
                    at++
                    while (at < text.length && text[at] != '"') {
                        if (text[at] == '\\' && at + 1 < text.length) at++
                        value.append(text[at])
                        at++
                    }
                    at++ // closing quote
                } else {
                    while (at < text.length && text[at] != ',') value.append(text[at++])
                }
                if (key.isNotEmpty()) parameters[key] = value.toString().trim()
            }
            return AuthChallenge(scheme, parameters)
        }
    }
}

/**
 * HTTP Digest (RFC 2617 and RFC 7616, including the RFC 2069 form without
 * `qop` that live555 uses) and Basic authentication for RTSP requests.
 */
object DigestAuth {
    /** The `response` value. [algorithm] is MD5, MD5-sess, SHA-256 or SHA-256-sess; [qop] null means RFC 2069. */
    fun response(
        algorithm: String,
        username: String,
        realm: String,
        password: String,
        nonce: String,
        method: String,
        uri: String,
        qop: String? = null,
        nonceCount: String? = null,
        cnonce: String? = null,
    ): String {
        val hash = hashFor(algorithm) ?: throw IllegalArgumentException("unsupported digest algorithm")
        var ha1 = hash("$username:$realm:$password")
        if (algorithm.endsWith("-sess", ignoreCase = true)) {
            requireNotNull(cnonce) { "-sess needs a cnonce" }
            ha1 = hash("$ha1:$nonce:$cnonce")
        }
        val ha2 = hash("$method:$uri")
        return if (qop == null) {
            hash("$ha1:$nonce:$ha2")
        } else {
            requireNotNull(nonceCount) { "qop needs a nonce count" }
            requireNotNull(cnonce) { "qop needs a cnonce" }
            hash("$ha1:$nonce:$nonceCount:$cnonce:$qop:$ha2")
        }
    }

    /** A hex digest function for a Digest algorithm name, or null when unsupported. */
    internal fun hashFor(algorithm: String): ((String) -> String)? {
        val name = when (algorithm.uppercase().removeSuffix("-SESS")) {
            "MD5" -> "MD5"
            "SHA-256" -> "SHA-256"
            else -> return null
        }
        return { text ->
            val bytes = text.encodeToByteArray()
            (if (name == "MD5") Digests.md5(bytes) else Digests.sha256(bytes)).hexString()
        }
    }

    fun basic(username: String, password: String): String =
        "Basic " + Base64.Default.encode("$username:$password".encodeToByteArray())
}

/**
 * Remembers the server's challenge and signs each request with it. Holds the
 * password; [toString] does not print it. Thread-safe.
 */
internal class RtspAuthenticator(private val username: String, private val password: String) {
    private var challenge: AuthChallenge? = null
    private var nonceCount = 0
    private var cnonce = ""
    private val lock = SynchronizedObject()

    /** True once a challenge has been adopted, so requests carry credentials. */
    val hasChallenge: Boolean get() = synchronized(lock) { challenge != null }

    /** True when the adopted challenge said the old nonce had merely expired (`stale=true`). */
    val isStale: Boolean get() = synchronized(lock) { challenge?.parameters?.get("stale").equals("true", ignoreCase = true) }

    /**
     * Adopts the best challenge among `WWW-Authenticate` header values:
     * Digest with SHA-256, then Digest with MD5, then Basic. Returns false when
     * none can be answered.
     */
    fun adopt(headerValues: List<String>): Boolean = synchronized(lock) { adoptLocked(headerValues) }

    /** The `Authorization` header value for [method] on [uri], or null before any challenge. */
    fun authorization(method: String, uri: String): String? = synchronized(lock) { authorizationLocked(method, uri) }

    private fun adoptLocked(headerValues: List<String>): Boolean {
        val challenges = headerValues.mapNotNull { AuthChallenge.parse(it) }
        val digests = challenges.filter {
            it.scheme.equals("Digest", ignoreCase = true) && it.realm != null && it.nonce != null &&
                DigestAuth.hashFor(it.parameters["algorithm"] ?: "MD5") != null && qopFor(it) != QOP_UNSUPPORTED
        }
        val chosen = digests.firstOrNull { (it.parameters["algorithm"] ?: "MD5").uppercase().startsWith("SHA-256") }
            ?: digests.firstOrNull()
            ?: challenges.firstOrNull { it.scheme.equals("Basic", ignoreCase = true) }
            ?: return false
        challenge = chosen
        nonceCount = 0
        cnonce = secureRandomBytes(8).hexString()
        return true
    }

    private fun authorizationLocked(method: String, uri: String): String? {
        val c = challenge ?: return null
        if (c.scheme.equals("Basic", ignoreCase = true)) return DigestAuth.basic(username, password)
        val algorithm = c.parameters["algorithm"]
        val qop = qopFor(c)
        val realm = c.realm.orEmpty()
        val nonce = c.nonce.orEmpty()
        val nc = if (qop != null) (++nonceCount).hex(8) else null
        val needsCnonce = qop != null || algorithm?.endsWith("-sess", ignoreCase = true) == true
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

    override fun toString(): String = "RtspAuthenticator(username=$username, password=<redacted>)"

    private fun qopFor(c: AuthChallenge): String? {
        val offered = c.parameters["qop"] ?: return null
        val options = offered.split(',').map { it.trim().lowercase() }
        return if ("auth" in options) "auth" else QOP_UNSUPPORTED
    }

    private fun quote(value: String): String = value.replace("\\", "\\\\").replace("\"", "\\\"")

    private companion object {
        const val QOP_UNSUPPORTED = "unsupported"
    }
}
