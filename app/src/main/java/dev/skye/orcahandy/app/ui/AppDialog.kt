package dev.skye.orcahandy.app.ui

import androidx.compose.foundation.layout.size
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalContext
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.currentCompositionLocalContext
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.dialog
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.launch

/**
 * OrcaHandy's pop-up: it grows out of what was tapped (a [popsFrom] tile or row, else the place the finger was) and goes
 * back into it; with nothing tapped it rises into place. Used as Material's AlertDialog, and shaped
 * like it. [wide] takes up to 560 dp, Material's most, where there's that much.
 *
 * It's drawn by [PopupsHost], not where it's called: that's what lets it go back after its caller has let go of it.
 */
@Composable
fun AppDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: (@Composable () -> Unit)? = null,
    icon: (@Composable () -> Unit)? = null,
    title: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null,
    wide: Boolean = false,
) {
    val host = LocalPopups.current
    val popup = remember { OpenPopup(LastTap.take()) }
    val parts = PopupParts(onDismissRequest, confirmButton, dismissButton, icon, title, text, wide)
    if (host == null) {
        popup.parts = parts
        PopupWindow(popup, onGone = {})
        return
    }
    val locals = currentCompositionLocalContext
    SideEffect {
        popup.parts = parts
        popup.locals = locals
    }
    DisposableEffect(popup) {
        host.show(popup)
        onDispose { popup.leaving = true }
    }
}

private data class PopupParts(
    val onDismiss: () -> Unit,
    val confirm: @Composable () -> Unit,
    val dismiss: (@Composable () -> Unit)?,
    val icon: (@Composable () -> Unit)?,
    val title: (@Composable () -> Unit)?,
    val text: (@Composable () -> Unit)?,
    val wide: Boolean,
)

private class OpenPopup(override val from: TapPlace?) : TapOwner {
    var parts by mutableStateOf<PopupParts?>(null)
    var locals by mutableStateOf<CompositionLocalContext?>(null)
    override var leaving by mutableStateOf(false)
    /** Its place among those open at once: the same one after a restart, so what was typed in it comes back. */
    var slot = 0
}

private class Popups {
    val open = mutableStateListOf<OpenPopup>()
    val pages = mutableStateListOf<OpenPage>()

    fun show(popup: OpenPopup) {
        if (popup in open) return
        popup.slot = generateSequence(0) { it + 1 }.first { n -> open.none { it.slot == n } }
        open += popup
    }
}

private val LocalPopups = staticCompositionLocalOf<Popups?> { null }

/** Round the whole app: notes what's tapped, and draws the pop-ups. Within another one it adds nothing. */
@Composable
fun PopupsHost(content: @Composable () -> Unit) {
    if (LocalPopups.current != null) return content()
    val popups = remember { Popups() }
    WindowBars(light = MaterialTheme.colorScheme.surface.luminance() > 0.5f)
    CompositionLocalProvider(LocalPopups provides popups) {
        Box(Modifier.notesTaps(), propagateMinConstraints = true) { content() }
    }
    popups.pages.forEach { page ->
        key(page) {
            page.locals?.let { locals ->
                CompositionLocalProvider(locals) {
                    val onGone = {
                        popups.pages.remove(page)
                        page.content = null
                        page.locals = null
                    }
                    if (page.sheet != null) SheetWindow(page, onGone) else PageWindow(page, onGone)
                }
            }
        }
    }
    popups.open.forEach { popup ->
        key(popup.slot) {
            popup.locals?.let { locals -> CompositionLocalProvider(locals) {
                    PopupWindow(popup) {
                        popups.open.remove(popup)
                        // The last tap may still know it: not its page too.
                        popup.parts = null
                        popup.locals = null
                    }
                } }
        }
    }
}

