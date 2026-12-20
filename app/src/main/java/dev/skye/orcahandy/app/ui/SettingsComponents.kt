@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package dev.skye.orcahandy.app.ui

import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import androidx.compose.runtime.snapshotFlow
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.relocation.BringIntoViewRequester
import kotlin.math.roundToInt
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.layout
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.clip
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.fadeOut
import androidx.compose.animation.fadeIn
import androidx.compose.animation.expandVertically
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.layout.Layout
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

/**
 * Building blocks shared by the settings screens: a page with a back arrow,
 * section headers, and grouped rows in the style of Android's own settings.
 */
/** The app's one snackbar host, so every settings page shows the app's notes (provided by OrcaHandyApp). */
val LocalAppSnackbarHost = androidx.compose.runtime.staticCompositionLocalOf<SnackbarHostState?> { null }

@Composable
fun SettingsPage(
    title: String,
    /** Null on a bottom tab's own page: no back arrow. */
    onBack: (() -> Unit)?,
    snackbarHostState: SnackbarHostState? = LocalAppSnackbarHost.current,
    maxWidth: androidx.compose.ui.unit.Dp = 640.dp,
    /** Where there's width the page's groups go in two columns; false for a page that lays itself out. */
    columns: Boolean = true,
    actions: @Composable RowScope.() -> Unit = {},
    content: LazyListScope.() -> Unit,
) {
    val window = rememberWindowShape()
    Scaffold(
        contentWindowInsets = SafeContentInsets,
        topBar = {
            TopAppBar(
                title = { Text(title, maxLines = 1, style = MaterialTheme.typography.titleLargeEmphasized) },
                navigationIcon = { onBack?.let { Named("Back") { IconButton(onClick = it) { Icon(OrcaIcons.ArrowBack, contentDescription = "Back") } } } },
                actions = actions,
                windowInsets = SafeBarInsets, expandedHeight = barHeight(),
            )
        },
        snackbarHost = { if (snackbarHostState != null) QuietSnackbarHost(snackbarHostState) },
    ) { padding ->
        // The same container either way: a page laid out anew when the phone turns would forget what's open in it (a
        // camera being added, with its address typed in).
        val parts = SettingsParts().apply(content).parts
        val both = columns && window.hasTwoColumns && parts.size > 1
        val scroll = rememberScrollState()
        OnTabAgain { scroll.animateScrollTo(0) }
        SettingsColumns(
            parts, both,
            Modifier
                .padding(padding.withoutBottom())
                .fillMaxSize()
                .verticalScroll(scroll)
                .padding(padding.insideEdges(centeredSidePadding(window.width, maxContentWidth = if (both) 1000.dp else maxWidth), top = 4.dp, bottom = 32.dp)),
        )
    }
}

/** A page's items in the pieces a column may hold: a title stays with what it's over, a note with what it's under. */
private class SettingsParts : LazyListScope {
    val parts = ArrayList<SettingsPart>()
    private var open = false

    override fun item(key: Any?, contentType: Any?, content: @Composable LazyItemScope.() -> Unit) {
        val name = key?.toString().orEmpty()
        if (parts.isEmpty() || !(open || "note" in name || name == "more")) parts += SettingsPart(key ?: parts.size, titled = "header" in name)
        parts.last().items += (key ?: parts.last().items.size) to content
        open = "header" in name || "intro" in name
    }

    override fun items(count: Int, key: ((index: Int) -> Any)?, contentType: (index: Int) -> Any?, itemContent: @Composable LazyItemScope.(index: Int) -> Unit) =
        repeat(count) { i -> item(key?.invoke(i), null) { itemContent(i) } }
}

private class SettingsPart(val key: Any, val titled: Boolean) {
    val items = ArrayList<Pair<Any, @Composable LazyItemScope.() -> Unit>>()
}

/** A settings item outside a list has no list to size itself by. */
private object OutsideAList : LazyItemScope {
    override fun Modifier.fillParentMaxSize(fraction: Float) = fillMaxWidth(fraction)
    override fun Modifier.fillParentMaxWidth(fraction: Float) = fillMaxWidth(fraction)
    override fun Modifier.fillParentMaxHeight(fraction: Float) = this
}

