package dev.skye.orcahandy.core.lan.camera

/** Sample H.264 parameter sets and RTP packets for the camera tests, on every platform (FakeRtspsServer uses them too). */
object H264Samples {
    const val SSRC = 0x1234ABCDL

    /** Real SPS and PPS (1920x1080, 30 fps, High profile) as produced by an H.264 encoder. */
    val SPS: ByteArray = hex("67640028acd940780227e5c044000003000400000300f03c60c658")
    val PPS: ByteArray = hex("68ebe3cb22c0")

    fun hex(text: String): ByteArray = ByteArray(text.length / 2) { text.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    /** An RTP packet with payload type 96. */
    fun rtp(sequence: Int, timestamp: Long, marker: Boolean, payload: ByteArray, payloadType: Int = 96, ssrc: Long = SSRC): ByteArray {
        val header = ByteArray(12)
        header[0] = 0x80.toByte()
        header[1] = ((if (marker) 0x80 else 0) or payloadType).toByte()
        header[2] = (sequence ushr 8).toByte()
        header[3] = sequence.toByte()
        for (i in 0 until 4) header[4 + i] = (timestamp ushr (24 - 8 * i)).toByte()
        for (i in 0 until 4) header[8 + i] = (ssrc ushr (24 - 8 * i)).toByte()
        return header + payload
    }
}
