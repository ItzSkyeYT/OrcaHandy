@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class, ExperimentalFoundationApi::class)

package dev.skye.orcahandy.app.ui

import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.draw.drawBehind
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.foundation.lazy.staggeredgrid.rememberLazyStaggeredGridState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridItemSpan
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.skye.orcahandy.app.files.FileCatalog
import dev.skye.orcahandy.app.files.FileItem
import dev.skye.orcahandy.app.files.FileKind
import dev.skye.orcahandy.app.files.FilePictures
import dev.skye.orcahandy.app.files.FileSort
import dev.skye.orcahandy.app.files.PLACE_ALL
import dev.skye.orcahandy.app.files.PLACE_PHONE
import dev.skye.orcahandy.app.files.Timelapse
import dev.skye.orcahandy.app.slicer.SlicerModel
import dev.skye.orcahandy.core.slicer.SlicerProfiles
import java.text.DateFormat
import java.util.Date
import java.util.Locale

/** One printer, as the Files tab shows it. */
data class FilesPrinter(
    val id: String,
    val name: String,
    val online: Boolean,
    /** Its storage has been read (maybe empty). */
    val listed: Boolean,
    /** Why its storage couldn't be read, if it couldn't. */
    val problem: String?,
    val canPrint: Boolean,
    /** Its storage is being read now (through Bambu Cloud that can take a while). */
    val reading: Boolean = false,
)

/** Something being sent to or read from a printer, shown as a bar at the top of the tab. */
data class FileTransfer(val id: String, val text: String, val progress: Float?, val failed: Boolean = false)

/** A print with several timelapses that nobody picked from yet: its name and its videos' addresses. */
data class FilesChoice(val id: String, val title: String, val videos: List<String>) {
    // The gallery and the app can write the same video's address differently; its number at the end is the same.
    fun has(video: Timelapse): Boolean = videos.any { it == video.uri || it.substringAfterLast('/') == video.uri.substringAfterLast('/') }
}

data class FilesActions(
    val onLoadPrinter: (id: String, force: Boolean) -> Unit,
    /** The page's "Read again": as [onLoadPrinter], and it says so when it can't. */
    val onReadAgain: (id: String) -> Unit = { onLoadPrinter(it, true) },
    val onOpenPrinter: (String) -> Unit,
    val onOpenChoice: (id: String) -> Unit,
    /** A slice on the phone (sent first) or a file on a printer: the printer's print setup. */
    val onPrint: (FileItem, printerId: String) -> Unit,
    val onSend: (List<FileItem.Slice>, printerId: String) -> Unit,
    /** Any file but a video: a model goes on the plate, a sliced one opens in the layer view. */
    val onOpenInSlicer: (FileItem) -> Unit,
    /** Whether the phone has a printer's file already. */
    val isHere: (FileItem.OnPrinter) -> Boolean,
    /** A timelapse, on the phone or on a printer (read from there first). */
    val onPlay: (FileItem) -> Unit,
    val onShare: (List<FileItem>) -> Unit,
    val onSave: (List<FileItem>) -> Unit,
    /** Already confirmed. */
    val onDelete: (List<FileItem>) -> Unit,
    val onRename: (FileItem.OnPrinter, String) -> Unit,
    /** Files on a printer, to wait in its print queue (issue #26). */
    val onQueue: (List<FileItem.OnPrinter>) -> Unit,
)

private const val HUB = "hub"
private const val SEARCH = "search"
private const val KIND = "kind:"
private const val PRINTER = "printer:"
private const val ALL_KINDS = "all"

/**
 * The Files tab: a hub of wide cards, one per
 * category (slices, timelapses, models, each printer) with their newest pictures; a card opens a picture grid
 * with pills, sort, search and long-press to pick several; a file opens its page, Open in Slicer first.
 */
