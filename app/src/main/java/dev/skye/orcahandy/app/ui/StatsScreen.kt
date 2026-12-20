@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)

package dev.skye.orcahandy.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.skye.orcahandy.app.cloud.BambuCloud
import dev.skye.orcahandy.app.stats.PrintStatsStore
import dev.skye.orcahandy.core.stats.PrintRecord
import dev.skye.orcahandy.core.stats.PrintResult
import dev.skye.orcahandy.core.stats.PrintStats
import dev.skye.orcahandy.core.stats.mergePrints
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Which prints the stats count: both, with a choice and "all". */
enum class StatsSource(val label: String) { ALL("All"), CLOUD("Bambu Cloud"), PHONE("This phone") }

/** Over what time. */
enum class StatsPeriod(val label: String, val days: Long?) {
    WEEK("7 days", 7),
    MONTH("30 days", 30),
    YEAR("12 months", 365),
    ALL("All time", null),
}

/** What the stats need from the app. */
data class StatsInput(
    val local: List<PrintRecord>,
    val cloud: List<PrintRecord>,
    val cloudHistory: PrintStatsStore.CloudHistory,
    val account: BambuCloud.Account,
    /** The printers, by id, for names and the printer filter. */
    val printers: List<PrinterUi>,
)

internal fun StatsInput.prints(source: StatsSource): List<PrintRecord> = when (source) {
    StatsSource.ALL -> mergePrints(local, cloud)
    StatsSource.CLOUD -> cloud
    StatsSource.PHONE -> local
}

internal fun List<PrintRecord>.within(period: StatsPeriod, now: Long = System.currentTimeMillis()): List<PrintRecord> {
    val days = period.days ?: return this
    val from = now - days * 86_400_000L
    return filter { it.startedAtEpochMs >= from }
}

/** The last 30 days in one line ("Last 30 days: 12 prints · 31 h · 92 % finished"), for the hub's row. */
@Composable
fun printsSummary(input: StatsInput): String {
    val recent = remember(input.local, input.cloud) { input.prints(StatsSource.ALL).within(StatsPeriod.MONTH) }
    val stats = remember(recent) { PrintStats.of(recent) }
    return if (stats.prints == 0) {
        "Stats, filament and recent prints"
    } else {
        "Last 30 days: " + listOfNotNull(
            if (stats.prints == 1) "1 print" else "${stats.prints} prints",
            duration(stats.seconds),
            stats.successRate?.let { "${(it * 100).toInt()} % finished" },
        ).joinToString(" · ")
    }
}

/** A card with [printsSummary] and the way into the stats. */
@Composable
fun PrintsSummaryCard(input: StatsInput, onOpen: () -> Unit) {
    Card(
        onClick = onOpen,
        modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
    ) {
        Row(Modifier.padding(horizontal = 20.dp, vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(OrcaIcons.BarChart, contentDescription = null, tint = MaterialTheme.colorScheme.onSecondaryContainer)
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text("Your prints", style = MaterialTheme.typography.titleSmallEmphasized, color = MaterialTheme.colorScheme.onSecondaryContainer)
                Text(
                    printsSummary(input),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                )
            }
            Icon(OrcaIcons.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSecondaryContainer)
        }
    }
}

