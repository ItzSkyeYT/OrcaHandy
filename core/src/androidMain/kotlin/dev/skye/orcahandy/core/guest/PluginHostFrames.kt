package dev.skye.orcahandy.core.guest

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * Framing of the plugin-host protocol: a
 * 4-byte big-endian length, then that many bytes of UTF-8 JSON.
 */
object PluginHostFrames {
    const val MAX_FRAME = 1 shl 20

    fun write(out: OutputStream, payload: ByteArray) {
        require(payload.size <= MAX_FRAME) { "frame too large: ${payload.size} bytes" }
        val n = payload.size
        out.write(byteArrayOf((n ushr 24).toByte(), (n ushr 16).toByte(), (n ushr 8).toByte(), n.toByte()))
        out.write(payload)
        out.flush()
    }

    /** Media frames have bit 31 of the length set (plugin-host to app only). */
    private const val MEDIA_FLAG = 0x80000000.toInt()
    const val MAX_MEDIA = 8 shl 20
    private const val MEDIA_HEADER = 10

    /** One frame from plugin-host: a JSON message, or a media sample (camera video). */
    sealed interface Frame {
        class Message(val json: ByteArray) : Frame

        /** kind 1 is video; flags bit 0 is a keyframe; data is H.264 Annex-B. */
        class Media(val kind: Int, val flags: Int, val presentationTimeUs: Long, val data: ByteArray) : Frame {
            val isKeyFrame: Boolean get() = flags and 1 != 0
        }
    }

    /** Reads a JSON message or a media frame; null on a clean end of stream. */
    fun readAny(input: InputStream): Frame? {
        val header = ByteArray(4)
        val got = readFully(input, header)
        if (got == 0) return null
        if (got < header.size) throw IOException("truncated frame header")
        val word = ((header[0].toInt() and 0xff) shl 24) or ((header[1].toInt() and 0xff) shl 16) or
            ((header[2].toInt() and 0xff) shl 8) or (header[3].toInt() and 0xff)
        if (word and MEDIA_FLAG == 0) {
            if (word > MAX_FRAME) throw IOException("frame too large: $word bytes")
            val payload = ByteArray(word)
            if (readFully(input, payload) < word) throw IOException("truncated frame")
            return Frame.Message(payload)
        }
        val size = word and MEDIA_FLAG.inv()
        if (size < MEDIA_HEADER || size > MAX_MEDIA + MEDIA_HEADER) throw IOException("bad media frame: $size bytes")
        val body = ByteArray(size)
        if (readFully(input, body) < size) throw IOException("truncated media frame")
        var pts = 0L
        for (i in 2 until MEDIA_HEADER) pts = (pts shl 8) or (body[i].toLong() and 0xff)
        return Frame.Media(body[0].toInt() and 0xff, body[1].toInt() and 0xff, pts, body.copyOfRange(MEDIA_HEADER, size))
    }

    /** Returns null on a clean end of stream before a frame starts. */
    fun read(input: InputStream): ByteArray? {
        val header = ByteArray(4)
        val got = readFully(input, header)
        if (got == 0) return null
        if (got < header.size) throw IOException("truncated frame header")
        val size = ((header[0].toInt() and 0xff) shl 24) or
            ((header[1].toInt() and 0xff) shl 16) or
            ((header[2].toInt() and 0xff) shl 8) or
            (header[3].toInt() and 0xff)
        if (size < 0 || size > MAX_FRAME) throw IOException("frame too large: $size bytes")
        val payload = ByteArray(size)
        if (readFully(input, payload) < size) throw IOException("truncated frame")
        return payload
    }

    private fun readFully(input: InputStream, buffer: ByteArray): Int {
        var done = 0
        while (done < buffer.size) {
            val n = input.read(buffer, done, buffer.size - done)
            if (n < 0) break
            done += n
        }
        return done
    }
}
