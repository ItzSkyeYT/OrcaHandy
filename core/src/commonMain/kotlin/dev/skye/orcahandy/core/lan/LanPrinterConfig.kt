package dev.skye.orcahandy.core.lan

import dev.skye.orcahandy.core.GatewayProtocolException
import dev.skye.orcahandy.core.JsonValue
import dev.skye.orcahandy.core.StrictJsonParser
import dev.skye.orcahandy.core.render

/**
 * One printer reached over the local network, as the user entered it.
 *
 * [accessCode] is a credential: it lives only in the encrypted vault and in
 * memory while connecting. [toString] redacts everything identifying, so a
 * config can never leak into a log line by accident.
 */
data class LanPrinterConfig(
    /** Opaque, random, and safe to use as the printer id in events. */
    val id: String,
    val name: String,
    val host: String,
    val serial: String,
    val accessCode: String,
    /** SHA-256 of the printer's TLS certificate, pinned on the first successful connection. */
    val certificateSha256: String? = null,
) {
    /** Best-effort model name from the serial number prefix, or null when unknown. */
    val model: String? get() = BambuModels.fromSerial(serial)

    override fun toString(): String =
        "LanPrinterConfig(id=$id, name=$name, host=<redacted>, serial=<redacted>, accessCode=<redacted>, " +
            "pinned=${certificateSha256 != null})"
}

/** What the user typed into the add-printer form, before it becomes a [LanPrinterConfig]. */
data class LanPrinterForm(
    val name: String,
    val host: String,
    val serial: String,
    val accessCode: String,
) {
    data class Problems(val host: String? = null, val serial: String? = null, val accessCode: String? = null) {
        val isEmpty: Boolean get() = host == null && serial == null && accessCode == null
    }

    /** Never prints what was typed: the form holds an access code. */
    override fun toString(): String =
        "LanPrinterForm(name=$name, host=<redacted>, serial=<redacted>, accessCode=<redacted>)"

    /** The form with whitespace trimmed and the serial upper-cased, as it will be saved. */
    fun normalized(): LanPrinterForm = copy(
        name = name.trim(),
        host = host.trim().removePrefix("http://").removePrefix("https://").trimEnd('/'),
        serial = serial.trim().replace(" ", "").uppercase(),
        accessCode = accessCode.trim(),
    )

    /** User-facing problems with each field, if any. */
    fun problems(): Problems {
        val form = normalized()
        return Problems(
            host = when {
                form.host.isEmpty() -> "Enter the printer’s IP address."
                !HOST.matches(form.host) -> "That doesn’t look like an IP address, for example 192.168.1.40."
                else -> null
            },
            serial = when {
                form.serial.isEmpty() -> "Enter the printer’s serial number."
                !SERIAL.matches(form.serial) -> "Serial numbers are letters and digits, usually 15 characters."
                else -> null
            },
            accessCode = when {
                form.accessCode.isEmpty() -> "Enter the access code shown on the printer."
                !ACCESS_CODE.matches(form.accessCode) -> "Access codes are letters and digits, usually 8 characters."
                else -> null
            },
        )
    }

    private companion object {
        val HOST = Regex("""^(?:\d{1,3}(?:\.\d{1,3}){3}|[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?(?:\.[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?)*)$""")
        val SERIAL = Regex("^[A-Z0-9]{8,24}$")
        val ACCESS_CODE = Regex("^[A-Za-z0-9]{4,32}$")
    }
}

/**
 * Serial-number prefixes Bambu Lab uses per model. Unknown prefixes simply
 * give no model name.
 */
object BambuModels {
    private val PREFIXES = listOf(
        "00M" to "X1 Carbon",
        "00W" to "X1",
        "03W" to "X1E",
        "01S" to "P1P",
        "01P" to "P1S",
        "030" to "A1 mini",
        "039" to "A1",
        "22E" to "P2S",
        "26A" to "A2L",
        "094" to "H2D",
        "239" to "H2D Pro",
        "093" to "H2S",
        "31B" to "H2C",
        "20P" to "X2D",
        "32X" to "H3C",
    )

    fun fromSerial(serial: String): String? = PREFIXES.firstOrNull { serial.startsWith(it.first) }?.second

    /** P1, A1 and A2L stream JPEG frames on port 6000; the others offer RTSPS when LAN live view is on. */
    fun usesJpegCamera(serial: String): Boolean = listOf("01S", "01P", "030", "039", "26A").any { serial.startsWith(it) }
}

/** Strict JSON for vault records. Only the vault stores these, sealed. */
object LanPrinterConfigCodec {
    fun encode(config: LanPrinterConfig): String = JsonValue.Obj(
        buildMap {
            put("v", JsonValue.Num("1"))
            put("id", JsonValue.Str(config.id))
            put("name", JsonValue.Str(config.name))
            put("host", JsonValue.Str(config.host))
            put("serial", JsonValue.Str(config.serial))
            put("access_code", JsonValue.Str(config.accessCode))
            config.certificateSha256?.let { put("certificate_sha256", JsonValue.Str(it)) }
        },
    ).render()

    fun decode(json: String): LanPrinterConfig {
        val fields = (StrictJsonParser.parse(json, maxDepth = 4) as? JsonValue.Obj)?.fields
            ?: throw GatewayProtocolException("printer record is not an object")
        fun string(name: String): String =
            (fields[name] as? JsonValue.Str)?.value ?: throw GatewayProtocolException("printer record lacks $name")
        if ((fields["v"] as? JsonValue.Num)?.asLongOrNull() != 1L) throw GatewayProtocolException("unknown printer record version")
        return LanPrinterConfig(
            id = string("id"),
            name = string("name"),
            host = string("host"),
            serial = string("serial"),
            accessCode = string("access_code"),
            certificateSha256 = (fields["certificate_sha256"] as? JsonValue.Str)?.value,
        )
    }
}
