@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package dev.skye.orcahandy.app.ui

import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.graphics.Color
import androidx.compose.material3.Surface
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.ListItem
import androidx.compose.material3.IconButton
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import dev.skye.orcahandy.core.camera.CameraConfig
import dev.skye.orcahandy.core.camera.CustomCamera

/**
 * One printer's camera choices, ready to drop into a per-printer settings
 * screen: which camera opens first, the printer's own extra cameras, and which
 * shared groups it shows. [onChange] receives a function that edits the whole
 * [CameraConfig] (the app saves the result).
 */
@Composable
fun PrinterCamerasSection(
    printerId: String,
    printerName: String,
    config: CameraConfig,
    onChange: ((CameraConfig) -> CameraConfig) -> Unit,
    modifier: Modifier = Modifier,
    /** The "Cameras" heading; off where the printer's name already heads the section. */
    showHeader: Boolean = true,
) {
    var editing by remember { mutableStateOf<CustomCamera?>(null) }
    var adding by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<CustomCamera?>(null) }
    var choosingStart by remember { mutableStateOf(false) }
    val prefs = config.prefsFor(printerId)
    val deck = config.deckFor(printerId)
    val own = config.camerasOfPrinter(printerId)
    fun entryName(index: Int) = deck.entries.getOrNull(index)?.let { entry ->
        (entry.camera?.name ?: "$printerName's own camera") + (entry.groupName?.let { " ($it)" } ?: "")
    }.orEmpty()

    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (showHeader) SettingsHeader("Cameras")
        SettingsGroup {
            SettingsRow(OrcaIcons.Videocam, "$printerName's own camera", "Built into the printer")
            own.forEachIndexed { index, camera ->
                CameraRow(
                    camera = camera,
                    onEdit = { editing = camera },
                    onDelete = { deleting = camera },
                    onMoveUp = if (index > 0) ({ onChange { it.movedCamera(camera.id, -1) } }) else null,
                    onMoveDown = if (index < own.lastIndex) ({ onChange { it.movedCamera(camera.id, +1) } }) else null,
                )
            }
            SettingsRow(OrcaIcons.Add, "Add a camera", "A spare phone, or any camera", onClick = { adding = true })
        }
        // Only worth asking with a choice to make.
        if (deck.entries.size > 1) {
            SettingsGroup(Modifier.padding(top = 8.dp)) {
                SettingsRow(OrcaIcons.Home, "Opens on", entryName(deck.startIndex), onClick = { choosingStart = true })
            }
        }
        // Groups stay out of sight until there is one.
        if (config.groups.isNotEmpty()) {
            SettingsHeader("Also shows")
            SettingsGroup {
                config.groups.forEach { group ->
                    val count = config.camerasInGroup(group.id).size
                    SettingsSwitchRow(
                        OrcaIcons.ViewTiles,
                        group.name,
                        if (count == 1) "1 shared camera" else "$count shared cameras",
                        checked = group.id in prefs.groupIds,
                    ) { on ->
                        onChange {
                            val old = it.prefsFor(printerId)
                            it.withPrinterPrefs(old.copy(groupIds = if (on) old.groupIds + group.id else old.groupIds - group.id))
                        }
                    }
                }
            }
        }
    }

    if (choosingStart) {
        ChoiceDialog(
            title = "Opens on",
            choices = deck.entries.indices.map { it to entryName(it) },
            selected = deck.startIndex,
            onSelect = { index ->
                choosingStart = false
                val entry = deck.entries[index]
                onChange { it.withPrinterPrefs(it.prefsFor(printerId).copy(defaultCameraId = entry.camera?.id)) }
            },
            onDismiss = { choosingStart = false },
        )
    }

    // This printer, or one of the shared groups (once there are any), to move a camera there.
    val owners = ownerChoices(listOf(CameraPrinter(printerId, printerName)), config.groups)
    if (adding) {
        AddCameraFlow(
            owner = CameraOwner(printerId = printerId),
            owners = owners,
            onSave = { camera ->
                adding = false
                onChange { it.withCamera(camera) }
            },
            onDismiss = { adding = false },
        )
    }
    editing?.let { camera ->
        CameraEditorDialog(
            initial = camera,
            owner = CameraOwner(printerId = printerId),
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

/** One extra camera as a settings row: a small picture, its name and kind, and one menu for the rest. */
@Composable
internal fun CameraRow(
    camera: CustomCamera,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onMoveUp: (() -> Unit)?,
    onMoveDown: (() -> Unit)?,
) {
    var menu by remember { mutableStateOf(false) }
    ListItem(
        headlineContent = { Text(camera.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supportingContent = {
            Text(if (camera.isOrcaHandyCam) "OrcaHandy Cam" else camera.summary(), maxLines = 1, overflow = TextOverflow.Ellipsis)
        },
        leadingContent = {
            Surface(
                shape = MaterialTheme.shapes.small,
                color = MaterialTheme.colorScheme.surfaceContainerLowest,
                modifier = Modifier.size(width = 64.dp, height = 36.dp),
            ) {
                CameraPreviewImage(key = "row:${camera.id}:${camera.hashCode()}", source = CameraSource.Custom(camera), intervalMs = 10_000)
            }
        },
        trailingContent = {
            Box {
                Named("More for ${camera.name}") { IconButton(onClick = { menu = true }) { Icon(OrcaIcons.MoreVert, contentDescription = "More for ${camera.name}") } }
                AppMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text("Edit") }, onClick = { menu = false; onEdit() })
                    onMoveUp?.let { up -> DropdownMenuItem(text = { Text("Move up") }, onClick = { menu = false; up() }) }
                    onMoveDown?.let { down -> DropdownMenuItem(text = { Text("Move down") }, onClick = { menu = false; down() }) }
                    DropdownMenuItem(
                        text = { Text("Delete", color = MaterialTheme.colorScheme.error) },
                        onClick = { menu = false; onDelete() },
                    )
                }
            }
        },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier.clickable(onClick = onEdit),
    )
}
