package dev.skye.orcahandy.app.ui.makerworld

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.skye.orcahandy.app.makerworld.MwCollection
import dev.skye.orcahandy.app.makerworld.SavedModels
import dev.skye.orcahandy.app.ui.AppSheet
import dev.skye.orcahandy.core.sources.makerworld.MwCard
import kotlinx.coroutines.launch

/**
 * "Save to": your MakerWorld collections with the ones [card] is in ticked (none yet: the default, as the site does), Done
 * puts it in exactly those. Can't reach MakerWorld:
 * kept on the phone instead, to go up later.
 */
@Composable
fun SaveSheet(card: MwCard, store: SavedModels, onSaved: (Boolean) -> Unit, onClose: () -> Unit) {
    var collections by remember { mutableStateOf<List<MwCollection>?>(null) }
    var before by remember { mutableStateOf<List<Long>?>(null) }
    var ticked by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var loading by remember { mutableStateOf(true) }
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    // A new collection, typed right here (saved models go into folders).
    var naming by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var creating by remember { mutableStateOf(false) }
    var createFailed by remember { mutableStateOf(false) }
    LaunchedEffect(card.id) {
        val list = store.loadCollections()
        val now = if (list != null) store.collectionsOf(card.id) else null
        collections = list
        before = now
        ticked = when {
            now == null -> emptySet()
            now.isNotEmpty() -> now.toSet()
            else -> setOfNotNull(list?.firstOrNull { it.isDefault }?.id ?: list?.firstOrNull()?.id)
        }
        loading = false
    }
    // Open all the way, the list scrolling between the title and the buttons, so Save is always there (on a phone on
    // its side the buttons were below the edge).
    AppSheet(onDismissRequest = onClose, whole = true) {
        Column(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, bottom = 16.dp)) {
            Text("Save to", style = MaterialTheme.typography.titleLarge)
            Text(card.title, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, modifier = Modifier.padding(top = 2.dp, bottom = 8.dp))
            val list = collections
            when {
                loading -> Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 3.dp) }
                list == null || before == null -> {
                    Text(
                        "Couldn't reach MakerWorld. Signed in?",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Row(Modifier.fillMaxWidth().padding(top = 16.dp), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = onClose) { Text("Cancel") }
                        Spacer(Modifier.width(8.dp))
                        Button(onClick = { if (!store.isSaved(card.id)) store.toggle(card); onSaved(true); onClose() }) { Text("Keep on this phone") }
                    }
                }
                else -> {
                    LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false)) {
                        items(list, key = { it.id }) { c ->
                            Row(
                                Modifier.fillMaxWidth().clickable { ticked = if (c.id in ticked) ticked - c.id else ticked + c.id }.padding(vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Checkbox(checked = c.id in ticked, onCheckedChange = { on -> ticked = if (on) ticked + c.id else ticked - c.id })
                                Column(Modifier.weight(1f)) {
                                    Text(c.title, style = MaterialTheme.typography.bodyLarge)
                                    Text(
                                        listOfNotNull("${c.count} models", "Default".takeIf { c.isDefault }, "Private".takeIf { c.private }).joinToString(" · "),
                                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                        item(key = "new") {
                            if (!naming) {
                                TextButton(onClick = { naming = true; createFailed = false }) {
                                    androidx.compose.material3.Icon(dev.skye.orcahandy.app.ui.OrcaIcons.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(8.dp))
                                    Text("New collection")
                                }
                            } else Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                androidx.compose.material3.OutlinedTextField(
                                    value = name, onValueChange = { name = it.take(32) }, singleLine = true,
                                    placeholder = { Text("Name", maxLines = 1) },
                                    modifier = Modifier.weight(1f),
                                )
                                Spacer(Modifier.width(8.dp))
                                Button(enabled = !creating && name.isNotBlank(), onClick = {
                                    creating = true
                                    createFailed = false
                                    scope.launch {
                                        val made = store.createCollection(name)
                                        creating = false
                                        if (made == null) createFailed = true else {
                                            collections = (collections ?: emptyList()) + made
                                            ticked = ticked + made.id
                                            naming = false
                                            name = ""
                                        }
                                    }
                                }) { if (creating) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) else Text("Create") }
                            }
                        }
                    }
                    if (createFailed) Text("Couldn't create it. Try again?", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 4.dp))
                    if (failed) Text("MakerWorld didn't take it. Try again?", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 4.dp))
                    val changed = ticked != before.orEmpty().toSet()
                    Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = onClose) { Text("Cancel") }
                        Spacer(Modifier.width(8.dp))
                        Button(enabled = !saving && changed, onClick = {
                            saving = true
                            failed = false
                            scope.launch {
                                val ok = store.setIn(card, list.map { it.id }.filter { it in ticked }, before.orEmpty())
                                saving = false
                                if (ok) { onSaved(ticked.isNotEmpty()); onClose() } else failed = true
                            }
                        }) {
                            if (saving) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                            else Text(if (ticked.isEmpty() && before.orEmpty().isNotEmpty()) "Remove" else "Save")
                        }
                    }
                }
            }
        }
    }
}
