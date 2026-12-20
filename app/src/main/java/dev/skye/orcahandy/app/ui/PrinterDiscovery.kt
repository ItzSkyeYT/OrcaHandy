@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package dev.skye.orcahandy.app.ui

import android.content.Context
import android.net.wifi.WifiManager
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.skye.orcahandy.core.lan.BambuDiscovery
import dev.skye.orcahandy.core.lan.FoundPrinter
import dev.skye.orcahandy.core.log.LogWords
import dev.skye.orcahandy.core.log.OrcaLog
import dev.skye.orcahandy.core.log.logFailure
import kotlinx.coroutines.delay

/** Bambu's model codes, for the list. Unknown ones show as they are. */
private fun modelName(code: String?): String? = when (code?.uppercase()) {
    null -> null
    "N7" -> "P2S"
    "C11" -> "P1P"
    "C12" -> "P1S"
    "C13" -> "X1E"
    "BL-P001" -> "X1 Carbon"
    "BL-P002" -> "X1"
    "N1" -> "A1 mini"
    "N2S" -> "A1"
    "O1D" -> "H2D"
    else -> code
}

/** The printers heard on this network while [enabled], newest news first; holds a multicast lock meanwhile. */
@Composable
fun rememberFoundPrinters(enabled: Boolean): List<FoundPrinter> {
    val context = LocalContext.current
    var found by remember { mutableStateOf<Map<String, FoundPrinter>>(emptyMap()) }
    DisposableEffect(enabled) {
        if (!enabled) return@DisposableEffect onDispose { }
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val lock = wifi?.createMulticastLock("orcahandy-find-printers")?.apply {
            setReferenceCounted(false)
            runCatching { acquire() }.logFailure(LogWords.PRINTER, "discovery: taking the multicast lock")
        }
        OrcaLog.i(LogWords.PRINTER, "discovery: the add-printer list is listening (multicast lock ${if (lock != null) "held" else "not available"})")
        val listener = BambuDiscovery.listen { printer ->
            // From a listener thread: snapshot state writes are safe from any thread.
            found = found + (printer.serial to printer)
        }
        onDispose {
            OrcaLog.i(LogWords.PRINTER, "discovery: the add-printer list stopped listening")
            listener.close()
            runCatching { lock?.release() }
        }
    }
    return found.values.sortedBy { it.name ?: it.serial }
}

/**
 * The top of "Add printer": the printers heard on this network. Tapping one fills in its address,
 * serial and name, so only the access code is left.
 */
@Composable
fun FoundPrintersCard(found: List<FoundPrinter>, knownSerials: Set<String>, onPick: (FoundPrinter) -> Unit) {
    var waitedLong by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(12_000)
        waitedLong = true
    }
    SettingsGroup {
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Printers on this network", style = MaterialTheme.typography.titleSmallEmphasized, modifier = Modifier.weight(1f))
            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
        }
        if (found.isEmpty()) {
            Text(
                if (waitedLong) {
                    "None found. Printer on, same Wi-Fi?"
                } else {
                    "Listening for printers…"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 16.dp),
            )
        }
        found.forEach { printer ->
            val added = printer.serial in knownSerials
            SettingsRow(
                OrcaIcons.Printer,
                printer.name ?: modelName(printer.model) ?: "Bambu printer",
                listOfNotNull(modelName(printer.model), printer.host, if (added) "already added" else null).joinToString(" · "),
                onClick = if (added) null else ({ onPick(printer) }),
            )
        }
        if (found.isNotEmpty()) {
            Text(
                "Tap yours. The access code is on its screen.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 16.dp),
            )
        }
    }
}
