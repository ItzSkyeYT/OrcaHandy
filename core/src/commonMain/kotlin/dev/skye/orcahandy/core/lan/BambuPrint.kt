package dev.skye.orcahandy.core.lan

import dev.skye.orcahandy.core.JsonValue

/**
 * Starting a print of a file that is already on the printer ("print from storage", Bambu Studio's
 * Device -> Files -> Print; facts from open-bamboo-networking's notes 08.08, no code taken): MQTT
 * `project_file` with the file's name, plate 1's G-code inside the 3MF, `md5` "from_sd_card" and no URL
 * (the printer finds the file by name). The AMS is used or not as asked, with no mapping: the printer
 * matches the plate's filaments itself. Experimental (off unless turned on in Settings) until tried on a printer.
 * plugin-host builds the same shape for the signed path; keep them in step.
 */
internal object BambuPrint {
    /**
     * The `print` body (without `sequence_id`) for [path] on the printer. [amsMapping] and [amsMapping2]
     * are Studio's two mapping arrays (see PrintMapping), empty when no spools were chosen. Only used for
     * printers in Developer Mode; others go through the plugin's start_sdcard_print, as Studio does.
     */
    fun projectFile(
        path: String,
        useAms: Boolean,
        plate: Int = 1,
        amsMapping: JsonValue.Arr = JsonValue.Arr(emptyList()),
        amsMapping2: JsonValue.Arr = JsonValue.Arr(emptyList()),
        bedLeveling: Boolean = true,
        flowCalibration: Boolean = false,
        timelapse: Boolean = false,
    ): JsonValue.Obj {
        val file = path.substringAfterLast('/')
        val name = file.removeSuffix(".3mf").removeSuffix(".gcode")
        return JsonValue.Obj(
            linkedMapOf(
                "command" to JsonValue.Str("project_file"),
                "param" to JsonValue.Str("Metadata/plate_$plate.gcode"),
                "project_id" to JsonValue.Str("0"),
                "profile_id" to JsonValue.Str("0"),
                "task_id" to JsonValue.Str("0"),
                "subtask_id" to JsonValue.Str("0"),
                "subtask_name" to JsonValue.Str(name),
                "file" to JsonValue.Str(file),
                "md5" to JsonValue.Str("from_sd_card"),
                "bed_type" to JsonValue.Str("auto"),
                "bed_leveling" to JsonValue.Bool(bedLeveling),
                "flow_cali" to JsonValue.Bool(flowCalibration),
                "vibration_cali" to JsonValue.Bool(false),
                "layer_inspect" to JsonValue.Bool(true),
                "timelapse" to JsonValue.Bool(timelapse),
                "use_ams" to JsonValue.Bool(useAms),
                "ams_mapping" to amsMapping,
                "ams_mapping2" to amsMapping2,
                "auto_bed_leveling" to JsonValue.Num("2"),
                "cfg" to JsonValue.Str("0"),
                "extrude_cali_flag" to JsonValue.Num("0"),
                "nozzle_offset_cali" to JsonValue.Num("0"),
            ),
        )
    }
}
