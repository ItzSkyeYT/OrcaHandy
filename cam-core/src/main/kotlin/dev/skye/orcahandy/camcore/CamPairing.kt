package dev.skye.orcahandy.camcore

import java.net.URLDecoder
import java.net.URLEncoder
import java.security.SecureRandom

/**
 * Everything OrcaHandy needs to watch and control a Cam, at home or from anywhere: where it is,
 * its ports, the pairing password (which also seals its remote room), and how it is reached away
 * from home (its Nostr relays and TURN relay). Cam shows it as a QR code of [CamPairing.link];
 * OrcaHandy reads it back with [CamPairing.parse]. Passwords are never printed.
 */
data class Pairing(
    /** The Cam's name, as the owner set it ("Printer cam"). */
    val name: String,
    /** Where to reach it, best first: local network addresses, then Tailscale ones, then public IPv6. */
    val hosts: List<String>,
    val rtspPort: Int = CAM_RTSP_PORT,
    val httpPort: Int = CAM_HTTP_PORT,
    val password: String,
    val version: Int = CamPairing.VERSION,
    /** This Cam, whatever its addresses become (empty in version 1 links). */
    val id: String = "",
    /** Whether it is reachable away from home (its setting); version 1 links said nothing, so true. */
    val remote: Boolean = true,
    /** The Nostr relays its remote room listens on; empty: the defaults both apps share. */
    val relays: List<String> = emptyList(),
    /** Its TURN relay, for networks where no direct link can be made: "turn:host:port", user, password. */
    val turnUrl: String = "",
    val turnUser: String = "",
    val turnPassword: String = "",
) {
    override fun toString(): String =
        "Pairing(name=$name, hosts=$hosts, rtspPort=$rtspPort, httpPort=$httpPort, version=$version, id=$id, remote=$remote, " +
            "relays=$relays, turnUrl=$turnUrl, password=<redacted>, turnPassword=<redacted>)"
}

/**
 * The pairing link: orcahandy-cam://pair?v=2&name=...&host=...&host=...&rtsp=8554&http=4444&pw=...
 * then, for away from home, &id=...&remote=1&relay=wss://...&turn=turn:...&tu=...&tp=...
 * Version 1 links (no id, remote, relay or turn) are still read. Reading is strict: anything that
 * is not exactly such a link gives null, so a QR code of something else can never add a camera.
 * The public signatures are the contract the Cam app and OrcaHandy code against; keep them.
 */
object CamPairing {
    private val random = SecureRandom()

    /** Letters and digits that cannot be mistaken for one another when typed (no 0/O, 1/l/I). */
    private const val ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZabcdefghijkmnpqrstuvwxyz23456789"
    private const val PASSWORD_LENGTH = 20
    private const val PREFIX = "orcahandy-cam://pair?"
    const val VERSION = 2
    private const val MAX_HOSTS = 10
    private const val MAX_RELAYS = 8
    private val V1_FIELDS = setOf("v", "name", "host", "rtsp", "http", "pw")
    private val V2_FIELDS = V1_FIELDS + setOf("id", "remote", "relay", "turn", "tu", "tp")
    private const val MAX_NAME = 64

    /** A new random pairing password, long and typeable (no look-alike characters). */
    fun newPassword(): String = buildString(PASSWORD_LENGTH) {
        repeat(PASSWORD_LENGTH) { append(ALPHABET[random.nextInt(ALPHABET.length)]) }
    }

    /** The pairing link, for the QR code: orcahandy-cam://pair?... */
    fun link(pairing: Pairing): String {
        require(pairing.hosts.isNotEmpty()) { "a pairing needs at least one address" }
        val parts = ArrayList<String>()
        parts += "v=${pairing.version}"
        parts += "name=${encode(pairing.name)}"
        pairing.hosts.take(MAX_HOSTS).forEach { parts += "host=${encode(it)}" }
        parts += "rtsp=${pairing.rtspPort}"
        parts += "http=${pairing.httpPort}"
        parts += "pw=${encode(pairing.password)}"
        if (pairing.version >= 2) {
            if (pairing.id.isNotEmpty()) parts += "id=${encode(pairing.id)}"
            parts += "remote=${if (pairing.remote) 1 else 0}"
            pairing.relays.take(MAX_RELAYS).forEach { parts += "relay=${encode(it)}" }
            if (pairing.turnUrl.isNotEmpty()) {
                parts += "turn=${encode(pairing.turnUrl)}"
                if (pairing.turnUser.isNotEmpty()) parts += "tu=${encode(pairing.turnUser)}"
                if (pairing.turnPassword.isNotEmpty()) parts += "tp=${encode(pairing.turnPassword)}"
            }
        }
        return PREFIX + parts.joinToString("&")
    }

