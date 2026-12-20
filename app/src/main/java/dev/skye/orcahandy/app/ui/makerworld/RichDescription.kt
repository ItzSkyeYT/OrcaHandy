package dev.skye.orcahandy.app.ui.makerworld

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.skye.orcahandy.app.makerworld.LocalPictures
import dev.skye.orcahandy.app.makerworld.rememberPicture
import dev.skye.orcahandy.core.sources.makerworld.MwBlock
import dev.skye.orcahandy.core.sources.makerworld.MwModel
import dev.skye.orcahandy.core.sources.makerworld.MwRich
import dev.skye.orcahandy.core.sources.makerworld.MwSpan

/**
 * A model's "About": its description as the site draws it (pictures, tables of pictures, lists, links, MakerWorld's
 * boxes), folded at [FOLDED] with More, then its tags, licence and date (after Bambu Handy).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun About(
    model: MwModel,
    licence: String?,
    onLink: (String) -> Unit,
    onTag: ((String) -> Unit)?,
    onMore: () -> Unit,
    /** Unfolded from the start (the previews' look at its end). */
    startOpen: Boolean = false,
) {
    val blocks = remember(model.summaryHtml, model.summary) {
        if (model.summaryHtml.isNotBlank()) MwRich.parse(model.summaryHtml) else if (model.summary.isNotBlank()) MwRich.parse(model.summary) else emptyList()
    }
    // "Boost me" asks for points the app can't give: left out.
    val shown = remember(blocks) { blocks.filterNot { it is MwBlock.Box && it.kind == "boost" } }
    val tags = model.card.tags
    Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 20.dp)) {
        HorizontalDivider(Modifier.padding(bottom = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
        Text("About", style = MaterialTheme.typography.titleMedium)
        if (shown.isNotEmpty()) Folded(FOLDED, onMore, Modifier.padding(top = 10.dp), startOpen) { RichDescription(shown, onLink) }
        if (tags.isNotEmpty()) FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(top = 12.dp),
        ) {
            tags.forEach { tag ->
                SuggestionChip(onClick = { onTag?.invoke(tag) }, enabled = onTag != null, label = { Text(tag) })
            }
        }
        val date = remember(model.createdAt) { model.createdAt?.let(::publishedDate) }
        if (licence != null || date != null) Column(Modifier.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            licence?.let { l ->
                Surface(
                    shape = RoundedCornerShape(10.dp), color = Color.Transparent,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant), modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(l, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp))
                }
            }
            date?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}

/** "Nov 6, 2026" in the phone's own way; null when the time can't be read. */
internal fun publishedDate(iso: String): String? = runCatching {
    val at = runCatching { java.time.OffsetDateTime.parse(iso).toInstant() }
        .recoverCatching { java.time.LocalDateTime.parse(iso).toInstant(java.time.ZoneOffset.UTC) }.getOrThrow()
    java.time.format.DateTimeFormatter.ofLocalizedDate(java.time.format.FormatStyle.MEDIUM)
        .format(at.atZone(java.time.ZoneId.systemDefault()))
}.getOrNull()

/** The description's blocks, top to bottom. [onLink]: a tapped link or linked picture. */
@Composable
internal fun RichDescription(blocks: List<MwBlock>, onLink: (String) -> Unit, modifier: Modifier = Modifier) {
    val link by rememberUpdatedState(onLink)
    Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        for (b in blocks) when (b) {
            is MwBlock.Text -> RichText(b.spans, b.heading, onLink = { link(it) })
            is MwBlock.Bullets -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                b.items.forEachIndexed { i, item ->
                    Row {
                        Text(if (b.numbered) "${i + 1}." else "•", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.width(22.dp))
                        RichText(item, 0, { link(it) }, Modifier.weight(1f))
                    }
                }
            }
            is MwBlock.Picture -> RichPicture(b, { link(it) }, Modifier.fillMaxWidth())
            is MwBlock.Table -> RichTable(b) { link(it) }
            is MwBlock.Box -> MakerWorldBox(b)
            MwBlock.Gap -> Spacer(Modifier.height(0.dp))
            MwBlock.Rule -> HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }
    }
}

