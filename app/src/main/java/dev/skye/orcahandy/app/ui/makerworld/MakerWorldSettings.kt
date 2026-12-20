package dev.skye.orcahandy.app.ui.makerworld

import dev.skye.orcahandy.core.log.logFailure
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.ime
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import dev.skye.orcahandy.app.makerworld.MakerWorldBrowser
import dev.skye.orcahandy.app.makerworld.TasteKeeper
import dev.skye.orcahandy.app.ui.AppDialog
import dev.skye.orcahandy.app.ui.ChoiceDialog
import dev.skye.orcahandy.app.ui.OrcaIcons
import dev.skye.orcahandy.app.ui.SettingsGroup
import dev.skye.orcahandy.app.ui.SettingsHeader
import dev.skye.orcahandy.app.ui.SettingsLinkRow
import dev.skye.orcahandy.app.ui.SettingsNote
import dev.skye.orcahandy.app.ui.SettingsPage
import dev.skye.orcahandy.app.ui.SettingsRow
import dev.skye.orcahandy.app.ui.SettingsSwitchRow
import dev.skye.orcahandy.core.taste.ExplicitInterest
import dev.skye.orcahandy.core.taste.LearnSwitch
import dev.skye.orcahandy.core.taste.RecommendationsMode
import dev.skye.orcahandy.core.taste.TasteKnowledge
import dev.skye.orcahandy.core.taste.TasteSettings
import dev.skye.orcahandy.core.taste.ThingSwitch
import kotlinx.coroutines.launch

/**
 * Settings › MakerWorld: what For you is, your interests and gear, each thing it may learn
 * from or know about on its own switch, and What it knows.
 */
