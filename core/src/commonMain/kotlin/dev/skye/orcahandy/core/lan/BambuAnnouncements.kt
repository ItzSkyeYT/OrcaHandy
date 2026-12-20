package dev.skye.orcahandy.core.lan

/** A Bambu printer that announced itself on this network: what adding it needs, but the access code. */
data class FoundPrinter(
    val serial: String,
    val host: String,
    val name: String?,
    /** Bambu's model code ("N7" for the P2S, "C11" for the P1P...). */
    val model: String?,
    /** "lan" (LAN only) or "cloud", as the printer says. */
    val connect: String?,
)

/**
 * Reading a Bambu printer's SSDP NOTIFY (BambuDiscovery listens for them on Android), shared (12 Dec):
 * `USN` is the serial, `Location` the address, `DevName.bambu.com` its name and `DevModel.bambu.com` its model.
 */
object BambuAnnouncements {
    /** The printer [text] announces, or null when it is not a Bambu printer's NOTIFY. */
    fun parse(text: String, from: String? = null): FoundPrinter? {
        val lines = text.split("\r\n", "\n").map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.isEmpty() || !lines.first().startsWith("NOTIFY", ignoreCase = true)) return null
        val headers = lines.drop(1).mapNotNull { line ->
            val colon = line.indexOf(':')
            if (colon <= 0) null else line.substring(0, colon).trim().lowercase() to line.substring(colon + 1).trim()
        }.toMap()
        if (headers["nt"]?.contains("bambulab", ignoreCase = true) != true) return null
        val serial = headers["usn"]?.takeIf { it.matches(Regex("[A-Za-z0-9]{8,32}")) } ?: return null
        val host = headers["location"]?.takeIf(::plainIpv4) ?: from?.takeIf(::plainIpv4) ?: return null
        return FoundPrinter(
            serial = serial.uppercase(),
            host = host,
            name = headers["devname.bambu.com"]?.takeIf { it.isNotBlank() && it.length <= 64 && it.none(Char::isISOControl) },
            model = headers["devmodel.bambu.com"]?.takeIf { it.isNotBlank() && it.length <= 32 },
            connect = headers["devconnect.bambu.com"],
        )
    }

    private fun plainIpv4(text: String): Boolean =
        text.matches(Regex("^(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)(\\.(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)){3}$"))
}
