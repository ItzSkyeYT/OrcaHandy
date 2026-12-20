@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package dev.skye.orcahandy.app.ui

import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Button
import androidx.compose.foundation.clickable
import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.skye.orcahandy.app.AppearanceSettings
import dev.skye.orcahandy.app.CameraAutoStart
import dev.skye.orcahandy.app.CameraSettings
import dev.skye.orcahandy.app.StartScreen
import dev.skye.orcahandy.app.ThemeMode
import dev.skye.orcahandy.app.TimelapseMode
import dev.skye.orcahandy.app.cloud.BambuCloud
import dev.skye.orcahandy.core.PrinterId
import dev.skye.orcahandy.core.camera.CustomCamera
import dev.skye.orcahandy.core.cloud.CloudPrinter

/** The pages under Settings. Null means the hub itself (the avatar's page). */
enum class SettingsSection(val title: String) {
    APPEARANCE("Appearance"),
    CAMERA("Cameras"),
    PRINTERS("Printers"),
    STATS("Your prints"),
    SPOOLS("Your spools"),
    ALERTS("Notifications"),
    MAKERWORLD("MakerWorld"),
    REPORT("Report a problem"),
}

data class SettingsState(
    val appearance: AppearanceSettings,
    val camera: CameraSettings,
    val notificationsOn: Boolean,
    val account: BambuCloud.Account,
    /** The user's printers, to open each one's settings. */
    val printers: List<PrinterUi>,
    /** Account printers hidden on this phone, to bring back. */
    val hiddenPrinters: List<CloudPrinter>,
    /** Extra cameras set up on this phone (groups' and printers'). */
    val cameraCount: Int = 0,
    /** The prints for the stats; null leaves the stats out. */
    val stats: StatsInput? = null,
    /** "Your spools" (#12). */
    val spools: List<dev.skye.orcahandy.core.stats.SpoolList.Row> = emptyList(),
    /** OrcaHandy Cam phones paired with this phone. */
    val cams: List<CustomCamera> = emptyList(),
    /** The TURN relay for Cams away from home, or null. */
    val turnRelay: dev.skye.orcahandy.core.camera.TurnRelay? = null,
)

class SettingsActions(
    val onBack: () -> Unit,
    val onSection: (SettingsSection?) -> Unit,
    val onAppearanceChange: ((AppearanceSettings) -> AppearanceSettings) -> Unit,
    val onCameraChange: ((CameraSettings) -> CameraSettings) -> Unit,
    val onPickFolder: () -> Unit,
    val onNotifications: () -> Unit,
    val onOpenPrinter: (PrinterId) -> Unit,
    val onShowHiddenPrinter: (String) -> Unit,
    val onAccount: () -> Unit,
    val onSignOut: () -> Unit,
    /** Opens the cameras and groups screen. */
    val onCameras: () -> Unit,
    val onSignIn: () -> Unit,
    val onRetryCloud: () -> Unit,
    val onAddByIp: () -> Unit,
    val onHelp: () -> Unit,
    /** A search result: its page, with its row lit. */
    val onOpenSetting: (SettingEntry) -> Unit,
    val onRefreshCloudHistory: () -> Unit = {},
    /** "Add a camera", OrcaHandy Cam first, from the hub or Settings > Cameras. */
    val onAddCamera: () -> Unit = {},
    /** Plays one of OrcaHandy's timelapses (a content URI). */
    val onOpenVideo: (String) -> Unit = {},
    /** A new TURN relay (null: none), kept here and handed to every Cam at home. */
    val onTurnRelay: (dev.skye.orcahandy.core.camera.TurnRelay?) -> Unit = {},
    /** Settings › MakerWorld, drawn by the app that has it (Android); null: no such row (iOS, for now). */
    val makerWorldPage: (@Composable (onBack: () -> Unit) -> Unit)? = null,
)

/**
 * The avatar's page and its pages: the account, a search over every setting, and the categories.
 * [highlight] is the key of the row a search result opened (see [settingHighlight]).
 */