/** The stats page, under the hub. */
@Composable
fun StatsPage(
    input: StatsInput,
    onBack: () -> Unit,
    onRefreshCloud: () -> Unit,
    onSignIn: () -> Unit,
    onOpenVideo: (String) -> Unit,
) {
    val signedIn = input.account.phase == BambuCloud.Phase.SIGNED_IN
    var source by rememberSaveable { mutableStateOf(StatsSource.ALL) }
    var period by rememberSaveable { mutableStateOf(StatsPeriod.MONTH) }
    var printer by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(signedIn) { if (signedIn) onRefreshCloud() }
    // One print in full, its grams to the tenth.
    var opened by remember { mutableStateOf<PrintRecord?>(null) }
    opened?.let { print ->
        AppSheet(onDismissRequest = { opened = null }) {
            val printerUi = input.printers.firstOrNull { it.id.value == print.printerId }
            val passed = printPassed(print, input.prints(source), printerUi.idleNow(), System.currentTimeMillis(), printerUi.offlineNow())
            PrintDetails(print, printerUi?.name ?: print.printerName, passed) { video -> opened = null; onOpenVideo(video) }
        }
    }
    val prints = remember(input, source, period, printer) {
        input.prints(source).within(period).filter { printer == null || it.printerId == printer }
    }
    val stats = remember(prints) { PrintStats.of(prints) }
    val names = remember(input.printers) { input.printers.associate { it.id.value to it.name } }

    SettingsPage(title = "Your prints", onBack = onBack) {
        item(key = "filters") {
            Column(Modifier.padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                ChipRow(StatsSource.entries, source, { it.label }) { source = it }
                ChipRow(StatsPeriod.entries, period, { it.label }) { period = it }
                if (input.printers.size > 1) {
                    ChipRow(listOf<String?>(null) + input.printers.map { it.id.value }, printer, { id -> id?.let { names[it] } ?: "All printers" }) {
                        printer = it
                    }
                }
            }
        }
        item(key = "cloud-state") { CloudHistoryNote(input, source, signedIn, onRefreshCloud, onSignIn) }
        item(key = "totals") { TotalsCard(stats) }
        if (stats.filament.isNotEmpty()) {
            item(key = "filament-header") { SettingsHeader("Filament") }
            item(key = "filament") { FilamentCard(stats) }
        }
        item(key = "recent-header") { SettingsHeader("Recent prints") }
        if (prints.isEmpty()) {
            item(key = "none") {
                SettingsNote(
                    if (source == StatsSource.PHONE || !signedIn) {
                        "No prints in this time yet."
                    } else {
                        "No prints in this time."
                    },
                )
            }
        } else {
            item(key = "recent") {
                SettingsGroup {
                    prints.take(40).forEach { print ->
                        // Last seen printing, but over, seen or not ([printPassed]).
                        val printerUi = input.printers.firstOrNull { it.id.value == print.printerId }
                        val passed = printPassed(print, prints, printerUi.idleNow(), System.currentTimeMillis(), printerUi.offlineNow())
                        PrintRow(print, names[print.printerId] ?: print.printerName, onOpenVideo, passed) { opened = print }
                    }
                }
            }
            if (prints.size > 40) item(key = "more") { SettingsNote("And ${prints.size - 40} more in this time.") }
        }
    }
}

@Composable
private fun <T> ChipRow(options: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit) {
    ChoicePills(options, selected, label, Modifier.padding(horizontal = 4.dp), onSelect = onSelect)
}

@Composable
private fun CloudHistoryNote(input: StatsInput, source: StatsSource, signedIn: Boolean, onRefresh: () -> Unit, onSignIn: () -> Unit) {
    if (source == StatsSource.PHONE) return
    when {
        !signedIn && input.account.phase != BambuCloud.Phase.UNAVAILABLE -> Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "Sign in for your full Bambu Cloud history.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onSignIn) { Text("Sign in") }
        }
        input.cloudHistory == PrintStatsStore.CloudHistory.LOADING -> SettingsNote("Asking Bambu Cloud for your history…")
        input.cloudHistory == PrintStatsStore.CloudHistory.FAILED -> Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "Bambu Cloud's history didn't load" + if (input.cloud.isNotEmpty()) ". Showing the last one fetched." else ".",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onRefresh) { Text("Try again") }
        }
    }
}

@Composable
private fun TotalsCard(stats: PrintStats) {
    SettingsGroup(Modifier.padding(top = 8.dp)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 16.dp)) {
            Figure("Prints", stats.prints.toString(), Modifier.weight(1f))
            Figure("Printing", if (stats.seconds == 0L) "0 h" else duration(stats.seconds), Modifier.weight(1f))
            Figure("Finished", stats.successRate?.let { "${(it * 100).toInt()} %" } ?: "–", Modifier.weight(1f))
            Figure("Filament", grams(stats.grams), Modifier.weight(1f))
        }
    }
}

