@file:OptIn(ExperimentalForeignApi::class)

package dev.skye.orcahandy.ios

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import dev.skye.orcahandy.core.lan.camera.AccessUnit
import dev.skye.orcahandy.core.lan.camera.AnnexB
import dev.skye.orcahandy.core.lan.camera.H264
import dev.skye.orcahandy.core.lan.camera.VideoFormat
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.CPointerVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.StableRef
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.asStableRef
import kotlinx.cinterop.convert
import kotlinx.cinterop.cValue
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.set
import kotlinx.cinterop.staticCFunction
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFDictionarySetValue
import platform.CoreFoundation.CFNumberCreate
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.kCFNumberSInt32Type
import platform.CoreFoundation.kCFTypeDictionaryKeyCallBacks
import platform.CoreFoundation.kCFTypeDictionaryValueCallBacks
import platform.CoreMedia.CMBlockBufferCreateWithMemoryBlock
import platform.CoreMedia.CMBlockBufferRefVar
import platform.CoreMedia.CMBlockBufferReplaceDataBytes
import platform.CoreMedia.CMFormatDescriptionRef
import platform.CoreMedia.CMFormatDescriptionRefVar
import platform.CoreMedia.CMSampleBufferCreateReady
import platform.CoreMedia.CMSampleBufferRefVar
import platform.CoreMedia.CMTime
import platform.CoreMedia.CMVideoFormatDescriptionCreateFromH264ParameterSets
import platform.CoreVideo.CVImageBufferRef
import platform.CoreVideo.CVPixelBufferGetBaseAddress
import platform.CoreVideo.CVPixelBufferGetBytesPerRow
import platform.CoreVideo.CVPixelBufferGetHeight
import platform.CoreVideo.CVPixelBufferGetWidth
import platform.CoreVideo.CVPixelBufferLockBaseAddress
import platform.CoreVideo.CVPixelBufferUnlockBaseAddress
import platform.CoreVideo.kCVPixelBufferLock_ReadOnly
import platform.CoreVideo.kCVPixelBufferPixelFormatTypeKey
import platform.CoreVideo.kCVPixelFormatType_32BGRA
import platform.VideoToolbox.VTDecodeInfoFlags
import platform.VideoToolbox.VTDecompressionOutputCallbackRecord
import platform.VideoToolbox.VTDecompressionSessionCreate
import platform.VideoToolbox.VTDecompressionSessionDecodeFrame
import platform.VideoToolbox.VTDecompressionSessionInvalidate
import platform.VideoToolbox.VTDecompressionSessionRef
import platform.VideoToolbox.VTDecompressionSessionRefVar
import platform.darwin.OSStatus
import platform.posix.memcpy
import platform.posix.size_tVar
import platform.posix.uint8_tVar

/**
 * H.264 to pictures on iOS, with Apple's VideoToolbox (Android uses MediaCodec): the parameter sets make the
 * session, each access unit (Annex B, as the depacketizer gives it) goes in as AVCC, and each decoded frame comes
 * out as a Compose ImageBitmap through [onFrame] (on VideoToolbox's thread). Software decoding where there is no
 * hardware decoder, as in a macOS VM. (OrcaHandy on iOS.)
 */
class H264Decoder(private val onFrame: (ImageBitmap) -> Unit) : AutoCloseable {
    private var format: VideoFormat? = null
    private var description: CMFormatDescriptionRef? = null
    private var session: VTDecompressionSessionRef? = null
    private val self = StableRef.create(this)
    var errors = 0
        private set

    /** (Re)makes the session for [next]'s parameter sets; the same ones keep the session. */
    fun configure(next: VideoFormat) {
        if (next.hasSameParameterSets(format) && session != null) return
        release()
        format = next
        memScoped {
            val sets = allocArray<CPointerVar<uint8_tVar>>(2)
            val sizes = allocArray<size_tVar>(2)
            val sps = next.sps
            val pps = next.pps
            sps.usePinned { spsPin ->
                pps.usePinned { ppsPin ->
                    sets[0] = spsPin.addressOf(0).reinterpret()
                    sets[1] = ppsPin.addressOf(0).reinterpret()
                    sizes[0] = sps.size.convert()
                    sizes[1] = pps.size.convert()
                    val out = alloc<CMFormatDescriptionRefVar>()
                    val status = CMVideoFormatDescriptionCreateFromH264ParameterSets(null, 2u, sets, sizes, 4, out.ptr)
                    if (status != 0) {
                        errors++
                        return
                    }
                    description = out.value
                }
            }
            val attributes = CFDictionaryCreateMutable(null, 1, kCFTypeDictionaryKeyCallBacks.ptr, kCFTypeDictionaryValueCallBacks.ptr)
            val pixelFormat = alloc<platform.posix.int32_tVar>().apply { value = kCVPixelFormatType_32BGRA.toInt() }
            val number = CFNumberCreate(null, kCFNumberSInt32Type, pixelFormat.ptr)
            CFDictionarySetValue(attributes, kCVPixelBufferPixelFormatTypeKey, number)
            val callback = alloc<VTDecompressionOutputCallbackRecord>().apply {
                decompressionOutputCallback = staticCFunction(::decoded)
                decompressionOutputRefCon = self.asCPointer()
            }
            val out = alloc<VTDecompressionSessionRefVar>()
            val status = VTDecompressionSessionCreate(null, description, null, attributes, callback.ptr, out.ptr)
            CFRelease(number)
            CFRelease(attributes)
            if (status != 0) {
                errors++
                return
            }
            session = out.value
        }
    }

