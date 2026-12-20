package dev.skye.orcahandy.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * A small top-down drawing of one of Orca's infill patterns, shown next to each option. Not the engine's exact
 * paths: enough to tell the patterns apart at a glance.
 */
@Composable
fun InfillPicture(pattern: String, modifier: Modifier = Modifier) {
    val ink = MaterialTheme.colorScheme.primary
    val back = MaterialTheme.colorScheme.surfaceContainerHighest
    Canvas(modifier.size(36.dp).clip(RoundedCornerShape(8.dp)).background(back)) {
        val w = 1.4.dp.toPx()
        when (pattern) {
            "grid" -> { parallel(0.0, 5, ink, w); parallel(90.0, 5, ink, w) }
            "rectilinear" -> parallel(45.0, 6, ink, w)
            "alignedrectilinear" -> parallel(0.0, 6, ink, w)
            "line" -> parallel(90.0, 6, ink, w)
            "crosshatch" -> { parallel(45.0, 5, ink, w); parallel(-45.0, 5, ink, w) }
            "triangles" -> { parallel(0.0, 4, ink, w); parallel(60.0, 4, ink, w); parallel(120.0, 4, ink, w) }
            "tri-hexagon" -> { parallel(0.0, 4, ink, w, shift = 0.5f); parallel(60.0, 4, ink, w, shift = 0.5f); parallel(120.0, 4, ink, w, shift = 0.5f) }
            "cubic" -> { parallel(45.0, 4, ink, w); parallel(-45.0, 4, ink, w); parallel(0.0, 4, ink, w, shift = 0.5f) }
            "quartercubic" -> { parallel(45.0, 6, ink, w); parallel(-45.0, 6, ink, w); parallel(0.0, 6, ink, w, shift = 0.5f) }
            "adaptivecubic" -> adaptive(ink, w)
            "supportcubic" -> { clipTop { parallel(45.0, 5, ink, w); parallel(-45.0, 5, ink, w) } }
            "gyroid" -> waves(ink, w, vertical = false)
            "tpmsd" -> { waves(ink, w, vertical = false); waves(ink, w, vertical = true) }
            "honeycomb" -> hexagons(ink, w)
            "3dhoneycomb" -> octagons(ink, w)
            "zigzag" -> zigzag(ink, w)
            "concentric" -> concentric(ink, w)
            "hilbertcurve" -> hilbert(ink, w)
            "archimedeanchords" -> chords(ink, w)
            "octagramspiral" -> octagram(ink, w)
            "lightning" -> lightning(ink, w)
            else -> parallel(45.0, 5, ink, w)
        }
    }
}

/** [count] parallel lines at [deg] degrees across the square, offset by [shift] of a spacing. */
private fun DrawScope.parallel(deg: Double, count: Int, ink: Color, w: Float, shift: Float = 0f) {
    val s = size.minDimension
    val c = Offset(s / 2f, s / 2f)
    val a = deg * PI / 180.0
    val dir = Offset(cos(a).toFloat(), sin(a).toFloat())
    val normal = Offset(-dir.y, dir.x)
    val reach = s * 0.75f
    val step = s / count
    for (i in -count..count) {
        val o = c + normal * ((i + shift) * step)
        drawLine(ink, o - dir * reach, o + dir * reach, w)
    }
}

private fun DrawScope.adaptive(ink: Color, w: Float) {
    val s = size.minDimension
    // Wide cells in the middle, finer ones towards the walls.
    for (f in listOf(0.08f, 0.16f, 0.26f, 0.5f, 0.74f, 0.84f, 0.92f)) {
        drawLine(ink, Offset(f * s, 0f), Offset(f * s, s), w)
        drawLine(ink, Offset(0f, f * s), Offset(s, f * s), w)
    }
}

private fun DrawScope.clipTop(block: DrawScope.() -> Unit) {
    val s = size.minDimension
    drawContext.canvas.save()
    drawContext.canvas.clipRect(0f, 0f, s, s * 0.45f)
    block()
    drawContext.canvas.restore()
}

private fun DrawScope.waves(ink: Color, w: Float, vertical: Boolean) {
    val s = size.minDimension
    val rows = 4
    for (r in 0..rows) {
        val path = Path()
        val base = r * s / rows
        var t = 0f
        while (t <= s) {
            val off = sin(t / s * 2f * PI.toFloat() * 1.5f + r) * s * 0.07f
            val p = if (vertical) Offset(base + off, t) else Offset(t, base + off)
            if (t == 0f) path.moveTo(p.x, p.y) else path.lineTo(p.x, p.y)
            t += s / 24f
        }
        drawPath(path, ink, style = Stroke(w))
    }
}

