package dev.skye.orcahandy.app.guest

import dev.skye.orcahandy.core.guest.DnsAnswers
import dev.skye.orcahandy.core.log.OrcaLog
import java.net.InetAddress
import java.net.UnknownHostException

/**
 * Answers the guest's `dns_query` events with Android's own resolver, so the
 * user's network and Private DNS settings apply to Bambu's plugin too.
 */
object AndroidDns {
    data class Answer(val status: String, val addresses: List<String>)

    fun resolve(name: String): Answer =
        try {
            val addresses = DnsAnswers.addresses(InetAddress.getAllByName(name).toList())
            if (addresses.isEmpty()) Answer("notfound", emptyList()) else Answer("ok", addresses)
        } catch (e: UnknownHostException) {
            // Android wraps a (hidden) GaiException; a temporary failure says EAI_AGAIN.
            val temporary = generateSequence<Throwable>(e) { it.cause }.any { it.message?.contains("EAI_AGAIN") == true }
            if (temporary) Answer("tryagain", emptyList()) else Answer("notfound", emptyList())
        } catch (e: Exception) {
            OrcaLog.failed("OrcaGuest", "resolving $name for plugin-host", e)
            Answer("tryagain", emptyList())
        }
}
