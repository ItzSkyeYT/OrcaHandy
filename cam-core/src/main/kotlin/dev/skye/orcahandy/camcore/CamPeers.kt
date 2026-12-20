package dev.skye.orcahandy.camcore

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.NetworkInterface

/**
 * Who may even connect: the phone itself, the local network and Tailscale, never the internet.
 * A phone on mobile data can have a public IPv6 address, and an open Cam has no password, so
 * both servers turn away anyone else before reading a byte.
 */
object CamPeers {
    /**
     * [address] is the peer; [local], this phone's address the connection came in on. Mobile data
     * is never home: carriers hand out 10.x and 100.64.x addresses too, so a connection arriving
     * over it is refused whatever the peer's address looks like.
     */
    fun allowed(address: InetAddress?, local: InetAddress?): Boolean {
        val through = local?.let { runCatching { NetworkInterface.getByInetAddress(it)?.name }.getOrNull() }
        if (through != null && mobileData(through)) return false
        return allowed(address)
    }

    /** Android's names for mobile data interfaces (Qualcomm, MediaTek, Unisoc, and 464XLAT's stacked ones). */
    fun mobileData(interfaceName: String): Boolean = MOBILE.containsMatchIn(interfaceName)

    private val MOBILE = Regex("^(v4-)?(rmnet|r_rmnet|rev_rmnet|ccmni|seth|wwan|pdp|ppp)")

    fun allowed(address: InetAddress?): Boolean {
        if (address == null) return false
        if (address.isLoopbackAddress || address.isLinkLocalAddress || address.isSiteLocalAddress) return true
        val bytes = address.address
        return when (address) {
            is Inet4Address -> {
                val a = bytes[0].toInt() and 0xFF
                val b = bytes[1].toInt() and 0xFF
                // Tailscale (and other carrier-grade NAT) 100.64.0.0/10.
                a == 100 && b in 64..127
            }
            // Unique local addresses fc00::/7 (Tailscale's fd7a:115c:a1e0::/48 is one), and an IPv4
            // address carried in IPv6 (::ffff:a.b.c.d) judged as IPv4.
            is Inet6Address -> (bytes[0].toInt() and 0xFE) == 0xFC || mappedIpv4(bytes)?.let(::allowed) == true
            else -> false
        }
    }

    private fun mappedIpv4(bytes: ByteArray): InetAddress? {
        if (bytes.size != 16 || (0 until 10).any { bytes[it].toInt() != 0 }) return null
        if (bytes[10].toInt() and 0xFF != 0xFF || bytes[11].toInt() and 0xFF != 0xFF) return null
        return InetAddress.getByAddress(bytes.copyOfRange(12, 16))
    }
}