@Composable
fun SettingsScreen(
    state: SettingsState, section: SettingsSection?, actions: SettingsActions, highlight: String? = null,
    /** The hub as the Me tab: a tab has nowhere to go back to. */
    isTab: Boolean = false,
) {
    CompositionLocalProvider(LocalSettingHighlight provides highlight) {
        when (section) {
            null -> SettingsHome(state, actions, isTab)
            SettingsSection.APPEARANCE -> AppearancePage(state.appearance, actions)
            SettingsSection.CAMERA -> CameraPage(state, actions)
            SettingsSection.PRINTERS -> PrintersPage(state, actions)
            SettingsSection.ALERTS -> AlertsPage(state, actions)
            SettingsSection.SPOOLS -> SpoolsPage(
                state.spools,
                printerName = { id -> state.printers.firstOrNull { it.id.value == id }?.name?.trim() ?: "a removed printer" },
                onBack = { actions.onSection(null) },
            )
            SettingsSection.MAKERWORLD -> actions.makerWorldPage?.invoke { actions.onSection(null) }
            SettingsSection.REPORT -> ReportProblemPage(onBack = { actions.onSection(null) })
            SettingsSection.STATS -> state.stats?.let { input ->
                StatsPage(
                    input,
                    onBack = { actions.onSection(null) },
                    onRefreshCloud = actions.onRefreshCloudHistory,
                    onSignIn = actions.onSignIn,
                    onOpenVideo = actions.onOpenVideo,
                )
            }
        }
    }
}

// ---------------------------------------------------------------- the hub

@Composable
private fun SettingsHome(state: SettingsState, actions: SettingsActions, isTab: Boolean) {
    var query by rememberSaveable { mutableStateOf("") }
    OnTabAgain { query = "" }
    val index = remember(state.printers) { settingsIndex(state.printers) }
    val results = remember(query, index) { searchSettings(query, index) }
    val backUp = rememberPhoneMove()
    // The account in one row (all of the cloud is on its page), the search
    // right under it, then a short list of pages in small groups, nothing to switch on the hub itself.
    val twoColumns = rememberWindowShape().hasTwoColumns
    SettingsPage(title = "Settings", onBack = if (isTab) null else actions.onBack, maxWidth = if (twoColumns) 1000.dp else 640.dp, columns = false) {
        if (twoColumns) {
            item(key = "you-and-search") {
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { AccountRow(state.account, actions.onAccount) }
                    SettingsSearchField(query, { query = it }, Modifier.weight(1f).padding(top = 8.dp))
                }
            }
        } else {
            item(key = "you") { AccountRow(state.account, actions.onAccount) }
            item(key = "search") {
                SettingsSearchField(query, { query = it }, Modifier.padding(top = 12.dp, bottom = 4.dp))
            }
        }
        if (query.isNotBlank()) {
            item(key = "results") {
                if (results.isEmpty()) {
                    SettingsNote("Nothing found for “${query.trim()}”.")
                } else {
                    SettingsGroup(Modifier.padding(top = 8.dp)) {
                        results.take(12).forEach { entry ->
                            SettingsLinkRow(entry.icon, entry.title, entry.place) {
                                // A setting on the hub itself: back to the rows, with it lit.
                                if (entry.section == null && entry.printerId == null) query = ""
                                actions.onOpenSetting(entry)
                            }
                        }
                    }
                }
            }
        } else {
            val things: @Composable () -> Unit = {
                SettingsHeader("Your printers and cameras")
                SettingsGroup {
                    SettingsLinkRow(OrcaIcons.Printer, "Printers", printersSummary(state), key = "printers") {
                        actions.onSection(SettingsSection.PRINTERS)
                    }
                    CamerasLink(state, actions)
                    state.stats?.let { input ->
                        SettingsLinkRow(OrcaIcons.BarChart, "Your prints", printsSummary(input), key = "prints") {
                            actions.onSection(SettingsSection.STATS)
                        }
                    }
                }
            }
            val phone: @Composable () -> Unit = {
                SettingsHeader("This phone")
                SettingsGroup {
                    NotificationsLink(state, actions)
                    if (actions.makerWorldPage != null) {
                        SettingsLinkRow(OrcaIcons.MakerWorld, "MakerWorld", "For you, interests, gear", key = "makerworld") {
                            actions.onSection(SettingsSection.MAKERWORLD)
                        }
                    }
                    SettingsLinkRow(OrcaIcons.Palette, "Appearance", appearanceSummary(state.appearance), key = "appearance") {
                        actions.onSection(SettingsSection.APPEARANCE)
                    }
                    backUp?.let { open ->
                        SettingsRow(
                            OrcaIcons.Key, "Back up your settings",
                            "Printers, cameras and settings in one file, with a password",
                            onClick = open, key = "phone-move",
                        )
                    }
                }
            }
            val help: @Composable () -> Unit = {
                SettingsGroup(Modifier.padding(top = 16.dp)) {
                    SettingsLinkRow(OrcaIcons.Help, "Help and about", "Guide, version, credits", key = "help", onClick = actions.onHelp)
                    SettingsLinkRow(OrcaIcons.Bug, "Report a problem", "Logs and settings", key = "report") { actions.onSection(SettingsSection.REPORT) }
                }
            }
            if (twoColumns) {
                item(key = "both") {
                    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        Column(Modifier.weight(1f)) { things(); help() }
                        Column(Modifier.weight(1f)) { phone() }
                    }
                }
            } else {
                item(key = "things") { Column { things() } }
                item(key = "phone") { Column { phone() } }
                item(key = "help") { Column { help() } }
            }
        }
    }
}

