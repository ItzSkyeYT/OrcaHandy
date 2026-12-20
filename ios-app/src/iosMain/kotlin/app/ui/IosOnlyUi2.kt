// More iOS versions of Android-only UI pieces the shared screens name: the account button (AccountScreen.kt), the
// spool label reader (LabelScanner.kt, CameraX and ML Kit), "Get OrcaHandy Cam" (CamHandOver.kt) and the Cam check
// (CamPhones.kt). (OrcaHandy on iOS.)
package dev.skye.orcahandy.app.ui

import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.size
import androidx.compose.ui.draw.clip
import dev.skye.orcahandy.app.cloud.BambuCloud
import dev.skye.orcahandy.camcore.CAM_RTSP_PATH
import dev.skye.orcahandy.camcore.CAM_USERNAME
import dev.skye.orcahandy.core.camera.CameraKind
import dev.skye.orcahandy.core.camera.CustomCamera
import dev.skye.orcahandy.core.stats.SpoolLabel

val CustomCamera.isOrcaHandyCam: Boolean
    get() = kind == CameraKind.RTSP && username == CAM_USERNAME && url.substringBefore('?').endsWith(CAM_RTSP_PATH)

/** The top bar's way to the hub. No account on iOS, so always the plain icon. */
@Composable
fun AccountButton(@Suppress("UNUSED_PARAMETER") account: BambuCloud.Account, onClick: () -> Unit) {
    IconButton(onClick = onClick) { Icon(OrcaIcons.Account, contentDescription = "Account") }
}

/** Reading a spool's label needs the camera and text recognition; on iOS it says so and closes. */
@Composable
internal fun LabelScanner(@Suppress("UNUSED_PARAMETER") onUse: (SpoolLabel.Guess) -> Unit, onDismiss: () -> Unit) {
    AppDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("OK") } },
        title = { Text("Read the label") },
        text = { Text("Reading a spool's label with the camera isn't on iOS yet. Type its brand and weight instead.") },
    )
}

/** OrcaHandy Cam is an Android app for a spare phone; on iOS this only explains that. */
@Composable
fun GetCamDialog(onDismiss: () -> Unit) {
    AppDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("OK") } },
        title = { Text("OrcaHandy Cam") },
        text = { Text("OrcaHandy Cam turns a spare Android phone into a printer camera. Install it from OrcaHandy on an Android phone.") },
    )
}

/** Each Cam's state line (Android asks each Cam every 15 s); no Cams answer on iOS yet. */
@Composable
fun rememberCamStates(@Suppress("UNUSED_PARAMETER") cams: List<CustomCamera>): Map<String, String> = emptyMap()

/** "Back up your settings" (issue #30, once "Move to a new phone") packs Android's files; not on iOS. */
@Composable
internal fun rememberPhoneMove(): (() -> Unit)? = null

/** The account's picture or initial; on iOS the plain account icon in a circle. */
@Composable
fun AccountAvatar(@Suppress("UNUSED_PARAMETER") account: BambuCloud.Account, size: androidx.compose.ui.unit.Dp) {
    androidx.compose.foundation.layout.Box(
        androidx.compose.ui.Modifier
            .size(size)
            .clip(androidx.compose.foundation.shape.CircleShape)
            .background(androidx.compose.material3.MaterialTheme.colorScheme.primaryContainer),
        contentAlignment = androidx.compose.ui.Alignment.Center,
    ) {
        Icon(OrcaIcons.Account, contentDescription = null, tint = androidx.compose.material3.MaterialTheme.colorScheme.onPrimaryContainer)
    }
}

/** How to turn a spare phone into a Cam (CamPhones.kt's words; on iOS the link is pasted, there is no scanner yet). */
@Composable
fun SetUpCamDialog(onDismiss: () -> Unit) {
    var gettingCam by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    if (gettingCam) {
        GetCamDialog(onDismiss = { gettingCam = false })
        return
    }
    AppDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(OrcaIcons.Videocam, contentDescription = null) },
        title = { Text("Use a spare phone as a camera") },
        text = {
            androidx.compose.foundation.layout.Column(verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(10.dp)) {
                Text("1. Get OrcaHandy Cam on a spare Android phone.", style = MaterialTheme.typography.bodyMedium)
                androidx.compose.material3.FilledTonalButton(onClick = { gettingCam = true }) { Text("Get OrcaHandy Cam") }
                Text("2. Point the spare phone at the printer. In Cam, tap Start the camera, then Pairing code.", style = MaterialTheme.typography.bodyMedium)
                Text("3. Copy Cam's link to this iPhone, then Add a camera, Paste its link.", style = MaterialTheme.typography.bodyMedium)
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

/** Scanning Cam's code needs a camera scanner (CameraX and ML Kit on Android); on iOS it says so and closes. */
@Composable
internal fun CamCodeScanner(@Suppress("UNUSED_PARAMETER") onFound: (CamPrefill) -> Unit, onDismiss: () -> Unit) {
    AppDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("OK") } },
        title = { Text("Scan its code") },
        text = { Text("Scanning isn't on iOS yet. In Cam, tap Pairing code and copy the link, then use Paste its link here.") },
    )
}

/** What a notification's tap asks the app to open (TimelapsePlayer.kt's, the same fields; iOS sets none yet). */
internal object OpenRequests {
    const val MOTION_ALERTS = "motion_alerts"
    const val WALL = "wall"
    const val PRINTS = "prints"
    const val SPOOLS = "spools"
    const val TIMELAPSE = "timelapse"

    val page = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
    val video = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
    val alertsSheet = kotlinx.coroutines.flow.MutableStateFlow(false)
}
