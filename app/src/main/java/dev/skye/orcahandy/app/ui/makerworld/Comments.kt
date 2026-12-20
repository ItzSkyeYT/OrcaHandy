package dev.skye.orcahandy.app.ui.makerworld

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import dev.skye.orcahandy.app.makerworld.LocalPictures
import dev.skye.orcahandy.app.makerworld.MakerWorldBrowser.CommentsState
import dev.skye.orcahandy.app.makerworld.rememberPicture
import dev.skye.orcahandy.app.ui.OrcaIcons
import dev.skye.orcahandy.core.sources.makerworld.MakerWorldWrite
import dev.skye.orcahandy.core.sources.makerworld.MwComment
import dev.skye.orcahandy.core.sources.makerworld.MwCommentKind
import dev.skye.orcahandy.core.sources.makerworld.MwMyRating
import dev.skye.orcahandy.core.sources.makerworld.MwThreads

/**
 * What can be done with a model's comments from its page: like, reply, write, your
 * own edited or deleted, others' reported, the rest of a thread read, your print rated. Null on the page: shown only.
 */
class CommentActions(
    /** Your MakerWorld uid, once known: your own comments are the ones with it. */
    val me: Long? = null,
    val onLike: (MwComment) -> Unit = {},
    /** A reply in [top]'s thread, answering [to] (the thread itself or one of its replies). */
    val onReply: (top: MwComment, to: MwComment) -> Unit = { _, _ -> },
    val onWrite: () -> Unit = {},
    val onEdit: (MwComment) -> Unit = {},
    val onDelete: (MwComment) -> Unit = {},
    val onReport: (MwComment) -> Unit = {},
    val onMoreReplies: (MwComment) -> Unit = {},
    /** Threads whose replies are on their way, and those read to the end ([MwThreads.key]). */
    val loadingThreads: Set<String> = emptySet(),
    val endedThreads: Set<String> = emptySet(),
    /** Your print of this model, waiting for stars: "Rate your print". */
    val pending: MwMyRating? = null,
    val onRate: (MwMyRating) -> Unit = {},
)

/**
 * "Comments (N)" under About: the first [shown] with their replies under them, then "Show more". With [actions]: the place
 * to write one at the top (and your print to rate), and each one's Like, Reply and ⋮. Nothing at all when there are none
 * and nothing can be done; while the first ones come, the title with a small spinner.
 */
internal fun LazyListScope.commentItems(
    state: CommentsState?, shown: Int, onMore: () -> Unit, onPicture: (List<String>, Int) -> Unit, actions: CommentActions?,
) {
    if (state == null) return
    val all = state.comments
    if (all.isEmpty() && !state.loading && actions == null) return
    item(key = "comments-title") {
        Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 20.dp)) {
            HorizontalDivider(Modifier.padding(bottom = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
            Row(verticalAlignment = Alignment.CenterVertically) {
                // MakerWorld's own count when it gives one (more than the loaded ones), never fewer than those shown.
                Text(if (all.isEmpty()) "Comments" else "Comments (${maxOf(state.total ?: 0, all.size)})", style = MaterialTheme.typography.titleMedium)
                if (all.isEmpty() && state.loading) {
                    Spacer(Modifier.width(12.dp))
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                }
            }
            if (actions != null) {
                actions.pending?.let { p -> RatePrompt(p) { actions.onRate(p) } }
                WriteRow(if (all.isEmpty() && !state.loading) "Be the first to comment…" else "Add a comment…", actions.onWrite)
            }
        }
    }
    for (c in all.take(shown)) {
        val key = MwThreads.key(c)
        item(key = key) { Comment(c, null, onPicture, actions) }
        for (r in c.firstReplies) item(key = key + "/" + MwThreads.key(r)) { Comment(r, c, onPicture, actions) }
        val unshown = MwThreads.unshown(c)
        if (actions != null && unshown > 0 && key !in actions.endedThreads) item(key = "$key/more") {
            MoreReplies(unshown, loading = key in actions.loadingThreads) { actions.onMoreReplies(c) }
        }
    }
    val waiting = state.loading && all.size < shown
    val more = all.size > shown || !state.end
    if (all.isNotEmpty() && (waiting || more)) item(key = "comments-more") {
        Box(Modifier.fillMaxWidth().padding(start = 4.dp, end = 16.dp, top = 6.dp).height(48.dp), contentAlignment = Alignment.CenterStart) {
            if (waiting) CircularProgressIndicator(Modifier.padding(start = 12.dp).size(20.dp), strokeWidth = 2.dp)
            else TextButton(onClick = onMore) { Text("Show more") }
        }
    }
}

