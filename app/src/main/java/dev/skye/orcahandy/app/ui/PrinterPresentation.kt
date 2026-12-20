package dev.skye.orcahandy.app.ui

import dev.skye.orcahandy.app.airductModeName
import dev.skye.orcahandy.core.printSteps
import dev.skye.orcahandy.app.fanName
import dev.skye.orcahandy.app.fansFor
import dev.skye.orcahandy.core.Axis
import dev.skye.orcahandy.core.ConnectionState
import dev.skye.orcahandy.core.FanControl
import dev.skye.orcahandy.core.PRINT_RUNNING_STATES
import dev.skye.orcahandy.core.PrinterId
import dev.skye.orcahandy.core.PrinterState
import dev.skye.orcahandy.core.PrinterStatus
import dev.skye.orcahandy.core.PrinterSummary
import dev.skye.orcahandy.core.StatusFreshness
import dev.skye.orcahandy.core.freshnessAt
import java.time.ZoneId
import java.util.Locale

/** Colour family for a status. The theme decides the actual colours. */
enum class StatusTone {
    ACTIVE,
    PAUSED,
    SUCCESS,
    ERROR,
    IDLE,
    OFFLINE,
}

data class JobUi(
    val name: String,
    /** 0..1, or null while there is no meaningful progress yet. */
    val progress: Float?,
    val percentText: String?,
    val remainingText: String?,
    val etaText: String?,
    val layerText: String?,
    /** Issue #20: the spool feeding the print, "A2 · PLA Basic", while it runs; null when not known. */
    val filamentText: String? = null,
    /** Its colour, RRGGBBAA as Bambu writes it. */
    val filamentColor: String? = null,
)

/** Which way a heater is going, from its reading and its target. */
enum class HeatTrend {
    /** Heater off and already cool. */
    OFF,

    /** Below its target: warming up. */
    HEATING,

    /** Above its target, or off but still warm: cooling down. */
    COOLING,

    /** Within a couple of degrees of its target. */
    HOLDING,
}

data class TemperatureUi(
    val current: String,
    /** What the heater is doing, in words: "Heating to 220°", "Cooling to 60°", "At 220°", "Off". */
    val target: String,
    val currentCelsius: Double?,
    val targetCelsius: Int?,
    val trend: HeatTrend,
) {
    val isHeating: Boolean get() = trend == HeatTrend.HEATING
}

/** How the app reaches a printer. */
enum class PrinterSource {
    /** Added by IP address: straight over the local network. */
    LOCAL,

    /** From the Bambu account, through Bambu Cloud. */
    CLOUD,

}

