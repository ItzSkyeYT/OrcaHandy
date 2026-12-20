// iOS version of CameraPreview.kt's API: the still pictures the camera wall and the camera lists show. Android grabs
// them with MediaMetadataRetriever and its MJPEG and snapshot clients; on iOS the tile says to open the camera for the
// live view (the printer's own camera plays there). (OrcaHandy on iOS.)
package dev.skye.orcahandy.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

@Composable
fun CameraPreviewImage(
    key: String,
    source: CameraSource?,
    modifier: Modifier = Modifier,
    unavailable: String? = null,
    intervalMs: Long = 6_000,
    active: Boolean = true,
    showAge: Boolean = false,
) {
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val words = when {
            source == null -> unavailable ?: "Not available right now."
            source is CameraSource.Local -> "Open it to see it live."
            else -> "Not on iOS yet."
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(12.dp)) {
            Icon(OrcaIcons.Videocam, contentDescription = null, tint = MaterialTheme.colorScheme.outline, modifier = Modifier.size(24.dp))
            Text(
                words,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

/** "just now", "40 s ago", "3 min ago", "2 h ago". */
internal fun age(ms: Long): String {
    val seconds = (ms / 1000).coerceAtLeast(0)
    return when {
        seconds < 10 -> "just now"
        seconds < 60 -> "$seconds s ago"
        seconds < 3_600 -> "${seconds / 60} min ago"
        else -> "${seconds / 3_600} h ago"
    }
}
