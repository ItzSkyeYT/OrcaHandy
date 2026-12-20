@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package dev.skye.orcahandy.app.ui

import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarHost
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProgressIndicatorDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.WavyProgressIndicatorDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.skye.orcahandy.app.ui.theme.LocalStatusPalette
import dev.skye.orcahandy.app.ui.theme.numeric

/** Rounded status label. Active prints get a softly pulsing dot. */
@Composable
fun StatusPill(label: String, tone: StatusTone, modifier: Modifier = Modifier) {
    val colors = LocalStatusPalette.current.of(tone)
    Surface(
        modifier = modifier.semantics { contentDescription = "Status: $label" },
        shape = CircleShape,
        color = colors.container,
        contentColor = colors.content,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            val dotAlpha = if (tone == StatusTone.ACTIVE) {
                val transition = rememberInfiniteTransition(label = "pulse")
                val alpha by transition.animateFloat(
                    initialValue = 1f,
                    targetValue = 0.35f,
                    animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse),
                    label = "pulseAlpha",
                )
                alpha
            } else {
                1f
            }
            Box(
                Modifier
                    .size(8.dp)
                    .alpha(dotAlpha)
                    .clip(CircleShape)
                    .background(colors.accent),
            )
            Text(label, style = MaterialTheme.typography.labelLargeEmphasized)
        }
    }
}

/**
 * A print waves while it is actually printing and goes flat when paused or done.
 *
 * Remember the result rather than rebuilding it on every (once-a-second)
 * recomposition. Use full amplitude: on the emulator (API 37, Material 3 1.5.0)
 * the circular indicator drew fractional amplitudes such as 0.7 completely flat,
 * so a calmer wave comes from a thinner stroke and a longer wavelength instead.
 */
private fun waveFor(tone: StatusTone): (Float) -> Float =
    if (tone == StatusTone.ACTIVE) WavyProgressIndicatorDefaults.indicatorAmplitude else NoWave

/**
 * The hero ring: a wavy circular indicator with content in the middle.
 * Determinate while printing, an indeterminate wave while heating
 * (job but no progress yet), and a calm empty track when idle.
 */
@Composable
fun PrintRing(
    job: JobUi?,
    tone: StatusTone,
    modifier: Modifier = Modifier,
    thickness: Dp = 12.dp,
    content: @Composable BoxScope.() -> Unit,
) {
    val colors = LocalStatusPalette.current.of(tone)
    val track = MaterialTheme.colorScheme.surfaceContainerHighest
    val density = LocalDensity.current
    val stroke = remember(density, thickness) { Stroke(width = with(density) { thickness.toPx() }, cap = StrokeCap.Round) }
    val progress = job?.progress
    val amplitude = remember(tone) { waveFor(tone) }
    Box(modifier, contentAlignment = Alignment.Center) {
        when {
            progress != null -> {
                val animated by animateFloatAsState(progress, ProgressIndicatorDefaults.ProgressAnimationSpec, label = "ring")
                CircularWavyProgressIndicator(
                    progress = { animated },
                    modifier = Modifier.fillMaxSize(),
                    color = colors.accent,
                    trackColor = track,
                    stroke = stroke,
                    trackStroke = stroke,
                    amplitude = amplitude,
                    wavelength = 44.dp,
                )
            }
            job != null -> CircularWavyProgressIndicator(
                modifier = Modifier.fillMaxSize(),
                color = colors.accent,
                trackColor = track,
                stroke = stroke,
                trackStroke = stroke,
                amplitude = 1f,
                wavelength = 44.dp,
            )
            else -> CircularWavyProgressIndicator(
                progress = { 0f },
                modifier = Modifier.fillMaxSize(),
                color = colors.accent,
                trackColor = track,
                stroke = stroke,
                trackStroke = stroke,
                amplitude = NoWave,
            )
        }
        content()
    }
}

/** Linear version for printer cards. */
@Composable
fun PrintProgressBar(progress: Float?, tone: StatusTone, modifier: Modifier = Modifier) {
    val colors = LocalStatusPalette.current.of(tone)
    val track = MaterialTheme.colorScheme.surfaceContainerHighest
    val amplitude = remember(tone) { waveFor(tone) }
    if (progress != null) {
        val animated by animateFloatAsState(progress, ProgressIndicatorDefaults.ProgressAnimationSpec, label = "bar")
        LinearWavyProgressIndicator(
            progress = { animated },
            modifier = modifier.fillMaxWidth(),
            color = colors.accent,
            trackColor = track,
            amplitude = amplitude,
        )
    } else {
        LinearWavyProgressIndicator(modifier = modifier.fillMaxWidth(), color = colors.accent, trackColor = track)
    }
}