/** A dialog window over the whole screen, see-through but for the pop-up's card. */
@Composable
private fun PopupWindow(popup: OpenPopup, onGone: () -> Unit) {
    val gone by rememberUpdatedState(onGone)
    // Drawn on a PC (src/look) there's no way back to keep it for, and recording it there leaves it blank.
    val drawnOnly = LocalInspectionMode.current
    Dialog(onDismissRequest = { if (!popup.leaving) popup.parts?.onDismiss?.invoke() }, properties = popupProperties()) {
        PlainWindow(popup.leaving)
        val grown = remember(popup) { Animatable(0f) }
        val clock = remember(popup) { Animatable(0f) }
        // Where the card ends up, in this window.
        var card by remember(popup) { mutableStateOf(Rect.Zero) }
        var turned by remember(popup) { mutableStateOf(false) }
        LaunchedEffect(popup, popup.leaving) {
            if (popup.leaving) {
                if (PopupsGoBack) grown.animateTo(0f, Springs.calm())
                gone()
            } else {
                launch { clock.animateTo(1f, tween(CASCADE_MS, easing = LinearEasing)) }
                grown.animateTo(1f, Springs.soft())
            }
        }
        val scheme = MaterialTheme.colorScheme
        val picture = rememberGraphicsLayer()
        var window by remember(popup) { mutableStateOf(IntSize.Zero) }
        Box(
            Modifier
                .fillMaxSize()
                // The phone was turned: what it came from is somewhere else now.
                .onSizeChanged { if (window != IntSize.Zero && (window.width > window.height) != (it.width > it.height)) turned = true; window = it }
                .drawBehind { drawRect(Color.Black, alpha = 0.6f * grown.value.coerceIn(0f, 1f)) }
                .pointerInput(popup) { detectTapGestures { if (!popup.leaving) popup.parts?.onDismiss?.invoke() } }
                .notesTaps(popup),
        ) {
            Box(
                Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val t = grown.value
                        val moving = popup.leaving || grown.isRunning || t < 1f
                        clip = moving
                        if (!moving || card.isEmpty) {
                            alpha = if (moving) 0f else 1f
                            return@graphicsLayer
                        }
                        val from = popup.from?.now()?.takeIf { !turned }
                        val start = from?.place ?: card.deflate(card.width * 0.03f).translate(0f, 28.dp.toPx())
                        val now = mix(start, card, t)
                        val round = lerp(from?.radius?.dp?.toPx() ?: CARD_RADIUS.dp.toPx(), CARD_RADIUS.dp.toPx(), t.coerceIn(0f, 1f))
                        shape = PlacedShape(now, minOf(round, now.width / 2, now.height / 2))
                        alpha = (t * if (from != null) 8f else 3f).coerceIn(0f, 1f)
                    }
                    .drawBehind { if (popup.leaving || grown.value != 1f) drawRect(scheme.surfaceContainerHigh) },
            ) {
                if (popup.leaving) {
                    // Its caller may be gone and its words with it: what goes back is the last picture of it.
                    Spacer(
                        Modifier.fillMaxSize().graphicsLayer { alpha = ((grown.value - 0.12f) / 0.4f).coerceIn(0f, 1f) }.drawBehind {
                            if (!card.isEmpty) translate(card.left, card.top) { drawLayer(picture) }
                        },
                    )
                } else {
                    val parts = popup.parts
                    val short = rememberWindowShape().height < 480.dp
                    Box(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 24.dp, vertical = if (short) 8.dp else 24.dp), contentAlignment = Alignment.Center) {
                        if (parts != null) PopupBody(
                            parts,
                            Modifier
                                .widthIn(min = 280.dp)
                                .onPlaced { card = it.boundsInRoot() }
                                .semantics { paneTitle = "Pop-up"; dialog() }
                                // A tap on the card isn't one beside it.
                                .pointerInput(Unit) { detectTapGestures { } }
                                .drawWithContent {
                                    if (!drawnOnly) picture.record { this@drawWithContent.drawContent() }
                                    drawContent()
                                }
                                .clip(RoundedCornerShape(CARD_RADIUS.dp))
                                .background(scheme.surfaceContainerHigh),
                        ) { clock.value }
                    }
                }
            }
        }
    }
}

private const val CARD_RADIUS = 28

