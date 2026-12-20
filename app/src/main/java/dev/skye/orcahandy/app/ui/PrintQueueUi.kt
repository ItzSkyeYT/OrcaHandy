package dev.skye.orcahandy.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.skye.orcahandy.app.OrcaHandyApplication
import dev.skye.orcahandy.app.queueName
import dev.skye.orcahandy.core.CloudPrintMode
import dev.skye.orcahandy.core.JobFile
import dev.skye.orcahandy.core.QueuedPrint

/** A request from outside the page (the finished print's notification) to start a printer's next print. */
internal object QueueRequests {
    val startNext = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
}

/** Undo offers from parts of the app without the view model (the queue card); the app shows them. */
internal object UndoBar {
    val messages = kotlinx.coroutines.flow.MutableSharedFlow<dev.skye.orcahandy.app.PrintersViewModel.UndoMessage>(extraBufferCapacity = 4)

    fun offer(text: String, undo: () -> Unit) {
        messages.tryEmit(dev.skye.orcahandy.app.PrintersViewModel.UndoMessage(text, undo))
    }
}

/**
 * Issue #26: the printer's queue on its page. Prints wait in order; move or remove any. "Start next"
 * asks first whether the plate is clear (never by itself), then the usual start dialog. A print leaves
 * the queue once the printer is printing it (PrintNotifier), so a refused start keeps its place.
 */
@Composable
internal fun PrintQueueCard(
    printerId: String,
    printerName: String,
    canStart: Boolean,
    filament: dev.skye.orcahandy.core.FilamentStatus? = null,
    onStart: (JobFile, StartChoice) -> Unit,
) {
    val store = (LocalContext.current.applicationContext as OrcaHandyApplication).container.printQueue
    val queue by store.queue.collectAsState()
    val items = queue.of(printerId)
    var askPlate by rememberSaveable { mutableStateOf(false) }
    var starting by rememberSaveable { mutableStateOf<String?>(null) }
    val requested by QueueRequests.startNext.collectAsState()
    val context = LocalContext.current
    // The notification's Start next: taken here even when the queue is empty, so it can't pop up later;
    // asks only when the printer can start now (an old notification can be tapped mid-print).
    androidx.compose.runtime.LaunchedEffect(requested) {
        if (requested == printerId) {
            QueueRequests.startNext.value = null
            when {
                items.isEmpty() -> android.widget.Toast.makeText(context, "The queue is empty.", android.widget.Toast.LENGTH_SHORT).show()
                !canStart -> android.widget.Toast.makeText(context, "$printerName can't start a print right now.", android.widget.Toast.LENGTH_LONG).show()
                else -> askPlate = true
            }
        }
    }
    if (items.isEmpty()) return
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(Modifier.padding(vertical = 8.dp)) {
            Row(Modifier.padding(start = 16.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (items.size == 1) "1 print waiting" else "${items.size} prints waiting",
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                )
                FilledTonalButton(onClick = { askPlate = true }, enabled = canStart) { Text("Start next") }
            }
            items.forEachIndexed { index, item ->
                if (index > 0) HorizontalDivider(Modifier.padding(start = 16.dp, end = 16.dp))
                QueueRow(
                    item,
                    position = index + 1,
                    first = index == 0,
                    last = index == items.lastIndex,
                    onUp = { store.update { it.move(item.id, -1) } },
                    onDown = { store.update { it.move(item.id, 1) } },
                    onRemove = {
                        val at = queue.items.indexOfFirst { it.id == item.id }
                        store.update { it.remove(item.id) }
                        UndoBar.offer("${queueName(item.fileName)} taken off the queue") { store.update { it.restore(item, at) } }
                    },
                )
            }
        }
    }
    val next = items.first()
    if (askPlate) {
        AppDialog(
            onDismissRequest = { askPlate = false },
            title = { Text("Is the plate clear?") },
            text = { Text("${queueName(next.fileName)} prints next on $printerName.") },
            confirmButton = {
                TextButton(onClick = {
                    askPlate = false
                    starting = next.id
                }, enabled = canStart) { Text("It's clear") }
            },
            dismissButton = { TextButton(onClick = { askPlate = false }) { Text("Not yet") } },
        )
    }
    starting?.let { id ->
        val item = items.firstOrNull { it.id == id }
        if (item == null) {
            starting = null
        } else {
            StartPrintScreen(
                printerId = printerId,
                printerName = printerName,
                file = item.jobFile,
                filament = filament,
                onDismiss = { starting = null },
                onStart = { choice ->
                    starting = null
                    onStart(item.jobFile, choice)
                },
            )
        }
    }
}

@Composable
private fun QueueRow(item: QueuedPrint, position: Int, first: Boolean, last: Boolean, onUp: () -> Unit, onDown: () -> Unit, onRemove: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("$position", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(16.dp))
        Text(queueName(item.fileName), style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        Row(horizontalArrangement = Arrangement.spacedBy(0.dp)) {
            Named("Move ${queueName(item.fileName)} earlier") { IconButton(onClick = onUp, enabled = !first) { Icon(OrcaIcons.ArrowUp, contentDescription = "Move ${queueName(item.fileName)} earlier") } }
            Named("Move ${queueName(item.fileName)} later") { IconButton(onClick = onDown, enabled = !last) { Icon(OrcaIcons.ArrowDown, contentDescription = "Move ${queueName(item.fileName)} later") } }
            Named("Take ${queueName(item.fileName)} out of the queue") { IconButton(onClick = onRemove) { Icon(OrcaIcons.Close, contentDescription = "Take ${queueName(item.fileName)} out of the queue") } }
        }
    }
}

/** Adds [file] to [printerId]'s queue. */
internal fun queueFile(context: android.content.Context, printerId: String, file: JobFile) {
    val store = (context.applicationContext as OrcaHandyApplication).container.printQueue
    if (store.queue.value.items.size >= dev.skye.orcahandy.core.PrintQueue.MAX_ITEMS) {
        android.widget.Toast.makeText(context, "The queue is full (${dev.skye.orcahandy.core.PrintQueue.MAX_ITEMS} prints).", android.widget.Toast.LENGTH_SHORT).show()
        return
    }
    store.update {
        it.add(
            QueuedPrint(
                id = java.util.UUID.randomUUID().toString(),
                printerId = printerId,
                fileId = file.id,
                fileName = file.name,
                sizeBytes = file.sizeBytes,
                addedAtEpochMs = System.currentTimeMillis(),
            ),
        )
    }
}