@Composable
fun MakerWorldSettingsPage(keeper: TasteKeeper, browser: MakerWorldBrowser, onBack: () -> Unit) {
    var knowsOpen by rememberSaveable { mutableStateOf(false) }
    var checkOpen by rememberSaveable { mutableStateOf(false) }
    val version by keeper.changes.collectAsState()
    var settings by remember { mutableStateOf<TasteSettings?>(null) }
    var knows by remember { mutableStateOf<TasteKnowledge?>(null) }
    LaunchedEffect(version) { settings = keeper.settings(); knows = keeper.knows() }
    val s = settings ?: return
    val k = knows ?: return
    val set = { next: TasteSettings ->
        settings = next
        keeper.setSettings(next)
        browser.forYouMode = next.mode
        browser.printerInSearches = next.askForThingsLikeMine && next.uses(dev.skye.orcahandy.core.taste.ThingSwitch.PRINTERS)
        browser.showMature = next.showMature
        browser.forYouChanged()
    }
    if (knowsOpen) {
        BackHandler { knowsOpen = false }
        WhatItKnowsPage(k, keeper, onBack = { knowsOpen = false })
        return
    }
    if (checkOpen) {
        BlindCheckPage(browser, onBack = { checkOpen = false })
        return
    }
    var choosingMode by rememberSaveable { mutableStateOf(false) }
    // An entry being changed: an interest (by its key) or a piece of gear (by its place in the list).
    var editingInterest by rememberSaveable { mutableStateOf<String?>(null) }
    var editingGear by rememberSaveable { mutableStateOf<Int?>(null) }
    var pickingCategory by rememberSaveable { mutableStateOf(false) }
    var explainingBluetooth by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    val askBluetooth = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) set(s.withThing(ThingSwitch.BLUETOOTH, true))
    }

    SettingsPage(title = "MakerWorld", onBack = onBack) {
        item(key = "mode") {
            SettingsGroup(Modifier.padding(top = 8.dp)) {
                SettingsRow(OrcaIcons.MakerWorld, "For you", modeName(s.mode), onClick = { choosingMode = true }, key = "mw-mode")
            }
        }
        item(key = "mode-note") {
            SettingsNote(
                when (s.mode) {
                    RecommendationsMode.PRIVATE -> "Worked out on this phone. Nothing is sent."
                    RecommendationsMode.MAKERWORLD -> "MakerWorld's own list. Nothing learned here."
                    RecommendationsMode.OFF -> "Trending, events, New and Staff picks only."
                },
            )
        }

        item(key = "links-header") { SettingsHeader("Links") }
        item(key = "links") {
            // Read again each time Settings comes back, so turning it on in Android's page shows here at once.
            var linksOn by remember { mutableStateOf(opensMakerWorldLinks(context)) }
            androidx.lifecycle.compose.LifecycleResumeEffect(Unit) {
                linksOn = opensMakerWorldLinks(context)
                onPauseOrDispose { }
            }
            SettingsGroup {
                SettingsLinkRow(
                    OrcaIcons.OpenInNew, "Open makerworld.com links here",
                    when (linksOn) {
                        true -> "On"
                        false -> "Off. Open by default › Add link › makerworld.com"
                        null -> "Android asks each time. Pick OrcaHandy."
                    },
                    key = "mw-links",
                ) { openLinkSettings(context) }
            }
        }

        item(key = "interests-header") { SettingsHeader("Your interests") }
        item(key = "interests") {
            SettingsGroup {
                k.explicitInterests.forEach { i ->
                    val note = listOfNotNull(if (i.categoryId != null) "Category" else null, if (i.strength < 0f) "Less of it" else null).joinToString(" · ").ifEmpty { null }
                    RemovableRow(i.label, note, onClick = { editingInterest = i.key }) { keeper.dropInterest(i.key) }
                }
                AddRow("Add an interest") { text -> keeper.setInterest(ExplicitInterest(text)) }
                SettingsRow(OrcaIcons.Add, "Add a category", "Toys, tools, household…", onClick = { browser.loadCategories(); pickingCategory = true }, key = "mw-category")
            }
        }

        item(key = "interests-note") { SettingsNote("Topics like \"cable management\". Tap one to edit or see less of it.") }
        item(key = "gear-header") { SettingsHeader("Your gear") }
        item(key = "gear") {
            SettingsGroup {
                k.gear.forEachIndexed { n, g -> RemovableRow(g, null, onClick = { editingGear = n }) { keeper.setGear(k.gear - g) } }
                AddRow("Add gear") { text -> if (k.gear.none { it.equals(text, true) }) keeper.setGear(k.gear + text) }
            }
        }
        item(key = "gear-note") { SettingsNote("Things you own, like \"Steam Deck\". For you finds parts that fit.") }

        item(key = "learn-header") { SettingsHeader("Learn from") }
        item(key = "learn") {
            SettingsGroup {
                LearnSwitch.entries.forEach { l ->
                    SettingsSwitchRow(OrcaIcons.Tune, learnName(l), null, s.learns(l), key = "mw-learn-${l.wire}") { on -> set(s.withLearn(l, on)) }
                }
            }
        }

        item(key = "things-header") { SettingsHeader("Your things") }
        item(key = "things") {
            SettingsGroup {
                ThingSwitch.entries.forEach { t ->
                    SettingsSwitchRow(OrcaIcons.Tune, thingName(t), thingNote(t), s.uses(t), key = "mw-thing-${t.wire}") { on ->
                        when {
                            t == ThingSwitch.BLUETOOTH && on -> explainingBluetooth = true
                            else -> set(s.withThing(t, on))
                        }
                    }
                }
            }
        }

        item(key = "ask-header") { SettingsHeader("What MakerWorld sees") }
        item(key = "ask") {
            SettingsGroup {
                SettingsSwitchRow(
                    OrcaIcons.Search, "Ask MakerWorld for things like mine",
                    "Searches your interests and gear, signed out but from your IP.",
                    s.askForThingsLikeMine, key = "mw-ask",
                ) { on -> set(s.copy(askForThingsLikeMine = on)) }
                var follow by remember { mutableStateOf(followsAccountMature(context)) }
                SettingsSwitchRow(
                    OrcaIcons.VisibilityOff, "Mature models as my MakerWorld account says",
                    if (follow) "From your account: ${if (s.showMature) "shown" else "hidden"} now." else null,
                    follow, key = "mw-mature-follow",
                ) { on -> follow = on; setFollowsAccountMature(context, on) }
                if (!follow) SettingsSwitchRow(OrcaIcons.VisibilityOff, "Show mature models", null, s.showMature, key = "mw-mature") { on -> set(s.copy(showMature = on)) }
            }
        }

        item(key = "knows-header") { SettingsHeader("What it knows") }
        item(key = "knows") {
            SettingsGroup {
                SettingsLinkRow(OrcaIcons.Visibility, "What it knows", knowsSummary(k), key = "mw-knows") { knowsOpen = true }
                if (s.mode == RecommendationsMode.PRIVATE) {
                    SettingsLinkRow(
                        OrcaIcons.CheckCircle, "Check For you", "Blind test against Trending",
                        key = "mw-blind-check",
                    ) { checkOpen = true }
                }
            }
        }
    }

    editingInterest?.let { key ->
        val i = k.explicitInterests.firstOrNull { it.key == key }
        if (i == null) editingInterest = null else InterestEditor(i, onDismiss = { editingInterest = null }) { next ->
            editingInterest = null
            if (next.key != i.key) keeper.dropInterest(i.key)
            keeper.setInterest(next)
        }
    }
    editingGear?.let { n ->
        val g = k.gear.getOrNull(n)
        if (g == null) editingGear = null else TextEditor("Change gear", g, onDismiss = { editingGear = null }) { text ->
            editingGear = null
            if (k.gear.withIndex().none { (j, o) -> j != n && o.equals(text, true) }) keeper.setGear(k.gear.mapIndexed { j, o -> if (j == n) text else o })
        }
    }
    if (choosingMode) ChoiceDialog(
        title = "For you",
        choices = RecommendationsMode.entries.map { it to modeName(it) },
        selected = s.mode,
        onSelect = { m -> choosingMode = false; set(s.copy(mode = m)) },
        onDismiss = { choosingMode = false },
    )
    if (pickingCategory) {
        val categories by browser.categories.collectAsState()
        ChoiceDialog(
            title = "Add a category",
            choices = categories.map { it to it.name },
            selected = null,
            onSelect = { c -> pickingCategory = false; c?.let { keeper.setInterest(ExplicitInterest(it.name, 1f, TasteKeeper.MW + it.id)) } },
            onDismiss = { pickingCategory = false },
        )
    }
    if (explainingBluetooth) AppDialog(
        onDismissRequest = { explainingBluetooth = false },
        title = { Text("Use your Bluetooth devices?") },
        text = {
            Text(
                "Only their names, sent as searches while \"Ask MakerWorld for things like mine\" is on.",
            )
        },
        confirmButton = {
            TextButton(onClick = {
                explainingBluetooth = false
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
                    ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
                ) set(s.withThing(ThingSwitch.BLUETOOTH, true))
                else askBluetooth.launch(Manifest.permission.BLUETOOTH_CONNECT)
            }) { Text("Continue") }
        },
        dismissButton = { TextButton(onClick = { explainingBluetooth = false }) { Text("Not now") } },
    )
}

