@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package dev.skye.orcahandy.app.ui

import dev.skye.orcahandy.core.camera.CustomCamera
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.zIndex
import dev.skye.orcahandy.core.camera.CameraConfig
import dev.skye.orcahandy.core.camera.CameraWall
import dev.skye.orcahandy.core.camera.TileSize
import dev.skye.orcahandy.core.camera.WallTile
import java.util.UUID

/** A printer on the wall, with where its own camera comes from (or why it has none now). */
data class WallPrinter(val id: String, val name: String, val builtIn: CameraSource?, val unavailable: String?)

/** What one tile shows. */
private class WallItem(val tile: WallTile, val key: String, val source: CameraSource?, val unavailable: String?, val intervalMs: Long) {
    val id: String get() = tile.entry.id
    val title: String get() = tile.entry.name
}

/** A camera as far as its picture goes: changing its alerts must not make the picture start over (it blinked at every tap). */
private fun CustomCamera.seenAs() = copy(motionAlerts = false, motionSensitivity = "normal", motionSchedule = null, useForTimelapses = null)
private fun pictureKey(camera: CustomCamera) = "wall:${camera.id}:${camera.seenAs().hashCode()}"

/** Live video for at most this many visible tiles; the others show a picture every few seconds. */
private const val LIVE_TILES = 4

/**
 * Every camera on one screen (bigger, tap to focus, arranged by hand, offline handled well,
 * live video for up to four tiles). Several named walls, each with its own order, sizes and hidden
 * cameras: long-press and drag to move a tile while arranging. Tap a tile for the whole screen, and
 * swipe there to the next camera.
 *
 * Plain parameters only: [onChange] gets a function that edits the whole [CameraConfig]; the caller
 * saves what it returns.
 */
