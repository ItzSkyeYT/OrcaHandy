package dev.skye.orcahandy.core.lan.camera

/** What the sequence parameter set says about the picture. */
data class SpsInfo(
    val profileIdc: Int,
    val levelIdc: Int,
    /** Displayed width after cropping. */
    val width: Int,
    /** Displayed height after cropping. */
    val height: Int,
    /** From the VUI timing information, when present. */
    val frameRate: Double?,
    val sarWidth: Int = 1,
    val sarHeight: Int = 1,
) {
    val pixelAspectRatio: Float get() = if (sarWidth > 0 && sarHeight > 0) sarWidth.toFloat() / sarHeight else 1f
}

/** Small H.264 (ITU-T H.264 / RFC 6184) helpers: NAL types, SPS parsing, slice headers. */
object H264 {
    const val NAL_SLICE = 1
    const val NAL_IDR = 5
    const val NAL_SEI = 6
    const val NAL_SPS = 7
    const val NAL_PPS = 8
    const val NAL_AUD = 9
    const val STAP_A = 24
    const val FU_A = 28

    val START_CODE: ByteArray = byteArrayOf(0, 0, 0, 1)

    /** Largest SPS or PPS accepted from the SDP or the stream; real ones are tens of bytes. */
    const val MAX_PARAMETER_SET_BYTES = 4096

    fun nalType(header: Byte): Int = header.toInt() and 0x1F

    fun nalType(nal: ByteArray): Int = if (nal.isEmpty()) -1 else nalType(nal[0])

    /** Slices of a picture (coded slice, partitions, IDR). */
    fun isVcl(type: Int): Boolean = type in NAL_SLICE..NAL_IDR

    /**
     * Parses an SPS NAL unit (with its one-byte header, without a start code).
     *
     * @throws IllegalArgumentException when the SPS is malformed or describes an implausible picture.
     */
    fun parseSps(nal: ByteArray): SpsInfo {
        require(nal.size in 4..MAX_PARAMETER_SET_BYTES) { "SPS has an implausible size" }
        require(nalType(nal) == NAL_SPS) { "not an SPS" }
        val bits = BitReader(unescapeRbsp(nal, 1))
        val profileIdc = bits.bits(8)
        bits.bits(8) // constraint flags and reserved bits
        val levelIdc = bits.bits(8)
        bits.ue() // seq_parameter_set_id
        var chromaFormatIdc = 1
        var separateColourPlane = false
        if (profileIdc in HIGH_PROFILES) {
            chromaFormatIdc = bits.ue()
            require(chromaFormatIdc in 0..3) { "bad chroma_format_idc" }
            if (chromaFormatIdc == 3) separateColourPlane = bits.flag()
            bits.ue() // bit_depth_luma_minus8
            bits.ue() // bit_depth_chroma_minus8
            bits.flag() // qpprime_y_zero_transform_bypass_flag
            if (bits.flag()) { // seq_scaling_matrix_present_flag
                val lists = if (chromaFormatIdc != 3) 8 else 12
                for (i in 0 until lists) {
                    if (bits.flag()) skipScalingList(bits, if (i < 6) 16 else 64)
                }
            }
        }
        bits.ue() // log2_max_frame_num_minus4
        when (bits.ue()) { // pic_order_cnt_type
            0 -> bits.ue() // log2_max_pic_order_cnt_lsb_minus4
            1 -> {
                bits.flag() // delta_pic_order_always_zero_flag
                bits.se() // offset_for_non_ref_pic
                bits.se() // offset_for_top_to_bottom_field
                val cycle = bits.ue()
                require(cycle <= 255) { "bad num_ref_frames_in_pic_order_cnt_cycle" }
                repeat(cycle) { bits.se() }
            }
            2 -> Unit
            else -> throw IllegalArgumentException("bad pic_order_cnt_type")
        }
        bits.ue() // max_num_ref_frames
        bits.flag() // gaps_in_frame_num_value_allowed_flag
        val widthInMbs = bits.ue() + 1
        val heightInMapUnits = bits.ue() + 1
        val frameMbsOnly = bits.flag()
        if (!frameMbsOnly) bits.flag() // mb_adaptive_frame_field_flag
        bits.flag() // direct_8x8_inference_flag
        var cropLeft = 0
        var cropRight = 0
        var cropTop = 0
        var cropBottom = 0
        if (bits.flag()) { // frame_cropping_flag
            cropLeft = bits.ue()
            cropRight = bits.ue()
            cropTop = bits.ue()
            cropBottom = bits.ue()
        }
        val fieldFactor = if (frameMbsOnly) 1 else 2
        val chromaArrayType = if (separateColourPlane) 0 else chromaFormatIdc
        val subWidthC = if (chromaFormatIdc == 3) 1 else 2
        val subHeightC = if (chromaFormatIdc == 1) 2 else 1
        val cropUnitX = if (chromaArrayType == 0) 1 else subWidthC
        val cropUnitY = if (chromaArrayType == 0) fieldFactor else subHeightC * fieldFactor
        val width = widthInMbs.toLong() * 16 - cropUnitX.toLong() * (cropLeft.toLong() + cropRight)
        val height = heightInMapUnits.toLong() * 16 * fieldFactor - cropUnitY.toLong() * (cropTop.toLong() + cropBottom)
        require(width in MIN_DIMENSION..MAX_DIMENSION && height in MIN_DIMENSION..MAX_DIMENSION) { "implausible picture size" }

        var sarWidth = 1
        var sarHeight = 1
        var frameRate: Double? = null
        if (bits.flag()) { // vui_parameters_present_flag
            if (bits.flag()) { // aspect_ratio_info_present_flag
                val idc = bits.bits(8)
                if (idc == EXTENDED_SAR) {
                    sarWidth = bits.bits(16)
                    sarHeight = bits.bits(16)
                } else if (idc in 1 until SAR_TABLE.size) {
                    sarWidth = SAR_TABLE[idc].first
                    sarHeight = SAR_TABLE[idc].second
                }
                if (sarWidth == 0 || sarHeight == 0) {
                    sarWidth = 1
                    sarHeight = 1
                }
            }
            if (bits.flag()) bits.flag() // overscan_info_present_flag, overscan_appropriate_flag
            if (bits.flag()) { // video_signal_type_present_flag
                bits.bits(3) // video_format
                bits.flag() // video_full_range_flag
                if (bits.flag()) bits.bits(24) // colour_description_present_flag, three 8-bit fields
            }
            if (bits.flag()) { // chroma_loc_info_present_flag
                bits.ue()
                bits.ue()
            }
            if (bits.flag()) { // timing_info_present_flag
                val unitsInTick = bits.bits(32).toLong() and 0xFFFFFFFFL
                val timeScale = bits.bits(32).toLong() and 0xFFFFFFFFL
                // One frame is two ticks (two fields) in H.264's timing model.
                if (unitsInTick > 0 && timeScale > 0) {
                    frameRate = (timeScale.toDouble() / (2.0 * unitsInTick)).takeIf { it in 0.1..1000.0 }
                }
            }
        }
        return SpsInfo(profileIdc, levelIdc, width.toInt(), height.toInt(), frameRate, sarWidth, sarHeight)
    }

