package dev.skye.orcahandy.core.lan.camera

/** RFC 6184 payload builders for tests. */
object TestPackets {
    /** An IDR slice NAL starting at macroblock 0, with a recognisable body. */
    fun idr(size: Int = 3000): ByteArray =
        byteArrayOf(0x65, 0x88.toByte(), 0x84.toByte()) + ByteArray(size) { (it % 251 + 1).toByte() }

    /** A non-IDR slice NAL starting at macroblock 0. */
    fun pSlice(marker: Int = 1): ByteArray = byteArrayOf(0x41, 0x9A.toByte(), marker.toByte(), 0x11, 0x22)

    fun stapA(vararg nals: ByteArray): ByteArray {
        var out = byteArrayOf(H264.STAP_A.toByte())
        for (nal in nals) out += byteArrayOf((nal.size ushr 8).toByte(), nal.size.toByte()) + nal
        return out
    }

    /** Splits [nal] into [pieces] FU-A payloads. */
    fun fuA(nal: ByteArray, pieces: Int): List<ByteArray> {
        val header = nal[0].toInt() and 0xFF
        val indicator = ((header and 0xE0) or H264.FU_A).toByte()
        val body = nal.copyOfRange(1, nal.size)
        val chunk = (body.size + pieces - 1) / pieces
        return (0 until pieces).map { i ->
            val from = i * chunk
            val to = minOf(body.size, from + chunk)
            var fu = header and 0x1F
            if (i == 0) fu = fu or 0x80
            if (i == pieces - 1) fu = fu or 0x40
            byteArrayOf(indicator, fu.toByte()) + body.copyOfRange(from, to)
        }
    }

    fun annexB(vararg nals: ByteArray): ByteArray = nals.fold(ByteArray(0)) { acc, nal -> acc + H264.START_CODE + nal }
}
