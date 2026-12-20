package dev.skye.orcahandy.core.lan.camera

/**
 * Receiver statistics for one RTP source and the RTCP receiver reports built
 * from them (RFC 3550 section 6.4.2 and appendix A). The printer's live555
 * RTP sink expects these: a receiver that never reports may be treated as gone.
 *
 * Not thread-safe; the client uses it from its reader thread only.
 */
internal class RtpReceiverStats(private val clockRate: Int, private val originNanos: Long = dev.skye.orcahandy.core.monotonicNanos()) {
    private var sourceSsrc = -1L
    private var baseSequence = 0
    private var maxSequence = 0
    private var cycles = 0L
    private var badSequence = NO_BAD_SEQUENCE
    private var received = 0L
    private var expectedPrior = 0L
    private var receivedPrior = 0L
    private var lastTransit = Long.MIN_VALUE

    /** Interarrival jitter in RTP timestamp units, times 16 (appendix A.8's fixed-point form). */
    private var jitterTimes16 = 0L
    private var lastSenderReport = 0L
    private var lastSenderReportNanos = 0L

    val hasData: Boolean get() = sourceSsrc >= 0

    /** The sender's SSRC, or -1 before its first packet. */
    val mediaSsrc: Long get() = sourceSsrc

    fun onRtp(sequence: Int, timestamp: Long, ssrc: Long, arrivalNanos: Long) {
        if (sourceSsrc != ssrc) {
            // First packet, or the sender restarted with a new source: start over.
            sourceSsrc = ssrc
            resetSequence(sequence)
            lastTransit = Long.MIN_VALUE
            jitterTimes16 = 0
        } else {
            val delta = (sequence - maxSequence) and 0xFFFF
            when {
                delta < MAX_DROPOUT -> {
                    if (sequence < maxSequence) cycles += SEQUENCE_MOD // wrapped
                    maxSequence = sequence
                }
                delta <= SEQUENCE_MOD - MAX_MISORDER -> {
                    // A big jump: believe it only if the next packet continues from it.
                    if (sequence == badSequence) {
                        resetSequence(sequence)
                    } else {
                        badSequence = (sequence + 1) and 0xFFFF
                        return
                    }
                }
                else -> Unit // Duplicate or reordered: counted, but max stays.
            }
        }
        received++

        val arrival = ((arrivalNanos - originNanos).toDouble() * clockRate / 1e9).toLong()
        val transit = arrival - timestamp
        if (lastTransit != Long.MIN_VALUE) {
            var d = transit - lastTransit
            if (d < 0) d = -d
            jitterTimes16 += d - ((jitterTimes16 + 8) shr 4)
        }
        lastTransit = transit
    }

    /** Remembers a sender report (its NTP time's middle 32 bits) to echo as LSR. */
    fun onSenderReport(ntpMiddle: Long, arrivalNanos: Long) {
        lastSenderReport = ntpMiddle and 0xFFFFFFFFL
        lastSenderReportNanos = arrivalNanos
    }

    /** A compound RTCP packet (RR with one report block, then SDES CNAME), or null before any RTP arrived. */
    fun receiverReport(ourSsrc: Long, cname: String, nowNanos: Long): ByteArray? {
        if (!hasData) return null
        val extendedMax = cycles + maxSequence
        val expected = extendedMax - baseSequence + 1
        val lost = (expected - received).coerceIn(-0x800000L, 0x7FFFFFL)
        val expectedInterval = expected - expectedPrior
        val receivedInterval = received - receivedPrior
        expectedPrior = expected
        receivedPrior = received
        val lostInterval = expectedInterval - receivedInterval
        val fraction = if (expectedInterval <= 0 || lostInterval <= 0) 0L else ((lostInterval shl 8) / expectedInterval).coerceAtMost(255)
        val delaySinceSr = if (lastSenderReportNanos == 0L) 0L else ((nowNanos - lastSenderReportNanos).coerceAtLeast(0) * 65536L / 1_000_000_000L)

        val cnameBytes = cname.encodeToByteArray().let { if (it.size > 255) it.copyOf(255) else it }
        // SDES chunk: SSRC, CNAME item (type, length, text), then at least one zero byte, padded to 32 bits.
        val chunkLength = 4 + 2 + cnameBytes.size + 1
        val paddedChunk = (chunkLength + 3) / 4 * 4
        val out = ByteArray(32 + 4 + paddedChunk)
        var at = 0
        fun put8(v: Long) { out[at++] = v.toByte() }
        fun put16(v: Long) { put8(v ushr 8); put8(v) }
        fun put32(v: Long) { put16(v ushr 16); put16(v) }

        put8(0x81) // V=2, P=0, RC=1
        put8(PT_RR.toLong())
        put16(7) // 8 words - 1
        put32(ourSsrc)
        put32(sourceSsrc)
        put8(fraction)
        put8(lost ushr 16)
        put16(lost)
        put32(extendedMax)
        put32(jitterTimes16 shr 4)
        put32(lastSenderReport)
        put32(delaySinceSr.coerceAtMost(0xFFFFFFFFL))

        put8(0x81) // V=2, P=0, SC=1
        put8(PT_SDES.toLong())
        put16(((4 + paddedChunk) / 4 - 1).toLong())
        put32(ourSsrc)
        put8(SDES_CNAME.toLong())
        put8(cnameBytes.size.toLong())
        cnameBytes.copyInto(out, at, 0, cnameBytes.size)
        // The rest is already zero: the end-of-list byte and the padding.
        return out
    }