@Composable
fun FilesScreen(
    items: List<FileItem>,
    printers: List<FilesPrinter>,
    choices: List<FilesChoice>,
    transfers: List<FileTransfer>,
    pictures: FilePictures,
    actions: FilesActions,
    /** Where it opens, for its pictures (src/look). */
    startPage: String = HUB,
    startFile: String? = null,
) {
    var page by rememberSaveable { mutableStateOf(startPage) }
    var detailKey by rememberSaveable { mutableStateOf(startFile) }
    var place by rememberSaveable { mutableStateOf(PLACE_ALL) }
    var kindPill by rememberSaveable { mutableStateOf(ALL_KINDS) }
    var sortName by rememberSaveable { mutableStateOf(FileSort.NEWEST.name) }
    var query by rememberSaveable { mutableStateOf("") }
    var selected by rememberSaveable { mutableStateOf(listOf<String>()) }
    var confirmDelete by remember { mutableStateOf<List<FileItem>?>(null) }
    var pickPrinter by remember { mutableStateOf<Pair<String, (String) -> Unit>?>(null) }
    var renaming by remember { mutableStateOf<FileItem.OnPrinter?>(null) }

    // The file stays open while its printer's list is being read again or doesn't answer; deleting it closes it.
    var lastDetail by remember { mutableStateOf<FileItem?>(null) }
    val detail = detailKey?.let { k -> items.firstOrNull { it.key == k } ?: lastDetail?.takeIf { it.key == k && it is FileItem.OnPrinter } }
    if (detail != null && detail != lastDetail) lastDetail = detail
    if (detailKey != null && detail == null) detailKey = null
    // Gone from the list (deleted, a printer went away): out of the selection too.
    if (selected.any { k -> items.none { it.key == k } }) selected = selected.filter { k -> items.any { it.key == k } }

    // Forward: the next page's cards come in one after the other. Back: they're where they were.
    var forward by remember { mutableStateOf(true) }
    // Back from a file, the list is where it was left; opened from the hub, it starts at the top.
    val pages = rememberSaveableStateHolder()
    fun open(next: String) {
        pages.removeState(next)
        forward = true
        page = next
        place = PLACE_ALL
        kindPill = ALL_KINDS
        selected = emptyList()
    }

    OnTabAgain {
        selected = emptyList()
        query = ""
        if (detailKey != null || page != HUB) pages.removeState(HUB)
        forward = false
        detailKey = null
        page = HUB
    }
    BackHandler(enabled = selected.isNotEmpty() || detailKey != null || page != HUB) {
        if (selected.isEmpty()) forward = false
        when {
            selected.isNotEmpty() -> selected = emptyList()
            detailKey != null -> detailKey = null
            else -> { page = HUB; query = "" }
        }
    }
    // Every printer's storage, read when the tab opens (each kept 30 s, so going back and forth is free).
    LaunchedEffect(printers.map { it.id to it.online }) {
        printers.filter { it.online }.forEach { actions.onLoadPrinter(it.id, false) }
    }

    // One that didn't answer is asked again by itself while the tab is open.
    val busy by rememberUpdatedState(transfers.isNotEmpty())
    LaunchedEffect(printers.filter { it.online && it.problem != null }.map { it.id }) {
        while (true) {
            kotlinx.coroutines.delay(20_000)
            if (busy) continue
            printers.filter { it.online && it.problem != null }.forEach { actions.onLoadPrinter(it.id, true) }
        }
    }

    /** Print or send on a printer: straight there when there's one, else the user picks. */
    fun onPrinter(title: String, candidates: List<FilesPrinter>, go: (String) -> Unit) {
        when (candidates.size) {
            0 -> Unit
            1 -> go(candidates[0].id)
            else -> pickPrinter = title to go
        }
    }
    val printActions = PrintChoice(
        print = { item ->
            when (item) {
                is FileItem.OnPrinter -> actions.onPrint(item, item.printer)
                else -> onPrinter("Print on", printers.filter { it.canPrint }) { id -> actions.onPrint(item, id) }
            }
        },
        send = { slices -> onPrinter("Send to", printers.filter { it.online }) { id -> actions.onSend(slices, id) } },
        canPrint = { item ->
            when (item) {
                is FileItem.OnPrinter -> printers.firstOrNull { it.id == item.printer }?.canPrint == true
                is FileItem.Slice -> printers.any { it.canPrint }
                else -> false
            }
        },
        canSend = printers.any { it.online },
    )

    // A file's picture is the same one on every page: it travels from the card to the list to the file's page, and back.
    SharedTransitionLayout {
    AnimatedContent(
        targetState = Triple(page, detailKey != null, Unit),
        transitionSpec = { fadeIn(tween(220, delayMillis = 40)) togetherWith fadeOut(tween(140)) },
        label = "files-page",
    ) { (shownPage, showingDetail, _) ->
        CompositionLocalProvider(LocalTravel provides Travel(this@SharedTransitionLayout, this@AnimatedContent)) {
        pages.SaveableStateProvider(if (showingDetail) "file:$shownPage" else shownPage) {
        when {
            // On its way out its file is closed already: it keeps the one it had, or there'd be no picture to go back into
            // its card.
            showingDetail && (detail ?: lastDetail) != null -> FileDetails(
                item = detail ?: lastDetail!!,
                printers = printers,
                pictures = pictures,
                transfers = transfers,
                choice = printActions,
                actions = actions,
                onBack = { forward = false; detailKey = null },
                onDelete = { confirmDelete = listOfNotNull(detail) },
                onRename = { renaming = it },
                pick = (detail as? FileItem.Video)?.let { video -> choices.firstOrNull { it.has(video.timelapse) } },
            )
            shownPage == HUB -> FilesHub(
                items = items,
                printers = printers,
                choicesWaiting = choices.size,
                transfers = transfers,
                pictures = pictures,
                onSearch = { open(SEARCH) },
                onOpen = { open(it) },
                arrival = rememberArrival(forward, LocalArrival.current.side),
            )
            else -> {
                val printer = shownPage.removePrefix(PRINTER).takeIf { shownPage.startsWith(PRINTER) }?.let { id -> printers.firstOrNull { it.id == id } }
                val kind = shownPage.removePrefix(KIND).takeIf { shownPage.startsWith(KIND) }?.let { runCatching { FileKind.valueOf(it) }.getOrNull() }
                if (shownPage.startsWith(PRINTER) && printer == null) {
                    LaunchedEffect(Unit) { page = HUB }
                    return@SaveableStateProvider
                }
                val sort = runCatching { FileSort.valueOf(sortName) }.getOrDefault(FileSort.NEWEST)
                val effectiveKind = kind ?: kindPill.takeIf { it != ALL_KINDS }?.let { runCatching { FileKind.valueOf(it) }.getOrNull() }
                val effectivePlace = printer?.id ?: place
                val shown = FileCatalog.select(items, effectiveKind, effectivePlace, query, sort)
                FilesGrid(
                    title = printer?.name ?: kind?.label ?: "Search",
                    searching = shownPage == SEARCH,
                    query = query,
                    onQuery = { query = it },
                    placePills = if (printer == null) listOf(PLACE_ALL to "All", PLACE_PHONE to "Phone") + printers.map { it.id to it.name } else emptyList(),
                    place = place,
                    onPlace = { place = it },
                    kindPills = if (kind == null) {
                        val present = FileKind.entries.filter { k -> items.any { it.kind == k && FileCatalog.inPlace(it, effectivePlace) } }
                        if (present.size > 1) listOf(ALL_KINDS to "All") + present.map { it.name to it.label } else emptyList()
                    } else emptyList(),
                    kindPill = kindPill,
                    onKind = { kindPill = it },
                    sort = sort,
                    onSort = { sortName = it.name },
                    files = shown,
                    empty = emptyText(kind, printer, query),
                    choices = if (kind == FileKind.TIMELAPSE && query.isBlank()) choices else emptyList(),
                    choiceVideos = items.filterIsInstance<FileItem.Video>(),
                    onChoice = actions.onOpenChoice,
                    printer = printer,
                    transfers = transfers,
                    pictures = pictures,
                    selected = selected,
                    onSelect = { key -> selected = if (key in selected) selected - key else selected + key },
                    onOpen = { pages.removeState("file:$page"); detailKey = it.key },
                    onBack = { forward = false; page = HUB; query = "" },
                    onRefresh = printer?.let { p -> { actions.onReadAgain(p.id) } },
                    selection = SelectionActions(
                        count = selected.size,
                        canSend = printActions.canSend && selected.any { k -> items.firstOrNull { it.key == k } is FileItem.Slice },
                        canQueue = items.any { it.key in selected && it.canQueue },
                        onClear = { selected = emptyList() },
                        onAll = { selected = shown.map { it.key } },
                        onShare = { actions.onShare(items.filter { it.key in selected }); selected = emptyList() },
                        onSave = { actions.onSave(items.filter { it.key in selected }); selected = emptyList() },
                        onSend = {
                            val slices = items.filter { it.key in selected }.filterIsInstance<FileItem.Slice>()
                            printActions.send(slices)
                            selected = emptyList()
                        },
                        onQueue = {
                            actions.onQueue(items.filter { it.key in selected && it.canQueue }.filterIsInstance<FileItem.OnPrinter>())
                            selected = emptyList()
                        },
                        onDelete = { confirmDelete = items.filter { it.key in selected } },
                    ),
                    arrival = rememberArrival(forward),
                )
            }
        }
        }
        }
    }
    }

    confirmDelete?.let { doomed ->
        val onPrinters = doomed.filterIsInstance<FileItem.OnPrinter>()
        val where = buildList {
            if (doomed.any { it.printerId == null }) add("this phone")
            onPrinters.map { it.printerName }.distinct().forEach { add(it) }
        }.joinToString(" and ")
        ConfirmDeleteDialog(
            title = if (doomed.size == 1) "Delete ${doomed[0].title}?" else "Delete ${doomed.size} files?",
            body = "From $where. " + if (onPrinters.isNotEmpty()) "Files on a printer can't be brought back." else "This can't be undone.",
            onConfirm = {
                actions.onDelete(doomed)
                selected = emptyList()
                if (doomed.any { it.key == detailKey }) detailKey = null
                confirmDelete = null
            },
            onDismiss = { confirmDelete = null },
        )
    }
    pickPrinter?.let { (title, go) ->
        val candidates = if (title == "Print on") printers.filter { it.canPrint } else printers.filter { it.online }
        ChoiceDialog(
            title = title,
            choices = candidates.map { it.id to it.name },
            selected = "",
            onSelect = { id -> pickPrinter = null; go(id) },
            onDismiss = { pickPrinter = null },
        )
    }
    renaming?.let { file -> RenameDialog(file, onRename = { name -> actions.onRename(file, name); renaming = null; if (detailKey == file.key) detailKey = null }, onDismiss = { renaming = null }) }
}