/** [parts] one under the other; with [both], down the left column and then the right one, split where they come out closest in height. */
@Composable
private fun SettingsColumns(parts: List<SettingsPart>, both: Boolean, modifier: Modifier) {
    // Kept once found: a row that opens must not send its neighbours to the other column.
    val split = remember(parts.size) { intArrayOf(0) }
    val arrival = LocalArrival.current
    Layout(
        content = {
            parts.forEachIndexed { i, part ->
                key(part.key) {
                    Column(Modifier.arrives(arrival, i), verticalArrangement = Arrangement.spacedBy(4.dp)) { part.items.forEach { (name, item) -> key(name) { item(OutsideAList) } } }
                }
            }
        },
        modifier = modifier,
    ) { measurables, constraints ->
        val gap = 16.dp.roundToPx()
        val between = 4.dp.roundToPx()
        val width = if (both) (constraints.maxWidth - gap) / 2 else constraints.maxWidth
        val placed = measurables.map { it.measure(Constraints.fixedWidth(width)) }
        fun height(from: Int, until: Int) = (from until until).sumOf { placed[it].height + between }
        if (both && split[0] == 0) split[0] = (1 until placed.size).minBy { maxOf(height(0, it), height(it, placed.size)) }
        val at = if (both) split[0].coerceAtMost(placed.size) else placed.size
        // A title keeps room above it under another group; at the top of a column it needs none.
        fun lift(part: Int) = if (both && parts.getOrNull(part)?.titled == true) 12.dp.roundToPx() else 0
        layout(constraints.maxWidth, maxOf(height(0, at) - lift(0), height(at, placed.size) - lift(at), constraints.minHeight)) {
            var y = -lift(0)
            placed.forEachIndexed { i, part ->
                if (i == at) y = -lift(at)
                part.placeRelative(if (i < at) 0 else width + gap, y)
                y += part.height + between
            }
        }
    }
}

/** A small coloured title above a group of rows. */
@Composable
fun SettingsHeader(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelLargeEmphasized,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 6.dp),
    )
}

/** Rows sharing one rounded surface. One that opens ([OpeningRow]) lifts out of it as a card of its own. */
@Composable
fun SettingsGroup(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val lifts = remember { mutableStateListOf<Lift>() }
    CompositionLocalProvider(LocalLifts provides lifts, LocalContentColor provides scheme.onSurface) {
        Column(
            modifier
                .fillMaxWidth()
                .drawBehind {
                    val round = CornerRadius(28.dp.toPx())
                    val path = Path()
                    fun piece(top: Float, bottom: Float, above: CornerRadius, below: CornerRadius, colour: Color) {
                        if (bottom - top < 1f) return
                        path.rewind()
                        path.addRoundRect(RoundRect(0f, top, size.width, bottom, above, above, below, below))
                        drawPath(path, colour)
                    }
                    // What's between the lifted rows stays one surface, rounded where one has left it.
                    var from = 0f
                    var above = round
                    lifts.filter { it.amount.value > 0.001f && it.bottom > it.top }.sortedBy { it.top }.forEach { row ->
                        val t = row.amount.value
                        val gap = LIFT_GAP.dp.toPx() * t
                        val corner = CornerRadius(24.dp.toPx() * t.coerceIn(0f, 1f))
                        val first = row.top - gap < 1f
                        val last = row.bottom + gap > size.height - 1f
                        piece(from, row.top - gap, above, corner, scheme.surfaceContainerLow)
                        piece(row.top, row.bottom, if (first) round else corner, if (last) round else corner, lerp(scheme.surfaceContainerLow, scheme.surfaceContainerHigh, t.coerceIn(0f, 1f)))
                        from = row.bottom + gap
                        above = corner
                    }
                    piece(from, size.height, above, round, scheme.surfaceContainerLow)
                }
                .clip(MaterialTheme.shapes.extraLarge),
            content = content,
        )
    }
}

/** A row that has left its group: where it is in it, and how far out, 0 to 1. */
internal class Lift(val amount: State<Float>) {
    var top by mutableFloatStateOf(0f)
    var bottom by mutableFloatStateOf(0f)
}

private val LocalLifts = staticCompositionLocalOf<MutableList<Lift>?> { null }
private const val LIFT_GAP = 10

/**
 * A row that opens on a tap: it lifts out of its [SettingsGroup] as a card of its own, its arrow
 * turns over, and what's in it comes in line by line. [inset] lines that up with the row's title.
 */
