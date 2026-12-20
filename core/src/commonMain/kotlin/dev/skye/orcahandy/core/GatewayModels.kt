package dev.skye.orcahandy.core

import kotlin.jvm.JvmInline

@JvmInline
value class PrinterId(val value: String)

enum class AuthState {
    SIGNED_OUT,
    LOGIN_REQUIRED,
    SIGNED_IN,
    EXPIRED,
    ERROR,
}

enum class ConnectionState {
    UNKNOWN,
    CONNECTING,
    CONNECTED,
    DISCONNECTED,
    RECONNECTING,
}

enum class PrinterState {
    UNKNOWN,
    IDLE,
    PREPARING,
    PRINTING,
    PAUSED,
    FINISHED,
    FAILED,
}

data class LoginRequest(
    val authorizationUri: String,
    val callbackScheme: String,
)

data class PrinterSummary(
    val id: PrinterId,
    val name: String,
    val model: String?,
    val connection: ConnectionState,
    val state: PrinterState,
    /** The printer's firmware version as it reports it, for example "01.03.00.00". */
    val firmware: String? = null,
)

data class PrinterStatus(
    val printerId: PrinterId,
    val connection: ConnectionState,
    val state: PrinterState,
    val jobName: String? = null,
    val progressPercent: Int? = null,
    val layer: Int? = null,
    val totalLayers: Int? = null,
    val remainingSeconds: Long? = null,
    val message: String? = null,
    val nozzleCelsius: Double? = null,
    val nozzleTargetCelsius: Int? = null,
    val bedCelsius: Double? = null,
    val bedTargetCelsius: Int? = null,
    /** False when the printer refuses commands from this app (for example Developer Mode off); null when unknown. */
    val controlsAvailable: Boolean? = null,
    /** User-facing explanation when [controlsAvailable] is false. */
    val controlsNote: String? = null,
    /** The chamber light, when the printer reports it. */
    val lightOn: Boolean? = null,
    /** The printer's own full-quality video of each print (`ipcam.ipcam_record`), when it reports it. */
    val videoRecording: Boolean? = null,
    /** The printer making its own timelapse of the print under way (`ipcam.timelapse`), when it reports it. */
    val printerTimelapse: Boolean? = null,
    /** The fans this printer has, in the order it lists them; empty until it reports them. */
    val fans: List<FanStatus> = emptyList(),
    /**
     * The air-duct mode on printers that have one (P2S, H2D...): 0 cooling,
     * 1 heating, 2 exhaust, 3 full cooling; null on the others.
     */
    val airductMode: Int? = null,
    /** The air duct's sub-mode (for cooling: 0 filter off, 1 on); null when not reported. */
    val airductSubMode: Int? = null,
    /** The air-duct modes it offers (0 cooling, 1 heating...), the exhaust mode left out. */
    val airductModes: List<Int> = emptyList(),
    /** The steps this print goes through before it prints (`stg`), and the one it's on (`stg_cur`). */
    val stagePlan: List<Int> = emptyList(),
    val stageNow: Int? = null,
    /** True when the printer lists its own fans (an air duct); they are then set with Bambu's `set_fan`. */
    val airduct: Boolean = false,
    /**
     * True when this status of a printer added by IP address came through Bambu
     * Cloud, because the local network could not reach it (away from home).
     */
    val viaCloud: Boolean = false,
    /** The print-speed preset: 1 silent, 2 standard, 3 sport, 4 ludicrous. */
    val speedLevel: Int? = null,
    /** When the print on now started, as the printer says; null when idle or not reported. */
    val jobStartedAtEpochMs: Long? = null,
    /**
     * The axes the printer has homed since it was switched on; null when it doesn't say.
     * Moving an axis that isn't homed may hit the end of the printer, so the app warns first.
     */
    val homedAxes: Set<Axis>? = null,
    /** The printer offers motor noise cancellation among its calibrations (`fun` bit 10, as Bambu Studio reads it). */
    val motorNoiseCalibration: Boolean = false,
    /** The AMS units, spools and what is loaded; null when the printer hasn't reported them. */
    val filament: FilamentStatus? = null,
    /** The printer's own health messages (Bambu's HMS), worst first as the printer lists them; empty when clear. */
    val alerts: List<PrinterAlert> = emptyList(),
    /** True when the printer says a firmware update waits ([firmwareNewVersion] names it when known). */
    val firmwareUpdate: Boolean = false,
    val firmwareNewVersion: String? = null,
    val observedAtEpochMs: Long,
)