/**
 * Material's own order, sizes and gaps; its parts come in one after the other. With next to no height (the keyboard, on a
 * phone on its side) only what it's about is left, with the buttons beside it: the same parts, so what's typed stays.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PopupBody(parts: PopupParts, modifier: Modifier, clock: () -> Float) {
    val scheme = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    @Composable
    fun Part(n: Int, colour: Color, style: TextStyle, content: (@Composable () -> Unit)?) {
        Box(Modifier.graphicsLayer { alpha = ((clock() * CASCADE_MS - 70 - n * 35) / 150f).coerceIn(0f, 1f) }) {
            if (content != null) CompositionLocalProvider(LocalContentColor provides colour) { ProvideTextStyle(style, content) }
        }
    }
    Layout(
        content = {
            Part(0, scheme.secondary, type.bodyMedium, parts.icon)
            Part(0, scheme.onSurface, type.headlineSmall.copy(textAlign = if (parts.icon != null) TextAlign.Center else TextAlign.Start), parts.title)
            Part(1, scheme.onSurfaceVariant, type.bodyMedium, parts.text)
            Part(2, scheme.primary, type.labelLarge) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    parts.dismiss?.invoke()
                    parts.confirm()
                }
            }
        },
        modifier = modifier,
    ) { (icon, title, text, buttons), constraints ->
        val tight = parts.text != null && constraints.hasBoundedHeight && constraints.maxHeight < 240.dp.roundToPx()
        val pad = (if (tight) 12 else 24).dp.roundToPx()
        val wide = constraints.maxWidth.coerceAtMost((if (tight || parts.wide) 560.dp else 400.dp).roundToPx()) - pad * 2
        val high = if (constraints.hasBoundedHeight) (constraints.maxHeight - pad * 2).coerceAtLeast(0) else Constraints.Infinity
        val gap = 16.dp.roundToPx()
        if (tight) {
            // One above the other where there's room for two, else next to each other.
            val column = high >= 100.dp.roundToPx()
            val across = if (column) buttons.minIntrinsicWidth(high) else buttons.maxIntrinsicWidth(high)
            val side = buttons.measure(Constraints(maxWidth = across.coerceAtMost(wide / 2), maxHeight = high))
            val about = text.measure(Constraints(maxWidth = wide - side.width - gap, maxHeight = high))
            val width = maxOf(constraints.minWidth, about.width + gap + side.width + pad * 2)
            val height = maxOf(about.height, side.height) + pad * 2
            layout(width, height) {
                about.place(pad, (height - about.height) / 2)
                side.place(width - pad - side.width, (height - side.height) / 2)
            }
        } else {
            val loose = Constraints(maxWidth = wide, maxHeight = high)
            // A phone on its side: its height is for what the pop-up says.
            val short = constraints.maxHeight < 400.dp.roundToPx()
            val below = if (parts.text == null) 0 else if (short) 8.dp.roundToPx() else pad
            val mark = icon.measure(if (short) Constraints.fixed(0, 0) else loose)
            val name = title.measure(loose)
            val end = buttons.measure(loose)
            fun Placeable.with(space: Int) = if (height > 0) height + space else 0
            val taken = mark.with(gap) + name.with(gap) + end.height + below
            val about = text.measure(loose.copy(maxHeight = if (high == Constraints.Infinity) high else (high - taken).coerceAtLeast(0)))
            val width = maxOf(constraints.minWidth, maxOf(mark.width, name.width, maxOf(about.width, end.width)) + pad * 2)
            layout(width, taken + about.height + pad * 2) {
                var y = pad
                if (mark.height > 0) mark.place((width - mark.width) / 2, y)
                y += mark.with(gap)
                name.place(if (mark.height > 0) (width - name.width) / 2 else pad, y)
                y += name.with(gap)
                about.place(pad, y)
                y += about.height + below
                end.place(width - pad - end.width, y)
            }
        }
    }
}

/** What's on a [PageDialog] while it goes back: the last picture of it, the page itself still running, or its bare ground (a camera's picture has gone back to its page by then). */
enum class PageLeaves { PICTURE, RUNNING, GROUND }

private class OpenPage(override val from: TapPlace?, val dark: Boolean, val leaves: PageLeaves) : TapOwner {
    var onClose by mutableStateOf({})
    var content by mutableStateOf<(@Composable () -> Unit)?>(null)
    var locals by mutableStateOf<CompositionLocalContext?>(null)
    override var leaving by mutableStateOf(false)
    /** A sheet from the bottom edge, with its settings; null for a whole page. */
    var sheet: SheetKind? = null
}

private class SheetKind(val whole: Boolean, val maxWidth: androidx.compose.ui.unit.Dp)

/**
 * A page of its own over the whole screen, bars and all; [dark] for one that always is. It grows out of what was tapped and
 * goes back into it, as [AppDialog] does and by the same means. A pop-up opened from it grows from what was tapped in it.
 */
@Composable
fun PageDialog(onClose: () -> Unit, dark: Boolean = false, leaves: PageLeaves = if (dark) PageLeaves.GROUND else PageLeaves.PICTURE, content: @Composable () -> Unit) {
    val host = LocalPopups.current
    val page = remember { OpenPage(LastTap.take(), dark, leaves) }
    if (host == null) {
        Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
            WindowBars(light = !dark && MaterialTheme.colorScheme.surface.luminance() > 0.5f)
            Box(Modifier.fillMaxSize().notesTaps(), propagateMinConstraints = true) { content() }
        }
        return
    }
    Hosted(host, page, onClose, content)
}

