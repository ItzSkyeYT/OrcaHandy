package dev.skye.orcahandy.app.ui.makerworld

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.skye.orcahandy.app.ui.OrcaIcons
import dev.skye.orcahandy.core.sources.makerworld.MwCategory

/**
 * For you's fresh start (your MakerWorld history if there is some, else a few interests tapped the
 * first time): MakerWorld's categories to tap, at the top of For you while the engine knows nothing yet. Done keeps
 * them as your interests (Settings > MakerWorld, where they can be changed); Skip never asks again.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FreshStartCard(
    categories: List<MwCategory>,
    chosen: Set<Int>,
    onToggle: (MwCategory) -> Unit,
    onDone: () -> Unit,
    onSkip: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 10.dp)) {
            Text("What do you like to print?", style = MaterialTheme.typography.titleMedium)
            Text(
                "For you starts from these.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 2.dp, bottom = 10.dp),
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                categories.forEach { category ->
                    val on = category.id in chosen
                    // An icon either way (+ to pick, a tick once picked): a chip keeps its width and the rows don't jump.
                    FilterChip(
                        selected = on,
                        onClick = { onToggle(category) },
                        label = { Text(category.name) },
                        leadingIcon = { Icon(if (on) OrcaIcons.Check else OrcaIcons.Add, contentDescription = null, modifier = Modifier.size(18.dp)) },
                    )
                }
            }
            Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Spacer(Modifier.weight(1f))
                TextButton(onClick = onSkip) { Text("Skip") }
                Spacer(Modifier.size(8.dp))
                FilledTonalButton(onClick = onDone, enabled = chosen.isNotEmpty()) {
                    Text(if (chosen.isEmpty()) "Done" else "Done (${chosen.size})")
                }
            }
        }
    }
}