/** Everything a screen needs to draw one printer; derived, never stored. */
data class PrinterUi(
    val id: PrinterId,
    val name: String,
    val model: String?,
    val firmware: String?,
    val statusLabel: String,
    val tone: StatusTone,
    val isOnline: Boolean,
    /** Known to be off (not just reconnecting): its camera isn't even tried. */
    val isOff: Boolean = false,
    val job: JobUi?,
    val stage: String?,
    val nozzle: TemperatureUi?,
    val bed: TemperatureUi?,
    val updatedText: String?,
    val isStale: Boolean,
    /** When the last report came (ms): the "Updated 3 s ago" line ticks from it by itself ([UpdatedAgoText]). */
    val updatedAtMs: Long? = null,
    /** Why an offline printer is offline, when the backend knows ("Wrong access code."). */
    val offlineReason: String? = null,
    val canPause: Boolean,
    val canResume: Boolean,
    val canStop: Boolean,
    val canStartPrint: Boolean,
    val canSetTemperature: Boolean,
    /** The chamber light: true on, false off, null when the printer has not said. */
    val lightOn: Boolean? = null,
    /** The printer's own video of each print on its drive: null until it says. */
    val videoRecording: Boolean? = null,
    /** A print is under way (preparing, printing or paused): the printer's AI checks are watching it. */
    val printInProgress: Boolean = false,
    val canToggleLight: Boolean = false,
    /** The fans this printer has, as it reports them; empty until it does. */
    val fans: List<FanUi> = emptyList(),
    /** The air-duct mode in words ("Cooling"), on printers that have one. */
    val airductMode: String? = null,
    /** The modes it can be switched to by hand (number to words), while it isn't printing and is on the home network. */
    val airductChoices: List<Pair<Int, String>> = emptyList(),
    /** The steps a print goes through before printing, as Bambu Handy lists them. */
    val steps: List<dev.skye.orcahandy.core.PrintStep> = emptyList(),
    val canSetFans: Boolean = false,
    /** The speed preset, 1 silent to 4 ludicrous; it can only change during a print. */
    val speedLevel: Int? = null,
    val canSetSpeed: Boolean = false,
    /** Why controls are unavailable although the printer is online (for example Developer Mode off). */
    val controlsNote: String?,
    val source: PrinterSource = PrinterSource.CLOUD,
    /** A printer added by IP address that is reached through Bambu Cloud right now (away from home). */
    val viaCloud: Boolean = false,
    /** The head, bed and extruder may move now: online, controls on, and no print running (paused is fine). */
    val canMove: Boolean = false,
    /** Why they can't, in words, when [canMove] is false. */
    val moveNote: String? = null,
    /** The axes homed since the printer was switched on; null when it doesn't say. */
    val homedAxes: Set<Axis>? = null,
    /** The printer's calibrations may start now: idle, finished or failed, never during a print (paused or not). */
    val canCalibrate: Boolean = false,
    /** Motor noise cancellation is among its calibrations. */
    val motorNoiseCalibration: Boolean = false,
    /** An A1-style printer: Z moves the head, not the bed. */
    val bedSlinger: Boolean = false,
    /** The printer's own health messages (Bambu's HMS; issue #25), while it is online. */
    val alerts: List<dev.skye.orcahandy.core.PrinterAlert> = emptyList(),
    /** A waiting firmware update (issue #32): its version, or "" when the printer doesn't name it; null when none. */
    val firmwareOffer: String? = null,
)

/** How the phone reaches the printer right now, for the little icon on its card. */
val PrinterUi.reachedVia: PrinterSource
    get() = if (viaCloud) PrinterSource.CLOUD else source

/**
 * A failed print's "Error 0700-8011" in Bambu's own words when its list is on the phone (HmsTexts), first sentence
 * only, the code kept after it: "Failed to get AMS mapping table (0700-8011)". Anything else comes back as it was.
 */
fun errorInWords(stage: String?, words: (Long) -> String?): String? {
    val match = stage?.let { Regex("""^Error ([0-9A-F]{4})-([0-9A-F]{4})$""").find(it.trim()) } ?: return stage
    val code = (match.groupValues[1] + match.groupValues[2]).toLong(16)
    val said = runCatching { words(code) }.getOrNull()
        ?.trim()?.substringBefore(". ")?.substringBefore("; ")?.trimEnd('.', ';', ' ')
        ?.takeIf { it.isNotBlank() } ?: return stage
    return "$said (${match.groupValues[1]}-${match.groupValues[2]})"
}

/** The first sentence of [PrinterUi.offlineReason], short enough for a list card. */
val PrinterUi.offlineHeadline: String
    get() = offlineReason?.substringBefore(". ")?.trimEnd('.')?.takeIf { it.isNotBlank() } ?: "Not reachable"

/** "Bambu Lab P2S · firmware 01.03.00.00", or whichever half is known. */
val PrinterUi.modelAndFirmware: String?
    get() = listOfNotNull(model, firmware?.let { "firmware $it" }).joinToString(" · ").ifBlank { null }

/** The small glyph that says how a printer is reached. */
val PrinterSource.icon: androidx.compose.ui.graphics.vector.ImageVector
    get() = when (this) {
        PrinterSource.LOCAL -> OrcaIcons.Wifi
        PrinterSource.CLOUD -> OrcaIcons.Cloud
    }

