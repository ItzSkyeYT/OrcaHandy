package dev.skye.orcahandy.core.log

/**
 * The one place that takes secrets out of what OrcaHandy logs and puts in a report: everything is logged, never a
 * secret. Every line [OrcaLog] writes goes through [text], every line the log keeper
 * saves on the phone goes through it again (lines of Android's own and of libraries too), and so does a report.
 *
 * Out: access codes and passwords, tokens and cookies, the signatures of signed addresses, the password inside an
 * address (`rtsps://bblp:…@…`), and email addresses (the Bambu account's above all). Kept: printer names, models,
 * firmware, file names, addresses on the home network, error codes; serials only by their last four characters,
 * through [serial] where new lines name a printer, and inside the ids and topics that carry one whole.
 */
object Redact {
    /** What a secret value becomes. */
    const val HIDDEN = "[hidden]"

    /** What an email address becomes. */
    const val EMAIL = "[email]"

    /** What a bare token (a JWT) becomes. */
    const val TOKEN = "[token]"

    /**
     * Names whose value is secret, compared without case, '-', '_' and '.': `access_code`, `accessCode` and
     * `Access-Code` are one. Exact names only: "code" (Bambu's error codes) and "key" (settings keys) stay readable.
     */
    private val SECRET_NAMES = setOf(
        "accesscode", "password", "passwd", "pwd", "pass", "passphrase", "secret", "clientsecret",
        "token", "accesstoken", "refreshtoken", "idtoken", "authtoken", "apitoken", "usertoken", "sessiontoken",
        "securitytoken", "csrftoken", "xsrftoken", "bearertoken", "xbbltoken", "xamzsecuritytoken", "xosssecuritytoken",
        "cookie", "setcookie", "cookies", "authorization", "proxyauthorization", "auth",
        "signature", "sig", "sign", "xamzsignature", "xosssignature", "xamzcredential", "xosscredential",
        "credential", "credentials", "ossaccesskeyid", "accesskeyid", "awsaccesskeyid", "policy", "keypairid",
        "session", "sessionid", "sessid", "phpsessid", "sid", "ticket",
        "apikey", "xapikey", "privatekey", "tfakey", "tfacode", "verificationcode", "verifycode", "authcode", "otp",
    )

    private fun secretName(name: String): Boolean =
        name.filter { it != '-' && it != '_' && it != '.' }.lowercase() in SECRET_NAMES

    /** `"name": "value"`, `'name': value`, `"name"=value`: a quoted name, then its value (quoted or not). */
    private val QUOTED = Regex("""(["'])([A-Za-z][\w.-]{0,40})\1(\s*[:=]\s*)("(?:[^"\\]|\\.)*"|'[^']*'|[^\s,;&)\]}]+)""")

    /** `name=value`, as in addresses, cookies and Kotlin's toString. A ':' after a bare word is ordinary text. */
    private val ASSIGNED = Regex("""(?<![\w.-])([A-Za-z][\w.-]{0,40})=("(?:[^"\\]|\\.)*"|[^\s&,;)\]}"']+)""")

    /**
     * HTTP headers whose whole value is secret, to the end of the line: the usual ones, and any `X-…` header whose name
     * is a secret name ([SECRET_NAMES]: `X-Amz-Security-Token`, `X-Oss-Credential`...).
     */
    private val HEADER = Regex("""(?im)\b(authorization|proxy-authorization|cookie|set-cookie|x-[A-Za-z0-9-]{2,40})(\s*:\s*)(\S.*)$""")

    /** A bearer token in free text ("Basic" is in filament names: an Authorization header is caught by [HEADER]). */
    private val BEARER = Regex("""(?i)\b(bearer)(\s+)[A-Za-z0-9._~+/=-]{8,}""")

    /** A JSON web token: three base64url parts, the first starting `{"`. */
    private val JWT = Regex("""\beyJ[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{4,}""")

