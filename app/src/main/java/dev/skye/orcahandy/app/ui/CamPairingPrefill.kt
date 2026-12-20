package dev.skye.orcahandy.app.ui

import dev.skye.orcahandy.camcore.CAM_RTSP_PATH
import dev.skye.orcahandy.camcore.CAM_USERNAME
import dev.skye.orcahandy.camcore.CamPairing

/** What OrcaHandy Cam's pairing link fills in: an RTSP camera with Cam's user name and password. */
internal data class CamPrefill(
    val name: String,
    val address: String,
    val username: String,
    val password: String,
    /** The whole code, kept with the camera: everything else it says is for watching it from anywhere. */
    val link: String = "",
) {
    override fun toString(): String = "CamPrefill(name=$name, address=$address, password=<redacted>)"
}

/**
 * The camera a pasted (or scanned) OrcaHandy Cam pairing link describes, or null for anything else.
 * Its first address is used: Cam lists the local network first, then Tailscale. The controls need
 * nothing more, since Cam answers them on port 4444, where OrcaHandy already looks.
 */
internal fun camPrefill(text: String): CamPrefill? {
    val pairing = CamPairing.parse(text) ?: return null
    val host = pairing.hosts.first().let { if (':' in it) "[$it]" else it }
    return CamPrefill(pairing.name, "rtsp://$host:${pairing.rtspPort}$CAM_RTSP_PATH", CAM_USERNAME, pairing.password, text.trim())
}
