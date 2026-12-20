package dev.skye.orcahandy.app.ui.slicer3d

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import dev.skye.orcahandy.app.ui.AppDialog
import dev.skye.orcahandy.app.ui.AppSwitch
import dev.skye.orcahandy.app.ui.OrcaIcons
import dev.skye.orcahandy.core.slicer.scene.ArrangeSettings
import kotlin.math.roundToInt

/**
 * OrcaSlicer's arrange options (its arrange menu, GLCanvas3D::_render_arrange_menu: "Spacing" from 0 to 100 mm where "0
 * means auto spacing", "Auto rotate for arrangement", Arrange and Reset), with printing one object at a time beside them,
 * since the spacing follows it. Orca keeps one set of options for each way of printing, and so does this:
 * [settings] are the ones for the way the plate prints now.
 */
@Composable
fun ArrangeOptionsDialog(
    byObject: Boolean,
    settings: ArrangeSettings,
    /** The gap [settings] come to on this plate (Orca's automatic one when the spacing is 0); null: not known. */
    gap: Float?,
    /** Printing by object: the print head's reach round each object, the least gap there can be. */
    reach: Float?,
    onByObject: (Boolean) -> Unit,
    onSettings: (ArrangeSettings) -> Unit,
    onArrange: () -> Unit,
    onDismiss: () -> Unit,
) {
    var spacing by remember(settings.distance, byObject) { mutableFloatStateOf(settings.distance) }
    AppDialog(
        onDismissRequest = onDismiss,
        title = { Text("Arrange") },
        text = { ArrangeOptionsBody(byObject, settings, spacing, { spacing = it }, gap, reach, onByObject, onSettings) },
        confirmButton = { Button(onClick = { onSettings(settings.copy(distance = spacing)); onArrange() }) { Text("Arrange") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

/** What [ArrangeOptionsDialog] holds: the print order switch, the spacing with what it comes to, turning, and Reset. */
@Composable
fun ArrangeOptionsBody(
    byObject: Boolean,
    settings: ArrangeSettings,
    /** The slider's place while it moves. */
    spacing: Float,
    onSpacing: (Float) -> Unit,
    gap: Float?,
    reach: Float?,
    onByObject: (Boolean) -> Unit,
    onSettings: (ArrangeSettings) -> Unit,
) {
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        SwitchLine(
            title = "One object at a time",
            detail = if (byObject) (reach?.let { "Each finished before the next, ${mm(it)} apart." } ?: "Each finished before the next.")
            else "Off: all print together, layer by layer.",
            checked = byObject,
            onChange = onByObject,
        )
        HorizontalDivider(Modifier.padding(vertical = 4.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Spacing", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            Text(spacingWords(spacing, gap, reach), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
        }
        Slider(
            value = spacing,
            onValueChange = { onSpacing(it.roundToInt().toFloat()) },
            onValueChangeFinished = { onSettings(settings.copy(distance = spacing)) },
            valueRange = 0f..ArrangeSettings.MAX_DISTANCE,
        )
        Text(
            if (byObject) "At least the print head's reach${reach?.let { ", ${mm(it)}" }.orEmpty()}. 0: automatic."
            else "0: automatic.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        HorizontalDivider(Modifier.padding(vertical = 4.dp))
        SwitchLine(
            title = "Turn objects to fit",
            detail = "Fits more on the plate.",
            checked = settings.rotate,
            onChange = { onSettings(settings.copy(rotate = it)) },
        )
        val start = dev.skye.orcahandy.app.slicer.ArrangeChoices.defaults(byObject)
        if (settings != start) {
            TextButton(onClick = { onSettings(start) }) { Text("Back to the defaults") }
        }
    }
}

/** "Auto · 2 mm", "12 mm", by object under the reach "40 → 72 mm". */
internal fun spacingWords(spacing: Float, gap: Float?, reach: Float?): String = when {
    spacing <= 0f -> "Auto" + (gap?.let { " · ${mm(it)}" }.orEmpty())
    reach != null && spacing < reach -> "${mm(spacing)} → ${mm(reach)}"
    else -> mm(spacing)
}

/** "2 mm", "32.5 mm": to a tenth, without a trailing ".0". */
private fun mm(v: Float): String {
    val tenths = (v * 10f).roundToInt()
    return if (tenths % 10 == 0) "${tenths / 10} mm" else "${tenths / 10}.${kotlin.math.abs(tenths % 10)} mm"
}

@Composable
private fun SwitchLine(title: String, detail: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .toggleable(value = checked, role = Role.Switch, onValueChange = onChange)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(12.dp))
        AppSwitch(checked = checked, onCheckedChange = null)
    }
}

/**
 * A word over the plate after Arrange (how far apart it put them) with the way to its options, or about the purge tower
 * when it's tapped; [onOptions] null: just the words.
 */
@Composable
fun ArrangeNote(text: String, onOptions: (() -> Unit)?, modifier: Modifier = Modifier) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.inverseSurface.copy(alpha = 0.9f),
        contentColor = MaterialTheme.colorScheme.inverseOnSurface,
        modifier = modifier.then(if (onOptions != null) Modifier.clickable(role = Role.Button, onClick = onOptions) else Modifier),
    ) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(text, style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f, fill = false))
            if (onOptions != null) {
                Spacer(Modifier.width(10.dp))
                // The theme has no inverse primary of its own (Material's purple): bold in the pill's own colour.
                Text("Options", style = MaterialTheme.typography.labelLarge, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                Icon(OrcaIcons.ChevronRight, contentDescription = null, modifier = Modifier.size(18.dp))
            }
        }
    }
}

/**
 * The purge tower stands on [objects]: said in the error colours for as long as it does, as OrcaSlicer warns about it
 * ("Prime tower is too close to others, and collisions may be caused.") before slicing.
 */
@Composable
fun TowerWarning(objects: List<String>, modifier: Modifier = Modifier) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        modifier = modifier,
    ) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(OrcaIcons.Warning, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(towerWarningWords(objects), style = MaterialTheme.typography.labelLarge)
        }
    }
}

/** "Purge tower overlaps Wing. Move it." */
internal fun towerWarningWords(objects: List<String>): String {
    val names = when (objects.size) {
        1 -> objects[0]
        2 -> "${objects[0]} and ${objects[1]}"
        else -> "${objects[0]}, ${objects[1]} and ${objects.size - 2} more"
    }
    return "Purge tower overlaps $names. Move it."
}

/** What an arrange did, in a few words: "Arranged 6 mm apart", "One at a time, 72 mm apart · 1 to a new plate". */
internal fun arrangedWords(gap: Float, byObject: Boolean, toNewPlates: Int): String =
    (if (byObject) "One at a time, ${mm(gap)} apart" else "Arranged ${mm(gap)} apart") +
        if (toNewPlates > 0) " · $toNewPlates to a new plate" else ""