@Composable
private fun RichText(spans: List<MwSpan>, heading: Int, onLink: (String) -> Unit, modifier: Modifier = Modifier) {
    val link by rememberUpdatedState(onLink)
    val linkColor = MaterialTheme.colorScheme.primary
    val text = remember(spans, linkColor) {
        buildAnnotatedString {
            for (s in spans) {
                val style = SpanStyle(fontWeight = if (s.bold) FontWeight.Bold else null, fontStyle = if (s.italic) FontStyle.Italic else null)
                val url = s.link
                if (url != null) {
                    withLink(LinkAnnotation.Clickable(url, TextLinkStyles(SpanStyle(color = linkColor))) { link(url) }) {
                        withStyle(style) { append(s.text) }
                    }
                } else {
                    withStyle(style) { append(s.text) }
                }
            }
        }
    }
    Text(
        text,
        style = when (heading) {
            0 -> MaterialTheme.typography.bodyMedium
            in 1..3 -> MaterialTheme.typography.titleMedium
            else -> MaterialTheme.typography.titleSmall
        },
        fontWeight = if (heading > 0) FontWeight.Bold else null,
        modifier = modifier,
    )
}

/** A picture at its own shape, rounded; tapped, its link. [widthDp]: how wide it's drawn (the page, else). */
@Composable
private fun RichPicture(p: MwBlock.Picture, onLink: (String) -> Unit, modifier: Modifier, widthDp: Dp? = null) {
    val px = with(LocalDensity.current) { (widthDp ?: LocalConfiguration.current.screenWidthDp.dp).roundToPx() }
    val picture by rememberPicture(LocalPictures.current, p.url, px)
    val bitmap = picture
    val ratio = bitmap?.let { it.width.toFloat() / it.height.coerceAtLeast(1) }?.coerceIn(0.4f, 4f) ?: (4f / 3f)
    Box(
        modifier.aspectRatio(ratio).clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .then(p.link?.let { l -> Modifier.clickable { onLink(l) } } ?: Modifier),
    ) {
        bitmap?.let { Image(it.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
    }
}

/** A table as Handy draws it: bordered cells of a fixed width, scrolling sideways when wider than the page. */
@Composable
private fun RichTable(t: MwBlock.Table, onLink: (String) -> Unit) {
    val outline = MaterialTheme.colorScheme.outlineVariant
    val columns = t.rows.maxOf { it.size }
    val width = TABLE_CELL * columns + 1.dp * (columns - 1)
    Box(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
        Column(Modifier.width(width).border(1.dp, outline, RoundedCornerShape(8.dp)).clip(RoundedCornerShape(8.dp))) {
            t.rows.forEachIndexed { r, row ->
                if (r > 0) HorizontalDivider(color = outline)
                Row(Modifier.height(IntrinsicSize.Min)) {
                    for (c in 0 until columns) {
                        if (c > 0) Box(Modifier.width(1.dp).fillMaxHeight().background(outline))
                        val cell = row.getOrNull(c)
                        Column(Modifier.width(TABLE_CELL).padding(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            cell?.pictures?.forEach { RichPicture(it, onLink, Modifier.fillMaxWidth(), widthDp = TABLE_CELL) }
                            if (cell != null && cell.spans.isNotEmpty()) RichText(cell.spans, 0, onLink)
                        }
                    }
                }
            }
        }
    }
}

/** One of MakerWorld's boxes ("Membership": a commercial licence through the designer's membership). */
@Composable
private fun MakerWorldBox(b: MwBlock.Box) {
    Surface(
        shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant), modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (b.title.isNotBlank()) Text(b.title, style = MaterialTheme.typography.titleSmall)
            if (b.text.isNotBlank()) Text(b.text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** At most [max] tall until More, the cut faded; More only when there's more. */
@Composable
private fun Folded(max: Dp, onMore: () -> Unit, modifier: Modifier = Modifier, startOpen: Boolean = false, content: @Composable () -> Unit) {
    var open by rememberSaveable { mutableStateOf(startOpen) }
    var full by remember { mutableIntStateOf(0) }
    val maxPx = with(LocalDensity.current) { max.roundToPx() }
    val cut = !open && full > maxPx
    val fade = MaterialTheme.colorScheme.surface
    Column(modifier) {
        Box(Modifier.fillMaxWidth().then(if (open) Modifier else Modifier.heightIn(max = max).clipToBounds())) {
            Box(Modifier.fillMaxWidth().wrapContentHeight(align = Alignment.Top, unbounded = true).onSizeChanged { full = it.height }) { content() }
            if (cut) Box(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(72.dp)
                    .background(Brush.verticalGradient(listOf(Color.Transparent, fade))),
            )
        }
        if (cut) TextButton(onClick = { open = true; onMore() }, contentPadding = PaddingValues(0.dp)) { Text("More") }
    }
}

/** How tall a description stands before More. */
private val FOLDED = 560.dp

/** A table cell's width, as on MakerWorld's own page. */
private val TABLE_CELL = 150.dp