/** Settings › MakerWorld › What it knows (§7): all of it, in words, each removable. */
@Composable
private fun WhatItKnowsPage(k: TasteKnowledge, keeper: TasteKeeper, onBack: () -> Unit) {
    var confirming by rememberSaveable { mutableStateOf(false) }
    SettingsPage(title = "What it knows", onBack = onBack) {
        item(key = "counts-intro") {
            SettingsNote(
                "Last ${k.counts.days} days: ${k.counts.opens} opened, ${k.counts.downloads} taken, ${k.counts.prints} printed, " +
                    "${k.counts.notInterested} turned down. Only on this phone.",
            )
        }
        item(key = "interests-header") { SettingsHeader("Interests it learned") }
        item(key = "interests") {
            SettingsGroup {
                if (k.interests.isEmpty()) NoneRow("Nothing yet.")
                k.interests.forEach { i -> StrengthRow(i.label, i.strength, if (i.explicit) "You set it" else null) { keeper.removeInterest(i.key) } }
            }
        }
        item(key = "designers-header") { SettingsHeader("Designers you like") }
        item(key = "designers") {
            SettingsGroup {
                if (k.designers.isEmpty()) NoneRow("None yet.")
                k.designers.forEach { d -> StrengthRow(d.name, d.strength, null) { keeper.removeDesigner(d.id) } }
            }
        }
        item(key = "hidden-header") { SettingsHeader("Hidden") }
        item(key = "hidden") {
            SettingsGroup {
                if (k.hidden.isEmpty()) NoneRow("Nothing hidden. Long-press a card to hide.")
                k.hidden.forEach { h ->
                    ListItem(
                        headlineContent = { Text(h.title) },
                        trailingContent = { TextButton(onClick = { keeper.undoHide(h.id) }) { Text("Undo") } },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    )
                }
            }
        }
        item(key = "things-header") { SettingsHeader("Your things it uses") }
        item(key = "things") {
            SettingsGroup {
                if (k.things.isEmpty()) NoneRow("None.")
                k.things.forEach { t ->
                    ListItem(
                        headlineContent = { Text(t.name) },
                        supportingContent = { Text(if (t.on) "Used" else "Off") },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    )
                }
            }
        }
        item(key = "rates-note") {
            val r = k.rates
            val fy = r.forYou?.let { "%d%%".format((it * 100).toInt()) } ?: "–"
            val tr = r.trending?.let { "%d%%".format((it * 100).toInt()) } ?: "–"
            SettingsNote("Opened: $fy of For you, $tr of Trending.")
        }
        item(key = "over") {
            SettingsGroup(Modifier.padding(top = 16.dp)) {
                SettingsRow(OrcaIcons.Delete, "Start over", "Keeps your switches", onClick = { confirming = true }, key = "mw-start-over")
            }
        }
    }
    if (confirming) AppDialog(
        onDismissRequest = { confirming = false },
        title = { Text("Start over?") },
        text = { Text("Deletes your interests and gear list too. This can't be undone.") },
        confirmButton = { TextButton(onClick = { confirming = false; keeper.startOver() }) { Text("Start over") } },
        dismissButton = { TextButton(onClick = { confirming = false }) { Text("Keep it") } },
    )
}