@Composable
fun OpeningRow(icon: ImageVector, title: String, summary: String?, inset: Boolean = true, content: @Composable () -> Unit) {
    var open by rememberSaveable(title) { mutableStateOf(false) }
    val amount = animateFloatAsState(if (open) 1f else 0f, if (open) Springs.soft() else Springs.calm(), label = "lifted")
    val turn by animateFloatAsState(if (open) 180f else 0f, Springs.quick(), label = "arrow")
    val lift = remember { Lift(amount) }
    val lifts = LocalLifts.current
    DisposableEffect(lifts) {
        lifts?.add(lift)
        onDispose { lifts?.remove(lift) }
    }
    val clock = remember { Animatable(0f) }
    val view = remember { BringIntoViewRequester() }
    var tapped by remember { mutableStateOf(false) }
    LaunchedEffect(open) {
        if (!open) return@LaunchedEffect
        clock.snapTo(0f)
        launch { clock.animateTo(1f, tween(CASCADE_MS, easing = LinearEasing)) }
        // Opened at the foot of the page, it's brought up into view once it has its height.
        if (tapped) {
            snapshotFlow { amount.value }.first { it > 0.98f }
            view.bringIntoView()
        }
    }
    Column(
        Modifier
            .bringIntoViewRequester(view)
            .layout { measurable, constraints ->
                val row = measurable.measure(constraints)
                val gap = (LIFT_GAP.dp.toPx() * amount.value).roundToInt().coerceAtLeast(0)
                layout(row.width, row.height + gap * 2) { row.place(0, gap) }
            }
            .onPlaced {
                lift.top = it.positionInParent().y
                lift.bottom = lift.top + it.size.height
            }
            .graphicsLayer {
                val t = amount.value.coerceIn(0f, 1f)
                clip = t > 0f
                shape = RoundedCornerShape(24.dp * t)
            },
    ) {
        SettingsRow(icon, title, summary, onClick = { tapped = true; open = !open }) {
            Icon(
                OrcaIcons.ArrowDown, contentDescription = if (open) "Close" else "Open", tint = MaterialTheme.colorScheme.outline,
                modifier = Modifier.graphicsLayer { rotationZ = turn },
            )
        }
        AnimatedVisibility(
            open, enter = expandVertically(Springs.soft(), Alignment.Top) + fadeIn(Springs.calm()), exit = shrinkVertically(Springs.calm(), Alignment.Top) + fadeOut(Springs.calm()),
        ) {
            Cascade(
                { clock.value }, if (inset) Modifier.fillMaxWidth().padding(start = 72.dp, end = 20.dp, bottom = 16.dp) else Modifier.fillMaxWidth(),
                gap = if (inset) 10 else 0, content = content,
            )
        }
    }
}

/** Small explanation under a group. */
@Composable
fun SettingsNote(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
    )
}

/** The leading icon, in a soft round tile (the Slicer's settings use it too). */
@Composable
internal fun RowIcon(icon: ImageVector, tint: Color) {
    Box(
        Modifier
            .size(40.dp)
            .background(tint.copy(alpha = 0.12f), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(22.dp))
    }
}

/** One setting: icon, title, a line of summary, and whatever sits at the end. */
@Composable
fun SettingsRow(
    icon: ImageVector,
    title: String,
    summary: String? = null,
    onClick: (() -> Unit)? = null,
    tint: Color = MaterialTheme.colorScheme.primary,
    /** The row's key in the settings search ([SETTINGS_INDEX]), so a result can light it. */
    key: String? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = summary?.let { { Text(it) } },
        leadingContent = { RowIcon(icon, tint) },
        trailingContent = trailing,
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier.settingHighlight(key).then(if (onClick != null) Modifier.popsFrom(20f).clickable(onClick = onClick) else Modifier),
    )
}

/** A row that opens another page. */
@Composable
fun SettingsLinkRow(icon: ImageVector, title: String, summary: String?, key: String? = null, onClick: () -> Unit) {
    SettingsRow(icon, title, summary, onClick, key = key) {
        Icon(OrcaIcons.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.outline)
    }
}

/** A row with a switch; the whole row toggles it. */
@Composable
fun SettingsSwitchRow(
    icon: ImageVector,
    title: String,
    summary: String?,
    checked: Boolean,
    key: String? = null,
    onCheckedChange: (Boolean) -> Unit,
) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = summary?.let { { Text(it) } },
        leadingContent = { RowIcon(icon, MaterialTheme.colorScheme.primary) },
        trailingContent = { AppSwitch(checked = checked, onCheckedChange = null) },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier.settingHighlight(key).toggleable(value = checked, role = Role.Switch, onValueChange = onCheckedChange),
    )
}

/**
 * A dialog with one radio button per choice. It scrolls when the list is long (otherwise the
 * infill patterns ran off the bottom and piled up); with [firstShown], only the first few show until
 * [moreLabel] is tapped (the chosen one always shows).
 */
@Composable
fun <T> ChoiceDialog(
    title: String,
    choices: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    onDismiss: () -> Unit,
    firstShown: Int = Int.MAX_VALUE,
    moreLabel: String = "More",
    /** A small picture for each choice, beside its name (the infill patterns). */
    picture: (@Composable (T) -> Unit)? = null,
) {
    var all by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
    val shown = if (all || choices.size <= firstShown) choices
    else choices.take(firstShown) + choices.drop(firstShown).filter { it.first == selected }
    AppDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState())) {
                shown.forEach { (value, label) ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .selectable(selected = value == selected, role = Role.RadioButton, onClick = { onSelect(value) })
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = value == selected, onClick = null, modifier = Modifier.padding(end = 16.dp))
                        picture?.let { draw ->
                            draw(value)
                            Spacer(Modifier.width(14.dp))
                        }
                        Text(label, style = MaterialTheme.typography.bodyLarge)
                    }
                }
                if (shown.size < choices.size) {
                    TextButton(onClick = { all = true }, modifier = Modifier.padding(top = 4.dp)) { Text(moreLabel) }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
