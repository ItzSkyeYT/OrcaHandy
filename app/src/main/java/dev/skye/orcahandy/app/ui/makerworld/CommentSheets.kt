package dev.skye.orcahandy.app.ui.makerworld

import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.skye.orcahandy.app.makerworld.CommentPictures
import dev.skye.orcahandy.app.makerworld.LocalPictures
import dev.skye.orcahandy.app.makerworld.MakerWorldComments
import dev.skye.orcahandy.app.makerworld.MakerWorldComments.Picture
import dev.skye.orcahandy.app.makerworld.MakerWorldComments.Sheet
import dev.skye.orcahandy.app.makerworld.MakerWorldComments.Target
import dev.skye.orcahandy.app.makerworld.rememberPicture
import dev.skye.orcahandy.app.ui.AppDialog
import dev.skye.orcahandy.app.ui.AppSheet
import dev.skye.orcahandy.app.ui.OrcaIcons
import dev.skye.orcahandy.core.sources.makerworld.MakerWorldWrite
import dev.skye.orcahandy.core.sources.makerworld.MwComment
import dev.skye.orcahandy.core.sources.makerworld.MwCommentKind
import dev.skye.orcahandy.core.sources.makerworld.MwReason
import dev.skye.orcahandy.core.sources.makerworld.MwUser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Whatever [comments] has open over the model page: the composer, a report, a print's stars, or a delete to confirm. */
@Composable
fun CommentSheets(comments: MakerWorldComments) {
    val sheet by comments.sheet.collectAsState()
    when (val s = sheet) {
        null -> Unit
        is Sheet.Write -> key(s) { ComposerSheet(comments, s) }
        is Sheet.Report -> key(s) { ReportSheet(comments, s) }
        is Sheet.Rate -> key(s) { RateSheet(comments, s) }
        is Sheet.Delete -> DeleteCommentDialog(s.c, onDelete = { comments.delete(s) }, onCancel = { comments.close() })
    }
}

// ---- writing ----