@Composable
fun CameraWallScreen(
    config: CameraConfig,
    printers: List<WallPrinter>,
    onChange: ((CameraConfig) -> CameraConfig) -> Unit,
    onEditSources: () -> Unit,
    onBack: () -> Unit,
    /** "Add a camera", OrcaHandy Cam first. */
    onAddCamera: () -> Unit = onEditSources,
    /** Opens a printer's page from its camera. */
    onOpenPrinter: ((String) -> Unit)? = null,
    /** The quiet hours motion alerts keep (the print alerts' ones), and where to change them. */
    quietHours: dev.skye.orcahandy.core.QuietHours? = null,
    onQuietHours: () -> Unit = {},
    /** "Send a test" for motion alerts: each watching Cam sends the picture of now. */
    onTestAlerts: () -> Unit = {},
) {
    val window = rememberWindowShape()
    val wide = window.isWide
    val wall = config.wall()
    var arranging by rememberSaveable { mutableStateOf(false) }
    var wallMenu by remember { mutableStateOf(false) }
    var naming by remember { mutableStateOf<String?>(null) } // "new" or "rename"
    var deletingWall by remember { mutableStateOf(false) }
    var open by remember { mutableStateOf<Int?>(null) }
    var alertsSheet by rememberSaveable { mutableStateOf(false) }
    // "Motion alerts on"'s tap opens the wall with this sheet up.
    val sheetRequest by OpenRequests.alertsSheet.collectAsState()
    LaunchedEffect(sheetRequest) {
        if (sheetRequest) {
            alertsSheet = true
            OpenRequests.alertsSheet.value = false
        }
    }
    val cams = remember(config.cameras) { config.cameras.filter { it.isOrcaHandyCam } }

    val tiles = remember(config, printers) { config.wallTiles(printers.map { it.id to it.name }) }
    val items = remember(tiles, printers) {
        tiles.map { tile ->
            val camera = tile.entry.camera
            if (camera != null) {
                WallItem(tile, pictureKey(camera), CameraSource.Custom(camera.seenAs()), null, 6_000)
            } else {
                val printer = printers.firstOrNull { it.id == tile.entry.printerId }
                WallItem(tile, "wall:${tile.entry.id}", printer?.builtIn, printer?.unavailable, 10_000)
            }
        }
    }
    val byId = remember(items) { items.associateBy { it.id } }

    // The wall's own order; while a tile is dragged, a working copy changes first and is saved when let go.
    val order = remember { mutableStateListOf<String>() }
    var dragKey by remember { mutableStateOf<String?>(null) }
    // Rebuilt only when what it reads changes (the tiles, arranging, a drag): a new list each recomposition made
    // the visible-tiles tracking below start over each time.
    val shown by remember(items, byId, arranging) {
        derivedStateOf { (if (dragKey != null) order.mapNotNull { byId[it] } else items).filter { arranging || !it.tile.hidden } }
    }

    val grid = rememberLazyGridState()
    var dragStart by remember { mutableStateOf(Offset.Zero) }
    var dragTotal by remember { mutableStateOf(Offset.Zero) }
    fun info(key: String) = grid.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key }

    // Live: the first few tiles on screen that have a camera, unless arranging or one is on the whole screen.
    val live by remember(shown, arranging, open) {
        derivedStateOf {
            if (arranging || open != null) {
                emptySet()
            } else {
                grid.layoutInfo.visibleItemsInfo.mapNotNull { info -> byId[info.key as? String] }
                    .filter { it.source != null && !it.tile.hidden }
                    .take(LIVE_TILES)
                    .map { it.id }
                    .toSet()
            }
        }
    }

    if (alertsSheet) {
        MotionAlertsPage(
            cams = cams,
            quiet = quietHours,
            onChange = { id, on, level ->
                onChange { c -> c.copy(cameras = c.cameras.map { if (it.id == id) it.copy(motionAlerts = on, motionSensitivity = level) else it }) }
            },
            onTimes = { id, schedule -> onChange { c -> c.copy(cameras = c.cameras.map { if (it.id == id) it.copy(motionSchedule = schedule) else it }) } },
            onTest = onTestAlerts,
            onQuietHours = {
                alertsSheet = false
                onQuietHours()
            },
            onAddCam = {
                alertsSheet = false
                onAddCamera()
            },
            onDismiss = { alertsSheet = false },
            picture = { cam ->
                val item = items.firstOrNull { it.tile.entry.camera?.id == cam.id }
                CameraPreviewImage(item?.key ?: pictureKey(cam), item?.source ?: CameraSource.Custom(cam.seenAs()))
            },
        )
    }

    Scaffold(
        contentWindowInsets = SafeContentInsets,
        snackbarHost = { LocalAppSnackbarHost.current?.let { QuietSnackbarHost(it) } },
        topBar = {
            TopAppBar(
                title = {
                    Box {
                        Row(
                            Modifier.clip(MaterialTheme.shapes.large).clickable { wallMenu = true }.padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(wall.name, style = MaterialTheme.typography.titleLargeEmphasized, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Icon(OrcaIcons.ArrowDown, contentDescription = "Choose a wall")
                        }
                        AppMenu(expanded = wallMenu, onDismissRequest = { wallMenu = false }) {
                            config.walls.forEach { w ->
                                DropdownMenuItem(
                                    text = { Text(w.name) },
                                    leadingIcon = { RadioButton(selected = w.id == wall.id, onClick = null) },
                                    onClick = {
                                        wallMenu = false
                                        onChange { it.withCurrentWall(w.id) }
                                    },
                                )
                            }
                            HorizontalDivider()
                            DropdownMenuItem(text = { Text("New wall") }, leadingIcon = { Icon(OrcaIcons.Add, null) }, onClick = {
                                wallMenu = false
                                naming = "new"
                            })
                            DropdownMenuItem(text = { Text("Rename this wall") }, leadingIcon = { Icon(OrcaIcons.Edit, null) }, onClick = {
                                wallMenu = false
                                naming = "rename"
                            })
                            if (wall.id != CameraConfig.DEFAULT_WALL) {
                                DropdownMenuItem(
                                    text = { Text("Delete this wall", color = MaterialTheme.colorScheme.error) },
                                    leadingIcon = { Icon(OrcaIcons.Delete, null, tint = MaterialTheme.colorScheme.error) },
                                    onClick = {
                                        wallMenu = false
                                        deletingWall = true
                                    },
                                )
                            }
                            HorizontalDivider()
                            DropdownMenuItem(text = { Text("Cameras and groups") }, leadingIcon = { Icon(OrcaIcons.Videocam, null) }, onClick = {
                                wallMenu = false
                                onEditSources()
                            })
                        }
                    }
                },
                navigationIcon = { Named("Back") { IconButton(onClick = onBack) { Icon(OrcaIcons.ArrowBack, contentDescription = "Back") } } },
                actions = {
                    if (arranging) {
                        Button(onClick = { arranging = false }, modifier = Modifier.padding(end = 8.dp)) { Text("Done") }
                    } else {
                        // The motion alerts hub. Filled while any Cam watches.
                        val watching = cams.any { it.motionAlerts }
                        Named(if (watching) "Motion alerts, on" else "Motion alerts") { IconButton(onClick = { alertsSheet = true }) {
                            Icon(
                                if (watching) OrcaIcons.Notifications else OrcaIcons.NotificationsNone,
                                contentDescription = if (watching) "Motion alerts, on" else "Motion alerts",
                            )
                        } }
                        Named("Add a camera") { IconButton(onClick = onAddCamera) { Icon(OrcaIcons.Add, contentDescription = "Add a camera") } }
                        Named("Arrange the wall") { IconButton(onClick = { arranging = true }) { Icon(OrcaIcons.DragIndicator, contentDescription = "Arrange the wall") } }
                    }
                },
                windowInsets = SafeBarInsets, expandedHeight = barHeight(),
            )
        },
    ) { padding ->
        when {
            items.isEmpty() -> EmptyWall(onAddCamera, Modifier.padding(padding))
            shown.isEmpty() -> Column(
                Modifier.padding(padding).fillMaxSize().padding(32.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text("Everything on this wall is hidden.", style = MaterialTheme.typography.titleMedium)
                TextButton(onClick = { arranging = true }) { Text("Arrange it") }
            }
            else -> LazyVerticalGrid(
                columns = GridCells.Fixed(6),
                state = grid,
                modifier = Modifier.padding(padding.withoutBottom()).fillMaxSize(),
                contentPadding = padding.insideEdges(side = 12.dp, top = 4.dp, bottom = 32.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (arranging) {
                    item(key = "hint", span = { GridItemSpan(maxLineSpan) }) {
                        Text(
                            "Long-press and drag to move a camera.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                        )
                    }
                }
                items(shown, key = { it.id }, span = { GridItemSpan(spanOf(it.tile.size, wide)) }) { item ->
                    val dragging = dragKey == item.id
                    val dragModifier = if (arranging) {
                        Modifier.pointerInput(item.id) {
                            detectDragGesturesAfterLongPress(
                                onDragStart = {
                                    order.clear()
                                    order.addAll(items.map { it.id })
                                    dragKey = item.id
                                    dragStart = info(item.id)?.offset?.let { Offset(it.x.toFloat(), it.y.toFloat()) } ?: Offset.Zero
                                    dragTotal = Offset.Zero
                                },
                                onDrag = { change, amount ->
                                    change.consume()
                                    dragTotal += amount
                                    val me = info(item.id) ?: return@detectDragGesturesAfterLongPress
                                    val center = dragStart + dragTotal + Offset(me.size.width / 2f, me.size.height / 2f)
                                    val target = grid.layoutInfo.visibleItemsInfo.firstOrNull { other ->
                                        other.key != item.id && other.key in byId &&
                                            Rect(Offset(other.offset.x.toFloat(), other.offset.y.toFloat()), other.size.toSize()).contains(center)
                                    }
                                    if (target != null) {
                                        val from = order.indexOf(item.id)
                                        val to = order.indexOf(target.key as String)
                                        if (from >= 0 && to >= 0) order.add(to, order.removeAt(from))
                                    }
                                },
                                onDragEnd = {
                                    val saved = order.toList()
                                    dragKey = null
                                    onChange { it.withWallOrder(wall.id, saved) }
                                },
                                onDragCancel = {
                                    val saved = order.toList()
                                    dragKey = null
                                    onChange { it.withWallOrder(wall.id, saved) }
                                },
                            )
                        }
                    } else {
                        Modifier
                    }
                    WallTileView(
                        item = item,
                        live = item.id in live,
                        arranging = arranging,
                        aspect = if (item.tile.size == TileSize.LARGE && !wide) 4f / 3f else 16f / 9f,
                        modifier = (if (dragging) Modifier.zIndex(1f) else Modifier.animateItem())
                            .graphicsLayer {
                                if (dragging) {
                                    val current = info(item.id)?.offset?.let { Offset(it.x.toFloat(), it.y.toFloat()) } ?: dragStart
                                    val shift = dragStart + dragTotal - current
                                    translationX = shift.x
                                    translationY = shift.y
                                    scaleX = 1.04f
                                    scaleY = 1.04f
                                    shadowElevation = 12f
                                }
                            }
                            .then(dragModifier).popsFrom(),
                        onOpen = { open = shown.filter { !it.tile.hidden }.indexOfFirst { it.id == item.id }.takeIf { it >= 0 } },
                        onSize = { size -> onChange { it.withTileSize(wall.id, item.id, size) } },
                        onHide = { hidden -> onChange { it.withTileHidden(wall.id, item.id, hidden) } },
                    )
                }
            }
        }
    }

    open?.let { start ->
        val pages = shown.filter { !it.tile.hidden }
        if (pages.isEmpty() || start !in pages.indices) {
            LaunchedEffect(Unit) { open = null }
        } else {
            WallFullscreen(pages, start, onClose = { open = null }, onOpenPrinter = onOpenPrinter)
        }
    }
    when (naming) {
        "new" -> NameDialog("New wall", "", "Create", onConfirm = { name ->
            naming = null
            if (name.isNotBlank()) {
                val id = UUID.randomUUID().toString()
                onChange { it.withWall(CameraWall(id, name)).withCurrentWall(id) }
                arranging = true
            }
        }, onDismiss = { naming = null })
        "rename" -> NameDialog("Rename this wall", wall.name, "Rename", onConfirm = { name ->
            naming = null
            if (name.isNotBlank()) onChange { it.withWall(it.wall().copy(name = name)) }
        }, onDismiss = { naming = null })
    }
    if (deletingWall) {
        ConfirmDeleteDialog(
            title = "Delete the wall “${wall.name}”?",
            body = "The cameras stay.",
            onConfirm = {
                deletingWall = false
                onChange { it.withoutWall(wall.id) }
            },
            onDismiss = { deletingWall = false },
        )
    }
}

/** A sixth of the row each: on a phone, small is half a row and the others a whole one; wider, a third, a half, a whole. */
private fun spanOf(size: TileSize, wide: Boolean): Int = when (size) {
    TileSize.SMALL -> if (wide) 2 else 3
    TileSize.MEDIUM -> if (wide) 3 else 6
    TileSize.LARGE -> 6
}

private fun TileSize.label(): String = when (this) {
    TileSize.SMALL -> "Small"
    TileSize.MEDIUM -> "Medium"
    TileSize.LARGE -> "Large"
}

@Composable
private fun WallTileView(
    item: WallItem,
    live: Boolean,
    arranging: Boolean,
    aspect: Float,
    modifier: Modifier,
    onOpen: () -> Unit,
    onSize: (TileSize) -> Unit,
    onHide: (Boolean) -> Unit,
) {
    Card(
        modifier = modifier.fillMaxWidth().then(if (!arranging && item.source != null) Modifier.clickable(onClick = onOpen) else Modifier),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(aspect)
                // Seen on pure black too, before its picture comes.
                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                .graphicsLayer { alpha = if (arranging && item.tile.hidden) 0.4f else 1f },
        ) {
            val source = item.source
            if (live && source != null) {
                // Live, as on the printer's page (its own Live badge); a tap opens the whole screen.
                PrinterCameraView(source, Modifier.fillMaxSize(), autoStart = true) { }
            } else {
                CameraPreviewImage(item.key, source, unavailable = item.unavailable, intervalMs = item.intervalMs, active = !arranging, showAge = true)
            }
            // The camera's name over the picture, readable on any of them.
            Text(
                item.title,
                style = MaterialTheme.typography.labelLarge,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.65f))))
                    .padding(start = 12.dp, end = 12.dp, top = 18.dp, bottom = 8.dp),
            )
            if (arranging) {
                Icon(
                    OrcaIcons.DragIndicator,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.align(Alignment.TopStart).padding(8.dp).background(Color.Black.copy(alpha = 0.5f), CircleShape).padding(4.dp),
                )
                Row(Modifier.align(Alignment.TopEnd).padding(6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    val next = TileSize.entries[(item.tile.size.ordinal + 1) % TileSize.entries.size]
                    FilledTonalButton(
                        onClick = { onSize(next) },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                        modifier = Modifier.height(32.dp),
                    ) { Text(item.tile.size.label(), style = MaterialTheme.typography.labelMedium) }
                    Named(if (item.tile.hidden) "Show ${item.title} on this wall" else "Hide ${item.title} on this wall") { FilledIconButton(
                        onClick = { onHide(!item.tile.hidden) },
                        modifier = Modifier.size(32.dp),
                        colors = IconButtonDefaults.filledIconButtonColors(containerColor = Color.Black.copy(alpha = 0.55f), contentColor = Color.White),
                    ) {
                        Icon(
                            if (item.tile.hidden) OrcaIcons.VisibilityOff else OrcaIcons.Visibility,
                            contentDescription = if (item.tile.hidden) "Show ${item.title} on this wall" else "Hide ${item.title} on this wall",
                            modifier = Modifier.size(18.dp),
                        )
                    } }
                }
            }
        }
    }
}