    private fun resetSequence(sequence: Int) {
        baseSequence = sequence
        maxSequence = sequence
        badSequence = NO_BAD_SEQUENCE
        cycles = 0
        received = 0
        expectedPrior = 0
        receivedPrior = 0
    }

    companion object {
        const val PT_SR = 200
        const val PT_RR = 201
        const val PT_SDES = 202
        const val PT_BYE = 203
        const val SDES_CNAME = 1
        private const val SEQUENCE_MOD = 1 shl 16
        private const val MAX_DROPOUT = 3000
        private const val MAX_MISORDER = 100
        private const val NO_BAD_SEQUENCE = SEQUENCE_MOD + 1
    }
}

/** Reads the parts of incoming compound RTCP packets the client cares about. */
internal object RtcpReader {
    class Summary(val senderReportNtpMiddle: Long?, val bye: Boolean)

    /** Walks the compound packet in [length] bytes of [buffer]; stops quietly at anything malformed. */
    fun read(buffer: ByteArray, length: Int): Summary {
        var at = 0
        var ntpMiddle: Long? = null
        var bye = false
        while (at + 4 <= length) {
            val b0 = buffer[at].toInt() and 0xFF
            if (b0 ushr 6 != 2) break
            val type = buffer[at + 1].toInt() and 0xFF
            val size = (RtpPacket.u16(buffer, at + 2) + 1) * 4
            if (at + size > length) break
            when (type) {
                RtpReceiverStats.PT_SR -> if (size >= 20) {
                    val msw = RtpPacket.u32(buffer, at + 8)
                    val lsw = RtpPacket.u32(buffer, at + 12)
                    ntpMiddle = ((msw and 0xFFFF) shl 16) or (lsw ushr 16)
                }
                RtpReceiverStats.PT_BYE -> bye = true
            }
            at += size
        }
        return Summary(ntpMiddle, bye)
    }
}

/**
 * RTCP feedback asking the sender for a keyframe now, in both standard forms: a Picture Loss
 * Indication (RFC 4585 section 6.3.1) and a Full Intra Request (RFC 5104 section 4.3.1). It goes
 * after a receiver report in one compound packet; a sender that knows neither ignores it.
 */
internal fun keyFrameRequest(ourSsrc: Long, mediaSsrc: Long, firSequence: Int): ByteArray {
    val out = ByteArray(12 + 20)
    var at = 0
    fun put8(v: Long) { out[at++] = v.toByte() }
    fun put16(v: Long) { put8(v ushr 8); put8(v) }
    fun put32(v: Long) { put16(v ushr 16); put16(v) }
    // PLI: V=2, FMT=1, PT=206 (payload-specific feedback), 2 words after the header.
    put8(0x81)
    put8(PT_PSFB)
    put16(2)
    put32(ourSsrc)
    put32(mediaSsrc)
    // FIR: FMT=4, the media SSRC field unused (0), then one entry: the SSRC and a request number.
    put8(0x84)
    put8(PT_PSFB)
    put16(4)
    put32(ourSsrc)
    put32(0)
    put32(mediaSsrc)
    put8(firSequence.toLong() and 0xFF)
    put8(0)
    put16(0)
    return out
}

/** RTCP payload-specific feedback (RFC 4585). */
private const val PT_PSFB = 206L
