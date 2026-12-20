@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package dev.skye.orcahandy.app.ui

import androidx.compose.foundation.lazy.staggeredgrid.rememberLazyStaggeredGridState
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.add
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridScope
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridItemSpan
import androidx.compose.foundation.lazy.staggeredgrid.itemsIndexed
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.skye.orcahandy.app.cloud.BambuCloud
import dev.skye.orcahandy.app.ui.theme.LocalStatusPalette
import dev.skye.orcahandy.app.ui.theme.numeric
import dev.skye.orcahandy.core.GatewayProblem
import dev.skye.orcahandy.core.PrinterId

data class ListScreenState(
    val printers: List<PrinterUi>,
    val summary: String,
    /** False until a real printer is here (local or on the account): the screen then leads with "Connect your printer". */
    val hasOwnPrinters: Boolean,
    val account: BambuCloud.Account,
    val error: GatewayProblem?,
    val refreshing: Boolean,
    val showNotificationPrompt: Boolean,
)

/** Insets for content that must clear the status bar, navigation bar, and camera cutout in any rotation. */
val SafeContentInsets: WindowInsets
    @Composable get() = WindowInsets.safeDrawing.add(WindowInsets(left = LocalTabRailSpace.current, bottom = LocalTabBarSpace.current))

/** App bars handle the top edge and the sides (a landscape cutout sits on a side). */
val SafeBarInsets: WindowInsets
    @Composable get() = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal).add(WindowInsets(left = LocalTabRailSpace.current))