/** Words for [PrinterUi.source]. */
val PrinterSource.label: String
    get() = when (this) {
        PrinterSource.LOCAL -> "Local network"
        PrinterSource.CLOUD -> "Bambu Cloud"
    }

/** A status older than this is shown as stale rather than live. */
const val STALE_AFTER_MS = 30_000L

private val ACTIVE = setOf(PrinterState.PREPARING, PrinterState.PRINTING, PrinterState.PAUSED)
private val SHOWS_JOB = ACTIVE + setOf(PrinterState.FINISHED, PrinterState.FAILED)

fun presentPrinter(
    summary: PrinterSummary,
    status: PrinterStatus?,
    nowMs: Long,
    zone: ZoneId = ZoneId.systemDefault(),
    locale: Locale = Locale.getDefault(),
): PrinterUi {
    // A live status is newer than the summary from the printer list.
    val connection = status?.connection ?: summary.connection
    val state = status?.state ?: summary.state
    val isOnline = connection == ConnectionState.CONNECTED
    val isStale = isOnline && status != null &&
        status.freshnessAt(nowMs, STALE_AFTER_MS) == StatusFreshness.STALE
    // The printer says it will refuse commands: keep every control off and say why.
    val controllable = isOnline && status?.controlsAvailable != false
    // Settings (heaters, light, fans, speed) stay usable on the last known values while the printer
    // is reconnecting or away: a change waits up to 10 s for it and goes out when it connects.
    // Only while it is (re)connecting: a printer that is really offline would just let the changes expire.
    val settable = status != null && status.controlsAvailable != false &&
        connection in setOf(ConnectionState.CONNECTED, ConnectionState.CONNECTING, ConnectionState.RECONNECTING)
    val showsSettings = isOnline || settable

    val (label, tone) = when (connection) {
        ConnectionState.DISCONNECTED -> "Offline" to StatusTone.OFFLINE
        ConnectionState.RECONNECTING -> "Reconnecting" to StatusTone.OFFLINE
        ConnectionState.CONNECTING -> "Connecting" to StatusTone.OFFLINE
        ConnectionState.UNKNOWN -> "Unknown" to StatusTone.OFFLINE
        ConnectionState.CONNECTED -> when (state) {
            PrinterState.IDLE -> "Idle" to StatusTone.IDLE
            PrinterState.PREPARING -> "Preparing" to StatusTone.ACTIVE
            PrinterState.PRINTING -> "Printing" to StatusTone.ACTIVE
            PrinterState.PAUSED -> "Paused" to StatusTone.PAUSED
            PrinterState.FINISHED -> "Finished" to StatusTone.SUCCESS
            PrinterState.FAILED -> "Failed" to StatusTone.ERROR
            PrinterState.UNKNOWN -> "Unknown" to StatusTone.IDLE
        }
    }

    return PrinterUi(
        id = summary.id,
        name = summary.name.trim(),
        model = summary.model,
        firmware = summary.firmware,
        statusLabel = label,
        tone = tone,
        isOnline = isOnline,
        isOff = connection == ConnectionState.DISCONNECTED,
        job = status?.takeIf { isOnline && state in SHOWS_JOB }?.let { presentJob(it, state, nowMs, zone, locale) },
        // "Paused" under a "Paused" pill says nothing new.
        stage = status?.message?.takeIf { isOnline && !it.equals(label, ignoreCase = true) },
        nozzle = status?.takeIf { showsSettings }?.let { temperature(it.nozzleCelsius, it.nozzleTargetCelsius) },
        bed = status?.takeIf { showsSettings }?.let { temperature(it.bedCelsius, it.bedTargetCelsius) },
        updatedText = status?.let { "Updated ${formatAgo(nowMs - it.observedAtEpochMs)}" },
        updatedAtMs = status?.observedAtEpochMs,
        offlineReason = status?.message?.takeIf { !isOnline && it.isNotBlank() },
        isStale = isStale,
        canPause = controllable && (state == PrinterState.PRINTING || state == PrinterState.PREPARING),
        canResume = controllable && state == PrinterState.PAUSED,
        printInProgress = state == PrinterState.PREPARING || state == PrinterState.PRINTING || state == PrinterState.PAUSED,
        canStop = controllable && state in ACTIVE,
        canStartPrint = controllable && state in setOf(PrinterState.IDLE, PrinterState.FINISHED, PrinterState.FAILED),
        canSetTemperature = settable,
        lightOn = status?.lightOn?.takeIf { showsSettings },
        videoRecording = status?.videoRecording?.takeIf { showsSettings },
        canToggleLight = settable,
        fans = status?.takeIf { showsSettings }?.let { current ->
            fansFor(summary.model, current).map { fan ->
                FanUi(fan.id, fanName(summary.model, current, fan.id), fan.percent, fan.control)
            }
        }.orEmpty(),
        airductMode = status?.takeIf { showsSettings }?.let { airductModeName(it.airductMode) },
        // By hand while it isn't printing; away from home the command doesn't reach it yet.
        airductChoices = status?.takeIf { settable && state !in ACTIVE }
            ?.airductModes?.mapNotNull { m -> airductModeName(m)?.let { m to it } }?.takeIf { it.size > 1 }.orEmpty(),
        steps = status?.takeIf { isOnline && (state == PrinterState.PREPARING || state == PrinterState.PRINTING || state == PrinterState.PAUSED) }
            ?.printSteps().orEmpty(),
        canSetFans = settable,
        viaCloud = isOnline && status?.viaCloud == true,
        speedLevel = status?.speedLevel?.takeIf { showsSettings },
        canSetSpeed = settable && state in ACTIVE,
        controlsNote = status?.controlsNote?.takeIf { isOnline && !controllable },
        // Old news can't say whether a print started meanwhile (from the printer's screen, Handy or Studio).
        canMove = controllable && state in MOVABLE && !isStale,
        moveNote = when {
            !isOnline -> "${summary.name} isn't connected."
            !controllable -> status?.controlsNote ?: "Controls are off for this printer."
            state in PRINT_RUNNING_STATES -> "Pause the print to move things."
            state !in MOVABLE -> "Waiting for ${summary.name}."
            isStale -> "Waiting for ${summary.name} to update."
            else -> null
        },
        homedAxes = status?.homedAxes?.takeIf { isOnline },
        canCalibrate = controllable && state in CALIBRATABLE && !isStale,
        motorNoiseCalibration = status?.motorNoiseCalibration == true,
        alerts = status?.alerts?.takeIf { isOnline }.orEmpty(),
        firmwareOffer = status?.takeIf { isOnline && it.firmwareUpdate }?.let { it.firmwareNewVersion.orEmpty() },
        bedSlinger = summary.model?.lowercase()?.removePrefix("bambu lab ")?.trim()?.let { it == "a1" || it == "a1 mini" } == true,
    )
}

