package dev.skye.orcahandy.app.ui.makerworld

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.add
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SecondaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.skye.orcahandy.app.makerworld.LocalPictures
import dev.skye.orcahandy.app.makerworld.MakerWorldAccount
import dev.skye.orcahandy.app.makerworld.NoticeStore
import dev.skye.orcahandy.app.makerworld.rememberPicture
import dev.skye.orcahandy.app.ui.LocalTabBarSpace
import dev.skye.orcahandy.app.ui.LocalTabRailSpace
import dev.skye.orcahandy.app.ui.OrcaIcons

/** Your MakerWorld notifications, by kind; one about a model opens it. Opening a kind marks it read, as the site does. */
@Composable
fun MakerWorldNotices(store: NoticeStore, onBack: () -> Unit, onModel: (Long) -> Unit) {
    val kinds = MakerWorldAccount.Notice.entries
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val lists by store.lists.collectAsState()
    val failed by store.failed.collectAsState()
    val kind = kinds[tab]
    LaunchedEffect(kind) { store.open(kind) }
    // The bell's count at once here (unasked it waits up to 6 hours).
    LaunchedEffect(Unit) { store.count(force = true) }
    val room = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal).add(WindowInsets(left = LocalTabRailSpace.current))
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface).windowInsetsPadding(room)) {
        Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 12.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(OrcaIcons.ArrowBack, contentDescription = "Back") }
            Text("Notifications", style = MaterialTheme.typography.titleLarge)
        }
        SecondaryTabRow(selectedTabIndex = tab, containerColor = Color.Transparent) {
            kinds.forEachIndexed { i, k -> Tab(selected = i == tab, onClick = { tab = i }, text = { Text(k.title) }) }
        }
        val list = lists[kind]
        when {
            kind in failed && list == null -> Text(
                "Couldn't reach MakerWorld. Signed in?", style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(24.dp),
            )
            list == null -> Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 3.dp) }
            list.isEmpty() -> Text("Nothing here.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(24.dp))
            else -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp + LocalTabBarSpace.current)) {
                items(list, key = { it.id }) { n -> NoticeRow(n) { n.designId?.let(onModel) } }
            }
        }
    }
}

@Composable
private fun NoticeRow(n: MakerWorldAccount.NoticeItem, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(enabled = n.designId != null, onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Avatar(n.avatar, n.who ?: "M", 36)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            n.who?.let { Text(it, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            Text(n.text, style = MaterialTheme.typography.bodyMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
            n.about?.let { Text("on $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            n.time?.let { Text(whenText(it), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        n.picture?.let { url ->
            Spacer(Modifier.width(12.dp))
            val px = with(LocalDensity.current) { 56.dp.roundToPx() }
            val picture by rememberPicture(LocalPictures.current, url, px)
            Box(Modifier.size(56.dp).clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest)) {
                picture?.let { Image(it.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
            }
        }
        if (n.unread) {
            Spacer(Modifier.width(8.dp))
            Box(Modifier.size(8.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary))
        }
    }
}

/** "3 hours ago", "Nov 2025", from MakerWorld's ISO times. */
private fun whenText(iso: String): String = runCatching {
    val t = java.time.Instant.parse(iso)
    val ago = java.time.Duration.between(t, java.time.Instant.now())
    when {
        ago.toMinutes() < 60 -> "${ago.toMinutes().coerceAtLeast(1)} min ago"
        ago.toHours() < 24 -> "${ago.toHours()} h ago"
        ago.toDays() < 30 -> "${ago.toDays()} days ago"
        else -> java.time.format.DateTimeFormatter.ofPattern("MMM yyyy", java.util.Locale.ENGLISH).format(t.atZone(java.time.ZoneId.systemDefault()))
    }
}.getOrDefault(iso.take(10))
