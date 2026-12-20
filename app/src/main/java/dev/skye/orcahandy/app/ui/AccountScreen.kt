@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package dev.skye.orcahandy.app.ui

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.lazy.LazyListScope
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.foundation.Image
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.skye.orcahandy.app.cloud.BambuCloud
import dev.skye.orcahandy.app.cloud.BambuCloud.Phase
import dev.skye.orcahandy.core.log.logFailure

data class AccountScreenState(
    val account: BambuCloud.Account,
    /** False until the plugin has been downloaded once; the first sign-in then mentions the download. */
    val pluginDownloaded: Boolean,
    /** The account's printers shown on this phone, and the ones hidden here. */
    val printers: List<PrinterUi> = emptyList(),
    val hiddenPrinters: List<dev.skye.orcahandy.core.cloud.CloudPrinter> = emptyList(),
    /** The cloud camera away from home (Settings > Cameras has it too). */
    val cloudCamera: Boolean = false,
)

/** What the signed-in account page can do besides signing in and out. */
class AccountPageActions(
    val onOpenPrinter: (String) -> Unit = {},
    val onShowHidden: (String) -> Unit = {},
    val onCloudCamera: (Boolean) -> Unit = {},
)

/** Hooks for Bambu's sign-in page while it is on screen. */
class SignInPageHooks(
    val onPageMessage: (String) -> Unit,
    val onAttach: (BambuCloud.Page?) -> Unit,
)