    /** `first_mb_in_slice` of a slice NAL unit, or null when it cannot be read. 0 means the slice starts the picture. */
    fun firstMbInSlice(nal: ByteArray): Int? {
        if (nal.size < 2 || !isVcl(nalType(nal))) return null
        return try {
            BitReader(unescapeRbsp(nal, 1, limit = 16)).ue()
        } catch (malformed: IllegalArgumentException) {
            null
        }
    }

    /** Removes emulation-prevention bytes (`00 00 03` becomes `00 00`) from [from] on, reading at most [limit] bytes. */
    fun unescapeRbsp(nal: ByteArray, from: Int, limit: Int = Int.MAX_VALUE): ByteArray {
        val end = if (limit == Int.MAX_VALUE) nal.size else minOf(nal.size, from + limit)
        val out = ByteArray((end - from).coerceAtLeast(0))
        var size = 0
        var zeros = 0
        for (i in from until end) {
            val b = nal[i].toInt() and 0xFF
            if (zeros >= 2 && b == 3) {
                zeros = 0
                continue
            }
            out[size++] = b.toByte()
            zeros = if (b == 0) zeros + 1 else 0
        }
        return out.copyOf(size)
    }

    private fun skipScalingList(bits: BitReader, size: Int) {
        var last = 8
        var next = 8
        for (j in 0 until size) {
            if (next != 0) {
                val delta = bits.se()
                require(delta in -128..127) { "bad delta_scale" }
                next = (last + delta + 256) % 256
            }
            last = if (next == 0) last else next
        }
    }

    private const val MIN_DIMENSION = 16L
    private const val MAX_DIMENSION = 8192L
    private const val EXTENDED_SAR = 255

    /** Profiles whose SPS carries chroma format, bit depth and scaling matrices. */
    private val HIGH_PROFILES = setOf(100, 110, 122, 244, 44, 83, 86, 118, 128, 138, 139, 134, 135)

    /** Table E-1: sample aspect ratios by aspect_ratio_idc (index 0 is unspecified). */
    private val SAR_TABLE = listOf(
        1 to 1, 1 to 1, 12 to 11, 10 to 11, 16 to 11, 40 to 33, 24 to 11, 20 to 11, 32 to 11,
        80 to 33, 18 to 11, 15 to 11, 64 to 33, 160 to 99, 4 to 3, 3 to 2, 2 to 1,
    )
}

/** Reads bits most-significant first, with Exp-Golomb codes. Throws IllegalArgumentException past the end. */
internal class BitReader(private val data: ByteArray) {
    private var position = 0

    fun bit(): Int {
        require(position < data.size * 8) { "ran past the end of the bitstream" }
        val value = (data[position ushr 3].toInt() ushr (7 - (position and 7))) and 1
        position++
        return value
    }

    fun flag(): Boolean = bit() == 1

    /** Up to 32 bits as an unsigned value in an Int (32 bits come back as the raw bit pattern). */
    fun bits(count: Int): Int {
        require(count in 0..32)
        var value = 0
        repeat(count) { value = (value shl 1) or bit() }
        return value
    }

    /** Unsigned Exp-Golomb. Values above 2^31 - 2 are rejected as malformed. */
    fun ue(): Int {
        var leadingZeros = 0
        while (bit() == 0) {
            leadingZeros++
            require(leadingZeros <= 30) { "Exp-Golomb code too long" }
        }
        return ((1 shl leadingZeros) - 1) + bits(leadingZeros)
    }

    /** Signed Exp-Golomb. */
    fun se(): Int {
        val code = ue()
        return if (code and 1 == 1) (code + 1) / 2 else -(code / 2)
    }
}
