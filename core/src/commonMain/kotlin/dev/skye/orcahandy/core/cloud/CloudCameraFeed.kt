package dev.skye.orcahandy.core.cloud

import dev.skye.orcahandy.core.lan.camera.AccessUnit
import dev.skye.orcahandy.core.lan.camera.AnnexB
import dev.skye.orcahandy.core.lan.camera.CameraListener
import dev.skye.orcahandy.core.lan.camera.VideoFormat

/**
 * Turns samples from Bambu's camera library (H.264 Annex-B access units with
 * SPS and PPS in-band) into what the
 * app's camera view eats: a [VideoFormat] whenever the parameter sets change,
 * then access units, starting at the first keyframe.
 */
class CloudCameraFeed(private val listener: CameraListener) {
    private var format: VideoFormat? = null
    private var started = false

    fun onSample(data: ByteArray, presentationTimeUs: Long, keyFrame: Boolean) {
        val key = keyFrame || AnnexB.isKeyFrame(data)
        if (key || format == null) {
            AnnexB.formatOf(data)?.let { found ->
                if (!found.hasSameParameterSets(format)) {
                    format = found
                    listener.onFormat(found)
                }
            }
        }
        if (format == null) return // nothing can be decoded before the parameter sets
        if (!started && !key) return
        started = true
        listener.onAccessUnit(AccessUnit(data, presentationTimeUs, key))
    }
}
