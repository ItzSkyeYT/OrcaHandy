package dev.skye.orcahandy.core.camera

import dev.skye.orcahandy.core.log.OrcaLog
import dev.skye.orcahandy.core.log.logFailure
import java.net.DatagramPacket
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URLDecoder
import java.util.UUID

/**
 * Issue #40: IP cameras on this network that answer ONVIF's WS-Discovery probe (most IP cameras do):
 * a multicast "who's a network video transmitter?" to 239.255.255.250:3702, and each camera's answer
 * gives its address and, in its scopes, its name and model. The stream path still comes from the
 * camera editor's own check of the address. Android needs a Wi-Fi multicast lock held around [probe].
 */
object OnvifDiscovery {
    data class Found(val host: String, val name: String?, val model: String?) {
        /** What the camera editor fills in: its RTSP address, the path found by the editor's check. */
        val rtspAddress: String get() = "rtsp://${if (host.contains(':')) "[$host]" else host}:554/"
    }

    private const val GROUP = "239.255.255.250"
    private const val PORT = 3702
    private const val MAX_ANSWER = 64 * 1024
    private const val MAX_FOUND = 32

    /** The WS-Discovery Probe for network video transmitters, with a fresh message id. */
    fun probeMessage(messageId: String = "uuid:" + UUID.randomUUID()): String =
        """<?xml version="1.0" encoding="UTF-8"?>""" +
            """<e:Envelope xmlns:e="http://www.w3.org/2003/05/soap-envelope" xmlns:w="http://schemas.xmlsoap.org/ws/2004/08/addressing" """ +
            """xmlns:d="http://schemas.xmlsoap.org/ws/2005/04/discovery" xmlns:dn="http://www.onvif.org/ver10/network/wsdl">""" +
            """<e:Header><w:MessageID>$messageId</w:MessageID><w:To e:mustUnderstand="true">urn:schemas-xmlsoap-org:ws:2005:04:discovery</w:To>""" +
            """<w:Action e:mustUnderstand="true">http://schemas.xmlsoap.org/ws/2005/04/discovery/Probe</w:Action></e:Header>""" +
            """<e:Body><d:Probe><d:Types>dn:NetworkVideoTransmitter</d:Types></d:Probe></e:Body></e:Envelope>"""

    /** Sends the probe and collects answers for [waitMs]. Blocking: call it off the main thread. */
    fun probe(waitMs: Int = 3_000, target: InetSocketAddress = InetSocketAddress(GROUP, PORT)): List<Found> {
        val found = LinkedHashMap<String, Found>()
        MulticastSocket(null as java.net.SocketAddress?).use { socket ->
            socket.reuseAddress = true
            socket.bind(InetSocketAddress(0))
            socket.timeToLive = 2
            val probe = probeMessage().toByteArray(Charsets.UTF_8)
            // Twice, as UDP can drop one.
            repeat(2) { socket.send(DatagramPacket(probe, probe.size, target)) }
            val deadline = System.currentTimeMillis() + waitMs
            val buffer = ByteArray(MAX_ANSWER)
            while (found.size < MAX_FOUND) {
                val left = deadline - System.currentTimeMillis()
                if (left <= 0) break
                socket.soTimeout = left.toInt().coerceAtLeast(1)
                val packet = DatagramPacket(buffer, buffer.size)
                try {
                    socket.receive(packet)
                } catch (done: SocketTimeoutException) {
                    break
                }
                val answer = String(packet.data, 0, packet.length, Charsets.UTF_8)
                parse(answer, packet.address.hostAddress)?.let { found.putIfAbsent(it.host, it) }
            }
        }
        OrcaLog.i("OrcaCamera", "camera search (ONVIF): ${found.size} answered in $waitMs ms")
        return found.values.toList()
    }

    /**
     * One ProbeMatch: the host from its XAddrs (its device service address), else the sender's; the name
     * and model from its onvif:// scopes. Null when it isn't a probe answer.
     */
    fun parse(answer: String, sender: String?): Found? {
        if (!answer.contains("ProbeMatch")) return null
        val xaddrs = tag(answer, "XAddrs")?.split(Regex("\\s+")).orEmpty()
        val hosts = xaddrs.mapNotNull { runCatching { URI(it).host?.trim('[', ']') }.logFailure("OrcaCamera", "camera search: reading an answer's address").getOrNull()?.takeIf { h -> h.isNotEmpty() } }
        // An IPv4 address first: an IPv6 link-local one can't be reached without its zone.
        val host = hosts.firstOrNull { !it.contains(':') } ?: sender?.takeIf { !it.contains(':') } ?: hosts.firstOrNull() ?: sender ?: return null
        val scopes = tag(answer, "Scopes")?.split(Regex("\\s+")).orEmpty()
        fun scope(kind: String) = scopes.firstOrNull { it.startsWith("onvif://www.onvif.org/$kind/") }
            ?.substringAfter("onvif://www.onvif.org/$kind/")
            ?.let { runCatching { URLDecoder.decode(it, "UTF-8") }.logFailure("OrcaCamera", "camera search: reading an answer's name").getOrDefault(it) }
            ?.replace('_', ' ')?.trim()?.take(60)?.takeIf { it.isNotEmpty() }
        return Found(host, scope("name"), scope("hardware"))
    }

    /** The text of the first element named [local] (any namespace prefix). */
    private fun tag(xml: String, local: String): String? =
        Regex("<(?:[A-Za-z0-9_-]+:)?$local(?:\\s[^>]*)?>(.*?)</(?:[A-Za-z0-9_-]+:)?$local>", RegexOption.DOT_MATCHES_ALL)
            .find(xml)?.groupValues?.get(1)?.trim()
}