private fun DrawScope.hexagons(ink: Color, w: Float) {
    val s = size.minDimension
    val r = s / 5f
    val dx = r * 1.5f
    val dy = r * sqrt(3f)
    var col = 0
    var x = 0f
    while (x <= s + r) {
        var y = if (col % 2 == 0) 0f else dy / 2f
        while (y <= s + r) {
            drawPath(polygon(Offset(x, y), r, 6, 0f), ink, style = Stroke(w))
            y += dy
        }
        x += dx; col++
    }
}

private fun DrawScope.octagons(ink: Color, w: Float) {
    val s = size.minDimension
    val step = s / 2.4f
    var x = 0f
    while (x <= s + step) {
        var y = 0f
        while (y <= s + step) {
            drawPath(polygon(Offset(x, y), step * 0.54f, 8, (PI / 8).toFloat()), ink, style = Stroke(w))
            y += step
        }
        x += step
    }
}

private fun DrawScope.zigzag(ink: Color, w: Float) {
    val s = size.minDimension
    val rows = 4
    for (r in 0 until rows) {
        val path = Path()
        val y0 = (r + 0.5f) * s / rows
        val amp = s / rows * 0.35f
        var i = 0
        var x = 0f
        while (x <= s) {
            val y = y0 + if (i % 2 == 0) -amp else amp
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            x += s / 6f; i++
        }
        drawPath(path, ink, style = Stroke(w))
    }
}

private fun DrawScope.concentric(ink: Color, w: Float) {
    val s = size.minDimension
    var inset = s * 0.1f
    while (inset < s / 2f) {
        drawRect(ink, Offset(inset, inset), androidx.compose.ui.geometry.Size(s - 2 * inset, s - 2 * inset), style = Stroke(w))
        inset += s * 0.12f
    }
}

private fun DrawScope.hilbert(ink: Color, w: Float) {
    val s = size.minDimension
    val n = 8 // order 3
    val cell = s / n
    val path = Path()
    for (d in 0 until n * n) {
        var x = 0
        var y = 0
        var t = d
        var k = 1
        while (k < n) {
            val rx = 1 and (t / 2)
            val ry = 1 and (t xor rx)
            if (ry == 0) {
                if (rx == 1) { x = k - 1 - x; y = k - 1 - y }
                val tmp = x; x = y; y = tmp
            }
            x += k * rx; y += k * ry
            t /= 4; k *= 2
        }
        val p = Offset((x + 0.5f) * cell, (y + 0.5f) * cell)
        if (d == 0) path.moveTo(p.x, p.y) else path.lineTo(p.x, p.y)
    }
    drawPath(path, ink, style = Stroke(w))
}

private fun DrawScope.chords(ink: Color, w: Float) {
    val s = size.minDimension
    val c = Offset(s / 2f, s / 2f)
    var r = s * 0.08f
    while (r < s * 0.75f) {
        drawCircle(ink, r, c, style = Stroke(w))
        r += s * 0.11f
    }
}

private fun DrawScope.octagram(ink: Color, w: Float) {
    val s = size.minDimension
    val c = Offset(s / 2f, s / 2f)
    val path = Path()
    var a = 0f
    var r = s * 0.04f
    var first = true
    while (r < s * 0.62f) {
        val k = if ((a / (PI.toFloat() / 8f)).toInt() % 2 == 0) 1f else 0.72f
        val p = c + Offset(cos(a), sin(a)) * (r * k)
        if (first) { path.moveTo(p.x, p.y); first = false } else path.lineTo(p.x, p.y)
        a += PI.toFloat() / 8f
        r += s * 0.012f
    }
    drawPath(path, ink, style = Stroke(w))
}

private fun DrawScope.lightning(ink: Color, w: Float) {
    val s = size.minDimension
    fun l(x1: Float, y1: Float, x2: Float, y2: Float) = drawLine(ink, Offset(x1 * s, y1 * s), Offset(x2 * s, y2 * s), w, cap = StrokeCap.Round)
    l(0.5f, 0.05f, 0.45f, 0.4f); l(0.45f, 0.4f, 0.2f, 0.65f); l(0.45f, 0.4f, 0.6f, 0.7f)
    l(0.2f, 0.65f, 0.1f, 0.95f); l(0.2f, 0.65f, 0.35f, 0.92f); l(0.6f, 0.7f, 0.55f, 0.95f); l(0.6f, 0.7f, 0.88f, 0.9f)
    l(0.45f, 0.4f, 0.8f, 0.3f)
}

private fun polygon(centre: Offset, radius: Float, sides: Int, start: Float): Path = Path().apply {
    for (i in 0..sides) {
        val a = start + i * 2f * PI.toFloat() / sides
        val p = centre + Offset(cos(a), sin(a)) * radius
        if (i == 0) moveTo(p.x, p.y) else lineTo(p.x, p.y)
    }
    close()
}
