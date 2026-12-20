package dev.skye.orcahandy.core.lan.camera

/**
 * One RTP packet (RFC 3550). [payloadOffset] and [payloadLength] point into
 * [buffer], which the caller may reuse once [H264Depacketizer.push] returns.
 */
class RtpPacket(
    val payloadType: Int,
    val marker: Boolean,
    val sequenceNumber: Int,
    /** Unsigned 32-bit RTP timestamp. */
    val timestamp: Long,
    val ssrc: Long,
    val buffer: ByteArray,
    val payloadOffset: Int,
    val payloadLength: Int,
) {
    companion object {
        /** Parses an RTP packet from [length] bytes of [buffer], or returns null when it is not valid RTP version 2. */
        fun parse(buffer: ByteArray, length: Int): RtpPacket? {
            if (length < 12 || length > buffer.size) return null
            val b0 = buffer[0].toInt() and 0xFF
            if (b0 ushr 6 != 2) return null
            val b1 = buffer[1].toInt() and 0xFF
            var offset = 12 + 4 * (b0 and 0x0F)
            if (offset > length) return null
            if (b0 and 0x10 != 0) { // header extension
                if (offset + 4 > length) return null
                offset += 4 + 4 * u16(buffer, offset + 2)
                if (offset > length) return null
            }
            var end = length
            if (b0 and 0x20 != 0) { // padding
                val padding = buffer[length - 1].toInt() and 0xFF
                if (padding == 0 || offset + padding > end) return null
                end -= padding
            }
            return RtpPacket(
                payloadType = b1 and 0x7F,
                marker = b1 and 0x80 != 0,
                sequenceNumber = u16(buffer, 2),
                timestamp = u32(buffer, 4),
                ssrc = u32(buffer, 8),
                buffer = buffer,
                payloadOffset = offset,
                payloadLength = end - offset,
            )
        }

        internal fun u16(b: ByteArray, at: Int): Int = ((b[at].toInt() and 0xFF) shl 8) or (b[at + 1].toInt() and 0xFF)

        internal fun u32(b: ByteArray, at: Int): Long = (u16(b, at).toLong() shl 16) or u16(b, at + 2).toLong()
    }
}

/**
 * Turns H.264 RTP packets (RFC 6184, packetization mode 0 or 1: single NAL
 * units, STAP-A and FU-A) into Annex-B access units.
 *
 * Loss handling is deliberately simple: a gap in sequence numbers, a broken
 * fragment, or an over-long picture discards the picture it touched and every
 * picture after it until the next IDR picture, so the decoder never sees a
 * picture whose references are missing. The stream also starts at the first
 * IDR picture.
 *
 * SPS and PPS come from the SDP ([initialSps], [initialPps]) and are replaced
 * by any that arrive in-band; [Output.onFormat] reports each new pair before
 * the first access unit that uses it.
 *
 * Memory is bounded by [maxAccessUnitBytes] (one picture in progress) plus one
 * fragment buffer of the same size. Not thread-safe: feed it from one thread.
 */
