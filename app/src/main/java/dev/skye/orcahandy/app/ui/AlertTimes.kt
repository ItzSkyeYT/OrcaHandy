package dev.skye.orcahandy.app.ui

import androidx.compose.ui.draw.drawBehind
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.skye.orcahandy.core.camera.AlertSchedule

private val DAY_WORDS = listOf("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday")

/**
 * When a Cam's motion alerts are on: always, or at set times, each with its days and its from and to. Used on the camera
 * wall's motion alerts sheet and in the Cam's editor.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AlertTimes(schedule: AlertSchedule?, onChange: (AlertSchedule?) -> Unit) {
    Column(Modifier.animateContentSize(Springs.soft()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ChoicePills(listOf("Always", "At set times"), if (schedule == null) 0 else 1, { i ->
            if (i == 0) onChange(null) else if (schedule == null) onChange(AlertSchedule.DEFAULT)
        })
        if (schedule == null) {
            Note("Whenever the printer is idle.")
            return@Column
        }
        schedule.times.forEachIndexed { i, time ->
            fun put(new: AlertSchedule.Time) = onChange(AlertSchedule(schedule.times.toMutableList().also { it[i] = new }))
            TimeCard(
                time = time,
                onChange = ::put,
                onRemove = if (schedule.times.size > 1) ({ onChange(AlertSchedule(schedule.times.filterIndexed { n, _ -> n != i })) }) else null,
            )
        }
        // A pill like From and To, so it reads as a button.
        OutlinedButton(onClick = { onChange(AlertSchedule(schedule.times + nextTime(schedule))) }) {
            Icon(OrcaIcons.Add, contentDescription = null, modifier = Modifier.size(18.dp))
            Text("Add another time", Modifier.padding(start = 8.dp))
        }
        val now = java.time.Instant.now().atZone(java.time.ZoneId.systemDefault())
        Text(
            schedule.status(now.dayOfWeek.value, now.hour * 60 + now.minute) + ".",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.primary,
        )
        Note("No alerts outside these times.")
    }
}

/** A new time starts with the days the others leave free, or the weekend. */
private fun nextTime(schedule: AlertSchedule): AlertSchedule.Time {
    val free = AlertSchedule.EVERY_DAY - schedule.times.flatMap { it.days }.toSet()
    return AlertSchedule.Time(free.ifEmpty { setOf(6, 7) }, 22 * 60, 7 * 60)
}

private enum class Edge { FROM, TO }

@Composable
private fun TimeCard(time: AlertSchedule.Time, onChange: (AlertSchedule.Time) -> Unit, onRemove: (() -> Unit)?) {
    var picking by remember { mutableStateOf<Edge?>(null) }
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerHighest) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                for (day in 1..7) {
                    // The last day stays: a time without days would never be on.
                    Day(day, on = day in time.days) { on -> (if (on) time.days + day else time.days - day).ifEmpty { null }?.let { onChange(time.copy(days = it)) } }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { picking = Edge.FROM }) { Text("From ${AlertSchedule.clock(time.from)}") }
                OutlinedButton(onClick = { picking = Edge.TO }) { Text("To ${AlertSchedule.clock(time.to)}") }
                Box(Modifier.weight(1f))
                if (onRemove != null) Named("Remove this time") { IconButton(onClick = onRemove) { Icon(OrcaIcons.Delete, contentDescription = "Remove this time") } }
            }
            if (time.nextDay) Note(if (time.from == time.to) "A whole day, until the next day." else "Until the next day.")
        }
    }
    picking?.let { edge ->
        ClockDialog(
            title = if (edge == Edge.FROM) "On from" else "Until",
            minute = if (edge == Edge.FROM) time.from else time.to,
            onPick = { picked ->
                picking = null
                onChange(if (edge == Edge.FROM) time.copy(from = picked) else time.copy(to = picked))
            },
            onDismiss = { picking = null },
        )
    }
}

@Composable
private fun Day(day: Int, on: Boolean, onToggle: (Boolean) -> Unit) {
    val colours = MaterialTheme.colorScheme
    // The colour grows out of the middle of the day.
    val full by androidx.compose.animation.core.animateFloatAsState(if (on) 1f else 0f, Springs.quick(), label = "day")
    Box(
        Modifier
            .size(40.dp)
            .clip(CircleShape)
            .toggleable(value = on, role = Role.Checkbox, onValueChange = onToggle)
            .semantics { contentDescription = DAY_WORDS[day - 1] },
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = CircleShape,
            color = colours.surface,
            contentColor = androidx.compose.ui.graphics.lerp(colours.onSurfaceVariant, colours.onPrimary, full.coerceIn(0f, 1f)),
            modifier = Modifier.matchParentSize(),
        ) {
            Box(Modifier.drawBehind { if (full > 0f) drawCircle(colours.primary, size.minDimension / 2 * full) }, contentAlignment = Alignment.Center) { Text(DAY_WORDS[day - 1].take(1), style = MaterialTheme.typography.labelLarge) }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ClockDialog(title: String, minute: Int, onPick: (Int) -> Unit, onDismiss: () -> Unit) {
    val state = rememberTimePickerState(initialHour = minute / 60, initialMinute = minute % 60, is24Hour = true)
    // On its side the hours sit beside the dial, and the dial takes the height there is.
    val side = rememberWindowShape().isPhoneOnItsSide
    AppDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Box(if (side) Modifier.fillMaxWidth() else Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), contentAlignment = Alignment.Center) { TimePicker(state) } },
        wide = side,
        confirmButton = { TextButton(onClick = { onPick(state.hour * 60 + state.minute) }) { Text("OK") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun Note(text: String) = Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
