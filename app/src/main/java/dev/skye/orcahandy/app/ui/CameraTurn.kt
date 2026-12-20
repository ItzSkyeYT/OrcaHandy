package dev.skye.orcahandy.app.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.OrientationEventListener
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.util.WeakHashMap

/**
 * When the phone counts as turned sideways, from [OrientationEventListener]'s degrees (Bambu Handy and YouTube put a
 * video on the whole screen when the phone turns).
 * Sideways for [holdMs] counts once; it then waits for the phone to be upright again, so closing the full screen while
 * still holding it sideways doesn't open it again, nor does a page that appears with the phone already sideways.
 */
internal class SidewaysWatch(private val holdMs: Long = HOLD_MS) {
    private var armed = false
    private var sidewaysSince = -1L

    /** Sideways, the hold not over yet: the caller feeds the last reading again later (the sensor may say nothing new). */
    val holding: Boolean get() = sidewaysSince >= 0

    /** One reading (degrees, -1 lying flat); true once when the phone was turned sideways. */
    fun feed(degrees: Int, nowMs: Long): Boolean {
        if (degrees < 0) {
            sidewaysSince = -1
            return false
        }
        val d = degrees % 360
        if (d <= 30 || d >= 330) {
            armed = true
            sidewaysSince = -1
            return false
        }
        val sideways = d in 60..120 || d in 240..300
        if (!sideways || !armed) {
            sidewaysSince = -1
            return false
        }
        if (sidewaysSince < 0) sidewaysSince = nowMs
        if (nowMs - sidewaysSince < holdMs) return false
        armed = false
        sidewaysSince = -1
        return true
    }

    companion object {
        const val HOLD_MS = 350L
    }
}

/**
 * The page's watch for the phone turned sideways over its live camera, kept by the page above its one- and two-column
 * layouts: with auto-rotate on, Android turns the page into its two-column layout as the phone turns, which threw away a
 * watch kept in the camera card, the new one waiting for the phone upright first. Each live camera card
 * says whether it's at least half on screen ([SidewaysCard]).
 */
@Stable
internal class SidewaysOpener {
    internal val cards = mutableStateMapOf<Any, Boolean>()
    val cardOnScreen: Boolean get() = cards.values.any { it }
}

/** The sensor side of [SidewaysOpener]: on only while the page is in front, not in the background. */
private class SidewaysSensor(context: Context, private val onSideways: () -> Unit) {
    private val handler = Handler(Looper.getMainLooper())
    private var watch = SidewaysWatch()
    private var last = OrientationEventListener.ORIENTATION_UNKNOWN
    private val again = Runnable { feed(last) }
    private val listener = object : OrientationEventListener(context, SensorManager.SENSOR_DELAY_UI) {
        override fun onOrientationChanged(orientation: Int) {
            last = orientation
            feed(orientation)
        }
    }

    private fun feed(degrees: Int) {
        handler.removeCallbacks(again)
        if (watch.feed(degrees, SystemClock.uptimeMillis())) {
            onSideways()
        } else if (watch.holding) {
            // The listener speaks only when the angle changes: a phone held still finishes its hold here.
            handler.postDelayed(again, SidewaysWatch.HOLD_MS / 2)
        }
    }

    fun start() {
        watch = SidewaysWatch() // back in front: upright first, never open at once
        last = OrientationEventListener.ORIENTATION_UNKNOWN
        if (listener.canDetectOrientation()) listener.enable()
    }

    fun stop() {
        listener.disable()
        handler.removeCallbacks(again)
    }
}

/**
 * Calls [onTurned] when the phone is turned sideways while [enabled] and a live camera card is on screen. The rotation
 * lock makes no difference: the sensor is read here.
 */
@Composable
internal fun rememberSidewaysOpener(enabled: Boolean, onTurned: () -> Unit): SidewaysOpener {
    val opener = remember { SidewaysOpener() }
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val turned by rememberUpdatedState(onTurned)
    val allowed by rememberUpdatedState(enabled)
    DisposableEffect(context, lifecycle) {
        val handler = Handler(Looper.getMainLooper())
        val openIfShown = Runnable { if (allowed && opener.cardOnScreen) turned() }
        val sensor = SidewaysSensor(context) {
            if (!allowed) return@SidewaysSensor
            if (opener.cardOnScreen) {
                turned()
            } else {
                // Between two layouts (auto-rotate turning the page as the phone turns): once more when the new one is up.
                handler.postDelayed(openIfShown, 400)
            }
        }
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> sensor.start()
                Lifecycle.Event.ON_PAUSE -> {
                    sensor.stop()
                    handler.removeCallbacks(openIfShown)
                }
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            sensor.stop()
            handler.removeCallbacks(openIfShown)
        }
    }
    return opener
}

/** Laid over a live camera's picture: tells [opener] whether it's at least half on screen. */
@Composable
internal fun SidewaysCard(opener: SidewaysOpener, modifier: Modifier) {
    val token = remember { Any() }
    Box(
        modifier.onGloballyPositioned { coords ->
            val whole = coords.size.width.toFloat() * coords.size.height
            val seen = coords.boundsInWindow().let { it.width * it.height }
            val on = whole > 0f && seen >= whole / 2
            if (opener.cards[token] != on) opener.cards[token] = on
        },
    )
    DisposableEffect(opener, token) {
        onDispose { opener.cards.remove(token) }
    }
}

/** Per activity: how many [FollowThePhone] are on, and its own orientation from before the first. */
private val following = WeakHashMap<Activity, IntArray>()

/**
 * While composed, the screen turns with the phone even with the rotation lock on (the camera on the whole screen, like
 * a video player's); the activity's own orientation comes back when the last one goes. Counted, as two can overlap (the
 * wall's full screen leaving while the printer's opens).
 */
@Composable
internal fun FollowThePhone() {
    val activity = LocalContext.current.findActivity() ?: return
    DisposableEffect(activity) {
        val state = following.getOrPut(activity) { intArrayOf(0, ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED) }
        if (state[0] == 0) state[1] = activity.requestedOrientation
        state[0]++
        activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR
        onDispose {
            state[0]--
            if (state[0] <= 0) {
                state[0] = 0
                activity.requestedOrientation = state[1]
            }
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
