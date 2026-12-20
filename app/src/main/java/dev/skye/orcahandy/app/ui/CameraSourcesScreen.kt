@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package dev.skye.orcahandy.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.skye.orcahandy.core.camera.CameraConfig
import dev.skye.orcahandy.core.camera.CameraGroup
import dev.skye.orcahandy.core.camera.CustomCamera
import java.util.UUID

/** A printer as the camera screens need it: its id and its name. */
data class CameraPrinter(val id: String, val name: String)

/**
 * Where the user manages extra cameras: groups (create, rename, reorder,
 * delete), the cameras in them, and, for each printer, its own cameras, the
 * groups it shows and the camera it opens on. Each camera card shows a preview
 * that refreshes every few seconds.
 *
 * Plain parameters only: [onChange] gets a function that edits the whole
 * [CameraConfig]; the caller saves what it returns.
 */
@Composable
fun CameraSourcesScreen(
    config: CameraConfig,
    printers: List<CameraPrinter>,
    onChange: ((CameraConfig) -> CameraConfig) -> Unit,
    onBack: () -> Unit,
) {
    var newGroup by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<CameraGroup?>(null) }
    var deletingGroup by remember { mutableStateOf<CameraGroup?>(null) }
    var addingTo by remember { mutableStateOf<CameraGroup?>(null) }
    var editing by remember { mutableStateOf<CustomCamera?>(null) }
    var deleting by remember { mutableStateOf<CustomCamera?>(null) }

    SettingsPage(title = "Cameras", onBack = onBack, maxWidth = 720.dp) {
        item(key = "about") {
            SettingsNote(
                "RTSP, RTSPS, MJPEG, snapshot or HLS. Previews aren't live.",
            )
        }
        item(key = "groups-header") { SettingsHeader("Groups") }
        if (config.groups.isEmpty()) {
            item(key = "no-groups-note") {
                SettingsNote("No groups yet. Any printer can show a group.")
            }
        }
        items(config.groups, key = { "group-${it.id}" }) { group ->
            Box(Modifier.padding(bottom = 8.dp)) {
                GroupCard(
                    group = group,
                    config = config,
                    first = config.groups.first() == group,
                    last = config.groups.last() == group,
                    onMove = { by -> onChange { it.movedGroup(group.id, by) } },
                    onRename = { renaming = group },
                    onDelete = { deletingGroup = group },
                    onAddCamera = { addingTo = group },
                    onEditCamera = { editing = it },
                    onDeleteCamera = { deleting = it },
                    onMoveCamera = { camera, by -> onChange { it.movedCamera(camera.id, by) } },
                )
            }
        }
        // "note" keeps it with what's above it when the page goes in two columns.
        item(key = "new-group-note") {
            FilledTonalButton(onClick = { newGroup = true }, modifier = Modifier.padding(start = 16.dp, top = 4.dp)) {
                Icon(OrcaIcons.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Text("New group", modifier = Modifier.padding(start = 8.dp))
            }
        }
        if (printers.isNotEmpty()) item(key = "printers-header") { SettingsHeader("Printers") }
        items(printers, key = { "printer-${it.id}" }) { printer ->
            Card(
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                shape = MaterialTheme.shapes.extraLarge,
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            ) {
                Column(Modifier.padding(16.dp)) {
                    Text(printer.name, style = MaterialTheme.typography.titleMediumEmphasized)
                    // The same section the per-printer settings screen can show.
                    PrinterCamerasSection(printer.id, printer.name, config, onChange, showHeader = false)
                }
            }
        }
    }

    if (newGroup) {
        NameDialog(
            title = "New group",
            initial = "",
            confirm = "Create",
            onConfirm = { name ->
                newGroup = false
                onChange { it.withGroup(CameraGroup(UUID.randomUUID().toString(), name)) }
            },
            onDismiss = { newGroup = false },
        )
    }
    renaming?.let { group ->
        NameDialog(
            title = "Rename group",
            initial = group.name,
            confirm = "Rename",
            onConfirm = { name ->
                renaming = null
                onChange { it.withGroup(group.copy(name = name)) }
            },
            onDismiss = { renaming = null },
        )
    }
    deletingGroup?.let { group ->
        val count = config.camerasInGroup(group.id).size
        ConfirmDeleteDialog(
            title = "Delete ${group.name}?",
            body = if (count == 0) "The group is removed." else "Its $count ${if (count == 1) "camera" else "cameras"} and their passwords go too.",
            onConfirm = {
                deletingGroup = null
                onChange { it.withoutGroup(group.id) }
            },
            onDismiss = { deletingGroup = null },
        )
    }
    val owners = ownerChoices(printers, config.groups)
    addingTo?.let { group ->
        AddCameraFlow(
            owner = CameraOwner(groupId = group.id),
            owners = owners,
            onSave = { camera ->
                addingTo = null
                onChange { it.withCamera(camera) }
            },
            onDismiss = { addingTo = null },
        )
    }
    editing?.let { camera ->
        CameraEditorDialog(
            initial = camera,
            owner = CameraOwner(groupId = camera.groupId, printerId = camera.printerId),
            onSave = { saved ->
                editing = null
                onChange { it.withCamera(saved) }
            },
            onDismiss = { editing = null },
            owners = owners,
        )
    }
    deleting?.let { camera ->
        ConfirmDeleteDialog(
            title = "Delete ${camera.name}?",
            body = "Its saved password goes too.",
            onConfirm = {
                deleting = null
                onChange { it.withoutCamera(camera.id) }
            },
            onDismiss = { deleting = null },
        )
    }
}

@Composable
private fun GroupCard(
    group: CameraGroup,
    config: CameraConfig,
    first: Boolean,
    last: Boolean,
    onMove: (Int) -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    onAddCamera: () -> Unit,
    onEditCamera: (CustomCamera) -> Unit,
    onDeleteCamera: (CustomCamera) -> Unit,
    onMoveCamera: (CustomCamera, Int) -> Unit,
) {
    val cameras = config.camerasInGroup(group.id)
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(Modifier.padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(group.name, style = MaterialTheme.typography.titleMediumEmphasized, modifier = Modifier.weight(1f))
                if (!first) Named("Move ${group.name} up") { IconButton(onClick = { onMove(-1) }) { Icon(OrcaIcons.ArrowUp, contentDescription = "Move ${group.name} up") } }
                if (!last) Named("Move ${group.name} down") { IconButton(onClick = { onMove(+1) }) { Icon(OrcaIcons.ArrowDown, contentDescription = "Move ${group.name} down") } }
                Named("Rename ${group.name}") { IconButton(onClick = onRename) { Icon(OrcaIcons.Edit, contentDescription = "Rename ${group.name}") } }
                Named("Delete ${group.name}") { IconButton(onClick = onDelete) { Icon(OrcaIcons.Delete, contentDescription = "Delete ${group.name}") } }
            }
            Column(Modifier.padding(end = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                cameras.forEachIndexed { index, camera ->
                    CameraSourceCard(
                        camera = camera,
                        onEdit = { onEditCamera(camera) },
                        onDelete = { onDeleteCamera(camera) },
                        onMoveUp = if (index > 0) ({ onMoveCamera(camera, -1) }) else null,
                        onMoveDown = if (index < cameras.lastIndex) ({ onMoveCamera(camera, +1) }) else null,
                    )
                }
                TextButton(onClick = onAddCamera) {
                    Icon(OrcaIcons.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text("Add a camera", modifier = Modifier.padding(start = 8.dp))
                }
            }
        }
    }
}