/** One heater: current reading large, target below, Set in the header. */
@Composable
fun TemperatureTile(
    title: String,
    icon: ImageVector,
    temperature: TemperatureUi?,
    onSet: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    Card(
        modifier = modifier,
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(
            Modifier.padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.heightIn(min = 48.dp)) {
                Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(8.dp))
                Text(
                    title,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                if (onSet != null) {
                    TextButton(onClick = onSet) {
                        Text("Set", modifier = Modifier.semantics { contentDescription = "Set $title temperature" })
                    }
                }
            }
            Text(
                temperature?.current ?: "–",
                style = MaterialTheme.typography.headlineMediumEmphasized.numeric(),
                modifier = Modifier.semantics { contentDescription = "$title ${temperature?.current ?: "unknown"}" },
            )
            Text(
                when {
                    temperature == null -> "No reading"
                    temperature.isHeating -> "Heating · ${temperature.target}"
                    else -> temperature.target
                },
                style = MaterialTheme.typography.bodySmall.numeric(),
                color = if (temperature?.isHeating == true) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

enum class BannerKind { INFO, ERROR }

/** Full-width message card with an optional action and dismiss button. */
@Composable
fun Banner(
    kind: BannerKind,
    icon: ImageVector,
    title: String,
    body: String,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    onDismiss: (() -> Unit)? = null,
) {
    val (container, content) = when (kind) {
        BannerKind.INFO -> MaterialTheme.colorScheme.secondaryContainer to MaterialTheme.colorScheme.onSecondaryContainer
        BannerKind.ERROR -> MaterialTheme.colorScheme.errorContainer to MaterialTheme.colorScheme.onErrorContainer
    }
    Surface(modifier = modifier.fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge, color = container, contentColor = content) {
        // The dismiss button brings its own touch padding; without it the text needs the same margin as the start.
        Row(
            Modifier.padding(start = 20.dp, top = 14.dp, bottom = 14.dp, end = if (onDismiss != null) 4.dp else 20.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Icon(icon, contentDescription = null, modifier = Modifier.padding(top = 2.dp).size(20.dp))
            Spacer(Modifier.width(14.dp))
            val beside = rememberWindowShape().isPhoneOnItsSide
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmallEmphasized)
                Text(body, style = MaterialTheme.typography.bodyMedium)
                if (actionLabel != null && onAction != null && !beside) {
                    TextButton(onClick = onAction, contentPadding = PaddingValues(0.dp)) {
                        Text(actionLabel, color = content, style = MaterialTheme.typography.labelLargeEmphasized)
                    }
                }
            }
            if (actionLabel != null && onAction != null && beside) {
                TextButton(onClick = onAction) { Text(actionLabel, color = content, style = MaterialTheme.typography.labelLargeEmphasized) }
            }
            if (onDismiss != null) {
                Named("Dismiss") { IconButton(onClick = onDismiss) { Icon(OrcaIcons.Close, contentDescription = "Dismiss") } }
            }
        }
    }
}

/** Small icon + value pair used in job summaries. */
@Composable
fun Fact(icon: ImageVector, text: String, modifier: Modifier = Modifier, tint: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(16.dp), tint = tint)
        Spacer(Modifier.width(6.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium.numeric(), color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Section title used on the detail screen. */
@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.titleMediumEmphasized,
        modifier = modifier.padding(top = 8.dp, bottom = 4.dp),
    )
}

private val NoWave: (Float) -> Float = { 0f }

/**
 * Short results ("Nozzle set to 200°") as a small, soft pill at the bottom
 * rather than the default high-contrast bar. Swipe it sideways to dismiss.
 */
/** A message that does something when the pill itself is tapped ("Print started" opens the printer's page). */
class TappableMessage(override val message: String) : androidx.compose.material3.SnackbarVisuals {
    override val actionLabel: String? = null
    override val withDismissAction: Boolean = false
    override val duration: androidx.compose.material3.SnackbarDuration = androidx.compose.material3.SnackbarDuration.Short
}

@Composable
fun QuietSnackbarHost(state: SnackbarHostState, modifier: Modifier = Modifier) {
    SnackbarHost(state, modifier) { data ->
        val swipe = rememberSwipeToDismissBoxState()
        SwipeToDismissBox(state = swipe, backgroundContent = {}, onDismiss = { data.dismiss() }) {
            Box(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp), contentAlignment = Alignment.Center) {
                val tappable = data.visuals is TappableMessage
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    shadowElevation = 2.dp,
                    // Only a message made for it opens anything on a tap: an Undo pill never undoes by being touched.
                    modifier = if (tappable) Modifier.clickable(onClickLabel = "Open") { data.performAction() } else Modifier,
                ) {
                    // A message with an action (Undo) carries its button inside the same pill.
                    val action = data.visuals.actionLabel
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            data.visuals.message,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .weight(1f, fill = false)
                                .padding(start = 18.dp, end = if (action != null) 4.dp else 18.dp, top = 10.dp, bottom = 10.dp),
                        )
                        if (action != null) {
                            androidx.compose.material3.TextButton(onClick = { data.performAction() }, modifier = Modifier.padding(end = 6.dp)) {
                                Text(action, style = MaterialTheme.typography.labelLarge)
                            }
                        }
                        if (tappable) {
                            androidx.compose.material3.Icon(
                                OrcaIcons.ChevronRight, contentDescription = null,
                                modifier = Modifier.padding(end = 12.dp).size(18.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}
