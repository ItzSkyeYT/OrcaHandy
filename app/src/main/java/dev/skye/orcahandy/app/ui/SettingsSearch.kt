package dev.skye.orcahandy.app.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.material3.Text
import androidx.compose.ui.unit.dp
import java.text.Normalizer
import kotlinx.coroutines.delay

/**
 * One setting as the search knows it: the page it is on ([section], null for the hub itself), the
 * key its row carries ([key], see [settingHighlight]), its title, and [words]: other words people
 * use for it, never shown. A search finds a setting by any of them, so "dark mode" finds Theme and
 * "logout" finds Sign out.
 */
data class SettingEntry(
    val section: SettingsSection?,
    val key: String,
    val title: String,
    val icon: ImageVector,
    val words: String = "",
    /** A printer's own settings (they open that printer's page), or null. */
    val printerId: String? = null,
    /** On the Bambu Lab account's page (everything cloud is there); [key] then only names it. */
    val accountPage: Boolean = false,
) {
    /** Where it is, as the result shows it. */
    val place: String get() = when {
        accountPage -> "Bambu Lab account"
        section != null -> section.title
        printerId != null -> "Printers"
        else -> "Settings"
    }
}

/**
 * Every setting on the hub and its pages, in their order. SettingsSearchTest holds it to the
 * screens: each key here must be on a row of SettingsScreen.kt.
 */
val SETTINGS_INDEX: List<SettingEntry> = listOf(
    SettingEntry(SettingsSection.STATS, "prints", "Your prints", OrcaIcons.BarChart, "stats statistics history hours filament grams success rate recent timelapse used"),
    SettingEntry(null, "printers", "Printers", OrcaIcons.Printer, "printer list machines bambu p2s rename remove hide connection"),
    SettingEntry(null, "cameras", "Cameras", OrcaIcons.Videocam, "camera webcam orcahandy cam phone ip camera rtsp mjpeg live view timelapse snapshot"),
    SettingEntry(SettingsSection.CAMERA, "set-up-cam", "Use a spare phone as a camera", OrcaIcons.Videocam, "orcahandy cam phone pair pairing qr code scan old phone webcam"),
    SettingEntry(SettingsSection.PRINTERS, "add-printer", "Add a printer", OrcaIcons.Add, "new printer connect setup ip address access code serial lan developer mode"),
    SettingEntry(SettingsSection.PRINTERS, "print-start", "Start prints from this phone", OrcaIcons.Printer, "print file start queue experimental storage"),
    SettingEntry(null, "notifications", "Notifications", OrcaIcons.Notifications, "alerts notify finished failed done progress sound"),
    SettingEntry(SettingsSection.ALERTS, "notifications-permission", "Print alerts", OrcaIcons.Notifications, "paused pause first layer almost done minutes before end bed cooled cool plate heads up notify quiet hours night silent do not disturb sleep spool running low filament empty grams left warning"),
    SettingEntry(null, "appearance", "Appearance", OrcaIcons.Palette, "look theme colours colors dark light start screen"),
    SettingEntry(null, "phone-move", "Back up your settings", OrcaIcons.Key, "back up backup restore export import save transfer move new phone file password"),
    SettingEntry(null, "account", "Bambu Lab account", OrcaIcons.Account, "sign in login log in cloud bambu handy profile picture name"),
    SettingEntry(null, "sign-out", "Sign out", OrcaIcons.Logout, "log out logout disconnect leave account", accountPage = true),
    SettingEntry(null, "help", "Help and about", OrcaIcons.Help, "help how to guide version licence license about credits open source"),
    SettingEntry(null, "report", "Report a problem", OrcaIcons.Bug, "bug report problem issue crash log logs logcat send share copy save file feedback broken error"),

    SettingEntry(SettingsSection.APPEARANCE, "theme", "Theme", OrcaIcons.Palette, "dark mode light mode night system"),
    SettingEntry(SettingsSection.APPEARANCE, "material-you", "Material You colours", OrcaIcons.Palette, "dynamic colors wallpaper monet palette"),
    SettingEntry(SettingsSection.APPEARANCE, "pure-black", "Pure black", OrcaIcons.Palette, "amoled oled black background battery"),
    SettingEntry(SettingsSection.APPEARANCE, "ams-look", "AMS like the printer's screen", OrcaIcons.Palette, "ams look drawing tiles spools filament bambu handy screen style toggle"),
    SettingEntry(SettingsSection.APPEARANCE, "start-screen", "Open on", OrcaIcons.Home, "start screen startup launch opens first page home wall list"),
    SettingEntry(SettingsSection.APPEARANCE, "chip-text", "Status bar chip shows", OrcaIcons.Notifications, "live update now bar status bar chip percent time left finish notification android 16"),

    SettingEntry(SettingsSection.CAMERA, "camera-sources", "All your cameras", OrcaIcons.Videocam, "add camera orcahandy cam phone ip camera rtsp mjpeg hls groups sources webcam pair motion alerts movement someone near printer intruder notification picture"),
    SettingEntry(SettingsSection.CAMERA, "live-start", "Start the live view", OrcaIcons.Videocam, "autostart auto start wifi wi-fi mobile data stream play"),
    SettingEntry(null, "cloud-camera", "Camera away from home", OrcaIcons.Cloud, "remote away outside internet bambu studio cloud camera", accountPage = true),
    SettingEntry(SettingsSection.CAMERA, "turn-relay", "TURN relay for Cams away from home", OrcaIcons.Cloud, "turn relay stun webrtc remote away mobile data network cam firewall nat"),
    SettingEntry(SettingsSection.CAMERA, "save-to", "Save to", OrcaIcons.PhotoCamera, "folder gallery photos videos snapshots clips storage location album"),
    SettingEntry(SettingsSection.CAMERA, "timelapse", "OrcaHandy timelapse", OrcaIcons.Schedule, "time lapse video layer interval recording"),

    SettingEntry(null, "hidden-printers", "Hidden on this phone", OrcaIcons.VisibilityOff, "hidden unhide show account printers", accountPage = true),
    SettingEntry(null, "signed-controls", "Signed controls", OrcaIcons.Key, "developer mode plugin signature signed commands lan only", accountPage = true),
)

