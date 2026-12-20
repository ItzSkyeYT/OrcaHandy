@file:OptIn(kotlin.io.encoding.ExperimentalEncodingApi::class)

package dev.skye.orcahandy.core.lan.camera


/** The H.264 video track offered in a DESCRIBE answer. */
class SdpVideoTrack(
    val payloadType: Int,
    val clockRate: Int,
    /** The track's `a=control:` value, absolute or relative; null when absent. */
    val control: String?,
    /** From `sprop-parameter-sets`, without start codes; null when absent or unreadable. */
    val sps: ByteArray?,
    val pps: ByteArray?,
    val packetizationMode: Int,
    val profileLevelId: String?,
    /** From `a=framerate:`, when present. */
    val frameRate: Double?,
)

/** What this client needs from an SDP session description (RFC 8866), with the media-level details for H.264. */
class SessionDescription(
    /** Session-level `a=control:` (often `*`), or null. */
    val sessionControl: String?,
    /** The first H.264 video track, or null when there is none. */
    val video: SdpVideoTrack?,
)

/** A forgiving SDP reader: unknown lines are ignored, but sizes are bounded. */
object Sdp {
    private const val MAX_LINES = 1024

    fun parse(text: String): SessionDescription {
        var sessionControl: String? = null
        val media = ArrayList<Media>()
        var current: Media? = null
        val lines = text.split('\n')
        if (lines.size > MAX_LINES) throw IllegalArgumentException("SDP too long")
        for (raw in lines) {
            val line = raw.trimEnd('\r')
            if (line.length < 2 || line[1] != '=') continue
            val value = line.substring(2)
            when (line[0]) {
                // A malformed m= line still opens a (useless) section, so its attributes stay out of the session level.
                'm' -> current = (parseMedia(value) ?: Media("", emptyList())).also { media += it }
                'a' -> {
                    val target = current
                    if (target == null) {
                        if (value.startsWith("control:")) sessionControl = value.substringAfter(':').trim()
                    } else {
                        target.attributes += value
                    }
                }
            }
        }
        return SessionDescription(sessionControl, media.asSequence().mapNotNull { videoTrack(it) }.firstOrNull())
    }

    private class Media(val type: String, val formats: List<Int>) {
        val attributes = ArrayList<String>()
    }

    private fun parseMedia(value: String): Media? {
        // m=<media> <port> <proto> <fmt> ...
        val parts = value.trim().split(' ').filter { it.isNotEmpty() }
        if (parts.size < 4) return null
        return Media(parts[0], parts.drop(3).mapNotNull { it.toIntOrNull()?.takeIf { pt -> pt in 0..127 } })
    }

    private fun videoTrack(media: Media): SdpVideoTrack? {
        if (!media.type.equals("video", ignoreCase = true)) return null
        var control: String? = null
        var frameRate: Double? = null
        val rtpmaps = HashMap<Int, Pair<String, Int>>()
        val fmtps = HashMap<Int, String>()
        for (attribute in media.attributes) {
            val name = attribute.substringBefore(':')
            val rest = attribute.substringAfter(':', "")
            when (name) {
                "control" -> control = rest.trim()
                "framerate" -> frameRate = rest.trim().toDoubleOrNull()?.takeIf { it > 0 && it < 1000 }
                "rtpmap" -> {
                    // a=rtpmap:<pt> <encoding>/<clock>[/<channels>]
                    val pt = rest.substringBefore(' ').trim().toIntOrNull() ?: continue
                    val encoding = rest.substringAfter(' ', "").trim().split('/')
                    val clock = encoding.getOrNull(1)?.toIntOrNull() ?: continue
                    rtpmaps[pt] = encoding[0] to clock
                }
                "fmtp" -> {
                    val pt = rest.substringBefore(' ').trim().toIntOrNull() ?: continue
                    fmtps[pt] = rest.substringAfter(' ', "").trim()
                }
            }
        }
        val payloadType = media.formats.firstOrNull { rtpmaps[it]?.first?.equals("H264", ignoreCase = true) == true }
            ?: return null
        val clockRate = rtpmaps.getValue(payloadType).second.takeIf { it > 0 } ?: return null
        val parameters = parseFmtp(fmtps[payloadType].orEmpty())
        var sps: ByteArray? = null
        var pps: ByteArray? = null
        parameters["sprop-parameter-sets"]?.split(',')?.forEach { encoded ->
            val nal = decodeBase64(encoded.trim()) ?: return@forEach
            when (H264.nalType(nal)) {
                H264.NAL_SPS -> if (sps == null) sps = nal
                H264.NAL_PPS -> if (pps == null) pps = nal
            }
        }
        return SdpVideoTrack(
            payloadType = payloadType,
            clockRate = clockRate,
            control = control,
            sps = sps,
            pps = pps,
            packetizationMode = parameters["packetization-mode"]?.toIntOrNull() ?: 0,
            profileLevelId = parameters["profile-level-id"],
            frameRate = frameRate,
        )
    }

    /** `key=value;key=value` with lower-cased keys. */
    internal fun parseFmtp(value: String): Map<String, String> =
        value.split(';').mapNotNull { part ->
            val key = part.substringBefore('=', "").trim().lowercase()
            if (key.isEmpty()) null else key to part.substringAfter('=').trim()
        }.toMap()

    private fun decodeBase64(text: String): ByteArray? {
        if (text.isEmpty() || text.length > H264.MAX_PARAMETER_SET_BYTES * 2) return null
        return try {
            kotlin.io.encoding.Base64.Default.withPadding(kotlin.io.encoding.Base64.PaddingOption.PRESENT_OPTIONAL).decode(text).takeIf { it.size in 2..H264.MAX_PARAMETER_SET_BYTES }
        } catch (bad: IllegalArgumentException) {
            null
        }
    }

    /**
     * The URL for a track's `a=control:` value: absolute URLs as they are, `*`
     * or no value as [base] itself, and relative values appended to [base]
     * with one `/` between (the convention live555 and FFmpeg follow).
     */
    fun resolveControl(base: String, control: String?): String {
        if (control.isNullOrEmpty() || control == "*") return base
        if (control.startsWith("rtsp://", ignoreCase = true) || control.startsWith("rtsps://", ignoreCase = true)) return control
        return if (base.endsWith('/')) base + control.trimStart('/') else base + "/" + control.trimStart('/')
    }
}