@Composable
private fun RemovableRow(text: String, note: String?, onClick: (() -> Unit)? = null, onRemove: () -> Unit) {
    ListItem(
        headlineContent = { Text(text) },
        supportingContent = note?.let { { Text(it) } },
        trailingContent = { IconButton(onClick = onRemove) { Icon(OrcaIcons.Close, contentDescription = "Remove $text") } },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier,
    )
}

/** Changing an interest: its words (not a category's), and more or less of it. */
@Composable
private fun InterestEditor(i: ExplicitInterest, onDismiss: () -> Unit, onSave: (ExplicitInterest) -> Unit) {
    var text by rememberSaveable { mutableStateOf(i.label) }
    var less by rememberSaveable { mutableStateOf(i.strength < 0f) }
    val ok = i.categoryId != null || text.trim().length in 2..60
    AppDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (i.categoryId != null) i.label else "Change interest") },
        text = {
            Column {
                if (i.categoryId == null) OneLineField(text, { text = it }, "Interest")
                Row(Modifier.padding(top = 12.dp), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)) {
                    androidx.compose.material3.FilterChip(selected = !less, onClick = { less = false }, label = { Text("More of it") })
                    androidx.compose.material3.FilterChip(selected = less, onClick = { less = true }, label = { Text("Less of it") })
                }
            }
        },
        confirmButton = {
            TextButton(enabled = ok, onClick = { onSave(i.copy(label = if (i.categoryId != null) i.label else text.trim(), strength = if (less) -1f else 1f)) }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun TextEditor(title: String, start: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var text by rememberSaveable { mutableStateOf(start) }
    val ok = text.trim().length in 2..60
    AppDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { OneLineField(text, { text = it }, "Name") },
        confirmButton = { TextButton(enabled = ok, onClick = { onSave(text.trim()) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** One line, the cursor where the text is, a short hint (a two-line hint left the cursor floating in the middle). */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun OneLineField(value: String, onChange: (String) -> Unit, hint: String, modifier: Modifier = Modifier, onDone: (() -> Unit)? = null) {
    // Typing with the keyboard up: the page scrolls the field back into sight above it.
    // The page scrolls under the keyboard, so "in view" isn't enough: it's asked to show the field and a keyboard's height
    // of room below it.
    val view = remember { androidx.compose.foundation.relocation.BringIntoViewRequester() }
    var focused by remember { mutableStateOf(false) }
    var height by remember { mutableStateOf(0) }
    val keyboard = WindowInsets.isImeVisible
    val density = androidx.compose.ui.platform.LocalDensity.current
    val ime = WindowInsets.ime.getBottom(density)
    LaunchedEffect(focused, keyboard, ime) {
        if (!focused || !keyboard) return@LaunchedEffect
        kotlinx.coroutines.delay(200)
        val room = ime + with(density) { 24.dp.toPx() }
        runCatching { view.bringIntoView(androidx.compose.ui.geometry.Rect(0f, 0f, 1f, height + room)) }
    }
    OutlinedTextField(
        value = value, onValueChange = { onChange(it.take(60)) }, singleLine = true,
        placeholder = { Text(hint, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis) },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { onDone?.invoke() }),
        modifier = modifier.fillMaxWidth()
            .bringIntoViewRequester(view)
            .onSizeChanged { height = it.height }
            .onFocusChanged { focused = it.isFocused },
    )
}

@Composable
private fun StrengthRow(text: String, strength: Float, note: String?, onRemove: () -> Unit) {
    ListItem(
        headlineContent = { Text(text) },
        supportingContent = {
            Column {
                note?.let { Text(it) }
                Box(Modifier.padding(top = 6.dp).fillMaxWidth(0.7f).height(6.dp).clip(RoundedCornerShape(3.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest)) {
                    Box(Modifier.fillMaxWidth(strength.coerceIn(0.02f, 1f)).height(6.dp).clip(RoundedCornerShape(3.dp)).background(MaterialTheme.colorScheme.primary))
                }
            }
        },
        trailingContent = { IconButton(onClick = onRemove) { Icon(OrcaIcons.Close, contentDescription = "Remove $text") } },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
    )
}

@Composable
private fun NoneRow(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp))
}

/** A field to type a new entry in, added with the keyboard's Done or the + button. */
@Composable
private fun AddRow(hint: String, onAdd: (String) -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    val add = { text.trim().takeIf { it.length in 2..60 }?.let { onAdd(it); text = "" } }
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        OneLineField(text, { text = it }, hint, Modifier.weight(1f)) { add() }
        Spacer(Modifier.width(4.dp))
        IconButton(onClick = { add() }, enabled = text.trim().length >= 2) { Icon(OrcaIcons.Add, contentDescription = "Add") }
    }
}

/**
 * Whether Android opens makerworld.com links in OrcaHandy: the user's choice in "Open by default" (Android 12+; the domain
 * isn't ours to verify). Null before Android 12, where Android asks which app each time.
 */
private fun opensMakerWorldLinks(context: android.content.Context): Boolean? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
    return runCatching {
        val state = context.getSystemService(android.content.pm.verify.domain.DomainVerificationManager::class.java)
            ?.getDomainVerificationUserState(context.packageName) ?: return@runCatching false
        state.isLinkHandlingAllowed &&
            state.hostToStateMap["makerworld.com"] == android.content.pm.verify.domain.DomainVerificationUserState.DOMAIN_STATE_SELECTED
    }.logFailure("OrcaMakerWorld", "asking whether links open in OrcaHandy").getOrDefault(false)
}

/** Android's "Open by default" page for OrcaHandy (Android 12+); before that, the app's own page. */
private fun openLinkSettings(context: android.content.Context) {
    val app = android.net.Uri.fromParts("package", context.packageName, null)
    val details = android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, app)
    val page = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) android.content.Intent(android.provider.Settings.ACTION_APP_OPEN_BY_DEFAULT_SETTINGS, app) else details
    runCatching { context.startActivity(page) }.logFailure("OrcaMakerWorld", "opening the link settings")
        .onFailure { runCatching { context.startActivity(details) }.logFailure("OrcaMakerWorld", "opening the app's settings") }
}

