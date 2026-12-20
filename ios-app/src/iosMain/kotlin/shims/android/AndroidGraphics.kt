// android.graphics on iOS: a Bitmap that is a Compose ImageBitmap, Android's HSV colour maths, and typefaces
// that fall back to the system font. (OrcaHandy on iOS.)
package android.graphics

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image

class Bitmap(val image: ImageBitmap) {
    val width: Int get() = image.width
    val height: Int get() = image.height

    enum class CompressFormat { JPEG, PNG, WEBP }

    /** Encodes the picture (JPEG or PNG), as Bitmap.compress writes to its stream. */
    fun encode(format: CompressFormat, quality: Int): ByteArray? {
        val skia = org.jetbrains.skia.Bitmap()
        val info = org.jetbrains.skia.ImageInfo.makeN32Premul(width, height)
        skia.allocPixels(info)
        val pixels = IntArray(width * height)
        image.readPixels(pixels)
        val bytes = ByteArray(pixels.size * 4)
        for (i in pixels.indices) {
            val p = pixels[i]
            bytes[i * 4] = (p and 0xFF).toByte()
            bytes[i * 4 + 1] = ((p shr 8) and 0xFF).toByte()
            bytes[i * 4 + 2] = ((p shr 16) and 0xFF).toByte()
            bytes[i * 4 + 3] = ((p shr 24) and 0xFF).toByte()
        }
        skia.installPixels(info, bytes, width * 4)
        val kind = if (format == CompressFormat.PNG) EncodedImageFormat.PNG else EncodedImageFormat.JPEG
        return Image.makeFromBitmap(skia).encodeToData(kind, quality)?.bytes
    }

    fun recycle() = Unit

    /** Bitmap.compress, writing the encoded picture to [out]. */
    fun compress(format: CompressFormat, quality: Int, out: java.io.OutputStream): Boolean {
        val bytes = encode(format, quality) ?: return false
        out.write(bytes)
        return true
    }
}

object BitmapFactory {
    fun decodeByteArray(data: ByteArray, offset: Int, length: Int): Bitmap? = runCatching {
        Bitmap(Image.makeFromEncoded(data.copyOfRange(offset, offset + length)).toComposeImageBitmap())
    }.getOrNull()

    fun decodeFile(path: String): Bitmap? = runCatching { java.io.File(path).readBytes() }.getOrNull()?.let { decodeByteArray(it, 0, it.size) }
}

object Color {
    const val BLACK = -0x1000000
    const val WHITE = -0x1
    const val TRANSPARENT = 0

    fun argb(alpha: Int, red: Int, green: Int, blue: Int): Int = (alpha shl 24) or (red shl 16) or (green shl 8) or blue
    fun rgb(red: Int, green: Int, blue: Int): Int = argb(255, red, green, blue)
    fun alpha(color: Int): Int = color ushr 24
    fun red(color: Int): Int = (color shr 16) and 0xFF
    fun green(color: Int): Int = (color shr 8) and 0xFF
    fun blue(color: Int): Int = color and 0xFF

    fun parseColor(text: String): Int {
        val hex = text.removePrefix("#")
        val value = hex.toLong(16).toInt()
        return if (hex.length == 6) value or (0xFF shl 24) else value
    }

    /** Android's RGBToHSV: hue in degrees, saturation and value 0..1. */
    fun RGBToHSV(red: Int, green: Int, blue: Int, hsv: FloatArray) {
        val r = red / 255f
        val g = green / 255f
        val b = blue / 255f
        val max = maxOf(r, g, b)
        val min = minOf(r, g, b)
        val delta = max - min
        var hue = when {
            delta == 0f -> 0f
            max == r -> 60f * (((g - b) / delta) % 6f)
            max == g -> 60f * (((b - r) / delta) + 2f)
            else -> 60f * (((r - g) / delta) + 4f)
        }
        if (hue < 0f) hue += 360f
        hsv[0] = hue
        hsv[1] = if (max == 0f) 0f else delta / max
        hsv[2] = max
    }

    fun colorToHSV(color: Int, hsv: FloatArray) = RGBToHSV(red(color), green(color), blue(color), hsv)

    fun HSVToColor(hsv: FloatArray): Int = HSVToColor(255, hsv)

    fun HSVToColor(alpha: Int, hsv: FloatArray): Int {
        val h = ((hsv[0] % 360f) + 360f) % 360f
        val s = hsv[1].coerceIn(0f, 1f)
        val v = hsv[2].coerceIn(0f, 1f)
        val c = v * s
        val x = c * (1 - kotlin.math.abs((h / 60f) % 2f - 1))
        val m = v - c
        val (r, g, b) = when {
            h < 60 -> Triple(c, x, 0f)
            h < 120 -> Triple(x, c, 0f)
            h < 180 -> Triple(0f, c, x)
            h < 240 -> Triple(0f, x, c)
            h < 300 -> Triple(x, 0f, c)
            else -> Triple(c, 0f, x)
        }
        fun channel(value: Float) = kotlin.math.round((value + m) * 255f).toInt().coerceIn(0, 255)
        return argb(alpha, channel(r), channel(g), channel(b))
    }
}

class Typeface private constructor(val family: String, val weight: Int) {
    companion object {
        const val NORMAL = 0
        const val BOLD = 1
        val DEFAULT = Typeface("sans-serif", 400)
        fun create(family: String?, @Suppress("UNUSED_PARAMETER") style: Int): Typeface = Typeface(family ?: "sans-serif", 400)
        fun create(base: Typeface?, weight: Int, @Suppress("UNUSED_PARAMETER") italic: Boolean): Typeface = Typeface(base?.family ?: "sans-serif", weight)
    }
}