private class PrintChoice(
    val print: (FileItem) -> Unit,
    val send: (List<FileItem.Slice>) -> Unit,
    val canPrint: (FileItem) -> Boolean,
    val canSend: Boolean,
)

private class SelectionActions(
    val count: Int,
    val canSend: Boolean,
    val canQueue: Boolean,
    val onClear: () -> Unit,
    val onAll: () -> Unit,
    val onShare: () -> Unit,
    val onSave: () -> Unit,
    val onSend: () -> Unit,
    val onQueue: () -> Unit,
    val onDelete: () -> Unit,
)

/** A print on a printer's storage: it can wait in that printer's queue. */
private val FileItem.canQueue: Boolean get() = this is FileItem.OnPrinter && kind == FileKind.SLICE

private fun emptyText(kind: FileKind?, printer: FilesPrinter?, query: String): String = when {
    query.isNotBlank() -> "Nothing called \"${query.trim()}\"."
    printer != null && !printer.online -> "${printer.name} is offline."
    printer != null && printer.problem != null -> "${printer.name}'s storage can't be read: ${printer.problem}"
    printer != null && !printer.listed -> "Reading ${printer.name}'s storage…"
    printer != null -> "No files on ${printer.name}."
    kind == FileKind.SLICE -> "No slices yet."
    kind == FileKind.TIMELAPSE -> "No timelapses yet."
    kind == FileKind.MODEL -> "No models yet."
    else -> "Nothing here."
}

// --- The hub -------------------------------------------------------------------------------

@Composable
private fun FilesHub(
    items: List<FileItem>,
    printers: List<FilesPrinter>,
    choicesWaiting: Int,
    transfers: List<FileTransfer>,
    pictures: FilePictures,
    onSearch: () -> Unit,
    onOpen: (String) -> Unit,
    arrival: Arrival,
) {
    val window = rememberWindowShape()
    val side = window.hasTwoColumns
    Scaffold(
        contentWindowInsets = SafeContentInsets,
        topBar = {
            TopAppBar(
                title = { Text("Files", style = MaterialTheme.typography.titleLargeEmphasized) },
                // On its side the search goes up here: a row of its own would take the height of half a card.
                actions = { if (side) SearchBarButton(onSearch, Modifier.width(340.dp).padding(end = 16.dp), low = true) },
                windowInsets = SafeBarInsets, expandedHeight = barHeight(),
            )
        },
        snackbarHost = { LocalAppSnackbarHost.current?.let { QuietSnackbarHost(it) } },
    ) { padding ->
        val scroll = rememberLazyStaggeredGridState()
        OnTabAgain { scroll.animateScrollToItem(0) }
        LazyVerticalStaggeredGrid(
            state = scroll,
            columns = StaggeredGridCells.Fixed(if (side) 2 else 1),
            modifier = Modifier.padding(padding.withoutBottom()).fillMaxSize(),
            contentPadding = padding.insideEdges(centeredSidePadding(window.width, maxContentWidth = if (side) 1000.dp else 720.dp), top = 4.dp, bottom = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalItemSpacing = 10.dp,
        ) {
            if (!side) item(key = "search") { SearchBarButton(onSearch, Modifier.arrives(arrival, 0)) }
            if (transfers.isNotEmpty()) item(key = "transfers", span = StaggeredGridItemSpan.FullLine) { Transfers(transfers) }
            val phone = items.filter { it.printerId == null }
            fun newest(kind: FileKind) = FileCatalog.sorted(phone.filter { it.kind == kind }, FileSort.NEWEST)
            item(key = "slices") {
                val slices = newest(FileKind.SLICE)
                val onPrinters = items.count { it.printerId != null && it.kind == FileKind.SLICE }
                CategoryCard(
                    icon = OrcaIcons.Layers, title = "Slices", count = slices.size,
                    summary = when {
                        slices.isEmpty() && onPrinters == 0 -> "None yet"
                        slices.isEmpty() -> "$onPrinters on your printers"
                        else -> "Newest: ${slices[0].title}, ${relativeDay(slices[0].date)}" + if (onPrinters > 0) " · $onPrinters on your printers" else ""
                    },
                    files = slices, pictures = pictures,
                    onClick = { onOpen(KIND + FileKind.SLICE.name) },
                    modifier = Modifier.arrives(arrival, 1),
                )
            }
            item(key = "timelapses") {
                val videos = newest(FileKind.TIMELAPSE)
                CategoryCard(
                    icon = OrcaIcons.Videocam, title = "Timelapses", count = videos.size,
                    summary = if (videos.isEmpty()) "None yet" else "Newest: ${videos[0].title}",
                    files = videos, pictures = pictures,
                    // Only says so: the picking is at the top of the page the whole card opens (people
                    // went in and found nothing, the little tag was the button).
                    badge = if (choicesWaiting > 0) "$choicesWaiting to pick" else null,
                    onClick = { onOpen(KIND + FileKind.TIMELAPSE.name) },
                    modifier = Modifier.arrives(arrival, 2),
                )
            }
            item(key = "models") {
                val models = newest(FileKind.MODEL)
                CategoryCard(
                    icon = OrcaIcons.Cube, title = "Models", count = models.size,
                    summary = if (models.isEmpty()) "None yet" else "Newest: ${models[0].title}",
                    files = models, pictures = pictures,
                    onClick = { onOpen(KIND + FileKind.MODEL.name) },
                    modifier = Modifier.arrives(arrival, 3),
                )
            }
            printers.forEachIndexed { i, printer ->
                item(key = "printer-${printer.id}") {
                    val files = items.filter { it.printerId == printer.id }
                    CategoryCard(
                        icon = OrcaIcons.Printer, title = printer.name,
                        count = if (printer.listed) files.size else null,
                        countWord = "files",
                        status = if (printer.online) "online" to true else "offline" to false,
                        summary = when {
                            !printer.online && files.isEmpty() -> null
                            printer.problem != null -> "Its storage can't be read: ${printer.problem}"
                            !printer.listed -> "Reading its storage…"
                            files.isEmpty() -> "Nothing on its storage."
                            else -> null
                        },
                        files = files, pictures = pictures,
                        compact = !printer.online && files.isEmpty(),
                        onClick = { onOpen(PRINTER + printer.id) },
                        modifier = Modifier.arrives(arrival, 4 + i),
                    )
                }
            }
        }
    }
}

@Composable
private fun SearchBarButton(onClick: () -> Unit, modifier: Modifier = Modifier, low: Boolean = false) {
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = modifier.fillMaxWidth().heightIn(min = if (low) 40.dp else 48.dp),
    ) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = if (low) 8.dp else 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(OrcaIcons.Search, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(12.dp))
            Text("Search your files", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge)
        }
    }
}