private fun modeName(m: RecommendationsMode) = when (m) {
    RecommendationsMode.PRIVATE -> "OrcaHandy's, private"
    RecommendationsMode.MAKERWORLD -> "MakerWorld's own"
    RecommendationsMode.OFF -> "Off"
}

private fun learnName(l: LearnSwitch) = when (l) {
    LearnSwitch.LIKES -> "Likes and collections"
    LearnSwitch.DOWNLOADS -> "What I take"
    LearnSwitch.PRINTS -> "What I print"
    LearnSwitch.OPENS -> "What I open, and for how long"
    LearnSwitch.NOT_INTERESTED -> "Not interested"
    LearnSwitch.SEARCHES -> "What I search for"
}

private fun thingName(t: ThingSwitch) = when (t) {
    ThingSwitch.PRINTERS -> "My printers"
    ThingSwitch.AMS -> "My AMS"
    ThingSwitch.CAMS -> "My Cams"
    ThingSwitch.SPOOLS -> "My spools"
    ThingSwitch.PHONE -> "This phone"
    ThingSwitch.GEAR -> "My gear list"
    ThingSwitch.BLUETOOTH -> "Paired Bluetooth devices"
}

private fun thingNote(t: ThingSwitch): String? = when (t) {
    ThingSwitch.BLUETOOTH -> "Needs a permission"
    ThingSwitch.PHONE -> "Stands, docks and mounts for it"
    ThingSwitch.AMS -> "Your AMS units and their slots"
    ThingSwitch.SPOOLS -> "Filament types in Spools"
    // Pairing keeps only the name given to a Cam, not the phone's model: nothing to match yet.
    ThingSwitch.CAMS -> "Not used yet"
    else -> null
}

private fun knowsSummary(k: TasteKnowledge): String =
    if (k.events == 0 && k.explicitInterests.isEmpty() && k.gear.isEmpty()) "Nothing yet"
    else "${k.interests.size} interests, ${k.designers.size} designers, ${k.hidden.size} hidden"