@Composable
private fun ComposerSheet(comments: MakerWorldComments, s: Sheet.Write) {
    val start = remember(s) { comments.draftFor(s) }
    var value by remember(s) { mutableStateOf(TextFieldValue(start.text, TextRange(start.text.length))) }
    var picked by remember(s) { mutableStateOf(start.picked) }
    var pictures by remember(s) { mutableStateOf(start.pictures) }
    val working by comments.working.collectAsState()
    val problem by comments.problem.collectAsState()
    fun draft() = MakerWorldComments.Draft(value.text, picked, pictures)
    // "@" and a letter or two: people with that name, once typing pauses (300 ms).
    val mention = remember(value) { if (value.selection.collapsed) MakerWorldWrite.mentionAt(value.text, value.selection.start) else null }
    var people by remember(s) { mutableStateOf<List<MwUser>?>(null) }
    LaunchedEffect(mention?.second) {
        val typed = mention?.second
        if (typed == null) { people = null; return@LaunchedEffect }
        delay(300)
        people = comments.people(typed)
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(MakerWorldWrite.MAX_PICTURES)) { uris ->
        val room = (MakerWorldWrite.MAX_PICTURES - pictures.size).coerceAtLeast(0)
        pictures = pictures + uris.filter { u -> pictures.none { it.local == u } }.take(room).map { Picture(local = it) }
    }
    AppSheet(onDismissRequest = { comments.dismiss(s, draft()) }, whole = true) {
        ComposerContent(
            title = composerTitle(s.target),
            quote = (s.target as? Target.Reply)?.to?.text,
            value = value,
            onValue = { v -> value = if (v.text.length <= MakerWorldWrite.MAX_CHARS) v else v.copy(text = v.text.take(MakerWorldWrite.MAX_CHARS)) },
            pictures = pictures,
            onAdd = { pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
            onRemove = { i -> pictures = pictures.filterIndexed { j, _ -> j != i } },
            people = people,
            onPerson = { u ->
                val m = mention
                if (m != null) {
                    val shown = MakerWorldWrite.shownAs(picked, u.name, u.handle)
                    val (text, cursor) = MakerWorldWrite.withMention(value.text, m.first, value.selection.start, shown)
                    value = TextFieldValue(text, TextRange(cursor))
                    picked = picked.filter { it.handle != u.handle } + MakerWorldWrite.Picked(shown, u.handle)
                }
                people = null
            },
            working = working, problem = problem,
            send = if (s.target is Target.Edit) "Save" else "Post",
            onSend = { comments.post(s, draft()) },
            onCancel = { comments.dismiss(s, draft()) },
        )
    }
}

private fun composerTitle(t: Target): String = when (t) {
    Target.New -> "New comment"
    is Target.Reply -> "Replying to ${t.to.who}"
    is Target.Edit -> "Edit your ${kindWord(t.c)}"
}

/**
 * The composer as shown: what it's for, the words, the pictures with their × and the place to add more (8 at most), then
 * the people for an "@" being typed (just above the keyboard, as its own suggestions are) and Cancel and Post. The words
 * and pictures scroll between the title and the buttons, so Post is always there (a phone on its side, the keyboard up).
 * [working]: on its way, said in words.
 */
@Composable
fun ComposerContent(
    title: String,
    quote: String?,
    value: TextFieldValue,
    onValue: (TextFieldValue) -> Unit,
    pictures: List<Picture>,
    onAdd: (() -> Unit)?,
    onRemove: (Int) -> Unit,
    people: List<MwUser>?,
    onPerson: (MwUser) -> Unit,
    working: String?,
    problem: String?,
    send: String,
    onSend: () -> Unit,
    onCancel: () -> Unit,
    /** Straight into the words (the keyboard up); the look tests draw it without. */
    focus: Boolean = true,
) {
    val words = remember { FocusRequester() }
    if (focus) LaunchedEffect(Unit) { runCatching { words.requestFocus() } }
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 16.dp)) {
        Text(title, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        quote?.takeIf { it.isNotBlank() }?.let {
            Text(
                "“" + it.replace('\n', ' ').take(160) + "”", style = MaterialTheme.typography.bodySmall, color = quiet,
                maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp),
            )
        }
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
            OutlinedTextField(
                value = value, onValueChange = onValue, enabled = working == null,
                placeholder = { Text("Say something… (@ to mention)") },
                minLines = 3, maxLines = 10, shape = RoundedCornerShape(16.dp),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                supportingText = if (value.text.length > MakerWorldWrite.MAX_CHARS - 200) ({ Text("${value.text.length} / ${MakerWorldWrite.MAX_CHARS}") }) else null,
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp).focusRequester(words),
            )
            if (pictures.isNotEmpty() || onAdd != null) PicturesRow(pictures, onAdd.takeIf { working == null }, onRemove.takeIf { working == null })
            problem?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 10.dp)) }
        }
        if (!people.isNullOrEmpty()) People(people, onPerson)
        Buttons(working, send, enabled = value.text.isNotBlank() || pictures.isNotEmpty(), onSend, onCancel)
    }
}

/** The people whose name starts like the "@" being typed, one row to swipe through: a tap puts their name in. */
@Composable
private fun People(people: List<MwUser>, onPerson: (MwUser) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(top = 10.dp).horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        people.take(8).forEach { u ->
            Surface(onClick = { onPerson(u) }, shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.secondaryContainer) {
                Row(Modifier.padding(start = 6.dp, end = 16.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Avatar(u.avatar, u.name, 30)
                    Spacer(Modifier.width(10.dp))
                    Column {
                        Text(u.name, style = MaterialTheme.typography.labelLarge, maxLines = 1)
                        Text("@" + u.handle, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.75f), maxLines = 1)
                    }
                }
            }
        }
    }
}

/** The pictures going with it, each with its ×, and the place to add more while there's room. */
@Composable
private fun PicturesRow(pictures: List<Picture>, onAdd: (() -> Unit)?, onRemove: ((Int) -> Unit)?) {
    Row(Modifier.fillMaxWidth().padding(top = 12.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        pictures.forEachIndexed { i, p -> PictureThumb(p, onRemove?.let { r -> { r(i) } }) }
        if (onAdd != null && pictures.size < MakerWorldWrite.MAX_PICTURES) {
            Surface(onClick = onAdd, shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.size(72.dp)) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                    Icon(OrcaIcons.AddPhoto, contentDescription = "Add pictures", modifier = Modifier.size(22.dp))
                    Text("${pictures.size}/${MakerWorldWrite.MAX_PICTURES}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
                }
            }
        }
    }
}