@Composable
private fun Figure(label: String, value: String, modifier: Modifier) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, style = MaterialTheme.typography.titleLargeEmphasized, maxLines = 1)
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun FilamentCard(stats: PrintStats) {
    val most = stats.filament.maxOf { it.grams ?: 0.0 }.coerceAtLeast(1.0)
    SettingsGroup {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            stats.filament.take(12).forEach { use ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier
                            .size(18.dp)
                            .clip(CircleShape)
                            .background(filamentColor(use.color) ?: MaterialTheme.colorScheme.outlineVariant),
                    )
                    Spacer(Modifier.width(12.dp))
                    Text(use.type, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.width(72.dp), maxLines = 1)
                    Box(
                        Modifier
                            .weight(1f)
                            .height(8.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                    ) {
                        Box(
                            Modifier
                                .fillMaxWidth(((use.grams ?: 0.0) / most).toFloat().coerceIn(0.02f, 1f))
                                .height(8.dp)
                                .clip(RoundedCornerShape(4.dp))
                                .background(MaterialTheme.colorScheme.primary),
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Text(grams(use.grams ?: 0.0), style = MaterialTheme.typography.labelLarge, modifier = Modifier.width(56.dp), maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun PrintRow(print: PrintRecord, printerName: String?, onOpenVideo: (String) -> Unit, passed: Boolean = false, onOpen: () -> Unit = {}) {
    val (resultText, resultColor) = when (print.result ?: PrintResult.UNKNOWN.takeIf { passed }) {
        null -> "Printing" to MaterialTheme.colorScheme.primary
        PrintResult.FINISHED -> "Finished" to MaterialTheme.colorScheme.primary
        PrintResult.FAILED -> "Failed or stopped" to MaterialTheme.colorScheme.error
        PrintResult.UNKNOWN -> "Ended" to MaterialTheme.colorScheme.onSurfaceVariant
    }
    Row(Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(print.jobName.removeSuffix(".3mf").removeSuffix(".gcode"), style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                listOfNotNull(
                    printerName?.trim(),
                    whenText(print.startedAtEpochMs),
                    print.seconds?.takeIf { it > 0 }?.let { (if (print.endApproximate) "about " else "") + duration(it) },
                    print.weightGrams?.takeIf { it > 0 }?.let(::grams),
                ).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(resultText, style = MaterialTheme.typography.labelMedium, color = resultColor)
        }
        print.timelapse?.let { video ->
            FilledTonalButton(onClick = { onOpenVideo(video) }) {
                Icon(OrcaIcons.Videocam, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Timelapse")
            }
        }
    }
}

/** "3 h 25 min", "45 min", "under a minute". */
internal fun duration(seconds: Long): String {
    val minutes = seconds / 60
    return when {
        minutes < 1 -> "under a minute"
        minutes < 60 -> "$minutes min"
        minutes % 60 == 0L -> "${minutes / 60} h"
        else -> "${minutes / 60} h ${minutes % 60} min"
    }
}

/** "820 g", "1.4 kg": rounded, not cut (74.6 g was "74 g"). */
internal fun grams(value: Double): String = when {
    value <= 0.0 -> "–"
    value < 999.5 -> "${kotlin.math.round(value).toLong()} g"
    else -> String.format(Locale.US, "%.1f kg", value / 1_000)
}

/**
 * A print last seen printing is over, seen or not (else one from the day before could still say
 * "Printing", the app closed before its end): a later one began on that printer, the printer reports no print now
 * ([printerIdleNow]), it began more than [LONGEST_PRINT_MS] ago, or more than [LONGEST_UNSEEN_PRINT_MS] ago with the printer
 * reporting nothing at all ([printerOffline]: switched off since).
 */
internal fun printPassed(
    print: PrintRecord,
    prints: List<PrintRecord>,
    printerIdleNow: Boolean,
    now: Long,
    printerOffline: Boolean = false,
): Boolean = print.result == null && (
    prints.any { it.printerId == print.printerId && it.startedAtEpochMs > print.startedAtEpochMs } ||
        printerIdleNow ||
        now - print.startedAtEpochMs > (if (printerOffline) LONGEST_UNSEEN_PRINT_MS else LONGEST_PRINT_MS)
    )

/** The printer reports, freshly, that it has no print under way. */
internal fun PrinterUi?.idleNow(): Boolean = this != null && isOnline && !isStale && !printInProgress

/** The printer reports nothing at all (offline, off, or gone from the account). */
internal fun PrinterUi?.offlineNow(): Boolean = this == null || !isOnline

/** No print runs longer than this: one still "running" after it ended without the app seeing it. */
private const val LONGEST_PRINT_MS = 3L * 24 * 60 * 60 * 1000

/** A print whose printer has said nothing since is taken as over after a day (a moment offline doesn't end it). */
private const val LONGEST_UNSEEN_PRINT_MS = 24L * 60 * 60 * 1000

/** "74.3 g", "1.24 kg": a print's details, to the tenth of a gram. */
internal fun exactGrams(value: Double): String = when {
    value <= 0.0 -> "–"
    value < 999.95 -> String.format(Locale.US, "%.1f g", value)
    else -> String.format(Locale.US, "%.2f kg", value / 1_000)
}

/** A slot as Bambu's history numbers it (unit * 4 + slot): "A1" to "D4", the external spool; null for others. */
internal fun traySlot(tray: Int?): String? = when (tray) {
    null -> null
    in 0..15 -> "${'A' + tray / 4}${tray % 4 + 1}"
    254, 255 -> "External"
    else -> null
}

/** One print in full: when, how long, how it ended, each filament to the tenth of a gram, its layers and timelapse. */
@Composable
internal fun PrintDetails(print: PrintRecord, printerName: String?, passed: Boolean = false, onOpenVideo: (String) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(print.jobName.removeSuffix(".3mf").removeSuffix(".gcode"), style = MaterialTheme.typography.titleLarge, maxLines = 3, overflow = TextOverflow.Ellipsis)
        val ended = print.endedAtEpochMs?.let { end ->
            Instant.ofEpochMilli(end).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("HH:mm"))
        }
        Text(
            listOfNotNull(
                printerName?.trim(),
                whenTextWithClock(print.startedAtEpochMs) + (ended?.let { " to $it" } ?: ""),
                print.seconds?.takeIf { it > 0 }?.let { (if (print.endApproximate) "about " else "") + duration(it) },
            ).joinToString(" · "),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        val (resultText, resultColor) = when (print.result ?: PrintResult.UNKNOWN.takeIf { passed }) {
            null -> "Printing" to MaterialTheme.colorScheme.primary
            PrintResult.FINISHED -> "Finished" to MaterialTheme.colorScheme.primary
            PrintResult.FAILED -> "Failed or stopped" to MaterialTheme.colorScheme.error
            PrintResult.UNKNOWN -> "Ended" to MaterialTheme.colorScheme.onSurfaceVariant
        }
        Text(resultText, style = MaterialTheme.typography.labelLarge, color = resultColor)
        Spacer(Modifier.height(10.dp))
        val total = print.weightGrams ?: print.filaments.sumOf { it.grams ?: 0.0 }.takeIf { it > 0 }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Filament", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            Text(total?.let(::exactGrams) ?: "–", style = MaterialTheme.typography.titleMedium)
        }
        print.filaments.forEach { use ->
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                ColourDot(use.color, size = 22)
                Spacer(Modifier.width(12.dp))
                Text(
                    listOfNotNull(use.type.ifBlank { null } ?: "Filament", traySlot(use.tray)).joinToString(" · "),
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(use.grams?.let(::exactGrams) ?: "–", style = MaterialTheme.typography.bodyLarge)
            }
        }
        print.totalLayers?.takeIf { it > 0 }?.let { layers ->
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Layers", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                Text(layers.toString(), style = MaterialTheme.typography.bodyLarge)
            }
        }
        print.timelapse?.let { video ->
            Spacer(Modifier.height(12.dp))
            FilledTonalButton(onClick = { onOpenVideo(video) }) {
                Icon(OrcaIcons.Videocam, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Timelapse")
            }
        }
    }
}

/** "Today 14:02", "Yesterday 09:30", "3 Dec", "3 Dec 2025". */
internal fun whenText(epochMs: Long, zone: ZoneId = ZoneId.systemDefault(), today: LocalDate = LocalDate.now(zone)): String {
    val time = Instant.ofEpochMilli(epochMs).atZone(zone)
    val day = time.toLocalDate()
    val clock = time.format(DateTimeFormatter.ofPattern("HH:mm"))
    return when {
        day == today -> "Today $clock"
        day == today.minusDays(1) -> "Yesterday $clock"
        day.year == today.year -> time.format(DateTimeFormatter.ofPattern("d MMM", Locale.getDefault()))
        else -> time.format(DateTimeFormatter.ofPattern("d MMM yyyy", Locale.getDefault()))
    }
}

/**
 * As [whenText], with the clock on older days too ("18 Dec, 12:26"): a print's details say when it began, where the list's
 * "18 Dec" alone read as "18 Dec to 12:47".
 */
internal fun whenTextWithClock(epochMs: Long, zone: ZoneId = ZoneId.systemDefault(), today: LocalDate = LocalDate.now(zone)): String {
    val time = Instant.ofEpochMilli(epochMs).atZone(zone)
    val day = time.toLocalDate()
    val text = whenText(epochMs, zone, today)
    return if (day == today || day == today.minusDays(1)) text else text + ", " + time.format(DateTimeFormatter.ofPattern("HH:mm"))
}

/** Bambu's "1A1A1AFF" (or "#1A1A1AFF", or six digits) as a colour; null when it isn't one. */
internal fun filamentColor(text: String?): Color? {
    val hex = text?.removePrefix("#")?.takeIf { it.length == 6 || it.length == 8 } ?: return null
    val value = hex.toLongOrNull(16) ?: return null
    val rgb = if (hex.length == 8) value shr 8 else value
    return Color(0xFF000000 or rgb)
}
