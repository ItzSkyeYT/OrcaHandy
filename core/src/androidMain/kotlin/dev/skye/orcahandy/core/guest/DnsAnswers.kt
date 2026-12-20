package dev.skye.orcahandy.core.guest

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress

/**
 * Turns the Android resolver's answer into the `addresses` of a `dns_answer`
 * request.
 */
object DnsAnswers {
    /** plugin-host keeps at most this many (ORCA_HOST_RESOLVE_MAX). */
    const val MAX_ADDRESSES = 16

    fun addresses(found: List<InetAddress>): List<String> =
        found.asSequence()
            .mapNotNull { format(it) }
            .distinct()
            .take(MAX_ADDRESSES)
            .toList()

    // Formatted from the raw bytes so that the JVM and Android produce the
    // same text; the IPv6 scope id is dropped.
    private fun format(address: InetAddress): String? {
        val b = address.address
        return when (address) {
            is Inet4Address -> b.joinToString(".") { (it.toInt() and 0xff).toString() }
            is Inet6Address -> (0 until 8).joinToString(":") { i ->
                Integer.toHexString(((b[2 * i].toInt() and 0xff) shl 8) or (b[2 * i + 1].toInt() and 0xff))
            }
            else -> null
        }
    }
}
