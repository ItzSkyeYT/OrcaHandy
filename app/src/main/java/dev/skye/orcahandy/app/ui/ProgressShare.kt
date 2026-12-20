package dev.skye.orcahandy.app.ui

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import android.util.Log
import androidx.core.content.FileProvider
import java.io.File

/**
 * Issue #28: the print as a picture for any app (a message, a story): the camera's latest picture,
 * the job's name, a progress bar, the percentage, the time left and the layer, and a small OrcaHandy
 * mark. Drawn here on a plain canvas, the same in light and dark mode, so it reads the same wherever
 * it lands. Nothing about the printer's address, serial or account goes on it.
 */
internal object ProgressShare {
    private const val TAG = "OrcaShare"
    private const val WIDTH = 1080
    private const val PAD = 64f
    private const val FOLDER = "share"
    private const val FILE = "orcahandy-progress.jpg"

    /** The words that go with the picture: "Workshop P2S · Benchy: 42%, 1 h 20 min left (Done at 14:05)". */
    fun text(printerName: String, job: JobUi): String {
        val details = listOfNotNull(
            listOfNotNull(job.percentText, job.remainingText).joinToString(", ").ifEmpty { null },
            job.etaText?.let { "($it)" },
        ).joinToString(" ")
        return listOfNotNull(printerName.takeIf { it.isNotBlank() }, job.name.takeIf { it.isNotBlank() })
            .joinToString(" · ")
            .let { if (details.isEmpty()) it else "$it: $details" }
    }

    /** The card. [accent] colours the bar and the percentage (the printer's status colour). */
    fun render(printerName: String, statusLabel: String, job: JobUi, picture: Bitmap?, accent: Int): Bitmap {
        val pictureHeight = WIDTH * 9 / 16
        val height = pictureHeight + 500
        val card = Bitmap.createBitmap(WIDTH, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(card)
        canvas.drawColor(BACKGROUND)

        // The picture, filling a 16:9 band (cropped to fit), or a quiet gradient when there is none.
        val band = Rect(0, 0, WIDTH, pictureHeight)
        if (picture != null && !picture.isRecycled && picture.width > 0 && picture.height > 0) {
            canvas.drawBitmap(picture, centreCrop(picture.width, picture.height, band.width(), band.height()), band, Paint(Paint.FILTER_BITMAP_FLAG))
        } else {
            val glow = Paint().apply {
                shader = LinearGradient(0f, 0f, WIDTH.toFloat(), pictureHeight.toFloat(), Color.rgb(32, 38, 46), Color.rgb(18, 22, 28), Shader.TileMode.CLAMP)
            }
            canvas.drawRect(band, glow)
            val note = text(40f, Color.argb(150, 255, 255, 255), bold = false)
            val words = "No camera picture yet"
            canvas.drawText(words, (WIDTH - note.measureText(words)) / 2, pictureHeight / 2f + 14f, note)
        }
        // A soft fade from the picture into the card.
        val fade = Paint().apply {
            shader = LinearGradient(0f, pictureHeight - 120f, 0f, pictureHeight.toFloat(), Color.TRANSPARENT, BACKGROUND, Shader.TileMode.CLAMP)
        }
        canvas.drawRect(0f, pictureHeight - 120f, WIDTH.toFloat(), pictureHeight.toFloat(), fade)

        val inner = WIDTH - 2 * PAD
        var y = pictureHeight + 72f
        val title = text(56f, Color.WHITE, bold = true)
        canvas.drawText(ellipsize(job.name.ifBlank { "Printing" }, title, inner), PAD, y, title)
        y += 56f
        val subtitle = text(36f, MUTED, bold = false)
        canvas.drawText(ellipsize(listOf(printerName, statusLabel).filter { it.isNotBlank() }.joinToString(" · "), subtitle, inner), PAD, y, subtitle)

        // The bar.
        y += 52f
        val track = RectF(PAD, y, WIDTH - PAD, y + 28f)
        canvas.drawRoundRect(track, 14f, 14f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = TRACK })
        val progress = job.progress?.coerceIn(0f, 1f)
        if (progress != null && progress > 0f) {
            val filled = RectF(track.left, track.top, track.left + track.width() * progress.coerceAtLeast(0.02f), track.bottom)
            canvas.drawRoundRect(filled, 14f, 14f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accent })
        }

        // The percentage, large, and the time on the right.
        y += 28f + 120f
        val percent = text(112f, accent, bold = true)
        job.percentText?.let { canvas.drawText(it, PAD, y, percent) }
        val timeRight = text(40f, Color.WHITE, bold = true)
        job.remainingText?.let { canvas.drawText(it, WIDTH - PAD - timeRight.measureText(it), y - 52f, timeRight) }
        val eta = text(34f, MUTED, bold = false)
        job.etaText?.let { canvas.drawText(it, WIDTH - PAD - eta.measureText(it), y, eta) }

        // The layer, and the mark.
        y += 80f
        val small = text(32f, MUTED, bold = false)
        job.layerText?.let { canvas.drawText(ellipsize(it, small, inner * 0.6f), PAD, y, small) }
        val mark = text(32f, Color.argb(170, 255, 255, 255), bold = true)
        canvas.drawText("OrcaHandy", WIDTH - PAD - mark.measureText("OrcaHandy"), y, mark)
        return card
    }

    /** Saves [card] for sharing (off the main thread); null when it couldn't be saved. */
    fun save(context: Context, card: Bitmap): File? = runCatching {
        val dir = File(context.cacheDir, FOLDER).apply { mkdirs() }
        File(dir, FILE).also { out -> out.outputStream().use { card.compress(Bitmap.CompressFormat.JPEG, 92, it) } }
    }.onFailure { Log.w(TAG, "progress picture not saved: ${it.javaClass.simpleName}") }.getOrNull()

    /** Opens the system's share sheet for a saved card ([save]), with [words] as its text. */
    fun open(context: Context, file: File, words: String) {
        val uri = FileProvider.getUriForFile(context, context.packageName + ".files", file)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "image/jpeg"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_TEXT, words)
            clipData = ClipData.newRawUri(null, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(send, "Share the print").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /** The part of a [width] x [height] picture that fills a [boxWidth] x [boxHeight] box, centred. */
    internal fun centreCrop(width: Int, height: Int, boxWidth: Int, boxHeight: Int): Rect {
        val scale = maxOf(boxWidth.toFloat() / width, boxHeight.toFloat() / height)
        val cropWidth = (boxWidth / scale).toInt().coerceIn(1, width)
        val cropHeight = (boxHeight / scale).toInt().coerceIn(1, height)
        val left = (width - cropWidth) / 2
        val top = (height - cropHeight) / 2
        return Rect(left, top, left + cropWidth, top + cropHeight)
    }

    private fun text(size: Float, colour: Int, bold: Boolean) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = size
        color = colour
        typeface = Typeface.create(Typeface.DEFAULT, if (bold) Typeface.BOLD else Typeface.NORMAL)
    }

    private fun ellipsize(words: String, paint: TextPaint, width: Float): String =
        TextUtils.ellipsize(words, paint, width, TextUtils.TruncateAt.END).toString()

    // Computed when drawn (Android's Color isn't there in plain JVM tests of [text]).
    private val BACKGROUND get() = Color.rgb(16, 19, 24)
    private val MUTED get() = Color.argb(170, 255, 255, 255)
    private val TRACK get() = Color.argb(46, 255, 255, 255)
}
