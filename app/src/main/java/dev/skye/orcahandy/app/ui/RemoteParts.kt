package dev.skye.orcahandy.app.ui

import dev.skye.orcahandy.core.camera.HttpCameraClient
import java.io.ByteArrayInputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream

/**
 * One answer to a Cam's "get" over its link ([dev.skye.orcahandy.camcore.remote.RemoteControl]): its HTTP status,
 * and its words, or a piece of a video and the whole video's size.
 */
class RemotePart(val status: Int, val text: String?, val bytes: ByteArray, val size: Long)

/**
 * An answer over a Cam's link as an HTTP one, so the timelapse fetch reads it as it reads the Cam at home: words come
 * whole; a video's first piece is [first], the next ones come from [next] (asked at an offset) as the body is read.
 * Throws when there was no answer at all.
 */
internal fun remoteResponse(first: RemotePart?, next: (offset: Long) -> RemotePart?): HttpCameraClient.Response {
    first ?: throw IOException("the Cam didn't answer over the link")
    val body: InputStream = if (first.text != null) ByteArrayInputStream(first.text.toByteArray(Charsets.UTF_8)) else RemotePieces(first, next)
    return HttpCameraClient.Response(first.status, emptyMap(), body, Closeable { })
}

/** A video over the link, a megabyte at a time: the next piece is asked for once this one is read, three tries each. */
internal class RemotePieces(first: RemotePart, private val next: (offset: Long) -> RemotePart?) : InputStream() {
    private val size = first.size
    private var buffer = first.bytes
    private var at = 0
    private var offset = first.bytes.size.toLong()

    private fun more(): Boolean {
        if (size in 0..offset || (size < 0 && buffer.isEmpty())) return false
        repeat(TRIES) {
            val part = next(offset)
            if (part != null && part.text == null) {
                buffer = part.bytes
                at = 0
                offset += part.bytes.size
                return part.bytes.isNotEmpty()
            }
        }
        throw IOException("a piece of the video didn't come over the link (at $offset of $size bytes)")
    }

    override fun read(): Int {
        if (at >= buffer.size && !more()) return -1
        return buffer[at++].toInt() and 0xFF
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        if (at >= buffer.size && !more()) return -1
        val n = minOf(len, buffer.size - at)
        buffer.copyInto(b, off, at, at + n)
        at += n
        return n
    }

    private companion object {
        const val TRIES = 3
    }
}
