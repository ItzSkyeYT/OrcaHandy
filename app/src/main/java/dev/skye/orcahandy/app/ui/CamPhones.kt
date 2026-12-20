@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package dev.skye.orcahandy.app.ui

import dev.skye.orcahandy.core.log.logFailure
import androidx.compose.material3.FilledTonalButton
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import dev.skye.orcahandy.camcore.CAM_RTSP_PATH
import dev.skye.orcahandy.camcore.CAM_USERNAME
import dev.skye.orcahandy.core.camera.CameraKind
import dev.skye.orcahandy.core.camera.CustomCamera
import dev.skye.orcahandy.core.camera.IpCameraControl
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** A camera added from an OrcaHandy Cam pairing code: Cam's user name and its RTSP path. */
val CustomCamera.isOrcaHandyCam: Boolean
    get() = kind == CameraKind.RTSP && username == CAM_USERNAME && url.substringBefore('?').endsWith(CAM_RTSP_PATH)

/** How each Cam is doing, asked every 15 s while the hub is open: its id to a line ("Online, 1 watching"). */
@Composable
fun rememberCamStates(cams: List<CustomCamera>): Map<String, String> {
    var states by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    LaunchedEffect(cams.map { it.id to it.url }) {
        while (true) {
            states = cams.associate { cam ->
                val status = withContext(Dispatchers.IO) {
                    runCatching { IpCameraControl.detect(cam, timeoutMs = 2_500)?.status() }.logFailure("OrcaCam", "asking a Cam how it is").getOrNull()
                }
                cam.id to when {
                    status == null -> "Not answering"
                    status.sleeping -> "Online, camera asleep"
                    !status.streaming -> "On, camera starting"
                    status.viewers == 0 -> "Online"
                    status.viewers == 1 -> "Online, 1 watching"
                    else -> "Online, ${status.viewers} watching"
                }
            }
            delay(15_000)
        }
    }
    return states
}

/** How to turn a spare phone into a Cam, until OrcaHandy has its own scanner. */
@Composable
fun SetUpCamDialog(onDismiss: () -> Unit) {
    var gettingCam by remember { mutableStateOf(false) }
    if (gettingCam) {
        GetCamDialog(onDismiss = { gettingCam = false })
        return
    }
    AppDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(OrcaIcons.Videocam, contentDescription = null) },
        title = { Text("Use a spare phone as a camera") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("1. Get OrcaHandy Cam from this phone onto the spare one.", style = MaterialTheme.typography.bodyMedium)
                FilledTonalButton(onClick = { gettingCam = true }) { Text("Get OrcaHandy Cam") }
                Text("2. Point the spare phone at the printer. In Cam, tap Start the camera, then Pairing code.", style = MaterialTheme.typography.bodyMedium)
                Text(
                    "3. Here, tap Add a camera, then Scan its code.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    "Both on the same Wi-Fi or Tailscale.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Got it") } },
    )
}