@Composable
private fun CategoryCard(
    icon: ImageVector,
    title: String,
    count: Int?,
    summary: String?,
    files: List<FileItem>,
    pictures: FilePictures,
    onClick: () -> Unit,
    countWord: String? = null,
    status: Pair<String, Boolean>? = null,
    badge: String? = null,
    compact: Boolean = false,
    modifier: Modifier = Modifier,
) {
    Surface(
        onClick = onClick,
        shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = modifier.fillMaxWidth(),
    ) {
        val low = rememberWindowShape().isPhoneOnItsSide
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(10.dp))
                Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                    Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    if (count != null) {
                        Spacer(Modifier.width(8.dp))
                        Text(if (countWord != null) "$count $countWord" else "$count", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                    }
                    if (badge != null) {
                        Spacer(Modifier.width(8.dp))
                        Surface(shape = CircleShape, color = MaterialTheme.colorScheme.tertiaryContainer) {
                            Text(badge, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onTertiaryContainer, modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp))
                        }
                    }
                }
                Spacer(Modifier.width(8.dp))
                if (status != null) {
                    Text(status.first, style = MaterialTheme.typography.labelMedium, color = if (status.second) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline)
                    Spacer(Modifier.width(6.dp))
                }
                Icon(OrcaIcons.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.outline)
            }
            if (!compact && files.isNotEmpty()) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val shown = files.take(4)
                    shown.forEachIndexed { i, file ->
                        Box(Modifier.weight(1f).aspectRatio(if (low) 1.35f else 1f)) {
                            FileThumb(file, pictures, Modifier.travels(file.key).fillMaxSize())
                            val more = files.size - shown.size
                            if (i == shown.lastIndex && more > 0) {
                                Box(
                                    Modifier.fillMaxSize().clip(RoundedCornerShape(12.dp)).background(Color.Black.copy(alpha = 0.55f)),
                                    contentAlignment = Alignment.Center,
                                ) { Text("+$more", style = MaterialTheme.typography.titleMedium, color = Color.White) }
                            }
                        }
                    }
                    repeat(4 - shown.size) { Spacer(Modifier.weight(1f)) }
                }
            }
            if (summary != null) Text(summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun Transfers(transfers: List<FileTransfer>) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        transfers.forEach { t ->
            Surface(shape = MaterialTheme.shapes.large, color = if (t.failed) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer) {
                Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(t.text, style = MaterialTheme.typography.bodyMedium)
                    val progress = t.progress
                    if (!t.failed) {
                        if (progress != null) LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                        else LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                }
            }
        }
    }
}

// --- Pictures ------------------------------------------------------------------------------

/** The pages of Files being swapped, for what's on both. */
private class Travel(val pages: SharedTransitionScope, val page: AnimatedVisibilityScope)
private val LocalTravel = compositionLocalOf<Travel?> { null }

/** The same picture on two pages: going from one to the other it moves from its place here to its place there. */
@Composable
private fun Modifier.travels(key: String): Modifier {
    val travel = LocalTravel.current ?: return this
    return with(travel.pages) {
        this@travels.sharedElement(
            rememberSharedContentState(key), travel.page, boundsTransform = { _, _ -> Springs.soft() },
            clipInOverlayDuringTransition = OverlayClip(RoundedCornerShape(12.dp)),
        )
    }
}

/** A file's picture, or its kind's icon while there's none (yet). */
@Composable
private fun FileThumb(item: FileItem, pictures: FilePictures, modifier: Modifier = Modifier, sizeDp: Int = 160, spot: PictureFlight.Spot? = null) {
    val sizePx = with(LocalDensity.current) { sizeDp.dp.roundToPx() }.coerceIn(96, 640)
    // Its own state for each file: a card that gets another file must not keep the last one's picture.
    val picture by androidx.compose.runtime.key(item.key, sizePx) {
        produceState(pictures.cached(item, sizePx), item.key, sizePx) {
            while (value == null) {
                value = pictures.picture(item, sizePx)
                if (value != null || pictures.hopeless(item)) break
                kotlinx.coroutines.delay(FilePictures.RETRY_MS + 1_000)
            }
        }
    }
    Box(
        modifier.clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest),
        contentAlignment = Alignment.Center,
    ) {
        // While the right size is read, the one the card had.
        val bitmap = picture ?: if (sizeDp > 160) remember(item.key) { pictures.cachedAny(item) } else null
        val video = item.kind == FileKind.TIMELAPSE
        if (spot != null) SideEffect { spot.bitmap = bitmap?.takeIf { !video } }
        if (bitmap != null) {
            Image(
                bitmap.asImageBitmap(), contentDescription = null,
                contentScale = if (video) ContentScale.Crop else ContentScale.Fit,
                modifier = Modifier.fillMaxSize().then(if (video) Modifier else Modifier.padding(6.dp))
                    .then(if (spot == null) Modifier else Modifier.onGloballyPositioned { spot.box = Rect(it.positionInWindow(), it.size.toSize()) }),
            )
        } else {
            Icon(kindIcon(item.kind), contentDescription = null, tint = MaterialTheme.colorScheme.outline, modifier = Modifier.size(28.dp))
        }
        if (video) {
            Box(Modifier.size(30.dp).clip(CircleShape).background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.5f)), contentAlignment = Alignment.Center) {
                Icon(OrcaIcons.Play, contentDescription = null, tint = MaterialTheme.colorScheme.surface, modifier = Modifier.size(18.dp))
            }
        }
    }
}