data class JobFile(
    val id: String,
    val name: String,
    val sizeBytes: Long?,
    val source: JobSource,
)

enum class JobSource {
    PRINTER_STORAGE,
    CLOUD_LIBRARY,
    PHONE,
}

sealed interface GatewayEvent {
    data class AuthChanged(val state: AuthState) : GatewayEvent
    data class PrinterChanged(val printer: PrinterSummary) : GatewayEvent
    data class StatusChanged(val status: PrinterStatus) : GatewayEvent
    data class JobChanged(val printerId: PrinterId, val job: JobFile?) : GatewayEvent
    data class CommandFinished(val result: CommandResult) : GatewayEvent
    /** [printerId] is set when the problem is about one printer; it clears once that printer connects. */
    data class GatewayError(val code: String, val message: String, val printerId: PrinterId? = null) : GatewayEvent
}

sealed interface PrinterCommand {
    val printerId: PrinterId

    data class Pause(override val printerId: PrinterId) : PrinterCommand
    data class Resume(override val printerId: PrinterId) : PrinterCommand
    data class Stop(override val printerId: PrinterId) : PrinterCommand
    data class SetNozzleTemperature(
        override val printerId: PrinterId,
        val celsius: Int,
    ) : PrinterCommand
    data class SetBedTemperature(
        override val printerId: PrinterId,
        val celsius: Int,
    ) : PrinterCommand

    /** The chamber light on or off. */
    data class SetLight(
        override val printerId: PrinterId,
        val on: Boolean,
    ) : PrinterCommand

    /** One fan's speed, 0 (off) to 100 percent, by its [FanStatus.id]. */
    /** The air duct's mode (P2S, H2D...): 0 cooling, 1 heating, as Bambu Studio switches it. */
    data class SetAirduct(override val printerId: PrinterId, val mode: Int) : PrinterCommand

    /**
     * The printer's own video of each print on its USB drive or SD card (Bambu Studio's "auto-record monitoring";
     * separate from the timelapse). It can fill a P2S's 8 GB drive mid-print ("not enough space").
     */
    data class SetVideoRecording(override val printerId: PrinterId, val on: Boolean) : PrinterCommand

    data class SetFan(
        override val printerId: PrinterId,
        val fanId: Int,
        val percent: Int,
    ) : PrinterCommand

    /** The print-speed preset, 1 (silent) to 4 (ludicrous); only while printing. */
    data class SetSpeed(
        override val printerId: PrinterId,
        val level: Int,
    ) : PrinterCommand

    /**
     * Moving the head, the bed or the extruder: [Move], [Home] and [Extrude],
     * one group so shared `when`s take a single line. Bounds, state rules and
     * their encoding are in MotionCommands.kt.
     */
    sealed interface Motion : PrinterCommand

    /**
     * Moves the print head (X, Y) or the bed (Z) by [millimetres], relative to
     * where it is: 1 or 10 mm either way ([MotionLimits.MOVE_STEPS_MM]).
     * Directions are as the user sees them on a CoreXY printer, as in Bambu
     * Studio: X+ moves the head right, Y+ to the back, Z+ moves the bed away
     * from the nozzle (down). Adapters flip Y and Z on bed-slingers as Studio
     * does. Refused while a print runs ([motionProblem]); never sent twice.
     */
    data class Move(
        override val printerId: PrinterId,
        val axis: Axis,
        val millimetres: Int,
    ) : Motion

    /** Homes every axis. Refused while a print runs. */
    data class Home(override val printerId: PrinterId) : Motion