/** One picture going with it: from MakerWorld (being edited) or from the phone, small, with × to take it out. */
@Composable
private fun PictureThumb(p: Picture, onRemove: (() -> Unit)?) {
    val context = LocalContext.current
    val px = with(LocalDensity.current) { 72.dp.roundToPx() }
    val remote by rememberPicture(LocalPictures.current, p.remote, px)
    val local by produceState<Bitmap?>(null, p.local) {
        val uri = p.local ?: return@produceState
        value = withContext(Dispatchers.IO) { CommentPictures.thumb(context, uri, px) }
    }
    Box(Modifier.size(72.dp)) {
        Box(Modifier.fillMaxSize().clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest)) {
            (remote ?: local)?.let { Image(it.asImageBitmap(), contentDescription = "Picture", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
        }
        if (onRemove != null) Box(
            Modifier.align(Alignment.TopEnd).padding(4.dp).size(24.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.6f))
                .clickable(onClickLabel = "Remove picture", onClick = onRemove),
            contentAlignment = Alignment.Center,
        ) { Icon(OrcaIcons.Close, contentDescription = "Remove", tint = Color.White, modifier = Modifier.size(16.dp)) }
    }
}

/** What's going on (or nothing), Cancel, and the send button, which turns into a spinner while it goes. */
@Composable
private fun Buttons(working: String?, send: String, enabled: Boolean, onSend: () -> Unit, onCancel: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            working.orEmpty(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
        )
        TextButton(onClick = onCancel) { Text(if (working == null) "Cancel" else "Hide") }
        Spacer(Modifier.width(8.dp))
        Button(onClick = onSend, enabled = working == null && enabled) {
            if (working != null) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) else Text(send)
        }
    }
}

// ---- reporting ----

@Composable
private fun ReportSheet(comments: MakerWorldComments, s: Sheet.Report) {
    val reasons by comments.reasons.collectAsState()
    val failed by comments.reasonsFailed.collectAsState()
    val working by comments.working.collectAsState()
    val problem by comments.problem.collectAsState()
    var picked by remember(s) { mutableStateOf<Int?>(null) }
    var words by remember(s) { mutableStateOf("") }
    AppSheet(onDismissRequest = { comments.dismiss(s, null) }, whole = true) {
        ReportContent(
            s.c, reasons, failed, onRetry = { comments.loadReasons() }, picked = picked, onPick = { picked = it },
            words = words, onWords = { words = it.take(500) }, working = working, problem = problem,
            onSend = { picked?.let { comments.sendReport(s, it, words) } }, onCancel = { comments.dismiss(s, null) },
        )
    }
}

/** Why [c] is reported: MakerWorld's own reasons for comments, a few words more if you like, Send. */
@Composable
fun ReportContent(
    c: MwComment,
    reasons: List<MwReason>?,
    failed: Boolean,
    onRetry: () -> Unit,
    picked: Int?,
    onPick: (Int) -> Unit,
    words: String,
    onWords: (String) -> Unit,
    working: String?,
    problem: String?,
    onSend: () -> Unit,
    onCancel: () -> Unit,
) {
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 16.dp)) {
        Text("Report this ${kindWord(c)}", style = MaterialTheme.typography.titleLarge)
        Text(
            "What's wrong with ${c.who}'s ${kindWord(c)}?",
            style = MaterialTheme.typography.bodyMedium, color = quiet, modifier = Modifier.padding(top = 4.dp, bottom = 4.dp),
        )
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
            when {
                reasons != null -> reasons.forEach { r ->
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                            .selectable(selected = picked == r.code, enabled = working == null, role = Role.RadioButton) { onPick(r.code) },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = picked == r.code, onClick = null, modifier = Modifier.padding(start = 8.dp, end = 12.dp))
                        Text(r.name, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(vertical = 12.dp))
                    }
                }
                failed -> Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("MakerWorld's reasons didn't load.", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                    TextButton(onClick = onRetry) { Text("Try again") }
                }
                else -> Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.5.dp) }
            }
            OutlinedTextField(
                value = words, onValueChange = onWords, enabled = working == null,
                placeholder = { Text("Anything to add? (optional)") }, minLines = 2, maxLines = 5, shape = RoundedCornerShape(16.dp),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            )
            problem?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 10.dp)) }
        }
        Buttons(working, "Send", enabled = picked != null, onSend, onCancel)
    }
}

// ---- a print's stars ----

