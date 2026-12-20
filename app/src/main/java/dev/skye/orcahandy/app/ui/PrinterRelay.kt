package dev.skye.orcahandy.app.ui

import android.util.Log
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import android.os.SystemClock
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

private const val TAG = "OrcaRelay"

/** How long the Cam gets to answer through the internet before Bambu Cloud takes over. */
private const val CAM_CONNECT_WITHIN_MS = 15_000L

private enum class RelayMode { ASKING, LIVE, CLOUD }

/**
 * The printer's camera away from home through an OrcaHandy Cam at home (Option 2):
 * the Cam first, Bambu Cloud only when the Cam can't, by itself, with a badge saying
 * which ("via <Cam>" or "via Bambu Cloud"). The Cam's own picture never shows here: the link stays
 * hidden until the printer's picture is on. Back on the page, the Cam is asked again.
 */
@Composable
internal fun PrinterRelayView(
    source: CameraSource.Relay,
    modifier: Modifier = Modifier,
    badgePadding: PaddingValues = PaddingValues(12.dp),
    autoStart: Boolean = true,
    zoomable: Boolean = false,
    zoom: CameraZoom? = null,
    onTapPicture: ((Float, Float, Offset) -> Unit)? = null,
    overlay: @Composable BoxScope.(CameraHandle) -> Unit = {},
) {
    val serial = source.config.serial.uppercase()
    val camName = source.cam.name.ifBlank { "the Cam" }
    var mode by remember(serial, source.cam.id) { mutableStateOf(RelayMode.ASKING) }
    var why by remember(serial, source.cam.id) { mutableStateOf<String?>(null) }
    var started by remember(serial) { mutableStateOf(autoStart) }
    // The Cam's 15 s count from the first ask, not from each of the link's own retries.
    val askingSince = remember(serial, source.cam.id) { SystemClock.uptimeMillis() }

    fun toCloud(reason: String) {
        if (mode == RelayMode.CLOUD) return
        Log.i(TAG, "printer …${serial.takeLast(4)} through $camName: $reason; Bambu Cloud instead")
        why = reason
        mode = RelayMode.CLOUD
    }

    if (!started) {
        // On mobile data the camera waits for a tap (the camera auto-start setting), as the others do.
        Box(modifier.fillMaxWidth().aspectRatio(16f / 9f).background(Color.Black), contentAlignment = Alignment.Center) {
            FilledTonalButton(onClick = { started = true }) { Text("Start the camera") }
        }
        return
    }

    when (mode) {
        RelayMode.ASKING, RelayMode.LIVE -> RemoteCamView(
            source.cam,
            modifier,
            badgePadding,
            zoomable = zoomable,
            zoom = zoom,
            onTapPicture = onTapPicture,
            overlay = overlay,
            purpose = "printer:$serial",
            rememberAs = source.printerKey,
            label = "via $camName",
            // The printer's own camera through the Cam: never turned by how the Cam sits.
            ownPicture = false,
            showVideo = mode == RelayMode.LIVE,
            waitingWords = "Asking $camName for the printer's camera…",
            onSession = { session ->
                // A link starts hidden: its video is the Cam's own picture until the Cam switches it to the printer.
                mode = RelayMode.ASKING
                coroutineScope {
                    // When the Cam can't, Bambu Cloud takes over by itself. A failed link, before or
                    // while relaying, goes there at once rather than into the view's own retries (whose new
                    // link would show the Cam's own picture, or keep restarting the 15 s).
                    val watcher = launch {
                        session.state.first { it == RemoteCamSession.State.FAILED }
                        toCloud("the link to $camName failed")
                    }
                    val left = (askingSince + CAM_CONNECT_WITHIN_MS - SystemClock.uptimeMillis()).coerceAtLeast(1_000L)
                    val connected = withTimeoutOrNull(left) { session.state.first { it == RemoteCamSession.State.CONNECTED } }
                    val refused = if (connected == null) "$camName didn't answer through the internet" else session.relayPrinter(source.config)
                    if (refused != null) {
                        toCloud(refused)
                    } else {
                        Log.i(TAG, "printer …${serial.takeLast(4)}: picture on through $camName")
                        mode = RelayMode.LIVE
                        // A relay that stops while watched: Bambu Cloud takes over.
                        val stopped = session.events.first { it["event"] == "relay_stopped" }
                        toCloud(stopped["reason"] as? String ?: "the relay stopped")
                    }
                    watcher.cancel()
                }
            },
        )
        RelayMode.CLOUD -> {
            val cloud = source.cloud
            if (cloud == null) {
                Box(modifier.fillMaxWidth().aspectRatio(16f / 9f).background(Color.Black), contentAlignment = Alignment.Center) {
                    Text(
                        (why?.let { "$it. " } ?: "") + "Camera away from home is off in Settings.",
                        color = Color.White,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(24.dp),
                    )
                }
            } else {
                PrinterCameraView(
                    cloud,
                    modifier,
                    autoStart = true,
                    zoomable = zoomable,
                    badgePadding = badgePadding,
                    zoom = zoom,
                    onTapPicture = onTapPicture,
                    overlay = overlay,
                    via = "via Bambu Cloud",
                )
            }
        }
    }
}
