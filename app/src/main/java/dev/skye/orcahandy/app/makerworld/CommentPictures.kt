package dev.skye.orcahandy.app.makerworld

import dev.skye.orcahandy.core.log.OrcaLog
import dev.skye.orcahandy.core.log.Redact
import dev.skye.orcahandy.core.log.logFailure
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.net.Uri
import android.util.Log
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.roundToInt

/**
 * Pictures from the phone for a comment, a reply or a rating: each one made a plain JPEG (its long edge 2560 px at most,
 * quality 88; turned upright, and nothing of the photo's own details, its place included, goes along), then put at the
 * address MakerWorld gave for it, as its site does.
 */
object CommentPictures {
    const val LONG_EDGE = 2560
    const val QUALITY = 88

    /** The size a picture of [w] × [h] is brought down to: its long edge [max] at most, its shape kept. */
    fun fit(w: Int, h: Int, max: Int = LONG_EDGE): Pair<Int, Int> {
        if (w <= max && h <= max) return w to h
        val k = max.toDouble() / maxOf(w, h)
        return maxOf(1, (w * k).roundToInt()) to maxOf(1, (h * k).roundToInt())
    }

    /** The size for a small square picture of [w] × [h]: its short edge [side] (never larger than it is). */
    fun cover(w: Int, h: Int, side: Int): Pair<Int, Int> {
        if (minOf(w, h) <= side) return w to h
        val k = side.toDouble() / minOf(w, h)
        return maxOf(1, (w * k).roundToInt()) to maxOf(1, (h * k).roundToInt())
    }

    /** [uri] as the JPEG that goes up; null when it couldn't be read. Off the main thread: it's a whole photo. */
    fun jpeg(context: Context, uri: Uri): ByteArray? = runCatching {
        val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
            val (w, h) = fit(info.size.width, info.size.height)
            decoder.setTargetSize(w, h)
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
        // A picture that can be see-through (a PNG) on white: a JPEG has no see-through, and it would go black.
        val flat = if (!bitmap.hasAlpha()) bitmap else Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888).also { out ->
            Canvas(out).apply { drawColor(android.graphics.Color.WHITE); drawBitmap(bitmap, 0f, 0f, null) }
            bitmap.recycle()
        }
        ByteArrayOutputStream().use { out ->
            flat.compress(Bitmap.CompressFormat.JPEG, QUALITY, out)
            flat.recycle()
            out.toByteArray()
        }
    }.onFailure { Log.i(TAG, "a picture from the phone didn't read: ${it.javaClass.simpleName}") }.logFailure(TAG, "reading a picture from the phone").getOrNull()

    /** A small picture of [uri] for the composer, its short edge [px]; null when it couldn't be read. */
    fun thumb(context: Context, uri: Uri, px: Int): Bitmap? = runCatching {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
            val (w, h) = cover(info.size.width, info.size.height, px)
            decoder.setTargetSize(w, h)
        }
    }.logFailure(TAG, "reading a picture's thumbnail").getOrNull()

    /**
     * [bytes] put at [url], the signed address MakerWorld gave for [name], with the headers its site sends (no cookie: the
     * address itself is the permission). True when it took.
     */
    fun put(url: String, name: String, bytes: ByteArray): Boolean {
        val u = runCatching { URL(url) }.logFailure(TAG, "reading a picture's upload address").getOrNull() ?: return false
        if (u.protocol != "https") { OrcaLog.w(TAG, "PUT ${Redact.path(url)} not sent: not https"); return false }
        val c = runCatching { u.openConnection() as HttpURLConnection }.logFailure(TAG, "opening ${Redact.path(url)}").getOrNull() ?: return false
        val began = System.currentTimeMillis()
        return try {
            c.requestMethod = "PUT"
            c.doOutput = true
            c.instanceFollowRedirects = false
            c.useCaches = false
            c.connectTimeout = 15_000
            c.readTimeout = 60_000
            c.setFixedLengthStreamingMode(bytes.size)
            c.setRequestProperty("Content-Type", "image/jpeg")
            c.setRequestProperty("Content-Disposition", "attachment; filename=\"$name\"")
            c.outputStream.use { it.write(bytes) }
            val code = c.responseCode
            if (code !in 200..299) {
                Log.i(TAG, "a picture's upload answered $code")
                runCatching { c.errorStream?.use { it.readBytes() } }
            }
            val line = "PUT ${Redact.path(url)}: $code in ${System.currentTimeMillis() - began} ms, ${bytes.size} bytes sent"
            if (code in 200..299) OrcaLog.i(TAG, line) else OrcaLog.w(TAG, line)
            code in 200..299
        } catch (e: Exception) {
            Log.i(TAG, "a picture's upload failed: ${e.javaClass.simpleName}")
            OrcaLog.failed(TAG, "PUT ${Redact.path(url)} (${System.currentTimeMillis() - began} ms)", e)
            false
        } finally {
            c.disconnect()
        }
    }

    private const val TAG = "OrcaMakerWorld"
}