/** The states in which the head, bed and extruder may move (Bambu Studio allows paused too). */
private val MOVABLE = setOf(PrinterState.IDLE, PrinterState.PAUSED, PrinterState.FINISHED, PrinterState.FAILED)

/** A calibration ends a print, so paused doesn't count here (issue #11). */
private val CALIBRATABLE = setOf(PrinterState.IDLE, PrinterState.FINISHED, PrinterState.FAILED)

private fun presentJob(status: PrinterStatus, state: PrinterState, nowMs: Long, zone: ZoneId, locale: Locale): JobUi? {
    val name = status.jobName ?: return null
    val percent = status.progressPercent?.takeIf { state != PrinterState.PREPARING || it > 0 }
    val remaining = status.remainingSeconds?.takeIf { state in ACTIVE && it > 0 }
    val layer = status.layer
    val total = status.totalLayers
    return JobUi(
        name = name,
        progress = percent?.let { it / 100f },
        percentText = percent?.let { "$it%" },
        remainingText = remaining?.let { "${formatDuration(it)} left" },
        // A paused print has no honest finish time.
        etaText = remaining?.takeIf { state != PrinterState.PAUSED }?.let { "Done ${formatEta(nowMs, it, zone, locale)}" },
        layerText = if (layer != null && total != null && total > 0 && layer > 0) "Layer $layer of $total" else null,
        filamentText = activeSpool(status, state)?.first,
        filamentColor = activeSpool(status, state)?.second,
    )
}

