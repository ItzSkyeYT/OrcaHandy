package dev.skye.orcahandy.app.ui

import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import dev.skye.orcahandy.app.CrashKeeper
import dev.skye.orcahandy.app.OrcaHandyApplication
import dev.skye.orcahandy.app.report.ReportFiles
import dev.skye.orcahandy.core.log.LogWords
import dev.skye.orcahandy.core.log.OrcaLog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Report a problem: a few words if you like, then the report copied, shared as a file or saved to Downloads. The report
 * is made when a button is tapped, so it holds what happened up to then; its settings part shows below, as it will be sent.
 */

/** What the page shows about the report before it is made. */
data class ReportUi(
    /** The report's first part, settings and state, as it will be sent; null while it is read. */
    val preview: String? = null,
    /** What that part covers: "2 printers · slicer · 1 Cam". */
    val summary: String? = null,
    /** The log kept: "3 days · 2.4 MB". */
    val log: String? = null,
    /** When the last crash was, when one is kept. */
    val crash: String? = null,
    /** The file a share or a save makes. */
    val fileName: String? = null,
)

/** Report a problem's own page (Settings, and Help and about). */
@Composable
fun ReportProblemScreen(
    ui: ReportUi,
    words: String,
    onWords: (String) -> Unit,
    busy: Boolean,
    onCopy: () -> Unit,
    onShare: () -> Unit,
    onSave: () -> Unit,
    onBack: () -> Unit,
) {
    SettingsPage(title = "Report a problem", onBack = onBack) {
        item(key = "words") {
            OutlinedTextField(
                value = words,
                onValueChange = onWords,
                label = { Text("What happened? (optional)") },
                minLines = 3,
                maxLines = 8,
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            )
        }
        item(key = "send-header") { SettingsHeader("Send it") }
        item(key = "send") {
            SettingsGroup {
                SettingsRow(OrcaIcons.Copy, "Copy", "Settings and the latest lines", onClick = onCopy.unlessBusy(busy))
                SettingsRow(OrcaIcons.Share, "Share file", ui.log?.let { "Everything, ${it.substringAfter(" · ", it)}" } ?: "Everything", onClick = onShare.unlessBusy(busy))
                SettingsRow(OrcaIcons.Download, "Save to Downloads", ui.fileName ?: "A text file", onClick = onSave.unlessBusy(busy))
            }
        }
        item(key = "in-header") { SettingsHeader("In the report") }
        item(key = "in") {
            SettingsGroup {
                OpeningRow(OrcaIcons.Settings, "Settings and printers", ui.summary ?: "Reading…", inset = false) {
                    Text(
                        ui.preview ?: "Reading…",
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        softWrap = false,
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 16.dp),
                    )
                }
                SettingsRow(OrcaIcons.File, "Log", ui.log ?: "Reading…")
                ui.crash?.let { SettingsRow(OrcaIcons.Warning, "Last crash", it, tint = MaterialTheme.colorScheme.error) }
            }
        }
        item(key = "note") { SettingsNote("Codes, passwords and tokens are left out.") }
    }
}

private fun (() -> Unit).unlessBusy(busy: Boolean): (() -> Unit)? = if (busy) null else this

/** The sheet's insides: the reason it opened (a crash, a printer's error), a few words, the three ways out. */
@Composable
fun ReportSheetContent(
    reason: String?,
    words: String,
    onWords: (String) -> Unit,
    busy: Boolean,
    onCopy: () -> Unit,
    onShare: () -> Unit,
    onSave: () -> Unit,
    onSeeAll: (() -> Unit)?,
) {
    Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            RowIcon(OrcaIcons.Bug, MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text("Report a problem", style = MaterialTheme.typography.titleLarge)
                reason?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        }
        OutlinedTextField(
            value = words,
            onValueChange = onWords,
            label = { Text("What happened? (optional)") },
            minLines = 2,
            maxLines = 6,
            modifier = Modifier.fillMaxWidth(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            FilledTonalButton(onClick = onCopy, enabled = !busy, modifier = Modifier.weight(1f)) { ButtonWords(OrcaIcons.Copy, "Copy") }
            Button(onClick = onShare, enabled = !busy, modifier = Modifier.weight(1f)) { ButtonWords(OrcaIcons.Share, "Share") }
            FilledTonalButton(onClick = onSave, enabled = !busy, modifier = Modifier.weight(1f)) { ButtonWords(OrcaIcons.Download, "Save") }
        }
        if (onSeeAll != null) TextButton(onClick = onSeeAll, modifier = Modifier.align(Alignment.End)) { Text("See the report") }
    }
}

@Composable
private fun ButtonWords(icon: ImageVector, words: String) {
    Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
    Spacer(Modifier.width(6.dp))
    Text(words, maxLines = 1)
}

/** Asks for the sheet from anywhere: a crash at start, a printer's error. [OrcaHandyApp] shows it. */
object ReportRequests {
    /** Why the sheet is open (shown under its title), or null when it isn't. */
    val open = MutableStateFlow<ReportReason?>(null)

    fun ask(reason: ReportReason) {
        OrcaLog.i("OrcaReport", "report sheet opened: ${reason.words}")
        open.value = reason
    }
}