    /** A pairing link read back, or null for anything that is not a valid one. */
    fun parse(text: String): Pairing? {
        val link = text.trim()
        if (!link.startsWith(PREFIX) || link.length > 4_096) return null
        val fields = ArrayList<Pair<String, String>>()
        for (part in link.substring(PREFIX.length).split('&')) {
            val eq = part.indexOf('=')
            if (eq <= 0) return null
            val value = decode(part.substring(eq + 1)) ?: return null
            fields += part.substring(0, eq) to value
        }
        fun single(key: String): String? = fields.filter { it.first == key }.map { it.second }.singleOrNull()
        val version = single("v")?.toIntOrNull() ?: return null
        if (version != 1 && version != 2) return null
        if (fields.any { it.first !in (if (version == 1) V1_FIELDS else V2_FIELDS) }) return null
        val name = single("name")?.takeIf { it.isNotBlank() && it.length <= MAX_NAME && it.none(Char::isISOControl) } ?: return null
        val hosts = fields.filter { it.first == "host" }.map { it.second }
        if (hosts.isEmpty() || hosts.size > MAX_HOSTS || !hosts.all(::validHost)) return null
        val rtsp = single("rtsp")?.toIntOrNull()?.takeIf { it in 1..65_535 } ?: return null
        val http = single("http")?.toIntOrNull()?.takeIf { it in 1..65_535 } ?: return null
        val password = single("pw")?.takeIf { it.length in 12..64 && it.none(Char::isISOControl) && ' ' !in it } ?: return null
        if (version == 1) return Pairing(name, hosts, rtsp, http, password, version)
        fun optional(key: String): String? = if (fields.count { it.first == key } > 1) null else single(key)
        if (listOf("id", "remote", "turn", "tu", "tp").any { key -> fields.count { it.first == key } > 1 }) return null
        val id = optional("id").orEmpty()
        if (id.isNotEmpty() && !Regex("^[A-Za-z0-9_-]{1,40}$").matches(id)) return null
        val remote = when (optional("remote")) {
            null, "1" -> true
            "0" -> false
            else -> return null
        }
        val relays = fields.filter { it.first == "relay" }.map { it.second }
        if (relays.size > MAX_RELAYS || !relays.all(::validRelay)) return null
        val turnUrl = optional("turn").orEmpty()
        if (turnUrl.isNotEmpty() && !validTurn(turnUrl)) return null
        val turnUser = optional("tu").orEmpty()
        val turnPassword = optional("tp").orEmpty()
        if (listOf(turnUser, turnPassword).any { it.length > 128 || it.any(Char::isISOControl) }) return null
        return Pairing(name, hosts, rtsp, http, password, version, id, remote, relays, turnUrl, turnUser, turnPassword)
    }

    /** A secure WebSocket address with a host name and nothing a link could smuggle in. */
    private fun validRelay(url: String): Boolean {
        if (!url.startsWith("wss://") || url.length > 200) return false
        if (url.any { it.isWhitespace() || it.isISOControl() || it in "@\\\"'<>" }) return false
        val host = url.removePrefix("wss://").substringBefore('/').substringBefore(':')
        return host.isNotEmpty() && validHost(host)
    }

    /** turn:host:port or turns:host:port (with ?transport=), as WebRTC takes it. */
    internal fun validTurn(url: String): Boolean {
        if (!(url.startsWith("turn:") || url.startsWith("turns:")) || url.length > 200) return false
        if (url.any { it.isWhitespace() || it.isISOControl() || it in "@\\\"'<>/" }) return false
        val host = url.substringAfter(':').substringBefore('?').substringBeforeLast(':').removePrefix("[").removeSuffix("]")
        return host.isNotEmpty() && validHost(host)
    }

    /** An IPv4 address, an IPv6 address (no brackets), or a host name: nothing that could carry a path or a user. */
    private fun validHost(host: String): Boolean {
        if (host.isEmpty() || host.length > 253) return false
        val ipv4 = Regex("^(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)(\\.(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)){3}$")
        if (ipv4.matches(host)) return true
        // Digits and dots only, but not a valid IPv4 address (192.0.2.300): not a host name either.
        if (host.all { it.isDigit() || it == '.' }) return false
        if (':' in host) return host.length <= 45 && host.all { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' || it == ':' || it == '.' } && host.count { it == ':' } >= 2
        val label = Regex("^[A-Za-z0-9]([A-Za-z0-9-]{0,61}[A-Za-z0-9])?$")
        return host.split('.').all { label.matches(it) }
    }

    // ':' and '/' may stay as they are in a query (RFC 3986): addresses and relays then take a third less
    // room, so the QR code stays easy to scan with everything in it.
    private fun encode(value: String): String =
        URLEncoder.encode(value, "UTF-8").replace("+", "%20").replace("%3A", ":").replace("%2F", "/")

    private fun decode(value: String): String? = try {
        URLDecoder.decode(value.replace("+", "%2B"), "UTF-8")
    } catch (error: IllegalArgumentException) {
        null
    }
}