/**
 * The Bambu Lab account in one row at the top of the hub; its page holds everything cloud (the account's printers
 * and hidden ones, the camera away from home, signed controls, signing in and out).
 */
@Composable
private fun AccountRow(account: BambuCloud.Account, onOpen: () -> Unit) {
    val (title, body) = when (account.phase) {
        BambuCloud.Phase.SIGNED_IN -> (account.nickname ?: "Signed in") to "Bambu Lab account · connected"
        BambuCloud.Phase.WORKING, BambuCloud.Phase.SIGNING_IN -> "Connecting to Bambu Cloud" to (account.step ?: "One moment…")
        BambuCloud.Phase.FAILED -> "Bambu Cloud stopped" to (account.problem ?: "Something went wrong.") + " Tap to try again."
        BambuCloud.Phase.UNAVAILABLE -> "On this network only" to "Bambu Cloud is not part of this build."
        else -> "Bambu Lab account" to "Not signed in"
    }
    val warning = account.pluginNotice ?: account.problem.takeIf { account.phase == BambuCloud.Phase.SIGNED_IN }
    Card(
        onClick = onOpen,
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp).settingHighlight(key = "account"),
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            AccountAvatar(account, size = 44.dp)
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = MaterialTheme.typography.titleMediumEmphasized, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                warning?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            }
            Icon(OrcaIcons.ChevronRight, contentDescription = "Bambu Lab account", tint = MaterialTheme.colorScheme.outline)
        }
    }
}

/** Cameras on the hub: the Cams by name with how they are, then how many others. */
@Composable
private fun CamerasLink(state: SettingsState, actions: SettingsActions) {
    val camStates = rememberCamStates(state.cams)
    val others = (state.cameraCount - state.cams.size).coerceAtLeast(0)
    val summary = when {
        state.cams.isEmpty() && others == 0 -> "The printers' own"
        else -> (
            state.cams.map { cam -> cam.name + (camStates[cam.id]?.let { " " + it.substringBefore(',').lowercase() } ?: "") } +
                listOfNotNull(
                    when (others) {
                        0 -> null
                        1 -> if (state.cams.isEmpty()) "1 extra camera" else "1 more"
                        else -> if (state.cams.isEmpty()) "$others extra cameras" else "$others more"
                    },
                )
            ).joinToString(", ")
    }
    SettingsLinkRow(OrcaIcons.Videocam, "Cameras", summary, key = "cameras") { actions.onSection(SettingsSection.CAMERA) }
}

