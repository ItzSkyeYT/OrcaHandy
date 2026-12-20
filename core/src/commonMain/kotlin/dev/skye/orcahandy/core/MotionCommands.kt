package dev.skye.orcahandy.core

import kotlin.math.abs

/*
 * Moving the head, the bed or the extruder ([PrinterCommand.Motion]): the
 * bounds, the printer-state rule, the v1 encoding, and reading a request back
 * in an adapter. Kept here, apart from the shared command files, so other
 * command groups and this one each add a single line there.
 */

/** A printer axis, named as Bambu Studio names them. */
enum class Axis { X, Y, Z }

object MotionLimits {
    /**
     * One move is 1 or 10 mm either way: what Bambu Studio offers, and all a
     * printer's own move command (`xyz_ctrl`) knows. Longer moves are several
     * 10 mm moves ([MotionQueue]).
     */
    val MOVE_STEPS_MM: Set<Int> = setOf(1, 10)

    /** The extruder moves 10 mm at a time, as in Bambu Studio. */
    const val EXTRUDE_MM: Int = 10

    /** Bambu Studio's rule: the extruder moves only with the nozzle this hot or hotter. */
    const val EXTRUDE_MIN_NOZZLE_CELSIUS: Int = 170
}

/** The v1 request types of the motion commands. */
val MOTION_REQUEST_TYPES: Set<String> = setOf("move", "home", "extrude", "calibrate")

/**
 * The `option` bits of Bambu's `calibration` command (Bambu Studio and OrcaSlicer,
 * `MachineObject::command_start_calibration`): bit 0 the X1's lidar, 1 bed levelling,
 * 2 vibration compensation, 3 motor noise, 4 nozzle offset (two-nozzle printers), 5 the
 * heatbed (H2D), 6 the nozzle clumping position. Only 1 to 3 are offered so far.
 */
object CalibrationOptions {
    const val BED_LEVELING = 1 shl 1
    const val VIBRATION = 1 shl 2
    const val MOTOR_NOISE = 1 shl 3

    fun bits(bedLeveling: Boolean, vibration: Boolean, motorNoise: Boolean): Int =
        (if (bedLeveling) BED_LEVELING else 0) or (if (vibration) VIBRATION else 0) or (if (motorNoise) MOTOR_NOISE else 0)
}

/** The option bits of a [PrinterCommand.Calibrate]. */
val PrinterCommand.Calibrate.optionBits: Int get() = CalibrationOptions.bits(bedLeveling, vibration, motorNoise)

/** True for the commands that move something on the printer (axes, extruder). */
val PrinterCommand.isMotion: Boolean
    get() = this is PrinterCommand.Motion

/** The printer states in which nothing may move: a print is running or about to. */
val PRINT_RUNNING_STATES: Set<PrinterState> = setOf(PrinterState.PRINTING, PrinterState.PREPARING)

/**
 * Why a motion command must not go to a printer in [state] with its nozzle at
 * [nozzleCelsius], or null when it may (and for every other command). Idle,
 * paused (as Bambu Studio allows), finished and failed printers may move; a
 * running print, or a state the printer hasn't reported, may not. Adapters
 * check this against the printer's own report before anything is sent.
 */
fun PrinterCommand.motionProblem(state: PrinterState, nozzleCelsius: Double?): String? {
    if (this !is PrinterCommand.Motion) return null
    return when {
        this is PrinterCommand.Calibrate && (state in PRINT_RUNNING_STATES || state == PrinterState.PAUSED) ->
            "Can't calibrate during a print."
        state in PRINT_RUNNING_STATES -> "Pause the print to move things."
        state == PrinterState.UNKNOWN -> "The printer hasn't reported yet."
        this is PrinterCommand.Extrude && (nozzleCelsius ?: 0.0) < MotionLimits.EXTRUDE_MIN_NOZZLE_CELSIUS ->
            "Heat the nozzle to ${MotionLimits.EXTRUDE_MIN_NOZZLE_CELSIUS} °C or more first."
        else -> null
    }
}

/** The contract's bounds ([validationProblem] for motion). */
internal fun PrinterCommand.Motion.boundsProblem(): String? = when (this) {
    is PrinterCommand.Move -> if (abs(millimetres) in MotionLimits.MOVE_STEPS_MM) null else "A move is 1 or 10 mm."
    is PrinterCommand.Extrude -> if (abs(millimetres) == MotionLimits.EXTRUDE_MM) null else "The extruder moves 10 mm at a time."
    is PrinterCommand.Home -> null
    is PrinterCommand.Calibrate -> if (optionBits == 0) "Pick at least one calibration." else null
}

/** The allow-listed v1 request type. */
internal fun PrinterCommand.Motion.requestType(): String = when (this) {
    is PrinterCommand.Move -> "move"
    is PrinterCommand.Home -> "home"
    is PrinterCommand.Extrude -> "extrude"
    is PrinterCommand.Calibrate -> "calibrate"
}

/** The v1 payload beside `printer_id`. */
internal fun PrinterCommand.Motion.payload(): Map<String, JsonValue> = when (this) {
    is PrinterCommand.Move -> mapOf(
        "axis" to JsonValue.Str(axis.name),
        "millimetres" to JsonValue.Num(millimetres.toString()),
    )
    is PrinterCommand.Extrude -> mapOf("millimetres" to JsonValue.Num(millimetres.toString()))
    is PrinterCommand.Home -> emptyMap()
    is PrinterCommand.Calibrate -> mapOf(
        "bed_leveling" to JsonValue.Bool(bedLeveling),
        "vibration" to JsonValue.Bool(vibration),
        "motor_noise" to JsonValue.Bool(motorNoise),
    )
}

/**
 * The command a `move`, `home` or `extrude` request carries, read back by an
 * adapter for [printerId]; null when it can't be read (bounds are checked
 * separately, with [validationProblem]).
 */
internal fun motionCommandOf(request: GatewayEnvelope, printerId: PrinterId): PrinterCommand.Motion? {
    val fields = request.payload.fields
    val millimetres = (fields["millimetres"] as? JsonValue.Num)?.asLongOrNull()?.takeIf { it in -1000..1000 }?.toInt()
    return when (request.type) {
        "move" -> {
            val axis = (fields["axis"] as? JsonValue.Str)?.value?.let { name -> Axis.entries.firstOrNull { it.name == name } }
            if (axis == null || millimetres == null) null else PrinterCommand.Move(printerId, axis, millimetres)
        }
        "home" -> PrinterCommand.Home(printerId)
        "extrude" -> millimetres?.let { PrinterCommand.Extrude(printerId, it) }
        "calibrate" -> {
            fun flag(name: String) = (fields[name] as? JsonValue.Bool)?.value
            val bed = flag("bed_leveling")
            val vibration = flag("vibration")
            val motor = flag("motor_noise")
            if (bed == null || vibration == null || motor == null) null else PrinterCommand.Calibrate(printerId, bed, vibration, motor)
        }
        else -> null
    }
}