    /** Decodes one access unit; its frame comes through [onFrame]. */
    fun decode(unit: AccessUnit) {
        val current = session ?: return
        // AVCC: each NAL unit with a 4-byte length instead of a start code; parameter sets travel in the format.
        val nals = AnnexB.nals(unit.data).filter { H264.nalType(it) != 7 && H264.nalType(it) != 8 }
        if (nals.isEmpty()) return
        val size = nals.sumOf { it.size + 4 }
        val avcc = ByteArray(size)
        var at = 0
        for (nal in nals) {
            avcc[at] = (nal.size ushr 24).toByte()
            avcc[at + 1] = (nal.size ushr 16).toByte()
            avcc[at + 2] = (nal.size ushr 8).toByte()
            avcc[at + 3] = nal.size.toByte()
            nal.copyInto(avcc, at + 4)
            at += nal.size + 4
        }
        memScoped {
            val block = alloc<CMBlockBufferRefVar>()
            if (CMBlockBufferCreateWithMemoryBlock(null, null, size.convert(), null, null, 0u, size.convert(), 0u, block.ptr) != 0) return
            avcc.usePinned { CMBlockBufferReplaceDataBytes(it.addressOf(0), block.value, 0u, size.convert()) }
            val sizes = alloc<size_tVar>().apply { value = size.convert() }
            val sample = alloc<CMSampleBufferRefVar>()
            val made = CMSampleBufferCreateReady(null, block.value, description, 1, 0, null, 1, sizes.ptr, sample.ptr)
            CFRelease(block.value)
            if (made != 0) return
            val status = VTDecompressionSessionDecodeFrame(current, sample.value, 0u, null, null)
            CFRelease(sample.value)
            if (status != 0) errors++
        }
    }

    internal fun deliver(buffer: CVImageBufferRef?) {
        val pixels = buffer ?: return
        CVPixelBufferLockBaseAddress(pixels, kCVPixelBufferLock_ReadOnly)
        try {
            val width = CVPixelBufferGetWidth(pixels).toInt()
            val height = CVPixelBufferGetHeight(pixels).toInt()
            val rowBytes = CVPixelBufferGetBytesPerRow(pixels).toInt()
            val base = CVPixelBufferGetBaseAddress(pixels) ?: return
            val bytes = ByteArray(rowBytes * height)
            bytes.usePinned { memcpy(it.addressOf(0), base, bytes.size.convert()) }
            val image = Image.makeRaster(ImageInfo(width, height, ColorType.BGRA_8888, ColorAlphaType.PREMUL), bytes, rowBytes)
            onFrame(image.toComposeImageBitmap())
        } finally {
            CVPixelBufferUnlockBaseAddress(pixels, kCVPixelBufferLock_ReadOnly)
        }
    }

    private fun release() {
        session?.let {
            VTDecompressionSessionInvalidate(it)
            CFRelease(it)
        }
        session = null
        description?.let { CFRelease(it) }
        description = null
    }

    override fun close() {
        release()
        self.dispose()
    }
}

@Suppress("UNUSED_PARAMETER")
private fun decoded(
    refCon: COpaquePointer?,
    frameRefCon: COpaquePointer?,
    status: OSStatus,
    flags: VTDecodeInfoFlags,
    image: CVImageBufferRef?,
    pts: kotlinx.cinterop.CValue<CMTime>,
    duration: kotlinx.cinterop.CValue<CMTime>,
) {
    if (status != 0 || refCon == null) return
    runCatching { refCon.asStableRef<H264Decoder>().get().deliver(image) }
}