/** Notifications on the hub: off, or on with the quiet hours; the page has the permission and every alert. */
@Composable
private fun NotificationsLink(state: SettingsState, actions: SettingsActions) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val settings = (context.applicationContext as dev.skye.orcahandy.app.OrcaHandyApplication).container.settings
    val headsUps by settings.headsUps.collectAsState()
    SettingsLinkRow(
        OrcaIcons.Notifications,
        "Notifications",
        if (!state.notificationsOn) {
            "Off"
        } else {
            "On" + (headsUps.quiet?.let { " · quiet ${it.words}" } ?: "") +
                if (headsUps.on.isEmpty()) " · finished and failed only" else " · ${headsUps.on.size + 2} kinds of alerts"
        },
        key = "notifications",
    ) { actions.onSection(SettingsSection.ALERTS) }
}

private fun themeName(mode: ThemeMode) = when (mode) {
    ThemeMode.SYSTEM -> "Follow the phone"
    ThemeMode.LIGHT -> "Light"
    ThemeMode.DARK -> "Dark"
}

private fun startScreenName(screen: StartScreen) = when (screen) {
    StartScreen.ONLY_PRINTER -> "The printer, if only one"
    StartScreen.LIST -> "The printer list"
    StartScreen.CAMERA_WALL -> "The camera wall"
}

private fun appearanceSummary(a: AppearanceSettings) = themeName(a.theme) +
    if (a.materialYou && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) ", Material You colours" else ""

private fun chipName(choice: dev.skye.orcahandy.app.ChipText) = when (choice) {
    dev.skye.orcahandy.app.ChipText.PERCENT -> "How far it is (42%)"
    dev.skye.orcahandy.app.ChipText.TIME_LEFT -> "Time left (1h20)"
    dev.skye.orcahandy.app.ChipText.FINISH_TIME -> "When it's done (14:05)"
}

private fun autoStartName(mode: CameraAutoStart) = when (mode) {
    CameraAutoStart.WIFI_ONLY -> "On Wi-Fi only"
    CameraAutoStart.ALWAYS -> "Always"
    CameraAutoStart.NEVER -> "Never"
}

private fun printersSummary(state: SettingsState) = when (state.printers.size) {
    0 -> "None yet"
    1 -> "1 printer"
    else -> "${state.printers.size} printers"
}

private fun camerasSummary(state: SettingsState) = when (state.cameraCount) {
    0 -> "The printers' own"
    1 -> "1 extra camera"
    else -> "${state.cameraCount} extra cameras"
}


// ---------------------------------------------------------------- appearance