/** The loaded spool while a print runs: its slot and product ("A2 · PLA Basic") and colour. */
private fun activeSpool(status: PrinterStatus, state: PrinterState): Pair<String, String?>? {
    if (state !in ACTIVE) return null
    val filament = status.filament ?: return null
    val ref = filament.loaded ?: return null
    val slot = filament.slot(ref) ?: return null
    val what = slot.name?.takeIf { it.isNotBlank() } ?: slot.type?.takeIf { it.isNotBlank() } ?: return null
    return "${dev.skye.orcahandy.core.FilamentIds.slotName(ref, filament.external.size > 1)} · $what" to slot.color
}

private fun temperature(current: Double?, target: Int?): TemperatureUi? {
    if (current == null && target == null) return null
    // A target under room temperature is a heater that's off: the P2S reports 2° or 5° then (not "Cooling to 2°").
    val goal = target?.takeIf { it >= MIN_TARGET_CELSIUS }
    val (trend, words) = when {
        goal == null && current != null && current >= STILL_WARM_CELSIUS -> HeatTrend.COOLING to "Off · cooling down"
        goal == null -> HeatTrend.OFF to "Off"
        current == null -> HeatTrend.HOLDING to "Set to $goal°"
        current < goal - AT_TARGET_CELSIUS -> HeatTrend.HEATING to "Heating to $goal°"
        current > goal + AT_TARGET_CELSIUS -> HeatTrend.COOLING to "Cooling to $goal°"
        else -> HeatTrend.HOLDING to "At $goal°"
    }
    return TemperatureUi(
        current = current?.let(::formatCelsius) ?: "–",
        target = words,
        currentCelsius = current,
        targetCelsius = target,
        trend = trend,
    )
}

/** Close enough to the target to call it there. */
private const val AT_TARGET_CELSIUS = 2.0

/** A heater that is off but at least this warm is still cooling down. */
private const val STILL_WARM_CELSIUS = 40.0

/** Below this a heater's target means it's off: nothing heats to under room temperature. */
private const val MIN_TARGET_CELSIUS = 20

/** One line for the app bar: "1 printing · 1 ready · 1 offline". Zero counts are left out. */
fun summarize(printers: List<PrinterUi>): String {
    if (printers.isEmpty()) return "No printers"
    val printing = printers.count { it.isOnline && it.tone == StatusTone.ACTIVE }
    val paused = printers.count { it.isOnline && it.tone == StatusTone.PAUSED }
    val offline = printers.count { !it.isOnline }
    val ready = printers.size - printing - paused - offline
    return listOf(printing to "printing", paused to "paused", ready to "ready", offline to "offline")
        .filter { it.first > 0 }
        .joinToString("  ·  ") { "${it.first} ${it.second}" }
}

/** One fan on the printer page. */
data class FanUi(
    val id: Int,
    /** "Part fan", "Left aux fan"... */
    val name: String,
    val percent: Int?,
    /** Whether the user can set it in the printer's current air-duct mode. */
    val control: FanControl,
)

/** Which print a "don't ask again" about the light belongs to: this printer and this job. */
val PrinterUi.lightWarningKey: String
    get() = id.value + "|" + (job?.name ?: "")

/**
 * True when switching the light now should ask first: it is on, a print is under way, and the
 * owner has not said "don't ask again" for this print ([notAgainFor] is that print's key).
 */
fun shouldWarnBeforeLightOff(printer: PrinterUi, notAgainFor: String?): Boolean =
    printer.lightOn == true && printer.printInProgress && notAgainFor != printer.lightWarningKey