@Composable
private fun RateSheet(comments: MakerWorldComments, s: Sheet.Rate) {
    val start = remember(s) { comments.draftFor(s) }
    var stars by remember(s) { mutableIntStateOf(start.stars) }
    var text by remember(s) { mutableStateOf(start.text) }
    var pictures by remember(s) { mutableStateOf(start.pictures) }
    val working by comments.working.collectAsState()
    val problem by comments.problem.collectAsState()
    fun draft() = MakerWorldComments.Draft(text, emptyList(), pictures, stars)
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(MakerWorldWrite.MAX_PICTURES)) { uris ->
        val room = (MakerWorldWrite.MAX_PICTURES - pictures.size).coerceAtLeast(0)
        pictures = pictures + uris.filter { u -> pictures.none { it.local == u } }.take(room).map { Picture(local = it) }
    }
    AppSheet(onDismissRequest = { comments.dismiss(s, draft()) }, whole = true) {
        RateContent(
            title = if (s.editing != null) "Edit your rating" else "Rate your print",
            profile = s.pending?.profile,
            maxStars = MakerWorldWrite.maxStars(s.printed),
            stars = stars, onStars = { stars = it },
            text = text, onText = { text = it.take(MakerWorldWrite.MAX_CHARS) },
            pictures = pictures,
            onAdd = { pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
            onRemove = { i -> pictures = pictures.filterIndexed { j, _ -> j != i } },
            working = working, problem = problem,
            onSend = { comments.sendRating(s, draft()) }, onCancel = { comments.dismiss(s, draft()) },
        )
    }
}

/**
 * Stars for a print: 1 to 5, or 3 at most when MakerWorld says the print
 * failed, a few words and photos of it if you like, Send.
 */
@Composable
fun RateContent(
    title: String,
    profile: String?,
    maxStars: Int,
    stars: Int,
    onStars: (Int) -> Unit,
    text: String,
    onText: (String) -> Unit,
    pictures: List<Picture>,
    onAdd: (() -> Unit)?,
    onRemove: (Int) -> Unit,
    working: String?,
    problem: String?,
    onSend: () -> Unit,
    onCancel: () -> Unit,
) {
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 16.dp)) {
        Text(title, style = MaterialTheme.typography.titleLarge)
        profile?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = quiet, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp)) }
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
            Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.Center) {
                for (n in 1..5) {
                    val on = n <= stars
                    val allowed = n <= maxStars
                    IconButton(onClick = { onStars(n) }, enabled = allowed && working == null, modifier = Modifier.size(56.dp)) {
                        Icon(
                            if (on) OrcaIcons.Star else OrcaIcons.StarOutline,
                            contentDescription = if (n == 1) "1 star" else "$n stars",
                            tint = when {
                                on -> MaterialTheme.colorScheme.primary
                                allowed -> quiet
                                else -> MaterialTheme.colorScheme.outlineVariant
                            },
                            modifier = Modifier.size(36.dp),
                        )
                    }
                }
            }
            Text(
                when {
                    maxStars < 5 -> "Failed print: 3 stars at most."
                    stars == 0 -> "Tap a star."
                    else -> STAR_WORDS[stars.coerceIn(1, 5) - 1]
                },
                style = MaterialTheme.typography.bodySmall, color = quiet, modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
            OutlinedTextField(
                value = text, onValueChange = onText, enabled = working == null,
                placeholder = { Text("How did it print? (optional)") }, minLines = 3, maxLines = 8, shape = RoundedCornerShape(16.dp),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp).heightIn(min = 96.dp),
            )
            PicturesRow(pictures, onAdd.takeIf { working == null }, onRemove.takeIf { working == null })
            problem?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 10.dp)) }
        }
        Buttons(working, "Send", enabled = stars in 1..maxStars, onSend, onCancel)
    }
}

private val STAR_WORDS = listOf("It didn't go well.", "Not great.", "It's fine.", "Good print.", "Printed perfectly.")

// ---- deleting ----

/** Your own comment, reply or rating gone for good: asked first, saying it can't be undone. */
@Composable
fun DeleteCommentDialog(c: MwComment, onDelete: () -> Unit, onCancel: () -> Unit) {
    AppDialog(
        onDismissRequest = onCancel,
        title = { Text(deleteTitle(c)) },
        text = { Text(deleteText(c)) },
        confirmButton = { TextButton(onClick = onDelete) { Text("Delete", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onClick = onCancel) { Text("Cancel") } },
    )
}

internal fun deleteTitle(c: MwComment): String = "Delete your ${kindWord(c)}?"

@Suppress("UNUSED_PARAMETER")
internal fun deleteText(c: MwComment): String = "This can't be undone."