private fun kindIcon(kind: FileKind): ImageVector = when (kind) {
    FileKind.SLICE -> OrcaIcons.Layers
    FileKind.TIMELAPSE -> OrcaIcons.Videocam
    FileKind.MODEL -> OrcaIcons.Cube
    FileKind.OTHER -> OrcaIcons.File
}

// --- A category's grid -----------------------------------------------------------------------

@Composable
private fun FilesGrid(
    title: String,
    searching: Boolean,
    query: String,
    onQuery: (String) -> Unit,
    placePills: List<Pair<String, String>>,
    place: String,
    onPlace: (String) -> Unit,
    kindPills: List<Pair<String, String>>,
    kindPill: String,
    onKind: (String) -> Unit,
    sort: FileSort,
    onSort: (FileSort) -> Unit,
    files: List<FileItem>,
    empty: String,
    choices: List<FilesChoice>,
    choiceVideos: List<FileItem.Video>,
    onChoice: (id: String) -> Unit,
    printer: FilesPrinter?,
    transfers: List<FileTransfer>,
    pictures: FilePictures,
    selected: List<String>,
    onSelect: (String) -> Unit,
    onOpen: (FileItem) -> Unit,
    onBack: () -> Unit,
    onRefresh: (() -> Unit)?,
    selection: SelectionActions,
    arrival: Arrival,
) {
    val window = rememberWindowShape()
    var searchOpen by rememberSaveable { mutableStateOf(searching || query.isNotEmpty()) }
    var sortMenu by remember { mutableStateOf(false) }
    Scaffold(
        contentWindowInsets = SafeContentInsets,
        topBar = {
            if (selection.count > 0) {
                TopAppBar(
                    navigationIcon = { Named("Stop picking") { IconButton(onClick = selection.onClear) { Icon(OrcaIcons.Close, contentDescription = "Stop picking") } } },
                    title = { Text("${selection.count} picked") },
                    actions = {
                        Named("Pick all") { IconButton(onClick = selection.onAll) { Icon(OrcaIcons.SelectAll, contentDescription = "Pick all") } }
                        Named("Share") { IconButton(onClick = selection.onShare) { Icon(OrcaIcons.Share, contentDescription = "Share") } }
                        Named("Save to the phone") { IconButton(onClick = selection.onSave) { Icon(OrcaIcons.Download, contentDescription = "Save to the phone") } }
                        if (selection.canQueue) Named("Add to the print queue") { IconButton(onClick = selection.onQueue) { Icon(OrcaIcons.Add, contentDescription = "Add to the print queue") } }
                        if (selection.canSend) Named("Send to a printer") { IconButton(onClick = selection.onSend) { Icon(OrcaIcons.CloudUpload, contentDescription = "Send to a printer") } }
                        Named("Delete") { IconButton(onClick = selection.onDelete) { Icon(OrcaIcons.Delete, contentDescription = "Delete") } }
                    },
                    windowInsets = SafeBarInsets, expandedHeight = barHeight(),
                )
            } else {
                TopAppBar(
                    navigationIcon = { Named("Back") { IconButton(onClick = onBack) { Icon(OrcaIcons.ArrowBack, contentDescription = "Back") } } },
                    title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    actions = {
                        if (!searching) Named("Search") { IconButton(onClick = { searchOpen = !searchOpen; if (!searchOpen) onQuery("") }) {
                            Icon(OrcaIcons.Search, contentDescription = "Search")
                        } }
                        if (onRefresh != null) {
                            if (printer?.reading == true) Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) { LoadingIndicator(Modifier.size(28.dp)) }
                            else Named("Read again") { IconButton(onClick = onRefresh) { Icon(OrcaIcons.Refresh, contentDescription = "Read again") } }
                        }
                        Box {
                            Named("Sort") { IconButton(onClick = { sortMenu = true }) { Icon(OrcaIcons.ListBulleted, contentDescription = "Sort") } }
                            AppMenu(expanded = sortMenu, onDismissRequest = { sortMenu = false }) {
                                FileSort.entries.forEach { s ->
                                    DropdownMenuItem(
                                        text = { Text(s.label) },
                                        leadingIcon = { RadioButton(selected = s == sort, onClick = null) },
                                        onClick = { onSort(s); sortMenu = false },
                                    )
                                }
                            }
                        }
                    },
                    windowInsets = SafeBarInsets, expandedHeight = barHeight(),
                )
            }
        },
        snackbarHost = { LocalAppSnackbarHost.current?.let { QuietSnackbarHost(it) } },
    ) { padding ->
        val side = centeredSidePadding(window.width, maxContentWidth = 960.dp)
        LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = 150.dp),
            modifier = Modifier.padding(padding.withoutBottom()).fillMaxSize(),
            contentPadding = padding.insideEdges(side, top = 4.dp, bottom = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (searching || searchOpen) item(key = "search", span = { GridItemSpan(maxLineSpan) }) {
                SearchField(query, onQuery, autoFocus = query.isEmpty())
            }
            if (transfers.isNotEmpty()) item(key = "transfers", span = { GridItemSpan(maxLineSpan) }) { Transfers(transfers) }
            // The newest print's card in full, earlier ones as a line each, so the videos below stay in reach.
            items(choices, key = { "choice:${it.id}" }, span = { GridItemSpan(maxLineSpan) }) { choice ->
                if (choice.id == choices.first().id) PickCard(choice, choiceVideos.filter { choice.has(it.timelapse) }, pictures) { onChoice(choice.id) }
                else PickLine(choice) { onChoice(choice.id) }
            }
            // One line for both where they fit beside each other.
            if (window.hasTwoColumns && placePills.size > 2 && kindPills.isNotEmpty()) {
                item(key = "pills", span = { GridItemSpan(maxLineSpan) }) {
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                        Pills(placePills, place, onPlace, scrolls = false)
                        Pills(kindPills, kindPill, onKind, scrolls = false)
                    }
                }
            } else {
                if (placePills.size > 2) item(key = "places", span = { GridItemSpan(maxLineSpan) }) { Pills(placePills, place, onPlace) }
                if (kindPills.isNotEmpty()) item(key = "kinds", span = { GridItemSpan(maxLineSpan) }) { Pills(kindPills, kindPill, onKind) }
            }
            if (files.isEmpty()) {
                item(key = "empty", span = { GridItemSpan(maxLineSpan) }) {
                    Text(empty, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 24.dp, horizontal = 8.dp))
                }
            }
            itemsIndexed(files, key = { _, it -> it.key }) { i, file ->
                FileCard(
                    // Sorted, filtered or deleted from, the others slide to their new places.
                    modifier = Modifier.animateItem(placementSpec = Springs.soft()).arrives(arrival, i),
                    item = file,
                    showPlace = printer == null && place == PLACE_ALL,
                    pictures = pictures,
                    selected = file.key in selected,
                    onClick = { if (selected.isNotEmpty()) onSelect(file.key) else onOpen(file) },
                    onLongClick = { onSelect(file.key) },
                )
            }
        }
    }
}

