package dev.skye.orcahandy.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import dev.skye.orcahandy.core.AlertLevel
import kotlinx.coroutines.launch
import dev.skye.orcahandy.core.PrinterAlert
import dev.skye.orcahandy.app.ui.theme.numeric

/** The words for an alert's level, as the printer's own screen ranks them. */
internal fun AlertLevel.words(): String = when (this) {
    AlertLevel.FATAL -> "Needs you now"
    AlertLevel.SERIOUS -> "Serious"
    AlertLevel.COMMON -> "Warning"
    AlertLevel.INFO -> "Note"
    AlertLevel.UNKNOWN -> "Message"
}

/**
 * The wiki page for an alert of a printer (its id), found before it opens: null when Bambu's wiki has none. The plain
 * link by default (iOS, for now); Android looks the code up in Bambu's list for the printer's model (HmsPages).
 */
val LocalHmsPage = androidx.compose.runtime.staticCompositionLocalOf<suspend (PrinterAlert, String?) -> String?> { { alert, _ -> alert.helpUrl } }

/**
 * Issue #25: the printer's own health messages (Bambu's HMS), each with its code and a link to
 * Bambu's explanation, the way Bambu Handy shows them. Nothing when the printer is clear.
 */
@Composable
internal fun PrinterAlertsCard(alerts: List<PrinterAlert>, modifier: Modifier = Modifier, printerId: String? = null) {
    if (alerts.isEmpty()) return
    val links = LocalUriHandler.current
    val findPage = LocalHmsPage.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var noPage by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<PrinterAlert?>(null) }
    // Bambu's own words for each message, when its list is on the phone (HmsTexts; downloaded monthly).
    val context = androidx.compose.ui.platform.LocalContext.current
    val serial = androidx.compose.runtime.remember(printerId) { printerId?.let { (context.applicationContext as? dev.skye.orcahandy.app.OrcaHandyApplication)?.container?.serialOf(it) } }
    val serious = alerts.any { it.level == AlertLevel.FATAL || it.level == AlertLevel.SERIOUS }
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(
            containerColor = if (serious) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceContainerLow,
            contentColor = if (serious) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurface,
        ),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                if (alerts.size == 1) "The printer reports a problem" else "The printer reports ${alerts.size} problems",
                style = MaterialTheme.typography.titleSmall,
            )
            alerts.forEach { alert ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            listOfNotNull(alert.level.words(), alert.part).joinToString(" · "),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        dev.skye.orcahandy.app.HmsTexts.explain(serial, alert)?.let { words ->
                            Text(words, style = MaterialTheme.typography.bodySmall)
                        }
                        Text(alert.code, style = MaterialTheme.typography.bodySmall.numeric())
                    }
                    TextButton(
                        onClick = {
                            scope.launch {
                                val page = runCatching { findPage(alert, printerId) }.getOrDefault(alert.helpUrl)
                                if (page != null) runCatching { links.openUri(page) } else noPage = alert
                            }
                        },
                    ) { Text("What it means") }
                }
            }
            // Report a problem, with the codes named.
            TextButton(
                onClick = { ReportRequests.ask(ReportReason("HMS " + alerts.joinToString(", ") { it.code })) },
                modifier = Modifier.align(Alignment.End),
            ) { Text("Report") }
        }
    }
    noPage?.let { alert -> NoWikiPageDialog(alert, dev.skye.orcahandy.app.HmsTexts.explain(serial, alert), onSearch = { links.openUri(PrinterAlert.HMS_HOME) }, onDismiss = { noPage = null }) }
}

/**
 * A code Bambu's wiki has no page for: say so (rather than land on its home page), with Bambu's own
 * words for it when the phone has them, and its search one tap away (the code copied, to paste there).
 */
@Composable
private fun NoWikiPageDialog(alert: PrinterAlert, words: String?, onSearch: () -> Unit, onDismiss: () -> Unit) {
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    AppDialog(
        onDismissRequest = onDismiss,
        title = { Text(listOfNotNull(alert.level.words(), alert.part).joinToString(" · ")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (words != null) Text(words)
                Text(alert.code, style = MaterialTheme.typography.bodyMedium.numeric())
                Text(
                    "No wiki page yet. Code copied: paste it in the wiki's search.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = {
                clipboard.setText(androidx.compose.ui.text.AnnotatedString(alert.code))
                onSearch()
                onDismiss()
            }) { Text("Search the wiki") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

/**
 * Issue #32: the printer says a firmware update waits. Updating stays in Bambu Handy or on the
 * printer's screen; this only says so, with Bambu's release notes for the model one tap away.
 */
@Composable
internal fun FirmwareOfferCard(printerName: String, model: String?, version: String?, modifier: Modifier = Modifier) {
    if (version == null) return
    val links = LocalUriHandler.current
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Row(Modifier.padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    if (version.isEmpty()) "New firmware for $printerName" else "Firmware $version for $printerName",
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(
                    "Update it from Bambu Handy or the printer's screen.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TextButton(onClick = { runCatching { links.openUri(dev.skye.orcahandy.core.FirmwareOffer.releaseNotesUrl(model)) } }) { Text("What's new") }
        }
    }
}