/** The Bambu account: sign in, what signing in does, and sign out. */
@Composable
fun AccountScreen(
    state: AccountScreenState,
    page: SignInPageHooks,
    onBack: () -> Unit,
    onSignIn: () -> Unit,
    onCancelSignIn: () -> Unit,
    onRetry: () -> Unit,
    onSignOut: () -> Unit,
    more: AccountPageActions = AccountPageActions(),
) {
    val account = state.account
    val context = LocalContext.current
    val signingIn = account.phase == Phase.SIGNING_IN
    val window = rememberWindowShape()
    var confirmSignOut by rememberSaveable { mutableStateOf(false) }
    val snackbarHostState = LocalAppSnackbarHost.current
    Scaffold(
        contentWindowInsets = SafeContentInsets,
        snackbarHost = { if (snackbarHostState != null) QuietSnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Text(if (signingIn) "Sign in to Bambu Lab" else "Account", style = MaterialTheme.typography.titleLargeEmphasized)
                },
                navigationIcon = {
                    if (signingIn) {
                        Named("Cancel sign-in") { IconButton(onClick = onCancelSignIn) { Icon(OrcaIcons.Close, contentDescription = "Cancel sign-in") } }
                    } else {
                        Named("Back") { IconButton(onClick = onBack) { Icon(OrcaIcons.ArrowBack, contentDescription = "Back") } }
                    }
                },
                windowInsets = SafeBarInsets, expandedHeight = barHeight(),
            )
        },
    ) { padding ->
        val fade = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
        AnimatedContent(
            targetState = signingIn,
            transitionSpec = { fadeIn(fade) togetherWith fadeOut(fade) },
            modifier = Modifier.padding(padding.withoutBottom()).fillMaxSize(),
            label = "account",
        ) { showPage ->
            if (showPage) {
                Column(Modifier.fillMaxSize().padding(bottom = padding.calculateBottomPadding())) {
                    account.problem?.let { problem ->
                        Banner(
                            kind = BannerKind.ERROR,
                            icon = OrcaIcons.Warning,
                            title = "Not signed in",
                            body = problem,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        )
                    }
                    BambuSignInPage(
                        pluginVersion = account.pluginVersion.orEmpty(),
                        onPageMessage = page.onPageMessage,
                        onAttach = page.onAttach,
                        onOpenExternally = { url ->
                            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                                .logFailure("OrcaCloud", "opening the sign-in page in the browser (${Uri.parse(url).host})")
                        },
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                    )
                }
            } else {
                val rows: LazyListScope.() -> Unit = {
                    if (account.phase == Phase.SIGNED_IN) {
                        // Signed in: a page of the account's things, not a poster.
                        account.problem?.let { problem ->
                            item(key = "problem") { Banner(kind = BannerKind.ERROR, icon = OrcaIcons.Warning, title = "Bambu Cloud", body = problem) }
                        }
                        item(key = "printers-header") { SettingsHeader("Printers on this account") }
                        item(key = "printers") {
                            SettingsGroup {
                                if (state.printers.isEmpty() && state.hiddenPrinters.isEmpty()) {
                                    SettingsRow(OrcaIcons.Printer, "No printers yet", "Bound printers show here")
                                }
                                state.printers.forEach { printer ->
                                    SettingsLinkRow(
                                        OrcaIcons.Printer,
                                        printer.name,
                                        listOfNotNull(printer.model, if (printer.isOnline) "online" else "offline").joinToString(" · "),
                                    ) { more.onOpenPrinter(printer.id.value) }
                                }
                                state.hiddenPrinters.forEach { printer ->
                                    SettingsRow(OrcaIcons.VisibilityOff, printer.name, "Hidden on this phone") {
                                        TextButton(onClick = { more.onShowHidden(printer.serial) }) { Text("Show") }
                                    }
                                }
                            }
                        }
                        item(key = "uses-header") { SettingsHeader("What OrcaHandy does with it") }
                        item(key = "uses") {
                            SettingsGroup {
                                SettingsRow(
                                    OrcaIcons.Key,
                                    "Signed controls",
                                    "By Bambu's own plugin" + (account.pluginVersion?.let { " ($it)" } ?: ""),
                                )
                                SettingsSwitchRow(
                                    OrcaIcons.Cloud,
                                    "Camera away from home",
                                    "Through Bambu Cloud when you're away",
                                    checked = state.cloudCamera,
                                    onCheckedChange = more.onCloudCamera,
                                )
                                SettingsRow(OrcaIcons.Lock, "Your password", "Never seen by OrcaHandy")
                            }
                        }
                        item(key = "sign-out") {
                            SettingsGroup(Modifier.padding(top = 16.dp)) {
                                SettingsRow(
                                    OrcaIcons.Logout,
                                    "Sign out",
                                    "Removes the account's printers; local ones stay",
                                    onClick = { confirmSignOut = true },
                                    tint = MaterialTheme.colorScheme.error,
                                )
                            }
                        }
                    } else {
                        item(key = "actions") {
                            AccountActions(account, onSignIn = onSignIn, onRetry = onRetry, onSignOut = { confirmSignOut = true })
                        }
                        item(key = "facts") { AccountFacts(account, state.pluginDownloaded) }
                    }
                }
                if (window.hasTwoColumns) {
                    Row(Modifier.fillMaxSize().padding(horizontal = centeredSidePadding(window.width, maxContentWidth = 1100.dp)), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        Box(Modifier.weight(0.75f).fillMaxHeight().verticalScroll(rememberScrollState()), contentAlignment = Alignment.Center) { AccountHero(account) }
                        LazyColumn(
                            modifier = Modifier.weight(1f).fillMaxHeight(),
                            contentPadding = padding.insideEdges(side = 0.dp, top = 8.dp, bottom = 32.dp),
                            verticalArrangement = Arrangement.spacedBy(16.dp),
                            content = rows,
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = padding.insideEdges(centeredSidePadding(window.width, maxContentWidth = 620.dp), top = 8.dp, bottom = 32.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        item(key = "hero") { AccountHero(account) }
                        rows()
                    }
                }
            }
        }
    }
    if (confirmSignOut) {
        SignOutDialog(
            onConfirm = {
                confirmSignOut = false
                onSignOut()
            },
            onDismiss = { confirmSignOut = false },
        )
    }
}

@Composable
private fun AccountHero(account: BambuCloud.Account) {
    val scheme = MaterialTheme.colorScheme
    val (title, body) = when (account.phase) {
        Phase.UNAVAILABLE -> "Not in this build" to
            "Bambu Cloud is off. Local printers still work."
        Phase.SIGNED_OUT, Phase.SIGNING_IN -> "Your printers, anywhere" to
            "Sign in with your Bambu Lab account."
        Phase.WORKING -> (account.step ?: "One moment…") to
            (account.progress?.let { "${(it * 100).toInt()} %" } ?: "Takes a few seconds.")
        Phase.SIGNED_IN -> (account.nickname ?: "Signed in") to when (account.printerCount) {
            0 -> "Bambu Lab account · no printers yet"
            1 -> "Bambu Lab account · 1 printer"
            else -> "Bambu Lab account · ${account.printerCount} printers"
        }
        Phase.FAILED -> "Bambu Cloud stopped" to (account.problem ?: "Something went wrong.")
    }
    Column(
        Modifier
            .fillMaxWidth()
            .padding(top = 16.dp, bottom = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        val (shapeColor, onShape) = when (account.phase) {
            Phase.FAILED -> scheme.errorContainer to scheme.onErrorContainer
            Phase.SIGNED_IN -> scheme.primary to scheme.onPrimary
            else -> scheme.primaryContainer to scheme.onPrimaryContainer
        }
        Box(
            Modifier
                .size(112.dp)
                .clip((if (account.phase == Phase.SIGNED_IN) MaterialShapes.Cookie12Sided else MaterialShapes.Cookie9Sided).toShape())
                .background(shapeColor),
            contentAlignment = Alignment.Center,
        ) {
            when (account.phase) {
                Phase.WORKING -> LoadingIndicator(color = onShape, modifier = Modifier.size(72.dp))
                Phase.SIGNED_IN -> {
                    val picture = rememberAvatar(account)
                    val initial = account.nickname?.trim()?.firstOrNull()?.uppercaseChar()
                    when {
                        picture != null -> Image(
                            picture,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                        initial != null ->
                            Text(initial.toString(), style = MaterialTheme.typography.displayMediumEmphasized, color = onShape)
                        else -> Icon(OrcaIcons.Account, contentDescription = null, tint = onShape, modifier = Modifier.size(56.dp))
                    }
                }
                Phase.FAILED -> Icon(OrcaIcons.Warning, contentDescription = null, tint = onShape, modifier = Modifier.size(48.dp))
                Phase.UNAVAILABLE -> Icon(OrcaIcons.CloudOff, contentDescription = null, tint = onShape, modifier = Modifier.size(52.dp))
                else -> Icon(OrcaIcons.Cloud, contentDescription = null, tint = onShape, modifier = Modifier.size(52.dp))
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(title, style = MaterialTheme.typography.headlineSmallEmphasized, textAlign = TextAlign.Center)
        Text(
            body,
            style = MaterialTheme.typography.bodyMedium,
            color = scheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.widthIn(max = 440.dp),
        )
        if (account.phase == Phase.WORKING && account.progress != null) {
            LinearWavyProgressIndicator(
                progress = { account.progress },
                modifier = Modifier.padding(top = 8.dp).fillMaxWidth(0.7f),
            )
        }
    }
}

@Composable
private fun AccountActions(account: BambuCloud.Account, onSignIn: () -> Unit, onRetry: () -> Unit, onSignOut: () -> Unit) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        when (account.phase) {
            Phase.SIGNED_OUT -> {
                account.problem?.let { Banner(kind = BannerKind.INFO, icon = OrcaIcons.Info, title = "Signed out", body = it) }
                Button(
                    onClick = onSignIn,
                    shapes = ButtonDefaults.shapes(),
                    contentPadding = ButtonDefaults.MediumContentPadding,
                    modifier = Modifier.fillMaxWidth().height(ButtonDefaults.MediumContainerHeight),
                ) {
                    Text("Sign in with Bambu Lab", style = MaterialTheme.typography.titleMedium)
                }
            }
            Phase.SIGNED_IN -> {
                account.problem?.let { Banner(kind = BannerKind.ERROR, icon = OrcaIcons.Warning, title = "Bambu Cloud", body = it) }
                OutlinedButton(onClick = onSignOut, shapes = ButtonDefaults.shapes()) {
                    Icon(OrcaIcons.Logout, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Sign out")
                }
            }
            Phase.FAILED -> {
                Button(onClick = onRetry, shapes = ButtonDefaults.shapes(), modifier = Modifier.fillMaxWidth()) {
                    Icon(OrcaIcons.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Try again")
                }
                TextButton(onClick = onSignOut) { Text("Sign out") }
            }
            else -> Unit
        }
    }
}

@Composable
private fun AccountFacts(account: BambuCloud.Account, pluginDownloaded: Boolean) {
    val facts = when (account.phase) {
        Phase.UNAVAILABLE -> return
        Phase.SIGNED_IN -> listOfNotNull(
            Triple(
                OrcaIcons.Printer,
                "In your printer list",
                "Next to your other printers",
            ),
            Triple(
                OrcaIcons.Key,
                "Signed controls",
                "By Bambu's own plugin" + (account.pluginVersion?.let { " ($it)" } ?: ""),
            ),
        )
        else -> listOfNotNull(
            Triple(
                OrcaIcons.Lock,
                "On Bambu's own page",
                "OrcaHandy never sees your password.",
            ),
            Triple(
                OrcaIcons.Key,
                "Signed by Bambu's software",
                "Bambu's official plugin, as in Bambu Studio.",
            ),
            Triple(
                OrcaIcons.CloudDownload,
                "One download from Bambu",
                "About 21 MB, the first time.",
            ).takeIf { !pluginDownloaded },
        )
    }
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        facts.forEachIndexed { index, (icon, title, body) ->
            if (index > 0) HorizontalDivider(Modifier.padding(start = 58.dp), color = MaterialTheme.colorScheme.outlineVariant)
            FactRow(icon, title, body)
        }
    }
}

@Composable
private fun FactRow(icon: ImageVector, title: String, body: String) {
    Row(Modifier.padding(horizontal = 20.dp, vertical = 16.dp), verticalAlignment = Alignment.Top) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 2.dp).size(22.dp))
        Spacer(Modifier.width(16.dp))
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmallEmphasized)
            Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/**
 * The top bar's way into the account: the account's initial once signed in,
 * a ring while it connects, a dot when it needs attention.
 */
@Composable
fun AccountButton(account: BambuCloud.Account, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val initial = account.nickname?.trim()?.firstOrNull()?.uppercaseChar()
    val description = when (account.phase) {
        Phase.SIGNED_IN -> "Account, signed in" + (account.nickname?.let { " as $it" } ?: "")
        Phase.WORKING -> "Account, connecting"
        Phase.FAILED -> "Account, needs attention"
        else -> "Account"
    }
    Named(description) { IconButton(onClick = onClick, modifier = Modifier.semantics { contentDescription = description }) {
        Box(contentAlignment = Alignment.Center) {
            val picture = rememberAvatar(account)
            if (account.phase == Phase.SIGNED_IN && picture != null) {
                Image(
                    picture,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.size(30.dp).clip(CircleShape),
                )
            } else if (account.phase == Phase.SIGNED_IN && initial != null) {
                Box(
                    Modifier
                        .size(30.dp)
                        .clip(CircleShape)
                        .background(scheme.primaryContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(initial.toString(), style = MaterialTheme.typography.labelLargeEmphasized, color = scheme.onPrimaryContainer)
                }
            } else {
                Icon(OrcaIcons.Account, contentDescription = null)
            }
            if (account.phase == Phase.WORKING) {
                CircularProgressIndicator(Modifier.size(36.dp), strokeWidth = 2.dp)
            }
            if (account.phase == Phase.FAILED) {
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .size(9.dp)
                        .clip(CircleShape)
                        .background(scheme.error),
                )
            }
        }
    } }
}

/** The account's picture in a circle, its initial, or a plain account icon (also how Bambu Cloud is doing). */
@Composable
fun AccountAvatar(account: BambuCloud.Account, size: androidx.compose.ui.unit.Dp) {
    val scheme = MaterialTheme.colorScheme
    val picture = rememberAvatar(account)
    val initial = account.nickname?.trim()?.firstOrNull()?.uppercaseChar()
    Box(
        Modifier
            .size(size)
            .clip(CircleShape)
            .background(if (account.phase == Phase.FAILED) scheme.errorContainer else scheme.primaryContainer),
        contentAlignment = Alignment.Center,
    ) {
        when {
            account.phase == Phase.SIGNED_IN && picture != null ->
                Image(picture, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            account.phase == Phase.SIGNED_IN && initial != null ->
                Text(initial.toString(), style = MaterialTheme.typography.titleLargeEmphasized, color = scheme.onPrimaryContainer)
            account.phase == Phase.WORKING || account.phase == Phase.SIGNING_IN ->
                CircularProgressIndicator(Modifier.size(size * 0.5f), strokeWidth = 2.dp, color = scheme.onPrimaryContainer)
            account.phase == Phase.FAILED ->
                Icon(OrcaIcons.Warning, contentDescription = null, tint = scheme.onErrorContainer, modifier = Modifier.size(size * 0.5f))
            account.phase == Phase.UNAVAILABLE ->
                Icon(OrcaIcons.Wifi, contentDescription = null, tint = scheme.onPrimaryContainer, modifier = Modifier.size(size * 0.5f))
            else -> Icon(OrcaIcons.Account, contentDescription = null, tint = scheme.onPrimaryContainer, modifier = Modifier.size(size * 0.55f))
        }
    }
}

/** The last avatar decoded, kept for the app's life: the home screen's top bar shows it on every return. */
private object AvatarCache {
    @Volatile var key: String? = null
    @Volatile var bitmap: ImageBitmap? = null
}

/**
 * The account's profile picture, decoded small enough for an avatar; null until it has been downloaded (and for
 * the moment it decodes). For smoothness, decoded off the UI thread and once, not in composition each
 * time the home screen came back mid-transition.
 */
@Composable
private fun rememberAvatar(account: BambuCloud.Account): ImageBitmap? {
    val path = account.avatarFile ?: return null
    val key = "$path#${account.avatarStamp}"
    val cached = AvatarCache.bitmap.takeIf { AvatarCache.key == key }
    val picture by androidx.compose.runtime.produceState(cached, key) {
        if (cached != null) return@produceState
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(path, bounds)
                // Decode at most about 512 px wide: plenty for a 112 dp circle.
                var sample = 1
                while (bounds.outWidth / (sample * 2) >= 512) sample *= 2
                BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })?.asImageBitmap()
            }.logFailure("OrcaCloud", "decoding the account's picture").getOrNull()
        }?.also {
            AvatarCache.key = key
            AvatarCache.bitmap = it
        }
    }
    return picture
}