/** A print with a timelapse from each camera: says so where the videos are, with a button that looks like one. */
@Composable
private fun PickCard(choice: FilesChoice, videos: List<FileItem.Video>, pictures: FilePictures, onPick: () -> Unit) {
    Surface(onClick = onPick, shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth()) {
        val words: @Composable () -> Unit = {
            Text("Pick the timelapse to keep", style = MaterialTheme.typography.titleMedium)
            Text(
                "${choice.title}: ${choice.videos.size}, one per camera.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.8f),
            )
        }
        val button: @Composable () -> Unit = {
            Button(onClick = onPick, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Watch and pick") }
        }
        val pictured: @Composable (Modifier) -> Unit = { modifier ->
            if (videos.isNotEmpty()) {
                Row(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    videos.take(3).forEach { FileThumb(it, pictures, Modifier.weight(1f).aspectRatio(16f / 9f)) }
                }
            }
        }
        if (rememberWindowShape().hasTwoColumns) {
            Row(Modifier.padding(14.dp), horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                pictured(Modifier.weight(1.2f))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) { words(); button() }
            }
        } else {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) { words(); pictured(Modifier); button() }
        }
    }
}

/** An earlier print that still has timelapses to pick from. */
@Composable
private fun PickLine(choice: FilesChoice, onPick: () -> Unit) {
    Surface(onClick = onPick, shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(choice.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${choice.videos.size} timelapses", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.8f))
            }
            Spacer(Modifier.width(8.dp))
            Button(onClick = onPick) { Text("Pick") }
        }
    }
}

@Composable
private fun SearchField(query: String, onQuery: (String) -> Unit, autoFocus: Boolean) {
    val focus = remember { FocusRequester() }
    OutlinedTextField(
        value = query,
        onValueChange = onQuery,
        singleLine = true,
        placeholder = { Text("Search your files") },
        leadingIcon = { Icon(OrcaIcons.Search, contentDescription = null) },
        trailingIcon = { if (query.isNotEmpty()) Named("Clear") { IconButton(onClick = { onQuery("") }) { Icon(OrcaIcons.Close, contentDescription = "Clear") } } },
        shape = CircleShape,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        modifier = Modifier.fillMaxWidth().focusRequester(focus),
    )
    if (autoFocus) LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
}

@Composable
private fun Pills(pills: List<Pair<String, String>>, chosen: String, onChoose: (String) -> Unit, scrolls: Boolean = true) {
    ChoicePills(pills.map { it.second }, pills.indexOfFirst { it.first == chosen }, { onChoose(pills[it].first) }, scrolls = scrolls)
}

