// iOS version of core's OnvifDiscovery (androidMain, java.net's MulticastSocket). Multicast from an iOS app needs
// Apple's multicast entitlement, which a free Apple ID can't get, so the search finds nothing here and the editor
// says to type the camera's address. (OrcaHandy on iOS.)
package dev.skye.orcahandy.core.camera

object OnvifDiscovery {
    data class Found(val host: String, val name: String?, val model: String?) {
        val rtspAddress: String get() = "rtsp://${if (host.contains(':')) "[$host]" else host}:554/"
    }

    @Suppress("UNUSED_PARAMETER")
    fun probe(waitMs: Int = 3_000): List<Found> = emptyList()
}
