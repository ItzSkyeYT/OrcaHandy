package dev.skye.orcahandy.app.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.GraphicsLayerScope
import dev.skye.orcahandy.core.log.OrcaLog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/**
 * How far each OrcaHandy Cam's picture is turned on show, as the Cam says from how it sits in its mount (a
 * Galaxy S10+'s camera can't turn its own picture). Kept on the phone, so the picture is the
 * right way up at once, away from home too, before any status is read; each status read updates it.
 */
internal object CamTurns {
    private const val PREFS = "cam_turns"
    private val state = MutableStateFlow<Map<String, Int>>(emptyMap())
    @Volatile private var app: Context? = null

    /** At the app's start: what was known before. */
    fun init(context: Context) {
        val appContext = context.applicationContext
        app = appContext
        val saved = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).all
        state.value = saved.mapNotNull { (id, value) -> (value as? Int)?.let { id to it } }.toMap()
    }

    /** The Cam [cameraId] says its picture needs turning by [rotation] degrees clockwise. */
    fun note(cameraId: String, rotation: Int) {
        val turn = quarter(rotation)
        if ((state.value[cameraId] ?: 0) == turn) return
        state.update { it + (cameraId to turn) }
        app?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)?.edit()?.putInt(cameraId, turn)?.apply()
        OrcaLog.i("OrcaCamera", "a Cam's picture is turned $turn° now (how it sits in its mount)")
    }

    @Composable
    fun of(cameraId: String): Int {
        val turns by state.collectAsState()
        return turns[cameraId] ?: 0
    }

    private fun quarter(rotation: Int): Int = ((rotation % 360 + 360) % 360).takeIf { it % 90 == 0 } ?: 0

    /**
     * Turns a layer's picture by [turn] degrees clockwise about its centre, inside its zoom (pans still follow the
     * finger on screen). A quarter turn shrinks it to fit the frame it filled, standing.
     */
    fun GraphicsLayerScope.turnPicture(turn: Int) {
        if (turn == 0) return
        rotationZ = turn.toFloat()
        if (turn % 180 != 0 && size.width > 0f && size.height > 0f) {
            val fit = minOf(size.width, size.height) / maxOf(size.width, size.height)
            scaleX *= fit
            scaleY *= fit
        }
    }

    /** A tap at ([x], [y]) on a picture turned by [turn], as fractions of the camera's own picture (for its focus). */
    fun untap(x: Float, y: Float, turn: Int): Pair<Float, Float> = when (turn) {
        90 -> y to 1 - x
        180 -> (1 - x) to (1 - y)
        270 -> (1 - y) to x
        else -> x to y
    }

    /** [bitmap] turned upright (a snapshot of the screen's picture). */
    fun Bitmap.turned(turn: Int): Bitmap =
        if (turn == 0) this else Bitmap.createBitmap(this, 0, 0, width, height, Matrix().apply { postRotate(turn.toFloat()) }, true)
}