/** A sheet from the bottom edge (Material's), that also goes down again when a button in it is what closes it. [whole]: never half open. */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun AppSheet(onDismissRequest: () -> Unit, whole: Boolean = false, maxWidth: androidx.compose.ui.unit.Dp = androidx.compose.material3.BottomSheetDefaults.SheetMaxWidth, content: @Composable () -> Unit) {
    val host = LocalPopups.current
    val page = remember { OpenPage(LastTap.take(), dark = false, PageLeaves.PICTURE) }
    page.sheet = SheetKind(whole, maxWidth)
    if (host == null) {
        page.content = content
        page.onClose = onDismissRequest
        SheetWindow(page, onGone = {})
        return
    }
    Hosted(host, page, onDismissRequest, content)
}

@Composable
private fun Hosted(host: Popups, page: OpenPage, onClose: () -> Unit, content: @Composable () -> Unit) {
    val locals = currentCompositionLocalContext
    SideEffect {
        page.onClose = onClose
        page.content = content
        page.locals = locals
    }
    DisposableEffect(page) {
        if (page !in host.pages) host.pages += page
        onDispose { page.leaving = true }
    }
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun SheetWindow(page: OpenPage, onGone: () -> Unit) {
    val kind = page.sheet ?: return
    val gone by rememberUpdatedState(onGone)
    val state = androidx.compose.material3.rememberModalBottomSheetState(skipPartiallyExpanded = kind.whole)
    val picture = rememberGraphicsLayer()
    val drawnOnly = LocalInspectionMode.current
    LaunchedEffect(page.leaving) {
        if (!page.leaving) return@LaunchedEffect
        state.hide()
        gone()
    }
    androidx.compose.material3.ModalBottomSheet(onDismissRequest = { if (!page.leaving) page.onClose() }, sheetState = state, sheetMaxWidth = kind.maxWidth) {
        if (page.leaving) {
            val density = androidx.compose.ui.platform.LocalDensity.current
            Spacer(Modifier.size(with(density) { picture.size.width.toDp() }, with(density) { picture.size.height.toDp() }).drawBehind { drawLayer(picture) })
        } else {
            Box(Modifier.notesTaps(page).drawWithContent { if (drawnOnly) drawContent() else { picture.record { this@drawWithContent.drawContent() }; drawLayer(picture) } }) { page.content?.invoke() }
        }
    }
}

@Composable
private fun PageWindow(page: OpenPage, onGone: () -> Unit) {
    val gone by rememberUpdatedState(onGone)
    val drawnOnly = LocalInspectionMode.current
    Dialog(onDismissRequest = { if (!page.leaving) page.onClose() }, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        PlainWindow(page.leaving)
        val ground = if (page.dark) Color.Black else MaterialTheme.colorScheme.surface
        WindowBars(light = ground.luminance() > 0.5f)
        val grown = remember(page) { Animatable(0f) }
        LaunchedEffect(page, page.leaving) {
            if (!page.leaving) grown.animateTo(1f, Springs.soft())
            else {
                if (PopupsGoBack) grown.animateTo(0f, Springs.calm())
                gone()
            }
        }
        val picture = rememberGraphicsLayer()
        var window by remember(page) { mutableStateOf(IntSize.Zero) }
        var turned by remember(page) { mutableStateOf(false) }
        Box(
            Modifier
                .fillMaxSize()
                .onSizeChanged { if (window != IntSize.Zero && (window.width > window.height) != (it.width > it.height)) turned = true; window = it }
                .drawBehind { drawRect(Color.Black, alpha = 0.5f * grown.value.coerceIn(0f, 1f)) }
                .graphicsLayer {
                    if (grown.value == 1f && !grown.isRunning && !page.leaving) return@graphicsLayer
                    val from = page.from?.now()?.takeIf { !turned }
                    growFrom(from?.place, from?.radius ?: 28f, grown.value)
                }
                .drawBehind { if (page.leaving || grown.value != 1f) drawRect(ground) }
                .notesTaps(page),
            propagateMinConstraints = true,
        ) {
            when {
                // The same place in the code for one that keeps running: elsewhere it would be built anew.
                !page.leaving || page.leaves == PageLeaves.RUNNING -> Box(
                    if (page.leaves != PageLeaves.PICTURE || drawnOnly) Modifier
                    else Modifier.drawWithContent { picture.record { this@drawWithContent.drawContent() }; drawLayer(picture) },
                    propagateMinConstraints = true,
                ) { page.content?.invoke() }
                page.leaves == PageLeaves.PICTURE -> Spacer(Modifier.fillMaxSize().drawBehind { drawLayer(picture) })
                else -> Spacer(Modifier.fillMaxSize())
            }
        }
    }
}