    /**
     * Pushes (positive) or pulls (negative) filament through the nozzle by
     * [millimetres]: always 10 ([MotionLimits.EXTRUDE_MM]), only with the
     * nozzle at [MotionLimits.EXTRUDE_MIN_NOZZLE_CELSIUS] or more, and not
     * while a print runs.
     */
    data class Extrude(
        override val printerId: PrinterId,
        val millimetres: Int,
    ) : Motion

    /**
     * The printer's own calibrations (issue #11): bed levelling, vibration compensation and motor noise
     * cancellation, as Bambu Studio's calibration dialog starts them (`calibration` with an option
     * bitmask, [CalibrationOptions]). Only while idle, finished or failed, never during a print, paused
     * or not; never sent twice. Motor noise only on printers that say they have it
     * ([PrinterStatus.motorNoiseCalibration]).
     */
    data class Calibrate(
        override val printerId: PrinterId,
        val bedLeveling: Boolean,
        val vibration: Boolean,
        val motorNoise: Boolean,
    ) : Motion
}

/**
 * One fan a printer has, as it reports it. Newer printers (P2S, H2D...) list
 * their fans themselves (Bambu's "air duct"); for the others the classic part,
 * aux and chamber fans are used, as Bambu Studio does.
 */
data class FanStatus(
    /** Bambu's fan id, see [FanIds]. */
    val id: Int,
    /** Speed in percent (10 % steps on Bambu printers), when reported. */
    val percent: Int?,
    val control: FanControl = FanControl.MANUAL,
)

/** Whether the user can set a fan in the printer's current air-duct mode. */
enum class FanControl {
    /** The user sets it. */
    MANUAL,

    /** The printer runs it itself in this mode. */
    AUTO,

    /** Held off in this mode. */
    OFF,
}

/** Bambu's fan ids (Bambu Studio's AIR_FUN), which are also the `M106 P` numbers of the classic fans. */
object FanIds {
    const val HOTEND = 0
    const val PART = 1
    const val AUX = 2
    const val CHAMBER = 3
    const val HOTEND_2 = 4
    const val BOARD = 5
    const val INNER_LOOP = 6
    const val AUX_2 = 10
    val RANGE = 0..255
}

/** A start refused only because the connection dropped after it went out: it may have started. */
const val START_MAYBE_SENT = "Connection dropped after sending. Check the printer before retrying."

data class PrintRequest(
    val printerId: PrinterId,
    val file: JobFile,
    val cloudMode: CloudPrintMode,
    val confirmUploadToCloud: Boolean,
    /** Print from the AMS (the printer matches the plate's filaments), or from the external spool. */
    val useAms: Boolean = true,
    /** The plate to print, from 1. */
    val plate: Int = 1,
    /** The spool chosen for each of the file's filaments; null: none sent (the printer decides). */
    val mapping: PrintMapping? = null,
    val bedLeveling: Boolean = true,
    val flowCalibration: Boolean = false,
    /**
     * The printer films the print itself, one picture a layer (Bambu's traditional timelapse: no purge tower, the head where
     * it is). On unless asked otherwise: the printer's own video, not the phone's (the smooth one's tower wastes
     * filament).
     */
    val timelapse: Boolean = true,
)

enum class CloudPrintMode {
    CLOUD_ONLY,
    LAN_FIRST,
    LAN_ONLY,
}

data class CommandResult(
    val accepted: Boolean,
    val operationId: String? = null,
    val message: String? = null,
    /**
     * True only when the printer itself answered that it took the command. False
     * when it went out without an answer ("Sent to the printer.") or was refused.
     * A long move goes on to its next step only after a confirmed one.
     */
    val confirmed: Boolean = false,
)

data class CameraSession(
    val printerId: PrinterId,
    val streamDescriptor: String,
    val close: () -> Unit,
)

/** One step a print goes through before printing ("Changing filament"), done, under way or still to come. */
data class PrintStep(val name: String, val state: State) {
    enum class State { DONE, NOW, NEXT }
}
