package dev.skye.orcahandy.core.lan

import dev.skye.orcahandy.core.fixed
import dev.skye.orcahandy.core.HexBits
import dev.skye.orcahandy.core.Axis
import dev.skye.orcahandy.core.JsonValue
import kotlin.math.abs

/**
 * How Bambu printers take motion commands, read as Bambu Studio does it
 * (`DeviceCore/DevAxis.cpp`, `DevAxis.h`, `StatusPanel.cpp`,
 * `DeviceManager.cpp` `command_extruder_control`). Native plugin-host builds
 * the same shapes for signed commands (`op_printer_command`); keep them in step.
 */
internal object BambuMotion {
    /** What a printer's report says about its motion commands. */
    data class Support(
        /** `fun` bit 38: the printer's own `xyz_ctrl` (1 or 10 mm); otherwise relative G-code. */
        val printerMoves: Boolean = false,
        /** `fun` bit 32: the printer's own `back_to_center`; otherwise `G28`. */
        val printerHoming: Boolean = false,
        /**
         * The new report format (`cfg`, `fun`, `aux` and `stat` all present, Studio's
         * `is_enable_np`): the extruder takes `set_extrusion_length`; otherwise G-code.
         */
        val extrusionCommand: Boolean = false,
        /** The working extruder for `set_extrusion_length` (two-nozzle printers); 0 otherwise. */
        val extruder: Int = 0,
        /** `fun` bit 10: motor noise cancellation among the calibrations (Studio's `is_support_motor_noise_cali`). */
        val motorNoiseCalibration: Boolean = false,
    )

    private const val HOMING_BIT = 32
    private const val MOTOR_NOISE_CALIBRATION_BIT = 10
    private const val AXIS_CONTROL_BIT = 38

    /** Bambu Studio's speeds: X and Y at 3000 mm/min, Z and the extruder at 900. */
    private const val XY_FEED = 3000
    private const val Z_FEED = 900
    private const val E_FEED = 900

    fun support(fields: Map<String, JsonValue>): Support {
        val bits = (fields["fun"] as? JsonValue.Str)?.value?.trim()?.takeIf { it.isNotEmpty() }
            ?.let { runCatching { HexBits.parse(it) }.getOrNull() }
        val newFormat = listOf("cfg", "fun", "aux", "stat").all { fields[it] != null }
        val extruder = ((fields["device"] as? JsonValue.Obj)?.fields?.get("extruder") as? JsonValue.Obj)
            ?.fields?.get("state")?.let(::long)?.let { (it ushr 4) and 0xF }?.takeIf { it != 0xFL }?.toInt() ?: 0
        return Support(
            printerMoves = bits?.testBit(AXIS_CONTROL_BIT) == true,
            printerHoming = bits?.testBit(HOMING_BIT) == true,
            extrusionCommand = newFormat,
            extruder = extruder,
            motorNoiseCalibration = bits?.testBit(MOTOR_NOISE_CALIBRATION_BIT) == true,
        )
    }

    /**
     * `home_flag` bits 0 to 2: X, Y and Z homed since power-on. Bambu Studio
     * treats a missing or zero flag as "homed" (it knows nothing); here that is
     * null, unknown, and the app does not warn.
     */
    fun homedAxes(value: JsonValue?): Set<Axis>? {
        val flag = long(value)?.takeIf { it != 0L } ?: return null
        return Axis.entries.filterIndexed { bit, _ -> (flag ushr bit) and 1L == 1L }.toSet()
    }

    /**
     * Bed-slingers (A1, A1 mini: Studio's `printer_arch` "i3") move the bed on Y
     * and the gantry on Z, so Studio flips Y and Z there. Known from the serial's
     * model prefix, or the model name when there is no serial.
     */
    fun isBedSlinger(serial: String?, model: String? = null): Boolean {
        if (serial != null && BambuModels.fromSerial(serial) != null) return serial.startsWith("030") || serial.startsWith("039")
        val name = model?.lowercase()?.removePrefix("bambu lab ")?.trim() ?: return false
        return name == "a1" || name == "a1 mini" || name == "a1mini"
    }

    /** The signed distance the printer itself is sent for a user's [millimetres] on [axis] (see [isBedSlinger]). */
    fun printerMillimetres(axis: Axis, millimetres: Int, bedSlinger: Boolean): Int =
        if (bedSlinger && (axis == Axis.Y || axis == Axis.Z)) -millimetres else millimetres

    /**
     * One move of [printerMm] (±1 or ±10, already flipped for bed-slingers):
     * `xyz_ctrl` where the printer has it, else Studio's relative G-code with the
     * soft limits on and the positioning mode put back after.
     */
    fun moveBody(axis: Axis, printerMm: Int, support: Support): JsonValue.Obj {
        require(abs(printerMm) == 1 || abs(printerMm) == 10) { "a move is 1 or 10 mm" }
        if (support.printerMoves) {
            return JsonValue.Obj(
                linkedMapOf(
                    "command" to JsonValue.Str("xyz_ctrl"),
                    "axis" to JsonValue.Str(axis.name),
                    "dir" to JsonValue.Num(if (printerMm > 0) "1" else "-1"),
                    "mode" to JsonValue.Num(if (abs(printerMm) >= 10) "1" else "0"),
                ),
            )
        }
        val feed = if (axis == Axis.Z) Z_FEED else XY_FEED
        val distance = printerMm.toDouble().fixed(1)
        return gcode("M211 S \nM211 X1 Y1 Z1\nM1002 push_ref_mode\nG91 \nG1 ${axis.name}$distance F$feed\nM1002 pop_ref_mode\nM211 R\n")
    }

    /** Home: `back_to_center` where the printer has it, else `G28` (only X while a print is paused, as Studio does). */
    fun homeBody(support: Support, paused: Boolean): JsonValue.Obj =
        if (support.printerHoming) {
            JsonValue.Obj(linkedMapOf("command" to JsonValue.Str("back_to_center")))
        } else {
            gcode(if (paused) "G28 X\n" else "G28 \n")
        }

    /** Pushes (positive) or pulls (negative) [millimetres] of filament: `set_extrusion_length`, else `M83` and `G0 E`. */
    fun extrudeBody(millimetres: Int, support: Support): JsonValue.Obj {
        require(abs(millimetres) == 10) { "the extruder moves 10 mm" }
        if (support.extrusionCommand) {
            return JsonValue.Obj(
                linkedMapOf(
                    "command" to JsonValue.Str("set_extrusion_length"),
                    "extruder_index" to JsonValue.Num(support.extruder.toString()),
                    "length" to JsonValue.Num(millimetres.toString()),
                ),
            )
        }
        val distance = millimetres.toDouble().fixed(1)
        return gcode("M83 \nG0 E$distance F$E_FEED\n")
    }

    /** The printer's calibrations: Bambu's `calibration` with the [option] bits ([dev.skye.orcahandy.core.CalibrationOptions]). */
    fun calibrationBody(option: Int): JsonValue.Obj = JsonValue.Obj(
        linkedMapOf("command" to JsonValue.Str("calibration"), "option" to JsonValue.Num(option.toString())),
    )

    private fun gcode(lines: String) = JsonValue.Obj(
        linkedMapOf("command" to JsonValue.Str("gcode_line"), "param" to JsonValue.Str(lines)),
    )

    private fun long(value: JsonValue?): Long? = when (value) {
        is JsonValue.Num -> value.asLongOrNull() ?: value.literal.toDoubleOrNull()?.toLong()
        is JsonValue.Str -> value.value.trim().toLongOrNull()
        else -> null
    }
}