/** Issue #21: which moments of a print notify, beyond finished and failed (always on). */
@Composable
private fun AlertsPage(state: SettingsState, actions: SettingsActions) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val settings = (context.applicationContext as dev.skye.orcahandy.app.OrcaHandyApplication).container.settings
    val headsUps by settings.headsUps.collectAsState()
    // One Notifications page, the phone's permission first, then every alert.
    SettingsPage(title = "Notifications", onBack = { actions.onSection(null) }) {
        item(key = "permission") {
            SettingsGroup(Modifier.padding(top = 8.dp)) {
                SettingsRow(
                    OrcaIcons.Notifications,
                    if (state.notificationsOn) "On for OrcaHandy" else "Off for OrcaHandy",
                    if (state.notificationsOn) "Each kind in Android's settings" else "Tap to turn on",
                    onClick = actions.onNotifications,
                    key = "notifications-permission",
                ) {
                    // On, the switch lives in Android's own settings, which this opens.
                    if (state.notificationsOn) Icon(OrcaIcons.OpenInNew, contentDescription = null, tint = MaterialTheme.colorScheme.outline)
                }
            }
        }
        item(key = "alerts-intro") {
            Text(
                "Finished and failed prints always notify.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }
        item(key = "alerts") {
            SettingsGroup {
                dev.skye.orcahandy.core.PrintHeadsUp.entries.forEach { kind ->
                    SettingsSwitchRow(
                        OrcaIcons.Notifications,
                        kind.title,
                        when (kind) {
                            dev.skye.orcahandy.core.PrintHeadsUp.ALMOST_DONE -> "${headsUps.almostDoneMinutes} minutes before the end"
                            dev.skye.orcahandy.core.PrintHeadsUp.LOW_SPOOL -> "Under ${headsUps.lowSpoolGrams} g, once per spool"
                            else -> kind.summary
                        },
                        kind in headsUps.on,
                        key = "alert-${kind.key}",
                    ) { on -> settings.setHeadsUp(kind, on) }
                }
            }
        }
        item(key = "quiet-header") { SettingsHeader("Quiet hours") }
        item(key = "quiet") {
            Column {
                Text(
                    "Silent, except failures, pauses and printer problems.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
                val hours = listOf(null) + dev.skye.orcahandy.core.QuietHours.CHOICES
                ChoicePills(hours, headsUps.quiet, { it?.words ?: "Off" }, Modifier.padding(horizontal = 16.dp)) { settings.setQuietHours(it) }
            }
        }
        if (dev.skye.orcahandy.core.PrintHeadsUp.ALMOST_DONE in headsUps.on) {
            item(key = "almost-done-header") { SettingsHeader("Almost done comes") }
            item(key = "almost-done") {
                ChoicePills(
                    dev.skye.orcahandy.core.PrintHeadsUp.ALMOST_DONE_CHOICES, headsUps.almostDoneMinutes, { "$it min before" }, Modifier.padding(horizontal = 16.dp),
                ) { settings.setAlmostDoneMinutes(it) }
            }
        }
        // Issue #16: the line a loaded spool's estimate goes under, like "Almost done comes" above.
        if (dev.skye.orcahandy.core.PrintHeadsUp.LOW_SPOOL in headsUps.on) item(key = "low-spool-header") { SettingsHeader("Spool running low under") }
        if (dev.skye.orcahandy.core.PrintHeadsUp.LOW_SPOOL in headsUps.on) item(key = "low-spool") {
            Column {
                Text(
                    "Once per spool.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
                ChoicePills(
                    dev.skye.orcahandy.core.stats.LowSpoolWatch.CHOICES, headsUps.lowSpoolGrams, { "$it g" }, Modifier.padding(horizontal = 16.dp),
                ) { settings.setLowSpoolGrams(it) }
            }
        }
    }
}

@Composable
private fun AppearancePage(appearance: AppearanceSettings, actions: SettingsActions) {
    var choosingTheme by rememberSaveable { mutableStateOf(false) }
    var choosingStart by rememberSaveable { mutableStateOf(false) }
    var choosingChip by rememberSaveable { mutableStateOf(false) }
    SettingsPage(title = "Appearance", onBack = { actions.onSection(null) }) {
        item(key = "theme") {
            SettingsGroup(Modifier.padding(top = 8.dp)) {
                SettingsRow(OrcaIcons.Palette, "Theme", themeName(appearance.theme), onClick = { choosingTheme = true }, key = "theme")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    SettingsSwitchRow(
                        OrcaIcons.Palette,
                        "Material You colours",
                        "Colours from your wallpaper",
                        appearance.materialYou,
                        key = "material-you",
                    ) { on -> actions.onAppearanceChange { it.copy(materialYou = on) } }
                }
                SettingsSwitchRow(
                    OrcaIcons.Palette,
                    "Pure black",
                    "Black background in the dark theme",
                    appearance.pureBlack,
                    key = "pure-black",
                ) { on -> actions.onAppearanceChange { it.copy(pureBlack = on) } }
            }
        }
        item(key = "ams-header") { SettingsHeader("Printers") }
        item(key = "ams") {
            SettingsGroup {
                SettingsSwitchRow(
                    OrcaIcons.Palette,
                    "AMS like the printer's screen",
                    if (appearance.amsLikeScreen) "As on the printer's screen"
                    else "A tile per spool, like Bambu Handy",
                    appearance.amsLikeScreen,
                    key = "ams-look",
                ) { on -> actions.onAppearanceChange { it.copy(amsLikeScreen = on) } }
            }
        }
        item(key = "start-header") { SettingsHeader("When OrcaHandy opens") }
        item(key = "start") {
            SettingsGroup {
                SettingsRow(OrcaIcons.Home, "Open on", startScreenName(appearance.startScreen), onClick = { choosingStart = true }, key = "start-screen")
            }
        }
        // Issue #27: Android 16 shows a running print as a chip in the status bar (Samsung: in the Now Bar too).
        if (Build.VERSION.SDK_INT >= 36) {
            item(key = "chip-header") { SettingsHeader("While a print runs") }
            item(key = "chip") {
                SettingsGroup {
                    SettingsRow(OrcaIcons.Notifications, "Status bar chip shows", chipName(appearance.chipText), onClick = { choosingChip = true }, key = "chip-text")
                }
            }
        }
    }
    if (choosingChip) {
        ChoiceDialog(
            title = "Status bar chip shows",
            choices = dev.skye.orcahandy.app.ChipText.entries.map { it to chipName(it) },
            selected = appearance.chipText,
            onSelect = { choice ->
                choosingChip = false
                actions.onAppearanceChange { it.copy(chipText = choice) }
            },
            onDismiss = { choosingChip = false },
        )
    }
    if (choosingTheme) {
        ChoiceDialog(
            title = "Theme",
            choices = ThemeMode.entries.map { it to themeName(it) },
            selected = appearance.theme,
            onSelect = { mode ->
                choosingTheme = false
                actions.onAppearanceChange { it.copy(theme = mode) }
            },
            onDismiss = { choosingTheme = false },
        )
    }
    if (choosingStart) {
        ChoiceDialog(
            title = "Open on",
            choices = StartScreen.entries.map { it to startScreenName(it) },
            selected = appearance.startScreen,
            onSelect = { screen ->
                choosingStart = false
                actions.onAppearanceChange { it.copy(startScreen = screen) }
            },
            onDismiss = { choosingStart = false },
        )
    }
}

// ---------------------------------------------------------------- cameras

@Composable
private fun CameraPage(state: SettingsState, actions: SettingsActions) {
    val camera = state.camera
    var choosingStart by rememberSaveable { mutableStateOf(false) }
    var choosingTimelapse by rememberSaveable { mutableStateOf(false) }
    var editingTurn by rememberSaveable { mutableStateOf(false) }
    if (editingTurn) {
        TurnRelayDialog(state.turnRelay, onSave = { relay ->
            editingTurn = false
            actions.onTurnRelay(relay)
        }, onDismiss = { editingTurn = false })
    }
    SettingsPage(title = "Cameras", onBack = { actions.onSection(null) }) {
        item(key = "yours") {
            val camStates = rememberCamStates(state.cams)
            SettingsGroup(Modifier.padding(top = 8.dp)) {
                // Our own features first. The Cam phones live here, each with how it is.
                state.cams.forEach { cam ->
                    SettingsLinkRow(OrcaIcons.Videocam, cam.name, camStates[cam.id] ?: "Checking…", onClick = actions.onCameras)
                }
                SettingsRow(
                    OrcaIcons.Add,
                    if (state.cams.isEmpty()) "Use a spare phone as a camera" else "Add another Cam phone",
                    "With OrcaHandy Cam",
                    onClick = actions.onAddCamera,
                    key = "set-up-cam",
                )
                SettingsLinkRow(
                    OrcaIcons.Videocam,
                    "All your cameras",
                    when (state.cameraCount) {
                        0 -> "IP camera, go2rtc, Frigate or webcam"
                        1 -> "1 extra camera, and groups"
                        else -> "${state.cameraCount} extra cameras, and groups"
                    },
                    key = "camera-sources",
                    onClick = actions.onCameras,
                )
            }
        }
        item(key = "live-header") { SettingsHeader("Live view") }
        item(key = "live") {
            SettingsGroup {
                SettingsRow(
                    OrcaIcons.Videocam,
                    "Start the live view",
                    autoStartName(camera.autoStart),
                    onClick = { choosingStart = true },
                    key = "live-start",
                )
                SettingsRow(
                    OrcaIcons.Cloud,
                    "TURN relay for Cams away from home",
                    state.turnRelay?.url ?: "None",
                    onClick = { editingTurn = true },
                    key = "turn-relay",
                )
            }
        }
        item(key = "media-header") { SettingsHeader("Photos and videos") }
        item(key = "media") {
            SettingsGroup {
                SettingsRow(
                    OrcaIcons.PhotoCamera,
                    "Save to",
                    camera.mediaFolderName?.let { "The folder “$it”" } ?: "Your gallery (an OrcaHandy album)",
                    onClick = actions.onPickFolder,
                    key = "save-to",
                ) {
                    if (camera.mediaFolder != null) {
                        TextButton(onClick = { actions.onCameraChange { it.copy(mediaFolder = null, mediaFolderName = null) } }) {
                            Text("Use gallery")
                        }
                    }
                }
                SettingsRow(
                    OrcaIcons.Schedule,
                    "OrcaHandy timelapse",
                    timelapseName(camera.timelapse) + " (experimental)",
                    onClick = { choosingTimelapse = true },
                    key = "timelapse",
                )
                if (camera.timelapse == TimelapseMode.EVERY_INTERVAL) {
                    var seconds by remember(camera.timelapseIntervalSeconds) { mutableFloatStateOf(camera.timelapseIntervalSeconds.toFloat()) }
                    Column(Modifier.padding(start = 72.dp, end = 24.dp, bottom = 8.dp)) {
                        Text("One picture every ${seconds.toInt()} s", style = MaterialTheme.typography.bodyMedium)
                        Slider(
                            value = seconds,
                            onValueChange = { seconds = it },
                            onValueChangeFinished = { actions.onCameraChange { it.copy(timelapseIntervalSeconds = seconds.toInt()) } },
                            valueRange = CameraSettings.INTERVAL_SECONDS.first.toFloat()..CameraSettings.INTERVAL_SECONDS.last.toFloat(),
                        )
                    }
                }
            }
        }
        item(key = "timelapse-note") {
            SettingsNote(
                "Uses some battery. A Cam makes its own and sends it after the print.",
            )
        }
    }
    if (choosingStart) {
        ChoiceDialog(
            title = "Start the live view",
            choices = CameraAutoStart.entries.map { it to autoStartName(it) },
            selected = camera.autoStart,
            onSelect = { mode ->
                choosingStart = false
                actions.onCameraChange { it.copy(autoStart = mode) }
            },
            onDismiss = { choosingStart = false },
        )
    }
    if (choosingTimelapse) {
        ChoiceDialog(
            title = "OrcaHandy timelapse",
            choices = TimelapseMode.entries.map { it to timelapseName(it) },
            selected = camera.timelapse,
            onSelect = { mode ->
                choosingTimelapse = false
                actions.onCameraChange { it.copy(timelapse = mode) }
            },
            onDismiss = { choosingTimelapse = false },
        )
    }
}

private fun timelapseName(mode: TimelapseMode) = when (mode) {
    TimelapseMode.OFF -> "Off"
    TimelapseMode.EVERY_LAYER -> "One picture every layer"
    TimelapseMode.EVERY_INTERVAL -> "One picture every few seconds"
}

// ---------------------------------------------------------------- printers

@Composable
private fun PrintersPage(state: SettingsState, actions: SettingsActions) {
    var addingPrinter by rememberSaveable { mutableStateOf(false) }
    SettingsPage(title = "Printers", onBack = { actions.onSection(null) }) {
        item(key = "printers") {
            SettingsGroup(Modifier.padding(top = 8.dp)) {
                state.printers.forEach { printer ->
                    SettingsLinkRow(
                        printer.source.icon,
                        printer.name,
                        listOfNotNull(printer.model, printer.source.label).distinct().joinToString(", "),
                        key = "printer-" + printer.id.value,
                    ) { actions.onOpenPrinter(printer.id) }
                }
                SettingsRow(
                    OrcaIcons.Add,
                    "Add a printer",
                    "From your account or this network",
                    onClick = { addingPrinter = true },
                    key = "add-printer",
                )
            }
        }
        item(key = "print-start") {
            val context = androidx.compose.ui.platform.LocalContext.current
            val settings = (context.applicationContext as dev.skye.orcahandy.app.OrcaHandyApplication).container.settings
            val on by settings.experimentalPrintStart.collectAsState()
            SettingsGroup(Modifier.padding(top = 16.dp)) {
                SettingsSwitchRow(
                    OrcaIcons.Printer,
                    "Start prints from this phone (experimental)",
                    "Files on the printer. Try it with the printer in sight.",
                    on,
                    key = "print-start",
                ) { settings.setExperimentalPrintStart(it) }
                // Prints noticed with the app closed (timelapses from the first layer): needs Android's "unrestricted"
                // battery setting, which only the owner can give (PrintWatchProbe). Read again on coming back here.
                if (dev.skye.orcahandy.app.PrintWatchProbe.available) {
                var exempt by remember { mutableStateOf(dev.skye.orcahandy.app.PrintWatchProbe.isExempt(context)) }
                androidx.lifecycle.compose.LifecycleResumeEffect(Unit) {
                    exempt = dev.skye.orcahandy.app.PrintWatchProbe.isExempt(context)
                    if (exempt) dev.skye.orcahandy.app.PrintWatchProbe.schedule(context)
                    onPauseOrDispose {}
                }
                SettingsSwitchRow(
                    OrcaIcons.Printer,
                    "Notice prints when OrcaHandy is closed",
                    if (exempt) "Checks every 10 minutes. Uses some battery."
                    else "Needs unrestricted battery. Tap to allow.",
                    exempt,
                    key = "print-watch-probe",
                ) { dev.skye.orcahandy.app.PrintWatchProbe.openBatterySettings(context, exempt) }
                }
            }
        }
        if (state.hiddenPrinters.isNotEmpty()) {
            // The account's things are on its page; a pointer here so they're found.
            item(key = "hidden") {
                SettingsGroup(Modifier.padding(top = 16.dp)) {
                    SettingsLinkRow(
                        OrcaIcons.VisibilityOff,
                        if (state.hiddenPrinters.size == 1) "1 hidden on this phone" else "${state.hiddenPrinters.size} hidden on this phone",
                        "Unhide them on the account page",
                        key = "hidden",
                        onClick = actions.onAccount,
                    )
                }
            }
        }
    }
    if (addingPrinter) {
        AddPrinterDialog(state.account, onSignIn = actions.onSignIn, onAddByIp = actions.onAddByIp, onDismiss = { addingPrinter = false })
    }
}

/**
 * The TURN relay: its address ("turn:host:port" or "turns:host:port"), user and password, from
 * the relay service. Saved encrypted with the cameras and handed to every OrcaHandy Cam at home.
 */
@Composable
private fun TurnRelayDialog(current: dev.skye.orcahandy.core.camera.TurnRelay?, onSave: (dev.skye.orcahandy.core.camera.TurnRelay?) -> Unit, onDismiss: () -> Unit) {
    // Not saveable: the password must not go into saved state.
    var url by remember { mutableStateOf(current?.url.orEmpty()) }
    var user by remember { mutableStateOf(current?.user.orEmpty()) }
    var password by remember { mutableStateOf(current?.password.orEmpty()) }
    val trimmed = url.trim()
    val valid = trimmed.isEmpty() || ((trimmed.startsWith("turn:") || trimmed.startsWith("turns:")) && trimmed.none { it.isWhitespace() } && trimmed.length <= 200)
    AppDialog(
        onDismissRequest = onDismiss,
        title = { Text("TURN relay") },
        text = {
            androidx.compose.foundation.layout.Column(
                Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState()), verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
            ) {
                Text("From a TURN service (ExpressTURN, Metered…). Cams get it on your Wi-Fi.")
                androidx.compose.material3.OutlinedTextField(
                    value = url, onValueChange = { url = it.replace("\n", "") }, singleLine = true,
                    label = { Text("Address (turn:host:port)") }, isError = !valid, modifier = Modifier.fillMaxWidth(),
                )
                androidx.compose.material3.OutlinedTextField(value = user, onValueChange = { user = it.replace("\n", "") }, singleLine = true, label = { Text("User") }, modifier = Modifier.fillMaxWidth())
                androidx.compose.material3.OutlinedTextField(
                    value = password, onValueChange = { password = it.replace("\n", "") }, singleLine = true, label = { Text("Password") },
                    visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            androidx.compose.material3.TextButton(enabled = valid, onClick = {
                onSave(if (trimmed.isEmpty()) null else dev.skye.orcahandy.core.camera.TurnRelay(trimmed, user.trim(), password))
            }) { Text("Save") }
        },
        dismissButton = { androidx.compose.material3.TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