@Composable
fun PrinterListScreen(
    state: ListScreenState,
    snackbarHostState: SnackbarHostState,
    onOpenPrinter: (PrinterId) -> Unit,
    onRefresh: () -> Unit,
    onHelp: () -> Unit,
    /** The avatar: the hub with the account and every setting. */
    /** The avatar in the top bar; null since the Me tab took its place. */
    onAccount: (() -> Unit)?,
    onSignIn: () -> Unit,
    onAddByIp: () -> Unit,
    onRetryCloud: () -> Unit,
    onDismissError: () -> Unit,
    onEnableNotifications: () -> Unit,
    onDismissNotificationPrompt: () -> Unit,
    /** Opens the camera wall; the button is left out when this is null. */
    onCameraWall: (() -> Unit)? = null,
) {
    val window = rememberWindowShape()
    // A large collapsing header is lovely in portrait and wasteful on a short landscape screen.
    val scrollBehavior = if (window.isShort) {
        TopAppBarDefaults.pinnedScrollBehavior()
    } else {
        TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    }
    var addingPrinter by rememberSaveable { mutableStateOf(false) }
    // The camera wall and the avatar only; Help and Settings live in the avatar's hub.
    val actions: @Composable RowScope.() -> Unit = {
        if (onCameraWall != null) Named("Camera wall") { IconButton(onClick = onCameraWall) { Icon(OrcaIcons.GridView, contentDescription = "Camera wall") } }
        if (onAccount != null) AccountButton(state.account, onClick = onAccount)
    }
    Scaffold(
        contentWindowInsets = SafeContentInsets,
        topBar = {
            if (window.isShort) {
                TopAppBar(
                    title = {
                        Column {
                            Text("Printers", style = MaterialTheme.typography.titleLargeEmphasized)
                            Text(state.summary, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    },
                    actions = actions,
                    windowInsets = SafeBarInsets, expandedHeight = barHeight(),
                    scrollBehavior = scrollBehavior,
                )
            } else {
                LargeFlexibleTopAppBar(
                    title = { Text("Printers") },
                    subtitle = { Text(state.summary, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    actions = actions,
                    windowInsets = SafeBarInsets,
                    scrollBehavior = scrollBehavior,
                )
            }
        },
        snackbarHost = { QuietSnackbarHost(snackbarHostState) },
    ) { padding ->
        // The classic pull-to-refresh: the arrow follows the finger, then spins until it's done.
        val pull = rememberPullToRefreshState()
        PullToRefreshBox(
            isRefreshing = state.refreshing,
            onRefresh = onRefresh,
            modifier = Modifier.padding(padding.withoutBottom()).fillMaxSize(),
            state = pull,
            indicator = {
                PullToRefreshDefaults.Indicator(
                    state = pull,
                    isRefreshing = state.refreshing,
                    modifier = Modifier.align(Alignment.TopCenter),
                )
            },
        ) {
            val side = centeredSidePadding(window.width, maxContentWidth = 1200.dp)
            // One column on a portrait phone, two in landscape, three on a large tablet.
            // Staggered, so a short idle card never leaves a hole beside a tall printing one.
            val scroll = rememberLazyStaggeredGridState()
            OnTabAgain { scroll.animateScrollToItem(0) }
            val arrival = LocalArrival.current
            LazyVerticalStaggeredGrid(
                state = scroll,
                columns = StaggeredGridCells.Adaptive(minSize = 340.dp),
                // In here, not round everything: pulled down, the title comes back first and only then the refresh (until 14
                // Dec the refresh took the whole pull and the title stayed away).
                modifier = Modifier.fillMaxSize().nestedScroll(scrollBehavior.nestedScrollConnection),
                contentPadding = padding.insideEdges(side, top = 8.dp, bottom = 24.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalItemSpacing = 12.dp,
            ) {
                if (!state.hasOwnPrinters) {
                    fullWidth("connect") { ConnectPrinterCard(state.account, onSignIn = onSignIn, onAddByIp = onAddByIp, onHelp = onHelp) }
                }
                if (state.account.phase == BambuCloud.Phase.FAILED) {
                    fullWidth("cloud") {
                        Banner(
                            kind = BannerKind.ERROR,
                            icon = OrcaIcons.CloudOff,
                            title = "Bambu Cloud",
                            body = state.account.problem ?: "Bambu Cloud stopped.",
                            actionLabel = "Try again",
                            onAction = onRetryCloud,
                        )
                    }
                }
                state.error?.let { error ->
                    fullWidth("error") {
                        Banner(
                            kind = BannerKind.ERROR,
                            icon = OrcaIcons.Warning,
                            title = "Something went wrong",
                            body = error.message,
                            onDismiss = onDismissError,
                        )
                    }
                }
                if (state.showNotificationPrompt) {
                    fullWidth("notifications") {
                        Banner(
                            kind = BannerKind.INFO,
                            icon = OrcaIcons.Notifications,
                            title = "Know when a print is done",
                            body = "Get a notification when a print finishes or fails.",
                            actionLabel = "Turn on notifications",
                            onAction = onEnableNotifications,
                            onDismiss = onDismissNotificationPrompt,
                        )
                    }
                }
                if (state.printers.isEmpty() && state.hasOwnPrinters) {
                    fullWidth("empty") { EmptyPrinters() }
                }
                itemsIndexed(state.printers, key = { _, it -> it.id.value }) { i, printer ->
                    PrinterCard(printer, onClick = { onOpenPrinter(printer.id) }, modifier = Modifier.animateItem().arrives(arrival, i))
                }
                if (state.hasOwnPrinters) {
                    // Beside the printers where there are columns, else under them.
                    item(key = "add-printer") { Box(Modifier.arrives(arrival, state.printers.size)) { AddPrinterCard(onClick = { addingPrinter = true }) } }
                }
            }
        }
    }
    if (addingPrinter) {
        AddPrinterDialog(state.account, onSignIn = onSignIn, onAddByIp = onAddByIp, onDismiss = { addingPrinter = false })
    }
}

private fun LazyStaggeredGridScope.fullWidth(key: String, content: @Composable () -> Unit) =
    item(key = key, span = StaggeredGridItemSpan.FullLine) { content() }

@Composable
private fun PrinterCard(printer: PrinterUi, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val palette = LocalStatusPalette.current.of(printer.tone)
    Card(
        onClick = onClick,
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(
            Modifier
                .padding(20.dp)
                .animateContentSize(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        printer.name,
                        style = MaterialTheme.typography.titleMediumEmphasized,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    // How the app reaches it: Wi-Fi for the local network, a cloud for Bambu Cloud.
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            printer.reachedVia.icon,
                            contentDescription = printer.reachedVia.label,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(end = 6.dp).size(14.dp),
                        )
                        Text(
                            printer.modelAndFirmware ?: printer.reachedVia.label,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Spacer(Modifier.width(12.dp))
                StatusPill(printer.statusLabel, printer.tone)
            }

            printer.job?.let { job ->
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(
                            job.name,
                            style = MaterialTheme.typography.bodyLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        job.percentText?.let {
                            Text(it, style = MaterialTheme.typography.titleLargeEmphasized.numeric(), color = palette.accent)
                        }
                    }
                    PrintProgressBar(job.progress, printer.tone)
                    val facts = listOfNotNull(job.remainingText, job.etaText, printer.stage.takeIf { job.progress == null })
                    if (facts.isNotEmpty()) {
                        Text(
                            facts.joinToString("  ·  "),
                            style = MaterialTheme.typography.bodyMedium.numeric(),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    // Issue #20: the spool it's printing from.
                    job.filamentText?.let { spool ->
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            filamentColor(job.filamentColor)?.let { colour ->
                                Box(
                                    Modifier
                                        .size(10.dp)
                                        .background(colour, androidx.compose.foundation.shape.CircleShape)
                                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, androidx.compose.foundation.shape.CircleShape),
                                )
                            }
                            Text(spool, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }

            if (printer.job == null && printer.stage != null) {
                Text(printer.stage, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                if (printer.isOnline) {
                    printer.nozzle?.let { Fact(OrcaIcons.Nozzle, it.compact()) }
                    printer.bed?.let { Fact(OrcaIcons.HeatedBed, it.compact()) }
                } else {
                    Fact(OrcaIcons.CloudOff, printer.offlineHeadline)
                }
                Spacer(Modifier.weight(1f))
                Icon(OrcaIcons.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.outline)
            }

            if (printer.isStale) StaleFact(printer)
        }
    }
}

/** What a new user sees first: a short pointer to Help, which has every way to add a printer. */
@Composable
private fun ConnectPrinterCard(account: BambuCloud.Account, onSignIn: () -> Unit, onAddByIp: () -> Unit, onHelp: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        ),
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .size(56.dp)
                        .clip(MaterialShapes.Cookie9Sided.toShape())
                        .background(MaterialTheme.colorScheme.primary),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(OrcaIcons.Printer, contentDescription = null, tint = MaterialTheme.colorScheme.onPrimary)
                }
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Connect your Bambu printer", style = MaterialTheme.typography.titleMediumEmphasized)
                    Text(
                        "Sign in, or add one by IP.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (account.phase == BambuCloud.Phase.SIGNED_OUT) {
                    Button(onClick = onSignIn) { Text("Sign in with Bambu Lab") }
                }
                OutlinedButton(onClick = onAddByIp) { Text("Add on this network") }
                TextButton(onClick = onHelp) { Text("How it works") }
            }
        }
    }
}

@Composable
private fun EmptyPrinters() {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(OrcaIcons.Printer, contentDescription = null, modifier = Modifier.size(48.dp), tint = MaterialTheme.colorScheme.outline)
        Text("No printers yet", style = MaterialTheme.typography.titleMediumEmphasized)
        Text("Pull down to refresh.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** "219° / 220°" while a heater is on, just "24°" when it is off. */
private fun TemperatureUi.compact(): String =
    current + (targetCelsius?.takeIf { it > 0 }?.let { " / $it°" } ?: "")

/** "No live data · updated 2 min ago": its own composable, the only part of the card following the clock. */
@Composable
private fun StaleFact(printer: PrinterUi) {
    Fact(OrcaIcons.Warning, "No live data · ${updatedAgo(printer.updatedAtMs)?.lowercase()}", tint = MaterialTheme.colorScheme.error)
}
