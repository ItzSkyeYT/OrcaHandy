package dev.skye.orcahandy.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.skye.orcahandy.core.QuietHours
import dev.skye.orcahandy.core.camera.AlertSchedule
import dev.skye.orcahandy.core.camera.CustomCamera
import dev.skye.orcahandy.core.camera.MOTION_SENSITIVITIES

/**
 * The motion alerts' page, from the camera wall's bell (a page of its own: as a sheet, toggling the feature jolted, the
 * sheet fitting itself to its contents while they opened). Every OrcaHandy Cam is a card with what it sees: grey while
 * nobody's watching, in colour while it is. Under it, how much has to move and when it watches, both drawn as well as said. Then the quiet hours and a test.
 * (Each Cam's editor keeps the same switch.)
 */
@Composable
internal fun MotionAlertsPage(
    cams: List<CustomCamera>,
    quiet: QuietHours?,
    onChange: (cameraId: String, on: Boolean, sensitivity: String) -> Unit,
    onTimes: (cameraId: String, schedule: AlertSchedule?) -> Unit,
    onTest: () -> Unit,
    onQuietHours: () -> Unit,
    onAddCam: () -> Unit,
    onDismiss: () -> Unit,
    /** What a Cam sees now, as the wall shows it. */
    picture: @Composable (CustomCamera) -> Unit,
) {
    PageDialog(onDismiss) {
        CompositionLocalProvider(LocalArrival provides rememberArrival()) {
            SettingsPage("Motion alerts", onBack = onDismiss) {
                item("summary-intro") { Summary(cams) }
                cams.forEach { cam ->
                    item("cam-${cam.id}") { CamCard(cam, quiet, onChange, onTimes, picture) }
                }
                if (cams.isEmpty()) {
                    item("add") {
                        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                            Text(
                                "They come from an OrcaHandy Cam.",
                                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Button(onClick = onAddCam) { Text("Add a camera") }
                        }
                    }
                } else {
                    item("rest") {
                        SettingsGroup(Modifier.padding(top = 12.dp)) {
                            SettingsLinkRow(OrcaIcons.Moon, "Quiet hours", quiet?.let { "${it.words}, silent" } ?: "None", onClick = onQuietHours)
                            TestRow(enabled = cams.any { it.motionAlerts && it.pairing.isNotEmpty() }, onTest)
                        }
                    }
                }
            }
        }
    }
}

/** The bell, and in words what's being watched. It swings when one more Cam starts. */
@Composable
private fun Summary(cams: List<CustomCamera>) {
    val scheme = MaterialTheme.colorScheme
    val watching = cams.count { it.motionAlerts }
    val ground by animateColorAsState(if (watching > 0) scheme.primaryContainer else scheme.surfaceContainerHigh, Springs.calm(), label = "bell ground")
    val ink by animateColorAsState(if (watching > 0) scheme.onPrimaryContainer else scheme.onSurfaceVariant, Springs.calm(), label = "bell")
    val swing = remember { Animatable(0f) }
    var before by remember { mutableIntStateOf(watching) }
    LaunchedEffect(watching) {
        if (watching > before) swing.ring()
        before = watching
    }
    Row(Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(56.dp).clip(CircleShape).drawBehind { drawRect(ground) }, contentAlignment = Alignment.Center) {
            Icon(
                if (watching > 0) OrcaIcons.Notifications else OrcaIcons.NotificationsNone, contentDescription = null, tint = ink,
                modifier = Modifier.size(28.dp).hangs { swing.value },
            )
        }
        Spacer(Modifier.width(16.dp))
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                when {
                    cams.isEmpty() -> "Know when something moves"
                    watching == 0 -> "Nobody's watching"
                    cams.size == 1 -> "${cams[0].name} is watching"
                    watching == cams.size -> "All ${cams.size} Cams are watching"
                    else -> "$watching of ${cams.size} Cams watching"
                },
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                "A picture when something moves near the idle printer.",
                style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant,
            )
        }
    }
}

