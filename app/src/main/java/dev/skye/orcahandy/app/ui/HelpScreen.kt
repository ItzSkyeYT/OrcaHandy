@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package dev.skye.orcahandy.app.ui

import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Card
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import dev.skye.orcahandy.app.cloud.BambuCloud

/**
 * Help and about: the app at the top, then short topics
 * that open on a tap, each with what to do about it, then privacy and the licence and credits.
 */
@Composable
fun HelpScreen(
    versionName: String,
    account: BambuCloud.Account,
    onBack: () -> Unit,
    onSignIn: () -> Unit,
    onAddByIp: () -> Unit,
    onAddCamera: () -> Unit = {},
    onReport: () -> Unit = {},
) {
    val links = LocalUriHandler.current
    val canSignIn = account.phase == BambuCloud.Phase.SIGNED_OUT || account.phase == BambuCloud.Phase.FAILED
    val signedIn = account.phase == BambuCloud.Phase.SIGNED_IN
    SettingsPage(title = "Help and about", onBack = onBack) {
        item(key = "app") {
            Card(
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                shape = MaterialTheme.shapes.extraLarge,
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
            ) {
                Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier
                            .size(64.dp)
                            .clip(MaterialShapes.Cookie9Sided.toShape())
                            .background(MaterialTheme.colorScheme.primary),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(OrcaIcons.Mark, contentDescription = null, tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(50.dp))
                    }
                    Spacer(Modifier.width(16.dp))
                    Column(Modifier.weight(1f)) {
                        Text("OrcaHandy", style = MaterialTheme.typography.titleLargeEmphasized, color = MaterialTheme.colorScheme.onPrimaryContainer)
                        Text(
                            "Version $versionName · your Bambu printers, from your phone",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                    }
                }
            }
        }

        item(key = "start-header") { SettingsHeader("Get started") }
        item(key = "start") {
            SettingsGroup {
                OpeningRow(OrcaIcons.Printer, "Add a printer", "Your Bambu account, or your Wi-Fi") {
                    HelpPoint(
                        "With your Bambu Lab account",
                        when {
                            signedIn -> "You're signed in: they're already in your list."
                            account.phase == BambuCloud.Phase.UNAVAILABLE -> "Not part of this build."
                            else -> "Every printer on your account, near or far. Commands are signed by Bambu's own plugin, so Developer Mode can stay off."
                        },
                    )
                    HelpPoint(
                        "On this network",
                        "Straight to the printer, like OrcaSlicer's LAN mode. OrcaHandy lists the printers it hears on your Wi-Fi: " +
                            "pick yours, then type its access code.",
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (canSignIn) Button(onClick = onSignIn, shapes = ButtonDefaults.shapes()) { Text("Sign in") }
                        FilledTonalButton(onClick = onAddByIp, shapes = ButtonDefaults.shapes()) { Text("Add on this network") }
                    }
                }
                OpeningRow(OrcaIcons.Key, "Find the access code", "On the printer's own screen") {
                    HelpPoint(
                        "Where it is",
                        "On the printer: Settings, then Network (WLAN on some models). The access code and the IP address are there; " +
                            "the serial number is under the device page, and on a label on the printer.",
                    )
                    HelpPoint("Kept private", "OrcaHandy keeps it encrypted on this phone, and only shows it when you change the printer's details.")
                }
                OpeningRow(OrcaIcons.Videocam, "A spare phone as a camera", "With OrcaHandy Cam") {
                    HelpPoint("1. On the spare phone", "Get OrcaHandy Cam from this phone (below), point it at the printer and tap Start the camera.")
                    HelpPoint("2. Pair", "In Cam, tap Pairing code. On this phone, Add a camera, then Scan its code.")
                    HelpPoint("3. Watch", "It shows on the printer's page (swipe the camera) and on the camera wall.")
                    HelpPoint("Timelapses", "With OrcaHandy timelapse on (Settings, Cameras), a Cam with the printer makes the video at its best quality. It comes here when the print ends.")
                    HelpPoint("Motion alerts", "Edit the Cam and turn on Motion alerts: a picture when something moves near the idle printer, even with OrcaHandy closed. Silent in quiet hours. To try it, expand the \"Motion alerts on\" notification and tap Send a test.")
                    HelpPoint("Its battery", "In fullscreen, under the zoom: the Cam's battery, and \"hot\" or \"softer picture\" when it saves itself. \"Plugged in but falling\" means its charger can't keep up: use a wall charger.")
                    var gettingCam by remember { mutableStateOf(false) }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { gettingCam = true }, shapes = ButtonDefaults.shapes()) { Text("Get OrcaHandy Cam") }
                        FilledTonalButton(onClick = onAddCamera, shapes = ButtonDefaults.shapes()) { Text("Add a camera") }
                    }
                    if (gettingCam) GetCamDialog(onDismiss = { gettingCam = false })
                }
                OpeningRow(OrcaIcons.Cloud, "Away from home", "What works, and how") {
                    HelpPoint("Printers", "Signed in, your printers work from anywhere through Bambu Cloud. A printer added on your Wi-Fi switches to the cloud by itself when you're out.")
                    HelpPoint("The printer's camera", "With an OrcaHandy Cam at home, the Cam sends you the printer's own camera (\"via\" your Cam beside Live). Otherwise, or when the Cam can't, Bambu Cloud's: turn on Camera away from home in your account (at the top of Settings).")
                    HelpPoint("Your own cameras", "OrcaHandy Cams work over the internet with no setup. Other cameras: the same Wi-Fi, or a VPN such as Tailscale.")
                }
                OpeningRow(OrcaIcons.Printer, "Controls right after opening", "Why a move can say \"still being set up\"") {
                    HelpPoint("The printer's certificate", "Without Developer Mode, commands are signed by Bambu's plugin, which first installs the printer's certificate: about half a minute after OrcaHandy starts, as in Bambu Studio. Until then a move says so instead of being ignored.")
                    HelpPoint("Is it ready?", "Help and about > Diagnostics: each printer's line ends with \"certificate confirmed\" once it is.")
                }
                OpeningRow(OrcaIcons.Layers, "The Slicer", "Models, files that are already sliced, and shapes") {
                    HelpPoint("What opens", "A 3D model (STL, OBJ or 3MF) goes on the plate. A sliced file (.gcode.3mf) shows its layers; Edit brings its model back, made from the layers when the file has none.")
                    HelpPoint("Add a shape", "In the ⋮ menu: a block, a cylinder, a ball or a cone. Size it with Scale, put it in place with Move (Z lifts it), then Join makes it one with the model. Undo takes them apart.")
                    HelpPoint("What's that button?", "Hold any button that's only a picture, here and in the rest of the app: it says its name, and letting go does nothing.")
                }
                OpeningRow(OrcaIcons.Tune, "Calibrating", "Bed levelling, vibration and motor noise from the phone") {
                    HelpPoint("Where", "On a printer's page, under Print: Calibrate. It opens while the printer is idle, finished or failed; never during a print, paused or not, because calibrating ends it.")
                    HelpPoint("What it does", "The same as Bambu Studio's calibration: the printer measures its bed, tunes out the frame's shaking and, where it has it, quiets its motors. It then works on its own for a while: clear the bed first.")
                }
                OpeningRow(OrcaIcons.Notifications, "Alerts and the print queue", "What tells you what, and starting the next print") {
                    HelpPoint("Print alerts", "Finished and failed always notify. Paused, first layer done, almost done, bed cooled, a spool running low and the weekly summary are each yours to switch off, with quiet hours at night (Settings > Print alerts). Each printer can have its own level in its settings.")
                    HelpPoint("The running print", "Its notification has Camera, and Pause or Resume.")
                    HelpPoint("The queue", "In the Files tab, open a file on a printer and tap Add to the print queue. Start next asks whether the plate is clear first; a print leaves the queue once the printer starts it. Starting prints from the phone is experimental: switch it on in Settings > Printers.")
                    HelpPoint("Enough filament?", "When you start a print, OrcaHandy warns when a spool looks short. Its estimate follows the AMS and your prints, so it can be off by a few grams.")
                }
            }
        }

        item(key = "privacy-header") { SettingsHeader("Privacy") }
        item(key = "privacy") {
            SettingsGroup {
                OpeningRow(OrcaIcons.Lock, "What stays on this phone", "Access codes, camera passwords, your print log") {
                    HelpPoint("Encrypted", "Access codes and camera passwords are encrypted with a key that never leaves this phone.")
                    HelpPoint("Pinned", "Each printer's certificate is remembered: a different one is refused until you say so.")
                    HelpPoint("Your prints", "The print log OrcaHandy keeps itself never leaves the phone.")
                }
                OpeningRow(OrcaIcons.Cloud, "What goes to Bambu", "Only when you're signed in") {
                    HelpPoint("Bambu's own plugin", "Talks to Bambu's servers as Bambu Studio does; your password and tokens stay inside it.")
                    HelpPoint("Signed out", "Nothing goes to any cloud: OrcaHandy talks to your printers on your Wi-Fi only.")
                }
            }
        }

        item(key = "about-header") { SettingsHeader("About") }
        item(key = "about") {
            SettingsGroup {
                SettingsRow(OrcaIcons.File, "Licence", "GPL v3.0, plus one term: forks keep a visible thank-you to OrcaHandy and Skye", onClick = { links.openUri(REPO) }) {
                    Icon(OrcaIcons.OpenInNew, contentDescription = null, tint = MaterialTheme.colorScheme.outline)
                }
                // Issue #29: what to paste into a bug report, with no serials or addresses.
                val context = androidx.compose.ui.platform.LocalContext.current
                var diagnostics by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf<String?>(null) }
                SettingsRow(OrcaIcons.Info, "Diagnostics", "For a bug report", onClick = {
                    val container = (context.applicationContext as dev.skye.orcahandy.app.OrcaHandyApplication).container
                    diagnostics = dev.skye.orcahandy.app.Diagnostics.ofApp(context, versionName, account.phase.name.lowercase().replace('_', ' '), container)
                })
                diagnostics?.let { text ->
                    AppDialog(
                        onDismissRequest = { diagnostics = null },
                        title = { Text("Diagnostics") },
                        text = {
                            androidx.compose.foundation.layout.Column(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState())) {
                                Text(text, style = MaterialTheme.typography.bodySmall.copy(fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace))
                            }
                        },
                        confirmButton = {
                            androidx.compose.material3.TextButton(onClick = {
                                context.getSystemService(android.content.ClipboardManager::class.java)
                                    ?.setPrimaryClip(android.content.ClipData.newPlainText("OrcaHandy diagnostics", text))
                                diagnostics = null
                            }) { Text("Copy") }
                        },
                        dismissButton = { androidx.compose.material3.TextButton(onClick = { diagnostics = null }) { Text("Close") } },
                    )
                }
                SettingsLinkRow(OrcaIcons.Bug, "Report a problem", "Logs and settings", onClick = onReport)
                OpeningRow(OrcaIcons.Info, "Credits", "OrcaSlicer, open-bamboo-networking, QEMU, Termux, Material Icons") {
                    HelpPoint("OrcaSlicer", "Its way of loading Bambu's plugin and showing Bambu's sign-in page.")
                    HelpPoint("open-bamboo-networking", "Research notes on the plugin's interface and the printers' protocols (facts only, no code).")
                    HelpPoint("QEMU and Termux", "Made running Bambu's plugin on a phone possible.")
                    HelpPoint("Material Icons", "Path data for icons, Apache License 2.0.")
                    HelpPoint("Bambu's network plugin", "Bambu Lab's own software, downloaded from Bambu on first sign-in; not part of this app.")
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        CreditLink("OrcaSlicer", "https://github.com/OrcaSlicer/OrcaSlicer") { links.openUri(it) }
                        CreditLink("open-bamboo-networking", "https://github.com/ClusterM/open-bamboo-networking") { links.openUri(it) }
                    }
                }
                OpeningRow(OrcaIcons.File, "What it's built with", "Every part and its licence") { LicenceParts() }
            }
        }
    }
}

/** One short point inside a topic. */
@Composable
internal fun HelpPoint(title: String, body: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmallEmphasized)
        Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private const val REPO = "https://github.com/ItzSkyeYT/OrcaHandy"

@Composable
private fun CreditLink(name: String, url: String, open: (String) -> Unit) {
    androidx.compose.material3.TextButton(onClick = { open(url) }) { Text(name) }
}