    /** The password inside an address: `scheme://user:password@host`, and `turn:user:password@host` (no slashes). */
    private val USER_INFO = Regex("""\b([A-Za-z][A-Za-z0-9+.-]{1,15}:(?://)?[^/\s:@]*):([^@\s/]+)@""")

    private val EMAIL_ADDRESS = Regex("""[A-Za-z0-9._%+-]+@[A-Za-z0-9-]+(?:\.[A-Za-z0-9-]+)*\.[A-Za-z]{2,}\b""")

    /**
     * A printer's whole serial where the app's own ids and topics carry it: an account printer's id
     * (`bambu-cloud:<serial>`) and the MQTT topics (`device/<serial>/report`). Its last four characters stay.
     */
    private val SERIAL_IN_ID = Regex("""\b(bambu-cloud:|device/)([A-Za-z0-9]{5,})([A-Za-z0-9]{4})\b""")

    /** Pieces of a secret's name, or of its shape: a line with none of them is returned as it is, at no cost. */
    private val HINTS = listOf(
        "code", "pass", "pwd", "secret", "token", "cookie", "auth", "sig", "sess", "sid", "ticket", "key",
        "credential", "policy", "bearer", "otp", "eyj",
    )

    /** [text] without the secrets in it (see the class). Safe on any text, and on text already redacted. */
    fun text(text: String): String {
        if (text.isEmpty()) return text
        val hasAt = text.indexOf('@') >= 0
        val lower = text.lowercase()
        val hasSerial = "bambu-cloud:" in lower || "device/" in lower
        if (!hasAt && !hasSerial && HINTS.none { it in lower }) return text
        var out = text
        if (hasSerial) out = SERIAL_IN_ID.replace(out) { "${it.groupValues[1]}…${it.groupValues[3]}" }
        if (hasAt) out = USER_INFO.replace(out) { "${it.groupValues[1]}:$HIDDEN@" }
        out = HEADER.replace(out) {
            val name = it.groupValues[1]
            val secret = !name.startsWith("x-", ignoreCase = true) || secretName(name) || secretName(name.drop(2))
            if (!secret || it.groupValues[3] == HIDDEN) it.value else "$name${it.groupValues[2]}$HIDDEN"
        }
        out = BEARER.replace(out) { "${it.groupValues[1]}${it.groupValues[2]}$HIDDEN" }
        out = JWT.replace(out, TOKEN)
        out = QUOTED.replace(out) { m ->
            if (!secretName(m.groupValues[2])) return@replace m.value
            val value = m.groupValues[4]
            val quote = value.firstOrNull()?.takeIf { it == '"' || it == '\'' }
            val hidden = if (quote != null) "$quote$HIDDEN$quote" else HIDDEN
            "${m.groupValues[1]}${m.groupValues[2]}${m.groupValues[1]}${m.groupValues[3]}$hidden"
        }
        out = ASSIGNED.replace(out) { m ->
            if (!secretName(m.groupValues[1]) || m.groupValues[2] == HIDDEN) m.value else "${m.groupValues[1]}=$HIDDEN"
        }
        if (hasAt) out = EMAIL_ADDRESS.replace(out, EMAIL)
        return out
    }

    /** An address without its secrets ([text]) and without its fragment; null and blank stay as they are. */
    fun url(url: String?): String {
        if (url.isNullOrBlank()) return url.orEmpty()
        return text(url.substringBefore('#'))
    }

    /** An address as its host and path only: no query, no fragment, no password. For lines that name a call. */
    fun path(url: String?): String {
        if (url.isNullOrBlank()) return url.orEmpty()
        return text(url.substringBefore('#').substringBefore('?'))
    }

    /** A printer's serial as its last four characters ("…A1B2"), enough to tell printers apart. */
    fun serial(serial: String?): String {
        val s = serial?.trim().orEmpty()
        return when {
            s.isEmpty() -> "none"
            s.length <= 4 -> "…$s"
            else -> "…" + s.takeLast(4)
        }
    }

    /** Whether a secret is there, never what it is: "set" or "none". */
    fun presence(secret: String?): String = if (secret.isNullOrEmpty()) "none" else "set"
}