/** The place to write a comment: what the composer opens from. */
@Composable
private fun WriteRow(hint: String, onClick: () -> Unit) {
    Surface(
        onClick = onClick, shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth().padding(top = 14.dp),
    ) {
        Row(Modifier.padding(start = 18.dp, end = 14.dp, top = 13.dp, bottom = 13.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(hint, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
            Icon(OrcaIcons.AddPhoto, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
        }
    }
}

/** Your print of this model, waiting for its stars. */
@Composable
private fun RatePrompt(p: MwMyRating, onClick: () -> Unit) {
    Surface(
        onClick = onClick, shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.secondaryContainer,
        modifier = Modifier.fillMaxWidth().padding(top = 14.dp),
    ) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(OrcaIcons.Star, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("Rate your print", style = MaterialTheme.typography.titleSmall)
                Text(
                    p.profile ?: "You printed it: how did it go?", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.8f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            Icon(OrcaIcons.ChevronRight, contentDescription = null, modifier = Modifier.size(20.dp))
        }
    }
}

/**
 * One comment or rating, or ([top] set) one of its replies, indented under it: who and when, the stars of a rating, the words
 * (six lines, tap for all), the pictures, then Like, Reply and ⋮ (Edit and Delete for your own, Report for others').
 */
@Composable
private fun Comment(c: MwComment, top: MwComment?, onPicture: (List<String>, Int) -> Unit, actions: CommentActions?) {
    val reply = top != null
    var open by rememberSaveable(MwThreads.key(c)) { mutableStateOf(false) }
    // Only words that don't fit open on a tap: a short comment isn't a button.
    var long by remember(c.id) { mutableStateOf(false) }
    val time = remember(c.time) { commentWhen(c.time, System.currentTimeMillis()) }
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    val accent = MaterialTheme.colorScheme.primary
    val words = remember(c.text, accent) { withMentions(c.text, accent) }
    Row(Modifier.fillMaxWidth().padding(start = if (reply) 64.dp else 16.dp, end = 16.dp, top = if (reply) 8.dp else 16.dp)) {
        Avatar(c.avatar, c.who, if (reply) 28 else 36)
        Spacer(Modifier.width(if (reply) 10.dp else 12.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(c.who, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                // A reply to another reply: whom it answers.
                c.answers?.let { Text("  ›  $it", style = MaterialTheme.typography.bodySmall, color = quiet, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false)) }
                val stamp = listOfNotNull(time, "edited".takeIf { c.edited }).joinToString(" · ")
                if (stamp.isNotEmpty()) Text("  ·  $stamp", style = MaterialTheme.typography.bodySmall, color = quiet, maxLines = 1)
            }
            c.stars?.let { Stars(it, Modifier.padding(top = 2.dp)) }
            if (c.text.isNotEmpty()) Text(
                words, style = MaterialTheme.typography.bodyMedium, maxLines = if (open) Int.MAX_VALUE else 6, overflow = TextOverflow.Ellipsis,
                onTextLayout = { if (!open) long = it.hasVisualOverflow },
                modifier = Modifier.padding(top = 4.dp).then(if (long || open) Modifier.clickable { open = !open } else Modifier),
            )
            if (c.pictures.isNotEmpty()) Row(
                Modifier.padding(top = 10.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                c.pictures.forEachIndexed { i, url -> Thumb(url, if (reply) 64 else 72) { onPicture(c.pictures, i) } }
            }
            if (actions == null) {
                // Shown only (a preview): the counts as they are.
                Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(OrcaIcons.ThumbUp, contentDescription = "Likes", tint = quiet, modifier = Modifier.size(15.dp))
                    if (c.likes > 0) { Spacer(Modifier.width(6.dp)); Text(count(c.likes), style = MaterialTheme.typography.bodySmall, color = quiet) }
                    if (!reply && c.replies > 0) {
                        Spacer(Modifier.width(16.dp))
                        Text(if (c.replies == 1) "1 reply" else "${c.replies} replies", style = MaterialTheme.typography.bodySmall, color = quiet)
                    }
                }
            } else CommentButtons(c, top ?: c, actions)
        }
    }
}

/** Like (with its count), Reply, and ⋮ when there's something in it; quiet, under the words, as on Handy. */
@Composable
private fun CommentButtons(c: MwComment, top: MwComment, actions: CommentActions) {
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    val mine = actions.me != null && c.uid == actions.me
    val reportable = !mine && MakerWorldWrite.reportable(c)
    // Pulled left by the buttons' own padding, so the heart lines up with the words.
    Row(Modifier.fillMaxWidth().offset(x = (-8).dp), verticalAlignment = Alignment.CenterVertically) {
        Small(onClick = { actions.onLike(c) }, label = if (c.liked) "Unlike" else "Like") {
            Icon(
                if (c.liked) OrcaIcons.ThumbUpFilled else OrcaIcons.ThumbUp, contentDescription = null,
                tint = if (c.liked) MaterialTheme.colorScheme.primary else quiet, modifier = Modifier.size(16.dp),
            )
            if (c.likes > 0) {
                Spacer(Modifier.width(6.dp))
                Text(count(c.likes), style = MaterialTheme.typography.labelMedium, color = if (c.liked) MaterialTheme.colorScheme.primary else quiet)
            }
        }
        Small(onClick = { actions.onReply(top, c) }, label = "Reply to ${c.who}") {
            Text("Reply", style = MaterialTheme.typography.labelMedium, color = quiet)
        }
        Spacer(Modifier.weight(1f))
        if (mine || reportable) {
            var menu by remember { mutableStateOf(false) }
            Box(Modifier.offset(x = 16.dp)) {
                IconButton(onClick = { menu = true }) { Icon(OrcaIcons.MoreVert, contentDescription = "More", tint = quiet, modifier = Modifier.size(18.dp)) }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    if (mine) {
                        DropdownMenuItem(
                            text = { Text("Edit") }, leadingIcon = { Icon(OrcaIcons.Edit, contentDescription = null, modifier = Modifier.size(20.dp)) },
                            onClick = { menu = false; actions.onEdit(c) },
                        )
                        DropdownMenuItem(
                            text = { Text("Delete") }, leadingIcon = { Icon(OrcaIcons.Delete, contentDescription = null, modifier = Modifier.size(20.dp)) },
                            onClick = { menu = false; actions.onDelete(c) },
                        )
                    } else DropdownMenuItem(
                        text = { Text("Report") }, leadingIcon = { Icon(OrcaIcons.Flag, contentDescription = null, modifier = Modifier.size(20.dp)) },
                        onClick = { menu = false; actions.onReport(c) },
                    )
                }
            }
        }
    }
}

/** A small, quiet button: as big to the finger as any (48 dp), no bigger to the eye. */
@Composable
private fun Small(onClick: () -> Unit, label: String, content: @Composable () -> Unit) {
    Row(
        Modifier.minimumInteractiveComponentSize().clip(RoundedCornerShape(16.dp))
            .clickable(onClickLabel = label, onClick = onClick).padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) { content() }
}

/** "View 5 more replies" under a thread, or a small spinner while they come. */
@Composable
private fun MoreReplies(n: Int, loading: Boolean, onClick: () -> Unit) {
    Box(Modifier.fillMaxWidth().padding(start = 52.dp).height(44.dp), contentAlignment = Alignment.CenterStart) {
        if (loading) CircularProgressIndicator(Modifier.padding(start = 12.dp).size(18.dp), strokeWidth = 2.dp)
        else TextButton(onClick = onClick) { Text(if (n == 1) "View 1 more reply" else "View $n more replies") }
    }
}

/** A comment's picture, small and rounded; a tap opens it full screen. */
@Composable
internal fun Thumb(url: String, sizeDp: Int = 72, onClick: () -> Unit) {
    val px = with(LocalDensity.current) { sizeDp.dp.roundToPx() }
    val picture by rememberPicture(LocalPictures.current, url, px)
    Box(Modifier.size(sizeDp.dp).clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest).clickable(onClick = onClick)) {
        picture?.let { Image(it.asImageBitmap(), contentDescription = "Picture", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
    }
}

/** "★★★★☆": the rating a comment came with. */
@Composable
private fun Stars(n: Int, modifier: Modifier) {
    val on = MaterialTheme.colorScheme.primary
    val off = MaterialTheme.colorScheme.outlineVariant
    Text(
        buildAnnotatedString {
            withStyle(SpanStyle(color = on)) { append("★".repeat(n.coerceIn(0, 5))) }
            withStyle(SpanStyle(color = off)) { append("★".repeat(5 - n.coerceIn(0, 5))) }
        },
        style = MaterialTheme.typography.labelLarge, modifier = modifier,
    )
}

/** The words, each @mention in [accent] (MakerWorld writes them as "@handle"). */
internal fun withMentions(text: String, accent: Color): AnnotatedString = buildAnnotatedString {
    var from = 0
    for (m in MENTION.findAll(text)) {
        append(text.substring(from, m.range.first))
        withStyle(SpanStyle(color = accent)) { append(m.value) }
        from = m.range.last + 1
    }
    append(text.substring(from))
}

private val MENTION = Regex("""(?<![\w@])@[\w.\-]{1,40}""")

/** The comment's kind, said: "comment", "reply" or "rating". */
internal fun kindWord(c: MwComment): String = when {
    c.isReply -> "reply"
    c.kind == MwCommentKind.RATING -> "rating"
    else -> "comment"
}