/** What opened the sheet: its line under the title, and whether it is about the kept crash (forgotten once sent). */
data class ReportReason(val words: String, val crash: Boolean = false)

/** The copy, share and save of a report, with the messages they end on. Made fresh at each tap. */
private class ReportActions(private val context: android.content.Context, private val say: (String) -> Unit) {
    private val container get() = (context.applicationContext as OrcaHandyApplication).container

    suspend fun copy(words: String) {
        val made = ReportFiles.make(context, container, words)
        ReportFiles.copy(context, ReportFiles.copyText(made))
        // Android 13 and later show their own "Copied".
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) say("Copied")
    }

    suspend fun share(words: String) {
        val made = ReportFiles.make(context, container, words)
        if (!ReportFiles.share(context, made)) say("Couldn't share it")
    }

    suspend fun save(words: String) {
        val made = ReportFiles.make(context, container, words)
        runCatching { ReportFiles.saveToDownloads(context, made) }
            .onSuccess { say("Saved to Downloads") }
            .onFailure { say("Couldn't save it") }
    }
}

/** The page as the app shows it: the facts read as it opens, the report made at each tap. */
@Composable
fun ReportProblemPage(onBack: () -> Unit) {
    val context = LocalContext.current
    val snackbar = LocalAppSnackbarHost.current
    val scope = rememberCoroutineScope()
    var words by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var ui by remember { mutableStateOf(ReportUi()) }
    LaunchedEffect(Unit) { ui = readReportUi(context) }
    val actions = remember { ReportActions(context) { text -> scope.launch { snackbar?.showSnackbar(text) } } }
    fun run(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                block()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                OrcaLog.failed("OrcaReport", "making the report", e, OrcaLog.Level.ERROR)
                snackbar?.showSnackbar("Couldn't make the report")
            } finally {
                busy = false
            }
        }
    }
    val askStorage = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) run { actions.save(words) } else scope.launch { snackbar?.showSnackbar("Storage permission needed") }
    }
    ReportProblemScreen(
        ui, words, { words = it }, busy,
        onCopy = { run { actions.copy(words) } },
        onShare = { run { actions.share(words) } },
        onSave = {
            if (ReportFiles.needsPermission(context)) askStorage.launch(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
            else run { actions.save(words) }
        },
        onBack = onBack,
    )
}

/**
 * The sheet as the app shows it, for [reason]. A crash's sheet forgets the crash once it's sent or closed. [say] shows
 * a note where it outlives the sheet (the sheet closes as its job is done).
 */
@Composable
fun ReportSheet(reason: ReportReason, say: (String) -> Unit, onDismiss: () -> Unit, onSeeAll: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var words by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val actions = remember { ReportActions(context, say) }
    fun close() {
        if (reason.crash) CrashKeeper.clear(context)
        onDismiss()
    }
    fun run(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                block()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                OrcaLog.failed("OrcaReport", "making the report", e, OrcaLog.Level.ERROR)
                say("Couldn't make the report")
            } finally {
                busy = false
            }
            close()
        }
    }
    val askStorage = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) run { actions.save(words) } else say("Storage permission needed")
    }
    AppSheet(onDismissRequest = ::close) {
        ReportSheetContent(
            reason.words, words, { words = it }, busy,
            onCopy = { run { actions.copy(words) } },
            onShare = { run { actions.share(words) } },
            onSave = {
                if (ReportFiles.needsPermission(context)) askStorage.launch(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
                else run { actions.save(words) }
            },
            onSeeAll = {
                if (reason.crash) CrashKeeper.clear(context)
                onSeeAll()
            },
        )
    }
}

/** The page's facts: the settings part of the report, what it covers, the log's span and size, the crash kept. */
private suspend fun readReportUi(context: android.content.Context): ReportUi = runCatching {
    val app = context.applicationContext as OrcaHandyApplication
    val made = ReportFiles.make(context, app.container, null)
    val files = made.logFiles
    val from = files.firstOrNull()?.let { dev.skye.orcahandy.app.LogFiles.firstLineMs(it) }
    val days = from?.let { ((made.atMs - it) / (24 * 60 * 60 * 1000L)).toInt() }
    val span = when {
        days == null -> "Empty"
        days < 1 -> "Today"
        days == 1 -> "1 day"
        else -> "$days days"
    }
    val state = app.container.repository.snapshot()
    val cams = app.container.cameraStore.config.value.cameras.count { it.isOrcaHandyCam }
    ReportUi(
        preview = made.top,
        summary = listOfNotNull(
            state.printers.size.let { if (it == 1) "1 printer" else "$it printers" },
            "slicer",
            cams.takeIf { it > 0 }?.let { if (it == 1) "1 Cam" else "$it Cams" },
        ).joinToString(" · "),
        log = if (files.isEmpty()) "Empty" else "$span · ${LogWords.size(made.logBytes)}",
        crash = CrashKeeper.read(context)?.let { SimpleDateFormat("d MMM, HH:mm", Locale.getDefault()).format(Date(it.atMs)) },
        fileName = ReportFiles.name(made.atMs),
    )
}.onFailure { OrcaLog.failed("OrcaReport", "reading the report's facts", it) }.getOrDefault(ReportUi(preview = "Couldn't be read", summary = "Couldn't be read", log = "?"))