/** No camera at all yet: OrcaHandy Cam first, then any other camera. */
@Composable
private fun EmptyWall(onAddCamera: () -> Unit, modifier: Modifier) {
    Column(
        modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(OrcaIcons.GridView, contentDescription = null, tint = MaterialTheme.colorScheme.outline, modifier = Modifier.size(56.dp))
        Spacer(Modifier.height(16.dp))
        Text("No cameras yet", style = MaterialTheme.typography.titleLargeEmphasized)
        Text(
            "A spare phone with OrcaHandy Cam, or any camera.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 8.dp, bottom = 20.dp),
        )
        Button(onClick = onAddCamera) { Text("Set up OrcaHandy Cam") }
        Spacer(Modifier.height(8.dp))
        OutlinedButton(onClick = onAddCamera) { Text("Add another camera") }
    }
}

/** The wall's cameras on the whole screen: the one on show live, swipe for the next. */
@Composable
private fun WallFullscreen(pages: List<WallItem>, start: Int, onClose: () -> Unit, onOpenPrinter: ((String) -> Unit)?) {
    // Turns with the phone, rotation lock or not.
    FollowThePhone()
    PageDialog(onClose, dark = true) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            // The top row keeps below the status bar, not under the clock; the badge sits below Close, not behind it.
            val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
            val pager = rememberPagerState(initialPage = start) { pages.size }
            HorizontalPager(pager, modifier = Modifier.fillMaxSize(), key = { pages[it].id }) { page ->
                val item = pages[page]
                val source = item.source
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    if (page == pager.settledPage && source != null) {
                        PrinterCameraView(
                            source,
                            Modifier.fillMaxSize(),
                            autoStart = true,
                            zoomable = true,
                            badgePadding = PaddingValues(start = 12.dp, top = top + 72.dp),
                        ) { }
                    } else {
                        CameraPreviewImage(item.key, source, unavailable = item.unavailable, active = false)
                    }
                }
            }
            val current = pages.getOrNull(pager.currentPage)
            Named("Close", Modifier.align(Alignment.TopStart).padding(start = 12.dp, top = top + 12.dp)) {
                FilledIconButton(
                    onClick = onClose,
                    colors = IconButtonDefaults.filledIconButtonColors(containerColor = Color.Black.copy(alpha = 0.45f), contentColor = Color.White),
                ) { Icon(OrcaIcons.Close, contentDescription = "Close") }
            }
            current?.let { item ->
                Text(
                    item.title,
                    style = MaterialTheme.typography.labelLarge,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = top + 20.dp)
                        .widthIn(max = 200.dp)
                        .clip(MaterialTheme.shapes.extraLarge)
                        .background(Color.Black.copy(alpha = 0.45f))
                        .padding(horizontal = 14.dp, vertical = 6.dp),
                )
                val printerId = item.tile.entry.printerId
                if (onOpenPrinter != null && printerId != null) {
                    FilledTonalButton(
                        onClick = {
                            onClose()
                            onOpenPrinter(printerId)
                        },
                        modifier = Modifier.align(Alignment.TopEnd).padding(end = 12.dp, top = top + 12.dp),
                    ) { Text("Open printer") }
                }
            }
            if (pages.size > 1) {
                Row(
                    Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 24.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    pages.indices.forEach { index ->
                        Box(
                            Modifier
                                .size(if (index == pager.currentPage) 9.dp else 7.dp)
                                .background(Color.White.copy(alpha = if (index == pager.currentPage) 0.95f else 0.45f), CircleShape),
                        )
                    }
                }
            }
        }
    }
}