/** A few swings, each smaller than the last. In degrees. */
private suspend fun Animatable<Float, androidx.compose.animation.core.AnimationVector1D>.ring() {
    snapTo(0f)
    animateTo(0f, keyframes {
        durationMillis = 720
        18f at 90 using FastOutSlowInEasing
        -15f at 230 using FastOutSlowInEasing
        10f at 380 using FastOutSlowInEasing
        -6f at 530 using FastOutSlowInEasing
    })
}

/** Turned about its top, like a bell. */
private fun Modifier.hangs(degrees: () -> Float) = graphicsLayer {
    transformOrigin = TransformOrigin(0.5f, 0.08f)
    rotationZ = degrees()
}

@Composable
private fun CamCard(
    cam: CustomCamera,
    quiet: QuietHours?,
    onChange: (cameraId: String, on: Boolean, sensitivity: String) -> Unit,
    onTimes: (cameraId: String, schedule: AlertSchedule?) -> Unit,
    picture: @Composable (CustomCamera) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val on = cam.motionAlerts
    val awake by animateFloatAsState(if (on) 1f else 0f, tween(420, easing = FastOutSlowInEasing), label = "awake")
    // One look across the picture when it starts watching.
    val look = remember { Animatable(1f) }
    var was by remember { mutableStateOf(on) }
    LaunchedEffect(on) {
        if (on && !was) { look.snapTo(0f); look.animateTo(1f, tween(900, easing = FastOutSlowInEasing)) }
        was = on
    }
    Surface(shape = MaterialTheme.shapes.extraLarge, color = scheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
        Column {
            Box(Modifier.fillMaxWidth().aspectRatio(16f / 8f).clip(MaterialTheme.shapes.extraLarge).background(scheme.surfaceContainerHighest)) {
                picture(cam)
                Box(
                    Modifier.fillMaxSize().drawBehind {
                        // Asleep it's nearly in the dark.
                        drawRect(scheme.surfaceContainerLow, alpha = 0.72f * (1f - awake))
                        val t = look.value
                        if (t < 1f) {
                            val wide = size.width * 0.34f
                            val x = -wide + (size.width + wide * 2) * t
                            drawRect(
                                Brush.horizontalGradient(0f to Color.Transparent, 0.85f to scheme.primary.copy(alpha = 0.38f), 0.97f to scheme.primary.copy(alpha = 0.9f), 1f to Color.Transparent, startX = x - wide, endX = x),
                                Offset(x - wide, 0f), Size(wide, size.height),
                            )
                        }
                    },
                )
                StateTag(cam, Modifier.align(Alignment.BottomStart).padding(12.dp))
            }
            Row(
                Modifier
                    .fillMaxWidth()
                    .toggleable(value = on, role = Role.Switch, onValueChange = { onChange(cam.id, it, cam.motionSensitivity) })
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(cam.name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                AppSwitch(checked = on, onCheckedChange = null)
            }
            // Paired by an older version, a Cam's whole pairing code wasn't kept: alerts need it (the relays it listens on).
            if (cam.pairing.isEmpty()) {
                Text(
                    "Old pairing. Scan its pairing code again.",
                    style = MaterialTheme.typography.bodySmall, color = scheme.error, modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 16.dp),
                )
            }
            AnimatedVisibility(
                on,
                enter = expandVertically(Springs.soft(), expandFrom = Alignment.Top) + fadeIn(tween(220, delayMillis = 60)),
                exit = shrinkVertically(Springs.calm(), shrinkTowards = Alignment.Top) + fadeOut(tween(120)),
            ) {
                Column(Modifier.padding(start = 20.dp, end = 20.dp, bottom = 20.dp)) {
                    Title("How much has to move")
                    MovementPicture(cam.motionSensitivity)
                    Spacer(Modifier.height(6.dp))
                    ChoicePills(MOTION_SENSITIVITIES, cam.motionSensitivity, { level -> level.replaceFirstChar { it.uppercase() } }) { onChange(cam.id, true, it) }
                    Text(
                        when (cam.motionSensitivity) {
                            "low" -> "Bigger, lasting movement only"
                            "high" -> "Small movement too"
                            else -> "Someone walking up to the printer."
                        },
                        style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant,
                        // Room for the longest: the rest of the card doesn't move with the words.
                        minLines = 2,
                    )
                    Spacer(Modifier.height(16.dp))
                    Title("When it watches")
                    TodayPicture(cam.motionSchedule, quiet)
                    Spacer(Modifier.height(10.dp))
                    AlertTimes(cam.motionSchedule) { onTimes(cam.id, it) }
                }
            }
        }
    }
}