@Composable
private fun FileCard(item: FileItem, showPlace: Boolean, pictures: FilePictures, selected: Boolean, onClick: () -> Unit, onLongClick: () -> Unit, modifier: Modifier = Modifier) {
    val picked by animateFloatAsState(if (selected) 1f else 0f, Springs.soft(), label = "picked")
    val ring = MaterialTheme.colorScheme.primary
    Column(
        modifier
            .clip(RoundedCornerShape(14.dp))
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(2.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(1f)) {
            // Picked: the picture steps back inside a ring, and the tick springs in.
            Box(Modifier.fillMaxSize().drawBehind {
                if (picked > 0.01f) drawRoundRect(ring, cornerRadius = CornerRadius(16.dp.toPx()), style = Stroke(3.dp.toPx()), alpha = picked.coerceIn(0f, 1f))
            })
            FileThumb(item, pictures, Modifier.graphicsLayer { val s = 1f - 0.1f * picked; scaleX = s; scaleY = s }.travels(item.key).fillMaxSize())
            if (picked > 0.01f) {
                Icon(
                    OrcaIcons.CheckCircle, contentDescription = if (selected) "Picked" else null, tint = ring,
                    modifier = Modifier.align(Alignment.TopEnd).padding(6.dp).graphicsLayer { scaleX = picked; scaleY = picked; alpha = picked.coerceIn(0f, 1f) }
                        .background(MaterialTheme.colorScheme.surface, CircleShape),
                )
            }
            if (item is FileItem.OnPrinter && showPlace) {
                Icon(
                    OrcaIcons.Printer, contentDescription = "On ${item.printerName}", tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.align(Alignment.TopStart).padding(6.dp).size(18.dp),
                )
            }
        }
        Text(item.title, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(cardFacts(item, showPlace), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

private fun cardFacts(item: FileItem, showPlace: Boolean): String = when (item) {
    is FileItem.Slice -> "${formatDuration(item.record.printSeconds)} · ${"%.0f".format(item.record.weightGrams)} g"
    is FileItem.Model -> formatSize(item.model.sizeBytes, Locale.getDefault())
    is FileItem.Video -> listOfNotNull(item.timelapse.durationMs?.let(::lengthWords), relativeDay(item.timelapse.createdAt)).joinToString(" · ")
    is FileItem.OnPrinter -> listOfNotNull(
        if (showPlace) "on ${item.printerName}" else null,
        item.facts?.let { f -> listOfNotNull(f.seconds?.let(::formatDuration), "%.0f g".format(f.grams)).joinToString(" · ") } ?: item.file.sizeBytes?.let { formatSize(it, Locale.getDefault()) },
    ).joinToString(" · ")
}

/** A video's length: "21s", "1m 05s". */
internal fun lengthWords(ms: Long): String {
    val seconds = (ms + 500) / 1000
    return if (seconds < 60) "${seconds}s" else "${seconds / 60}m ${(seconds % 60).toString().padStart(2, '0')}s"
}

/** "today", "yesterday" or the date. */
private fun relativeDay(ms: Long?): String {
    if (ms == null) return ""
    val day = 24 * 3600 * 1000L
    val now = System.currentTimeMillis()
    val startOfToday = now - (now + java.util.TimeZone.getDefault().getOffset(now)) % day
    return when {
        ms >= startOfToday -> "today"
        ms >= startOfToday - day -> "yesterday"
        else -> DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(ms))
    }
}

// --- A file's page ---------------------------------------------------------------------------

@Composable
private fun FileDetails(
    item: FileItem,
    printers: List<FilesPrinter>,
    pictures: FilePictures,
    transfers: List<FileTransfer>,
    choice: PrintChoice,
    actions: FilesActions,
    onBack: () -> Unit,
    onDelete: () -> Unit,
    onRename: (FileItem.OnPrinter) -> Unit,
    /** The print this timelapse is one of several of, when nobody picked yet. */
    pick: FilesChoice? = null,
) {
    val window = rememberWindowShape()
    Scaffold(
        contentWindowInsets = SafeContentInsets,
        topBar = {
            TopAppBar(
                navigationIcon = { Named("Back") { IconButton(onClick = onBack) { Icon(OrcaIcons.ArrowBack, contentDescription = "Back") } } },
                title = { Text(item.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                windowInsets = SafeBarInsets, expandedHeight = barHeight(),
            )
        },
        snackbarHost = { LocalAppSnackbarHost.current?.let { QuietSnackbarHost(it) } },
    ) { padding ->
        val video = item.kind == FileKind.TIMELAPSE
        // Opened in the slicer, the picture is where the model sets off from.
        val spot = remember(item.key) { PictureFlight.Spot() }
        DisposableEffect(spot) {
            PictureFlight.spot = spot
            onDispose { if (PictureFlight.spot === spot) PictureFlight.spot = null }
        }
        val picture: @Composable (Modifier) -> Unit = { modifier ->
            Box(modifier.then(if (video) Modifier.popsFrom(12f).clickable { actions.onPlay(item) } else Modifier)) { FileThumb(item, pictures, Modifier.travels(item.key).fillMaxSize(), sizeDp = 320, spot = spot) }
        }
        val words: @Composable (Boolean) -> Unit = { titled ->
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (titled) Text(item.title, style = MaterialTheme.typography.titleLarge)
                facts(item).forEach { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        }
        val buttons: @Composable () -> Unit = { DetailActions(item, printers, choice, actions, onDelete, onRename, pick) }
        if (window.hasTwoColumns) {
            // On its side: the picture stays put, what it is and what can be done with it scroll beside it.
            Row(Modifier.padding(padding.withoutBottom()).fillMaxSize().padding(horizontal = centeredSidePadding(window.width, maxContentWidth = 1100.dp)), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                Box(Modifier.weight(1f).fillMaxHeight().padding(padding.insideEdges(side = 0.dp, top = 4.dp, bottom = 12.dp)), contentAlignment = Alignment.TopCenter) {
                    picture(if (video) Modifier.aspectRatio(16f / 9f) else Modifier.fillMaxSize())
                }
                LazyColumn(
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                    contentPadding = padding.insideEdges(side = 0.dp, top = 4.dp, bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (transfers.isNotEmpty()) item(key = "transfers") { Transfers(transfers) }
                    item(key = "facts") { words(false) }
                    item(key = "actions") { buttons() }
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.padding(padding.withoutBottom()).fillMaxSize(),
                contentPadding = padding.insideEdges(centeredSidePadding(window.width, maxContentWidth = 640.dp), top = 4.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item(key = "picture") { picture(Modifier.fillMaxWidth().aspectRatio(if (video) 16f / 9f else 4f / 3f)) }
                if (transfers.isNotEmpty()) item(key = "transfers") { Transfers(transfers) }
                item(key = "facts") { words(true) }
                item(key = "actions") { buttons() }
            }
        }
    }
}

private fun facts(item: FileItem): List<String> = when (item) {
    is FileItem.Slice -> with(item.record) {
        listOfNotNull(
            // A file sliced elsewhere and shared to OrcaHandy says less about itself.
            listOfNotNull(
                printSeconds.takeIf { it > 0 }?.let(::formatDuration), weightGrams.takeIf { it > 0 }?.let { "%.1f g".format(it) },
                filamentMm.takeIf { it > 0 }?.let { "%.2f m".format(it / 1000) },
            ).joinToString(" · ").ifEmpty { null },
            process.takeIf { it.isNotEmpty() }?.let { "${SlicerProfiles.shortName(it)} · $bedType" },
            filament.takeIf { it.isNotBlank() }?.let { f -> if (f.contains(", ")) f else SlicerProfiles.shortName(f) },
            if (process.isEmpty()) "Opened ${relativeDay(createdAt)}" else "Sliced ${relativeDay(createdAt)}, $layers layers",
            savedAs?.let { "Saved as $it" },
            dev.skye.orcahandy.app.slicer.Slicer.makerWorldOf(file3mf)?.line,
        )
    }
    is FileItem.Model -> listOfNotNull(
        formatSize(item.model.sizeBytes, Locale.getDefault()), "Opened ${relativeDay(item.model.openedAt)}",
        dev.skye.orcahandy.app.slicer.Slicer.makerWorldOf(item.model.path)?.line,
    )
    is FileItem.Video -> listOfNotNull(
        item.timelapse.durationMs?.let(::lengthWords),
        item.timelapse.sizeBytes?.let { formatSize(it, Locale.getDefault()) },
        "Made ${relativeDay(item.timelapse.createdAt)}",
    )
    is FileItem.OnPrinter -> listOfNotNull(
        item.facts?.let { f -> listOfNotNull(f.seconds?.let(::formatDuration), "%.1f g".format(f.grams), f.filaments.singleOrNull()?.type).joinToString(" · ") },
        item.facts?.perFilament(),
        "On ${item.printerName}" + (item.file.sizeBytes?.let { ", " + formatSize(it, Locale.getDefault()) } ?: ""),
        item.file.name,
    )
}

/**
 * Second to opening it, and never a print by itself: it opens the print setup,
 * where the plate, the spools and the start are. The dots say there's more to come.
 */
@Composable
private fun PrintSetupButton(choice: PrintChoice, item: FileItem, modifier: Modifier) {
    OutlinedButton(onClick = { choice.print(item) }, enabled = choice.canPrint(item), modifier = modifier) { Text("Set up a print…") }
}

/** Back to the MakerWorld page a model or slice was taken from; null when it wasn't. */
@Composable
private fun seeOnMakerWorld(path: String): ActionButton? {
    val id = remember(path) { dev.skye.orcahandy.app.slicer.Slicer.makerWorldIdOf(path) } ?: return null
    return ActionButton(OrcaIcons.MakerWorld, "MakerWorld") {
        OpenRequests.makerWorldLink.value = "https://makerworld.com/en/models/$id"
        OpenRequests.page.value = OpenRequests.MAKERWORLD
    }
}

@Composable
private fun DetailActions(
    item: FileItem,
    printers: List<FilesPrinter>,
    choice: PrintChoice,
    actions: FilesActions,
    onDelete: () -> Unit,
    onRename: (FileItem.OnPrinter) -> Unit,
    pick: FilesChoice?,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val wide = Modifier.fillMaxWidth()
        when (item) {
            is FileItem.Slice -> {
                Button(onClick = { actions.onOpenInSlicer(item) }, modifier = wide) { Text("Open in Slicer") }
                PrintSetupButton(choice, item, wide)
                if (!choice.canPrint(item)) Note(printNote(printers))
                ActionRow(
                    listOfNotNull(
                        if (choice.canSend) ActionButton(OrcaIcons.CloudUpload, sendLabel(printers)) { choice.send(listOf(item)) } else null,
                        ActionButton(OrcaIcons.Share, "Share") { actions.onShare(listOf(item)) },
                        ActionButton(OrcaIcons.Download, "Save to phone") { actions.onSave(listOf(item)) },
                        seeOnMakerWorld(item.record.file3mf),
                    ),
                )
            }
            is FileItem.Model -> {
                Button(onClick = { actions.onOpenInSlicer(item) }, modifier = wide) { Text("Open in Slicer") }
                ActionRow(
                    listOfNotNull(
                        ActionButton(OrcaIcons.Share, "Share") { actions.onShare(listOf(item)) },
                        ActionButton(OrcaIcons.Download, "Save to phone") { actions.onSave(listOf(item)) },
                        seeOnMakerWorld(item.model.path),
                    ),
                )
            }
            is FileItem.Video -> {
                Button(onClick = { actions.onPlay(item) }, modifier = wide) { Text("Play") }
                if (pick != null) OutlinedButton(onClick = { actions.onOpenChoice(pick.id) }, modifier = wide) { Text("Pick from ${pick.videos.size} timelapses") }
                ActionRow(listOf(ActionButton(OrcaIcons.Share, "Share") { actions.onShare(listOf(item)) }))
            }
            is FileItem.OnPrinter -> {
                val printer = printers.firstOrNull { it.id == item.printer }
                val off = printer?.online == false
                // What was opened before is on the phone: the printer needn't be on for it.
                val here by produceState(false, item.key, off) { value = withContext(Dispatchers.IO) { actions.isHere(item) } }
                if (item.kind == FileKind.TIMELAPSE) Button(onClick = { actions.onPlay(item) }, enabled = !off || here, modifier = wide) { Text("Play") }
                if (item.kind == FileKind.SLICE) {
                    Button(onClick = { actions.onOpenInSlicer(item) }, enabled = !off || here, modifier = wide) { Text("Open in Slicer") }
                    PrintSetupButton(choice, item, wide)
                    if (!choice.canPrint(item)) Note(if (off && here) "${item.printerName} is offline. The phone's copy still opens." else if (off) "${item.printerName} is offline." else "${item.printerName} can't start a print right now.")
                    OutlinedButton(onClick = { actions.onQueue(listOf(item)) }, modifier = wide) { Text("Add to the print queue") }
                }
                ActionRow(
                    listOf(
                        ActionButton(OrcaIcons.Download, "Save to phone") { actions.onSave(listOf(item)) },
                        ActionButton(OrcaIcons.Share, "Share") { actions.onShare(listOf(item)) },
                        ActionButton(OrcaIcons.Edit, "Rename") { onRename(item) },
                    ),
                )
                TextButton(onClick = { actions.onOpenPrinter(item.printer) }) { Text("Open ${item.printerName}") }
            }
        }
        OutlinedButton(
            onClick = onDelete,
            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
            modifier = wide,
        ) { Text(if (item is FileItem.OnPrinter) "Delete from ${item.printerName}" else "Delete") }
    }
}

private class ActionButton(val icon: ImageVector, val label: String, val onClick: () -> Unit)

@Composable
private fun ActionRow(buttons: List<ActionButton>) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        buttons.forEach { b ->
            OutlinedButton(onClick = b.onClick, modifier = Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 6.dp, vertical = 10.dp)) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(b.icon, contentDescription = null, modifier = Modifier.size(20.dp))
                    Text(b.label, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
private fun Note(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

private fun sendLabel(printers: List<FilesPrinter>): String =
    printers.filter { it.online }.singleOrNull()?.let { "Send to ${it.name}" } ?: "Send"

private fun printNote(printers: List<FilesPrinter>): String = when {
    printers.isEmpty() -> "Add a printer to print from here."
    printers.none { it.online } -> "Your printers are offline."
    else -> "No printer can start a print now."
}

@Composable
private fun RenameDialog(file: FileItem.OnPrinter, onRename: (String) -> Unit, onDismiss: () -> Unit) {
    val ending = file.file.name.removePrefix(file.title)
    var name by rememberSaveable { mutableStateOf(file.title) }
    val clean = name.trim()
    val ok = clean.isNotEmpty() && clean != file.title && clean.none { it in "/\\:*?\"<>|" }
    AppDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(OrcaIcons.Edit, contentDescription = null) },
        title = { Text("Rename on ${file.printerName}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true, suffix = { Text(ending) }, modifier = Modifier.fillMaxWidth())
                Text(
                    "A big file takes a while.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = { TextButton(onClick = { onRename(clean + ending) }, enabled = ok) { Text("Rename") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
