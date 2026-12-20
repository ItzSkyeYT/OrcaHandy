package dev.skye.orcahandy.core.lan.camera

/** H.264 Annex-B byte streams: NAL units separated by 00 00 01 / 00 00 00 01 start codes. */
object AnnexB {
    /** The NAL units in [data], without their start codes. */
    fun nals(data: ByteArray): List<ByteArray> {
        val starts = mutableListOf<Pair<Int, Int>>() // (start code position, payload position)
        var i = 0
        while (i + 3 <= data.size) {
            if (data[i] == 0.toByte() && data[i + 1] == 0.toByte()) {
                if (data[i + 2] == 1.toByte()) {
                    starts += i to i + 3
                    i += 3
                    continue
                }
                if (i + 4 <= data.size && data[i + 2] == 0.toByte() && data[i + 3] == 1.toByte()) {
                    starts += i to i + 4
                    i += 4
                    continue
                }
            }
            i++
        }
        return starts.mapIndexedNotNull { index, (_, payload) ->
            val end = starts.getOrNull(index + 1)?.first ?: data.size
            data.copyOfRange(payload, end).takeIf { it.isNotEmpty() }
        }
    }

    /** The format carried in-band by an access unit (its SPS and PPS), or null when it has none. */
    fun formatOf(data: ByteArray): VideoFormat? {
        val units = nals(data)
        val sps = units.firstOrNull { H264.nalType(it) == NAL_SPS } ?: return null
        val pps = units.firstOrNull { H264.nalType(it) == NAL_PPS } ?: return null
        val info = runCatching { H264.parseSps(sps) }.getOrNull()
        return VideoFormat(sps, pps, info?.width, info?.height, info?.frameRate, info?.pixelAspectRatio ?: 1f)
    }

    /** True when the access unit holds an IDR picture. */
    fun isKeyFrame(data: ByteArray): Boolean = nals(data).any { H264.nalType(it) == NAL_IDR }

    private const val NAL_IDR = 5
    private const val NAL_SPS = 7
    private const val NAL_PPS = 8
}