@Composable
private fun Title(text: String) = Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(bottom = 8.dp))

/** What it's doing this minute, on its picture: watching, waiting for its hours, or off. */
@Composable
private fun StateTag(cam: CustomCamera, modifier: Modifier) {
    val now = java.time.Instant.now().atZone(java.time.ZoneId.systemDefault())
    val schedule = cam.motionSchedule
    val looking = cam.motionAlerts && (schedule == null || schedule.isOn(now.dayOfWeek.value, now.hour * 60 + now.minute))
    val dot by animateColorAsState(if (looking) Color(0xFF7BDB8F) else Color(0xFF9AA3A9), Springs.calm(), label = "watching")
    Row(
        modifier.clip(CircleShape).background(Color.Black.copy(alpha = 0.6f)).padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(Modifier.size(8.dp).clip(CircleShape).drawBehind { drawRect(dot) })
        Text(if (looking) "Watching" else if (cam.motionAlerts) "Waiting for its hours" else "Off", style = MaterialTheme.typography.labelMedium, color = Color.White)
    }
}

/** How tall some movements are, from a moth to a person: those over the line would send an alert. */
private val MOVEMENTS = floatArrayOf(0.12f, 0.2f, 0.1f, 0.34f, 0.16f, 0.26f, 0.58f, 0.3f, 0.14f, 0.44f, 0.22f, 0.12f, 0.7f, 0.95f, 0.82f, 0.4f, 0.18f, 0.3f, 0.12f, 0.5f, 0.24f, 0.14f, 0.36f, 0.64f, 0.2f, 0.1f, 0.28f)

@Composable
private fun MovementPicture(level: String) {
    val scheme = MaterialTheme.colorScheme
    val line by animateFloatAsState(when (level) { "low" -> 0.74f; "high" -> 0.27f; else -> 0.47f }, Springs.soft(), label = "movement line")
    Box(
        Modifier.fillMaxWidth().height(64.dp).semantics { contentDescription = "Movement over the line sends an alert" }.drawBehind {
            val step = size.width / MOVEMENTS.size
            val wide = step * 0.56f
            MOVEMENTS.forEachIndexed { i, tall ->
                val over = ((tall - line) / 0.06f + 0.5f).coerceIn(0f, 1f)
                val h = size.height * tall
                drawRoundRect(lerp(scheme.outlineVariant, scheme.primary, over), Offset(i * step + (step - wide) / 2, size.height - h), Size(wide, h), CornerRadius(wide / 2))
            }
            val y = size.height * (1f - line)
            var x = 0f
            while (x < size.width) {
                drawRoundRect(scheme.onSurface, Offset(x, y - 0.75.dp.toPx()), Size(6.dp.toPx(), 1.5.dp.toPx()), CornerRadius(1.dp.toPx()))
                x += 11.dp.toPx()
            }
        },
    )
}

private const val SLOTS = 96