class H264Depacketizer(
    private val output: Output,
    private val clockRate: Int = DEFAULT_CLOCK_RATE,
    initialSps: ByteArray? = null,
    initialPps: ByteArray? = null,
    private val maxAccessUnitBytes: Int = DEFAULT_MAX_ACCESS_UNIT_BYTES,
) {
    interface Output {
        fun onFormat(format: VideoFormat)
        fun onAccessUnit(unit: AccessUnit)
    }

    init {
        require(clockRate > 0) { "clock rate must be positive" }
        require(maxAccessUnitBytes > 0)
    }

    private var sps: ByteArray? = initialSps?.takeIf { validParameterSet(it, H264.NAL_SPS) }
    private var pps: ByteArray? = initialPps?.takeIf { validParameterSet(it, H264.NAL_PPS) }
    private var announced: VideoFormat? = null

    private var lastSequence = -1
    private var needKeyFrame = true

    // The access unit being collected.
    private val nals = ArrayList<ByteArray>()
    private var pendingBytes = 0
    private var pendingTimestamp = -1L
    private var pendingCorrupt = false
    private var pendingAfterGap = false

    // The FU-A fragment being collected.
    private var fragment = ByteArray(0)
    private var fragmentSize = 0
    private var fragmentActive = false

    // RTP timestamps, unwrapped to 64 bits from the first picture.
    private var lastTimestamp = -1L
    private var extendedTimestamp = 0L

    /** Packets lost (sequence gaps), for diagnostics. */
    var lostPackets: Long = 0
        private set

    /** Access units dropped because they were damaged or could not be decoded on their own. */
    var droppedAccessUnits: Long = 0
        private set

    /** Reports the SDP's parameter sets now, if both are known and not reported yet. */
    fun announceFormat() {
        val s = sps ?: return
        val p = pps ?: return
        if (announced?.let { it.sps.contentEquals(s) && it.pps.contentEquals(p) } == true) return
        val format = formatOf(s, p)
        announced = format
        output.onFormat(format)
    }

    /** Reports the current parameter sets again (for a new listener), or the SDP's if none were reported yet. */
    fun announceFormatAgain() {
        val format = announced ?: return announceFormat()
        output.onFormat(format)
    }

    fun push(packet: RtpPacket) {
        val order = trackSequence(packet.sequenceNumber)
        if (order == Order.LATE) return
        val gap = order == Order.GAP
        if (gap) {
            needKeyFrame = true
            fragmentActive = false
            // The picture in progress may have lost its tail: it is dropped when it ends.
            if (pendingTimestamp >= 0) pendingCorrupt = true
        }
        if (pendingTimestamp >= 0 && packet.timestamp != pendingTimestamp) {
            // The marker bit of the previous picture was lost or never sent.
            finishAccessUnit()
        }
        if (pendingTimestamp < 0) {
            pendingTimestamp = packet.timestamp
            // A picture that begins right after a gap may have lost its first packets.
            pendingAfterGap = gap
        }
        depacketize(packet.buffer, packet.payloadOffset, packet.payloadLength)
        if (packet.marker) finishAccessUnit()
    }

    private enum class Order { NEXT, GAP, LATE }

    private fun trackSequence(sequence: Int): Order {
        val previous = lastSequence
        if (previous < 0) {
            lastSequence = sequence
            return Order.NEXT
        }
        val forward = (sequence - previous) and 0xFFFF
        // A duplicate, or a packet older than one already used: too late to help.
        if (forward == 0 || forward >= 0x8000) return Order.LATE
        lastSequence = sequence
        if (forward == 1) return Order.NEXT
        lostPackets += forward - 1
        return Order.GAP
    }

    private fun depacketize(b: ByteArray, offset: Int, length: Int) {
        if (length < 1) return
        val header = b[offset].toInt() and 0xFF
        if (header and 0x80 != 0) { // forbidden_zero_bit: the sender says this NAL is damaged
            pendingCorrupt = true
            return
        }
        when (val type = header and 0x1F) {
            in 1..23 -> addNal(b, offset, length)
            H264.STAP_A -> {
                var at = offset + 1
                val end = offset + length
                while (at < end) {
                    if (at + 2 > end) {
                        pendingCorrupt = true
                        return
                    }
                    val size = RtpPacket.u16(b, at)
                    at += 2
                    if (size == 0 || at + size > end) {
                        pendingCorrupt = true
                        return
                    }
                    addNal(b, at, size)
                    at += size
                }
            }
            H264.FU_A -> fragmentUnit(b, offset, length)
            else -> {
                // STAP-B, MTAP and FU-B only exist in interleaved packetization mode; 0, 30, 31 are unassigned.
                if (type != 0) pendingCorrupt = true
            }
        }
    }

    private fun fragmentUnit(b: ByteArray, offset: Int, length: Int) {
        if (length < 2) {
            pendingCorrupt = true
            fragmentActive = false
            return
        }
        val indicator = b[offset].toInt() and 0xFF
        val fuHeader = b[offset + 1].toInt() and 0xFF
        val start = fuHeader and 0x80 != 0
        val end = fuHeader and 0x40 != 0
        if (start) {
            if (fragmentActive) pendingCorrupt = true // the previous fragment never ended
            fragmentActive = true
            fragmentSize = 0
            appendFragment(byteArrayOf(((indicator and 0xE0) or (fuHeader and 0x1F)).toByte()), 0, 1)
        } else if (!fragmentActive) {
            // A middle or end piece whose start is missing.
            pendingCorrupt = true
            return
        }
        if (!appendFragment(b, offset + 2, length - 2)) {
            pendingCorrupt = true
            fragmentActive = false
            return
        }
        if (end) {
            fragmentActive = false
            addNal(fragment, 0, fragmentSize)
        }
    }

    private fun appendFragment(b: ByteArray, offset: Int, length: Int): Boolean {
        val needed = fragmentSize + length
        if (needed > maxAccessUnitBytes) return false
        if (needed > fragment.size) {
            fragment = fragment.copyOf(maxOf(needed, minOf(maxAccessUnitBytes, maxOf(64 * 1024, fragment.size * 2))))
        }
        b.copyInto(fragment, fragmentSize, offset, offset + length)
        fragmentSize = needed
        return true
    }

    private fun addNal(b: ByteArray, offset: Int, length: Int) {
        if (length < 1) return
        if (pendingBytes + length + H264.START_CODE.size > maxAccessUnitBytes || nals.size >= MAX_NALS_PER_ACCESS_UNIT) {
            pendingCorrupt = true
            return
        }
        nals += b.copyOfRange(offset, offset + length)
        pendingBytes += length + H264.START_CODE.size
    }

    private fun finishAccessUnit() {
        val units = ArrayList(nals)
        val timestamp = pendingTimestamp
        val corrupt = pendingCorrupt || fragmentActive
        val afterGap = pendingAfterGap
        nals.clear()
        pendingBytes = 0
        pendingTimestamp = -1
        pendingCorrupt = false
        pendingAfterGap = false
        fragmentActive = false
        val presentationTimeUs = presentationTime(timestamp)
        if (units.isEmpty()) {
            if (corrupt) drop() // Every piece of the picture was damaged or lost.
            return
        }

        // Complete parameter sets are usable even when other parts of the picture were lost.
        var parametersChanged = false
        for (nal in units) {
            when (H264.nalType(nal)) {
                H264.NAL_SPS -> if (validParameterSet(nal, H264.NAL_SPS) && !nal.contentEquals(sps)) {
                    sps = nal
                    parametersChanged = true
                }
                H264.NAL_PPS -> if (validParameterSet(nal, H264.NAL_PPS) && !nal.contentEquals(pps)) {
                    pps = nal
                    parametersChanged = true
                }
            }
        }
        if (parametersChanged) {
            // A new SPS may change the picture size; start again from a keyframe that uses it.
            if (announced != null) needKeyFrame = true
        }

        if (corrupt) {
            drop()
            return
        }
        if (!units.any { H264.isVcl(H264.nalType(it)) }) {
            return // Parameter sets or SEI on their own: nothing to show, and nothing lost.
        }
        val isKeyFrame = units.any { H264.nalType(it) == H264.NAL_IDR }
        if (needKeyFrame) {
            if (!isKeyFrame) {
                drop()
                return
            }
            if (afterGap) {
                // Packets were lost just before this picture: only trust it if it starts at macroblock 0.
                val firstSlice = units.firstOrNull { H264.isVcl(H264.nalType(it)) }
                if (firstSlice == null || H264.firstMbInSlice(firstSlice) != 0) {
                    drop()
                    return
                }
            }
            val s = sps
            val p = pps
            if (s == null || p == null) {
                drop() // No parameter sets yet: a decoder could not start here.
                return
            }
            needKeyFrame = false
        }
        announceFormat()
        output.onAccessUnit(AccessUnit(annexB(units, isKeyFrame), presentationTimeUs, isKeyFrame))
    }

    /**
     * Pictures resume only at the next keyframe: the sender skipped some (a stream that froze and
     * was played again), so the next ones refer to pictures this side never got.
     */
    fun waitForKeyFrame() {
        needKeyFrame = true
    }

    private fun drop() {
        droppedAccessUnits++
        needKeyFrame = true
    }

    /** Annex-B bytes for [units]; keyframes get the current SPS and PPS if they lack them, after any leading AUD. */
    private fun annexB(units: List<ByteArray>, isKeyFrame: Boolean): ByteArray {
        val ordered = ArrayList<ByteArray>(units.size + 2)
        val hasSps = units.any { H264.nalType(it) == H264.NAL_SPS }
        val hasPps = units.any { H264.nalType(it) == H264.NAL_PPS }
        var insertAt = 0
        while (insertAt < units.size && H264.nalType(units[insertAt]) == H264.NAL_AUD) insertAt++
        ordered.addAll(units.subList(0, insertAt))
        if (isKeyFrame) {
            if (!hasSps) sps?.let { ordered += it }
            if (!hasPps) pps?.let { ordered += it }
        }
        ordered.addAll(units.subList(insertAt, units.size))
        val out = ByteArray(ordered.sumOf { it.size + H264.START_CODE.size })
        var at = 0
        for (nal in ordered) {
            H264.START_CODE.copyInto(out, at, 0, H264.START_CODE.size)
            at += H264.START_CODE.size
            nal.copyInto(out, at, 0, nal.size)
            at += nal.size
        }
        return out
    }

    private fun presentationTime(timestamp: Long): Long {
        if (lastTimestamp < 0) {
            lastTimestamp = timestamp
            extendedTimestamp = 0
        } else {
            // Signed 32-bit difference, so the 32-bit RTP clock may wrap.
            extendedTimestamp += (timestamp - lastTimestamp).toInt().toLong()
            lastTimestamp = timestamp
        }
        return extendedTimestamp * 1_000_000L / clockRate
    }

    private fun formatOf(s: ByteArray, p: ByteArray): VideoFormat {
        val info = try {
            H264.parseSps(s)
        } catch (malformed: IllegalArgumentException) {
            null
        }
        return VideoFormat(
            sps = s,
            pps = p,
            width = info?.width,
            height = info?.height,
            frameRate = info?.frameRate,
            pixelAspectRatio = info?.pixelAspectRatio ?: 1f,
        )
    }

    private fun validParameterSet(nal: ByteArray, type: Int): Boolean =
        nal.size in 2..H264.MAX_PARAMETER_SET_BYTES && H264.nalType(nal) == type && nal[0].toInt() and 0x80 == 0

    companion object {
        const val DEFAULT_CLOCK_RATE = 90_000

        /** A 1080p keyframe from a printer camera is a few hundred KB; 4 MiB leaves room without letting a broken stream grow forever. */
        const val DEFAULT_MAX_ACCESS_UNIT_BYTES = 4 * 1024 * 1024
        private const val MAX_NALS_PER_ACCESS_UNIT = 4096
    }
}
