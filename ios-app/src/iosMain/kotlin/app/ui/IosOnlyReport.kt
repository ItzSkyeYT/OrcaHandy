// iOS versions of Report a problem (ReportProblem.kt): its log files, sharing and saving are Android's.
package dev.skye.orcahandy.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.padding

/** The sheet's requests: nothing opens it on iOS yet. */
object ReportRequests {
    fun ask(reason: ReportReason) = Unit
}

data class ReportReason(val words: String, val crash: Boolean = false)

@Composable
fun ReportProblemPage(onBack: () -> Unit) {
    SettingsPage(title = "Report a problem", onBack = onBack) {
        item {
            Text(
                "Not on iPhone yet.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(16.dp),
            )
        }
    }
}