/** Today from midnight to midnight: filled while it watches, paler in the quiet hours, with a line where it is now. */
@Composable
private fun TodayPicture(schedule: AlertSchedule?, quiet: QuietHours?) {
    val scheme = MaterialTheme.colorScheme
    val now = java.time.Instant.now().atZone(java.time.ZoneId.systemDefault())
    val day = now.dayOfWeek.value
    val minute = now.hour * 60 + now.minute
    val on = remember(schedule, day) { FloatArray(SLOTS) { if (schedule == null || schedule.isOn(day, it * 15)) 1f else 0f } }
    // From the day as it was drawn to the day as it is.
    var from by remember { mutableStateOf(on) }
    var to by remember { mutableStateOf(on) }
    val change = remember { Animatable(1f) }
    LaunchedEffect(on) {
        if (on === to) return@LaunchedEffect
        val t = change.value
        val was = to
        val old = from
        from = FloatArray(SLOTS) { old[it] + (was[it] - old[it]) * t }
        to = on
        change.snapTo(0f)
        change.animateTo(1f, Springs.calm())
    }
    Column(Modifier.semantics { contentDescription = "Today: " + (schedule?.times?.joinToString("; ") { it.words } ?: "all day") }) {
        Box(
            Modifier.fillMaxWidth().height(34.dp).drawBehind {
                val round = 10.dp.toPx()
                val bar = size.height - 6.dp.toPx()
                val top = 3.dp.toPx()
                val path = androidx.compose.ui.graphics.Path().apply { addRoundRect(androidx.compose.ui.geometry.RoundRect(0f, top, size.width, top + bar, CornerRadius(round))) }
                drawPath(path, scheme.surfaceContainerHighest)
                val wide = size.width / SLOTS
                clipPath(path) {
                    fun there(i: Int) = (from[i] + (to[i] - from[i]) * change.value).coerceIn(0f, 1f)
                    fun hushed(i: Int) = quiet?.contains(i / 4) == true
                    // Quarters of an hour that look alike in one piece: side by side they'd show their seams.
                    var i = 0
                    while (i < SLOTS) {
                        var end = i + 1
                        while (end < SLOTS && there(end) == there(i) && hushed(end) == hushed(i)) end++
                        if (there(i) > 0.01f) {
                            drawRect(if (hushed(i)) lerp(scheme.surfaceContainerHighest, scheme.primary, 0.45f) else scheme.primary, Offset(i * wide, top), Size((end - i) * wide, bar), alpha = there(i))
                        }
                        i = end
                    }
                }
                val x = (size.width * minute / 1440f).coerceIn(1.5.dp.toPx(), size.width - 1.5.dp.toPx())
                drawRoundRect(scheme.surfaceContainerLow, Offset(x - 3.dp.toPx(), 0f), Size(6.dp.toPx(), size.height), CornerRadius(3.dp.toPx()))
                drawRoundRect(scheme.onSurface, Offset(x - 1.5.dp.toPx(), 0f), Size(3.dp.toPx(), size.height), CornerRadius(1.5.dp.toPx()))
            },
        )
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            listOf("0", "6", "12", "18", "24").forEach { Text(it, style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant) }
        }
        if (quiet != null) Text("Paler: your quiet hours, without sound.", style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
    }
}

/** Its bell swings as it's sent: a test's answer takes the Cam a moment. */
@Composable
private fun TestRow(enabled: Boolean, onTest: () -> Unit) {
    val swing = remember { Animatable(0f) }
    var sent by remember { mutableIntStateOf(0) }
    LaunchedEffect(sent) { if (sent > 0) swing.ring() }
    Box(Modifier.graphicsLayer { alpha = if (enabled) 1f else 0.5f }) {
        SettingsRow(
            OrcaIcons.Notifications, "Send a test", if (enabled) "Each watching Cam sends a picture" else "Turn on a Cam first",
            onClick = if (enabled) ({ sent++; onTest() }) else null,
            trailing = { Icon(OrcaIcons.Notifications, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.hangs { swing.value }) },
        )
    }
}