/** The index plus one entry per printer, which opens that printer's settings. */
fun settingsIndex(printers: List<PrinterUi>): List<SettingEntry> = SETTINGS_INDEX + printers.map { printer ->
    SettingEntry(
        section = null,
        key = "printer-" + printer.id.value,
        title = printer.name,
        icon = printer.source.icon,
        words = listOfNotNull(printer.model, "printer settings rename name ip address access code serial connection remove cameras opens on")
            .joinToString(" "),
        printerId = printer.id.value,
    )
}

/** Lower case, accents gone, punctuation as spaces: "Wi-Fi" and "wifi", "é" and "e" meet. */
internal fun foldForSearch(text: String): String =
    Normalizer.normalize(text, Normalizer.Form.NFD)
        .replace(Regex("\\p{M}+"), "")
        .lowercase()
        .replace(Regex("[^a-z0-9]+"), " ")
        .trim()

/**
 * The settings [query] finds, best first. Every word of the query has to match a word of the
 * entry: exactly, as its start, or, for words of four letters and more, with one slip (two from
 * eight letters). A title counts more than the hidden words.
 */
fun searchSettings(query: String, entries: List<SettingEntry>): List<SettingEntry> {
    val tokens = foldForSearch(query).split(' ').filter { it.isNotEmpty() }
    if (tokens.isEmpty()) return emptyList()
    return entries
        .mapNotNull { entry ->
            val title = foldForSearch(entry.title).split(' ')
            val other = foldForSearch(entry.words + " " + entry.place).split(' ').filter { it.isNotEmpty() }
            // Also the title's words joined, so "wifi" finds "Wi-Fi" and "logout" finds "log out".
            val joined = listOf(title.joinToString(""))
            var score = 0
            for (token in tokens) {
                val inTitle = (title + joined).maxOf { matchScore(token, it) }
                val inOther = other.maxOfOrNull { matchScore(token, it) } ?: 0
                val best = maxOf(inTitle * 2, inOther)
                if (best == 0) return@mapNotNull null
                score += best
            }
            entry to score
        }
        .sortedByDescending { it.second }
        .map { it.first }
}

/** 3 for the same word, 2 for its start, 1 for a slip; 0 for no match. */
private fun matchScore(token: String, word: String): Int = when {
    word.isEmpty() -> 0
    word == token -> 3
    word.startsWith(token) -> 2
    token.length >= 4 && withinSlips(token, word.take(token.length + 1), if (token.length >= 8) 2 else 1) -> 1
    else -> 0
}

/** True when [a] and [b] differ by at most [max] letters added, dropped, changed or swapped. */
private fun withinSlips(a: String, b: String, max: Int): Boolean {
    if (kotlin.math.abs(a.length - b.length) > max + 1) return false
    val d = Array(a.length + 1) { IntArray(b.length + 1) }
    for (i in 0..a.length) d[i][0] = i
    for (j in 0..b.length) d[0][j] = j
    for (i in 1..a.length) {
        for (j in 1..b.length) {
            val cost = if (a[i - 1] == b[j - 1]) 0 else 1
            d[i][j] = minOf(d[i - 1][j] + 1, d[i][j - 1] + 1, d[i - 1][j - 1] + cost)
            if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) d[i][j] = minOf(d[i][j], d[i - 2][j - 2] + 1)
        }
    }
    // The word may go on past the typed part ("notif" in "notifications" with a slip): best prefix of b.
    return (0..b.length).minOf { d[a.length][it] } <= max
}

/** The key of the row a search result opened, lit for a moment so the eye finds it. */
val LocalSettingHighlight = compositionLocalOf<String?> { null }

/** On the row with [key]: when a search opened it, scroll it into view and light it briefly. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Modifier.settingHighlight(key: String?): Modifier {
    if (key == null || LocalSettingHighlight.current != key) return this
    val requester = remember { BringIntoViewRequester() }
    val glow = remember { Animatable(0f) }
    val color = MaterialTheme.colorScheme.primary
    LaunchedEffect(key) {
        delay(150)
        runCatching { requester.bringIntoView() }
        glow.animateTo(0.22f, tween(250))
        delay(1_100)
        glow.animateTo(0f, tween(900))
    }
    return this
        .bringIntoViewRequester(requester)
        .drawBehind { drawRect(color.copy(alpha = glow.value)) }
}

/** The hub's search box. */
@Composable
fun SettingsSearchField(query: String, onQueryChange: (String) -> Unit, modifier: Modifier = Modifier) {
    OutlinedTextField(
        value = query,
        onValueChange = { onQueryChange(it.replace("\n", "")) },
        singleLine = true,
        placeholder = { Text("Search settings") },
        leadingIcon = { Icon(OrcaIcons.Search, contentDescription = null) },
        trailingIcon = if (query.isNotEmpty()) {
            { Named("Clear the search") { IconButton(onClick = { onQueryChange("") }) { Icon(OrcaIcons.Close, contentDescription = "Clear the search") } } }
        } else {
            null
        },
        shape = CircleShape,
        colors = OutlinedTextFieldDefaults.colors(
            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            unfocusedBorderColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        ),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        modifier = modifier.fillMaxWidth().padding(horizontal = 4.dp),
    )
}
