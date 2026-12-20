package dev.skye.orcahandy.core.lan

import dev.skye.orcahandy.core.PrintStep
import kotlin.math.roundToLong
import dev.skye.orcahandy.core.hex
import dev.skye.orcahandy.core.HexBits
import dev.skye.orcahandy.core.Axis
import dev.skye.orcahandy.core.FanControl
import dev.skye.orcahandy.core.FanIds
import dev.skye.orcahandy.core.FanStatus
import dev.skye.orcahandy.core.FilamentStatus
import dev.skye.orcahandy.core.FilamentWire
import dev.skye.orcahandy.core.JsonValue
import dev.skye.orcahandy.core.PrinterState

/**
 * Reads Bambu Lab `device/<serial>/report` messages.
 *
 * Field names, units, and quirks, as tested against a P2S:
 * - P1 and A1 printers send only changed fields, so reports are deep-merged
 *   into a running state (objects merge, lists are replaced);
 * - `mc_remaining_time` is in minutes;
 * - newer models pack temperatures as `(target << 16) | current` under `device`;
 * - `print.fun` bit 29 set means Developer Mode is off (commands are refused).
 */
internal object BambuReport {
    /** What the app shows, read from the merged `print` object. */
    data class Snapshot(
        val state: PrinterState,
        val jobName: String?,
        val progressPercent: Int?,
        val remainingSeconds: Long?,
        val layer: Int?,
        val totalLayers: Int?,
        val nozzleCelsius: Double?,
        val nozzleTargetCelsius: Int?,
        val bedCelsius: Double?,
        val bedTargetCelsius: Int?,
        val message: String?,
        /** True when Developer Mode is on (commands allowed), false when off, null when unknown. */
        val developerMode: Boolean?,
        /** The chamber light, from `lights_report`; null when not reported. */
        val lightOn: Boolean? = null,
        /** The printer's own video of each print (`ipcam.ipcam_record`: "enable" / "disable"). */
        val videoRecording: Boolean? = null,
        /** The printer making its own timelapse of the print (`ipcam.timelapse`, as OrcaSlicer reads it). */
        val printerTimelapse: Boolean? = null,
        /** The printer's fans: its own list on air-duct printers, the classic ones otherwise. */
        val fans: List<FanStatus> = emptyList(),
        /** True when the printer lists its fans itself (`device.airduct`); fans are then set with `set_fan`. */
        val airduct: Boolean = false,
        val airductMode: Int? = null,
        val airductSubMode: Int? = null,
        /** The air-duct modes the printer offers (`modeList`, the exhaust mode left out, as Bambu Studio does). */
        val airductModes: List<Int> = emptyList(),
        /** The steps this print goes through before printing, in order (`stg`), and the one it's on (`stg_cur`). */
        val stagePlan: List<Int> = emptyList(),
        val stageNow: Int? = null,
        val speedLevel: Int? = null,
        /** When the print on now started (`gcode_start_time`), for the print log; null when idle or unknown. */
        val jobStartedAtEpochMs: Long? = null,
        /** The axes homed since power-on (`home_flag`); null when not reported. */
        val homedAxes: Set<Axis>? = null,
        /** Which motion commands this printer takes (from `fun` and the report's format). */
        val motion: BambuMotion.Support = BambuMotion.Support(),
        /** The AMS units, spools and what is loaded ([BambuFilament]). */
        val filament: FilamentStatus? = null,
        /** The printer's health messages ([BambuHms]); null when the report has none listed. */
        val alerts: List<dev.skye.orcahandy.core.PrinterAlert>? = null,
        /** True when the printer says a firmware update waits (`upgrade_state.new_version_state` 1); null when unknown. */
        val firmwareUpdate: Boolean? = null,
        /** The waiting version, when the printer names it. */
        val firmwareNewVersion: String? = null,
    )

    /**
     * Deep-merges [update] into [base]: objects merge recursively, everything else (lists too) is
     * replaced. One exception, as Bambu Studio reads it: the AMS unit list (`ams.ams`) merges unit by
     * unit `id`, so an update that leaves a unit's `tray` list out keeps its spools.
     */
    fun merge(base: JsonValue.Obj, update: JsonValue.Obj): JsonValue.Obj {
        val merged = LinkedHashMap(base.fields)
        for ((key, value) in update.fields) {
            val existing = merged[key]
            merged[key] = when {
                existing is JsonValue.Obj && value is JsonValue.Obj -> merge(existing, value)
                key == "ams" && existing is JsonValue.Arr && value is JsonValue.Arr -> mergeUnits(existing, value)
                else -> value
            }
        }
        return JsonValue.Obj(merged)
    }

    /** The units in [update] (units it leaves out are gone, as in Studio), each merged with what was known of it. */
    private fun mergeUnits(base: JsonValue.Arr, update: JsonValue.Arr): JsonValue.Arr {
        fun idOf(unit: JsonValue) = (unit as? JsonValue.Obj)?.fields?.get("id")?.let { (it as? JsonValue.Str)?.value ?: (it as? JsonValue.Num)?.literal }
        val known = base.items.mapNotNull { unit -> idOf(unit)?.let { it to unit } }.toMap()
        return JsonValue.Arr(
            update.items.map { unit ->
                val before = idOf(unit)?.let(known::get)
                if (before is JsonValue.Obj && unit is JsonValue.Obj) merge(before, unit) else unit
            },
        )
    }

    fun read(print: JsonValue.Obj): Snapshot {
        val fields = print.fields
        val gcodeState = (fields["gcode_state"] as? JsonValue.Str)?.value?.uppercase()
        val error = long(fields["print_error"]) ?: 0L
        val stopped = gcodeState == "FAILED" && (error == 0L || error == CANCELLED_ERROR)
        val state = when {
            stopped -> PrinterState.IDLE
            else -> when (gcodeState) {
                "IDLE" -> PrinterState.IDLE
                "PREPARE", "SLICING" -> PrinterState.PREPARING
                "RUNNING" -> PrinterState.PRINTING
                "PAUSE" -> PrinterState.PAUSED
                "FINISH" -> PrinterState.FINISHED
                "FAILED" -> PrinterState.FAILED
                else -> PrinterState.UNKNOWN
            }
        }
        val (nozzle, nozzleTarget) = nozzle(fields)
        val (bed, bedTarget) = bed(fields)
        val stage = long(fields["stg_cur"])?.toInt()?.let(::stageName)
        val airduct = (fields["device"] as? JsonValue.Obj)?.fields?.get("airduct") as? JsonValue.Obj
        return Snapshot(
            state = state,
            jobName = jobName(fields),
            progressPercent = long(fields["mc_percent"])?.toInt()?.coerceIn(0, 100),
            remainingSeconds = long(fields["mc_remaining_time"])?.takeIf { it >= 0 }?.times(60),
            layer = long(fields["layer_num"])?.toInt()?.takeIf { it >= 0 },
            totalLayers = long(fields["total_layer_num"])?.toInt()?.takeIf { it >= 0 },
            nozzleCelsius = nozzle,
            nozzleTargetCelsius = nozzleTarget,
            bedCelsius = bed,
            bedTargetCelsius = bedTarget,
            message = when {
                stopped -> "Print stopped"
                error != 0L && gcodeState == "FAILED" -> "Error ${errorCode(error)}"
                state == PrinterState.PAUSED && stage == null -> null
                else -> stage
            },
            developerMode = developerMode(fields["fun"]),
            lightOn = chamberLight(fields["lights_report"]),
            videoRecording = ((fields["ipcam"] as? JsonValue.Obj)?.fields?.get("ipcam_record") as? JsonValue.Str)?.value?.let {
                when (it) { "enable" -> true; "disable" -> false; else -> null }
            },
            printerTimelapse = ((fields["ipcam"] as? JsonValue.Obj)?.fields?.get("timelapse") as? JsonValue.Str)?.value?.let {
                when (it) { "enable" -> true; "disable" -> false; else -> null }
            },
            fans = airduct?.let(::airductFans) ?: classicFans(fields),
            airduct = airduct != null,
            airductMode = airduct?.let { long(it.fields["modeCur"])?.toInt() },
            airductSubMode = airduct?.let { long(it.fields["subMode"])?.toInt() },
            airductModes = airduct?.let { a ->
                (a.fields["modeList"] as? JsonValue.Arr)?.items.orEmpty()
                    .mapNotNull { (it as? JsonValue.Obj)?.fields?.get("modeId")?.let(::long)?.toInt() }
                    .filter { it != EXHAUST_MODE }.distinct()
            }.orEmpty(),
            stagePlan = (fields["stg"] as? JsonValue.Arr)?.items.orEmpty().mapNotNull { long(it)?.toInt() }.take(64),
            stageNow = long(fields["stg_cur"])?.toInt(),
            speedLevel = long(fields["spd_lvl"])?.toInt()?.takeIf { it in 1..4 },
            // Seconds since 1970, as a number or a string; only a plausible time is taken (after 2020).
            jobStartedAtEpochMs = long(fields["gcode_start_time"])?.takeIf { it in 1_577_836_800L..4_102_444_800L }?.times(1000)
                ?.takeIf { state == PrinterState.PREPARING || state == PrinterState.PRINTING || state == PrinterState.PAUSED },
            homedAxes = BambuMotion.homedAxes(fields["home_flag"]),
            motion = BambuMotion.support(fields),
            filament = BambuFilament.read(fields),
            alerts = BambuHms.read(fields["hms"]),
            firmwareUpdate = upgrade(fields)?.let { long(it["new_version_state"])?.let { state -> state == 1L } },
            firmwareNewVersion = upgrade(fields)?.let { upgrade ->
                dev.skye.orcahandy.core.FirmwareOffer.cleanVersion((upgrade["ota_new_version_number"] as? JsonValue.Str)?.value)
                    ?: (upgrade["new_ver_list"] as? JsonValue.Arr)?.items
                        ?.mapNotNull { (it as? JsonValue.Obj)?.fields }
                        ?.firstOrNull { (it["name"] as? JsonValue.Str)?.value == "ota" }
                        ?.let { dev.skye.orcahandy.core.FirmwareOffer.cleanVersion((it["new_ver"] as? JsonValue.Str)?.value) }
            },
        )
    }

    private fun upgrade(fields: Map<String, JsonValue>): Map<String, JsonValue>? = (fields["upgrade_state"] as? JsonValue.Obj)?.fields

    /**
     * What the print on now says about its file, for exact grams per spool (#13, [dev.skye.orcahandy.core.stats.ElsewherePrint]):
     * its name, `gcode_file`, `plate_idx` and `mapping` (the file's filaments to AMS slots). Null when no print is named.
     */
    /** The print an older firmware's `ams_mapping` came with: its name and, once known, its start (`gcode_start_time`). */
    data class MappingOrigin(val job: String?, val startTime: Long?)

    /**
     * After a report [message] (merged into [merged]): where the `ams_mapping` in the merged report came from. A
     * message carrying one names the print on now; the start time, often a report later, is filled in then, so a
     * reprint of the same file (same name, another start) is told apart.
     */
    fun mappingOrigin(previous: MappingOrigin?, message: JsonValue.Obj, merged: JsonValue.Obj): MappingOrigin? {
        val job = (merged.fields["subtask_name"] as? JsonValue.Str)?.value
        val start = long(merged.fields["gcode_start_time"])?.takeIf { it > 0 }
        return when {
            message.fields.containsKey("ams_mapping") -> MappingOrigin(job, start)
            previous != null && previous.startTime == null && previous.job == job && start != null -> previous.copy(startTime = start)
            else -> previous
        }
    }

    fun jobFileHints(print: JsonValue.Obj, amsMapping: MappingOrigin? = null): dev.skye.orcahandy.core.stats.ElsewherePrint.Hints? {
        val fields = print.fields
        val subtask = (fields["subtask_name"] as? JsonValue.Str)?.value?.takeIf { it.isNotBlank() }
        val gcode = (fields["gcode_file"] as? JsonValue.Str)?.value?.takeIf { it.isNotBlank() }
        if (subtask == null && gcode == null) return null
        val plate = long(fields["plate_idx"])?.toInt()
        // Newer firmware: `mapping` in every full status. Older: `ams_mapping`, once as the print starts, so it is
        // only believed for the print it came with ([amsMapping]): a print started from the external spool
        // alone may send none, and the previous print's would still be in the merged report.
        val mapping = (fields["mapping"] as? JsonValue.Arr)?.items?.mapNotNull { long(it)?.toInt() }?.takeIf { it.isNotEmpty() }
            ?: (fields["ams_mapping"] as? JsonValue.Arr)?.takeIf { amsMapping != null && amsMapping.job == subtask && sameStart(amsMapping, fields) }
                ?.items?.mapNotNull { long(it)?.toInt() }?.let(dev.skye.orcahandy.core.stats.ElsewherePrint::fromFlatSlots).orEmpty()
        return dev.skye.orcahandy.core.stats.ElsewherePrint.Hints(subtask, gcode, plate, mapping)
    }

    private fun sameStart(origin: MappingOrigin, fields: Map<String, JsonValue>): Boolean {
        val start = long(fields["gcode_start_time"])?.takeIf { it > 0 }
        return origin.startTime == null || start == null || origin.startTime == start
    }

    /** "0300-400C" style, as the printer and Bambu's apps show HMS errors. */
    fun errorCode(error: Long): String = error.hex(8, upper = true).let { "${it.take(4)}-${it.drop(4)}" }

    /** `(target << 16) | current` on newer firmware; plain numbers are just the current temperature. */
    fun unpack(value: Long): Pair<Double, Int?> =
        if (value > 0xFFFF) (value and 0xFFFF).toDouble() to (value ushr 16).toInt() else value.toDouble() to null

    fun stageName(stage: Int): String? = when (stage) {
        0, -1, 255 -> null // 0 is plain printing; -1 and 255 mean nothing in particular.
        else -> STAGES[stage]
    }

    private fun jobName(fields: Map<String, JsonValue>): String? {
        val subtask = (fields["subtask_name"] as? JsonValue.Str)?.value?.takeIf { it.isNotBlank() }
        if (subtask != null) return subtask
        val file = (fields["gcode_file"] as? JsonValue.Str)?.value?.takeIf { it.isNotBlank() } ?: return null
        return file.substringAfterLast('/').removeSuffix(".gcode").removeSuffix(".3mf").removeSuffix(".gcode")
    }

    private fun nozzle(fields: Map<String, JsonValue>): Pair<Double?, Int?> {
        double(fields["nozzle_temper"])?.let { return it to double(fields["nozzle_target_temper"])?.toInt() }
        val extruder = (fields["device"] as? JsonValue.Obj)?.fields?.get("extruder") as? JsonValue.Obj
        val info = (extruder?.fields?.get("info") as? JsonValue.Arr)?.items?.filterIsInstance<JsonValue.Obj>().orEmpty()
        if (info.isEmpty()) return null to null
        // On two-nozzle printers use the working extruder (state bits 4-7); otherwise the first.
        val working = long(extruder?.fields?.get("state"))?.let { (it ushr 4) and 0xF }?.takeIf { it != 0xFL }
        val chosen = info.firstOrNull { working != null && long(it.fields["id"]) == working } ?: info.first()
        val packed = long(chosen.fields["temp"]) ?: return null to null
        return unpack(packed)
    }

    private fun bed(fields: Map<String, JsonValue>): Pair<Double?, Int?> {
        double(fields["bed_temper"])?.let { return it to double(fields["bed_target_temper"])?.toInt() }
        val info = ((fields["device"] as? JsonValue.Obj)?.fields?.get("bed") as? JsonValue.Obj)?.fields?.get("info") as? JsonValue.Obj
        val packed = long(info?.fields?.get("temp")) ?: return null to null
        return unpack(packed)
    }

    /**
     * The fan list of air-duct printers (P2S, H2D...), read as Bambu Studio's
     * DevFan does: each part's `id` packs the kind (bits 0-3, 0 is a fan, 1 an
     * air door) and the fan id (bits 4-11); `state` holds the speed in percent
     * (bits 0-7). The current mode's `ctrl` list holds the fans the user sets,
     * its `off` list the fans held off; the printer runs the rest itself.
     * Studio leaves out mode 2 (exhaust), so in it every fan is the printer's.
     */
    private fun airductFans(airduct: JsonValue.Obj): List<FanStatus> {
        val current = long(airduct.fields["modeCur"])?.toInt()
        val modes = (airduct.fields["modeList"] as? JsonValue.Arr)?.items?.filterIsInstance<JsonValue.Obj>().orEmpty()
            .mapNotNull { mode ->
                val id = long(mode.fields["modeId"])?.toInt() ?: return@mapNotNull null
                id to (fanIds(mode.fields["ctrl"]) to fanIds(mode.fields["off"]))
            }
            .filter { (id, _) -> id != EXHAUST_MODE }
            .toMap()
        val parts = (airduct.fields["parts"] as? JsonValue.Arr)?.items?.filterIsInstance<JsonValue.Obj>().orEmpty()
        return parts.mapNotNull { part ->
            val raw = long(part.fields["id"])?.toInt() ?: return@mapNotNull null
            if (raw and 0xF != AIR_FAN) return@mapNotNull null
            val id = (raw ushr 4) and 0xFF
            val control = when {
                current == null || current < 0 || modes.isEmpty() -> FanControl.MANUAL
                else -> {
                    val (ctrl, off) = modes[current] ?: (emptySet<Int>() to emptySet())
                    when (id) {
                        in off -> FanControl.OFF
                        in ctrl -> FanControl.MANUAL
                        else -> FanControl.AUTO
                    }
                }
            }
            FanStatus(id, long(part.fields["state"])?.let { (it and 0xFF).toInt().coerceIn(0, 100) }, control)
        }.distinctBy { it.id }
    }

    /** A mode's `ctrl` or `off` list: packed part ids, the fan id in bits 4-11. */
    private fun fanIds(value: JsonValue?): Set<Int> =
        (value as? JsonValue.Arr)?.items?.mapNotNull { long(it)?.toInt()?.let { raw -> (raw ushr 4) and 0xFF } }?.toSet().orEmpty()

    /**
     * Printers without an air duct: the part fan always; the aux and chamber
     * fans only when the printer reports their speeds. `aux_part_fan: false`
     * means the aux fan isn't fitted.
     */
    private fun classicFans(fields: Map<String, JsonValue>): List<FanStatus> = buildList {
        add(FanStatus(FanIds.PART, fanPercent(fields["cooling_fan_speed"])))
        val auxFitted = (fields["aux_part_fan"] as? JsonValue.Bool)?.value != false
        if (auxFitted && fields["big_fan1_speed"] != null) add(FanStatus(FanIds.AUX, fanPercent(fields["big_fan1_speed"])))
        if (fields["big_fan2_speed"] != null) add(FanStatus(FanIds.CHAMBER, fanPercent(fields["big_fan2_speed"])))
    }

    /** Fans report a level 0 to 15; Bambu Studio shows it in 10 % steps (level / 1.5, rounded down). */
    private fun fanPercent(value: JsonValue?): Int? {
        val level = long(value) ?: return null
        return (kotlin.math.floor(level / 1.5) * 10).toInt().coerceIn(0, 100)
    }

    /** `lights_report: [{"node": "chamber_light", "mode": "on" | "off" | "flashing"}]`. */
    private fun chamberLight(value: JsonValue?): Boolean? {
        val lights = (value as? JsonValue.Arr)?.items?.filterIsInstance<JsonValue.Obj>() ?: return null
        val chamber = lights.firstOrNull { (it.fields["node"] as? JsonValue.Str)?.value == "chamber_light" } ?: return null
        return when ((chamber.fields["mode"] as? JsonValue.Str)?.value?.lowercase()) {
            "on", "flashing" -> true
            "off" -> false
            else -> null
        }
    }

    private fun developerMode(value: JsonValue?): Boolean? {
        val hex = (value as? JsonValue.Str)?.value?.takeIf { it.isNotBlank() } ?: return null
        val bits = runCatching { HexBits.parse(hex) }.getOrNull() ?: return null
        return !bits.testBit(DEVELOPER_MODE_OFF_BIT)
    }

    private fun long(value: JsonValue?): Long? = when (value) {
        is JsonValue.Num -> value.asLongOrNull() ?: value.literal.toDoubleOrNull()?.toLong()
        is JsonValue.Str -> value.value.trim().toLongOrNull()
        else -> null
    }

    private fun double(value: JsonValue?): Double? = when (value) {
        is JsonValue.Num -> value.literal.toDoubleOrNull()?.takeIf { it.isFinite() }
        is JsonValue.Str -> value.value.trim().toDoubleOrNull()?.takeIf { it.isFinite() }
        else -> null
    }

    /** Air-duct part kinds (bits 0-3 of a part's id): 0 a fan, 1 an air door. */
    private const val AIR_FAN = 0

    /** Bambu Studio hides the exhaust mode (STUDIO-12796). */
    private const val EXHAUST_MODE = 2

    /** The status fields for [Snapshot.fans] and the air-duct mode, shared by both transports. */
    fun fanFields(snapshot: Snapshot): Map<String, JsonValue> = buildMap {
        if (snapshot.fans.isNotEmpty()) {
            put(
                "fans",
                JsonValue.Arr(
                    snapshot.fans.map { fan ->
                        JsonValue.Obj(
                            buildMap {
                                put("id", JsonValue.Num(fan.id.toString()))
                                fan.percent?.let { put("percent", JsonValue.Num(it.toString())) }
                                put("control", JsonValue.Str(fan.control.name))
                            },
                        )
                    },
                ),
            )
        }
        if (snapshot.airduct) put("airduct", JsonValue.Bool(true))
        snapshot.airductMode?.let { put("airduct_mode", JsonValue.Num(it.toString())) }
        snapshot.airductSubMode?.let { put("airduct_sub_mode", JsonValue.Num(it.toString())) }
        if (snapshot.airductModes.isNotEmpty()) put("airduct_modes", JsonValue.Arr(snapshot.airductModes.map { JsonValue.Num(it.toString()) }))
    }

    /** The status fields about the printer's own camera (its video recording). */
    fun cameraFields(snapshot: Snapshot): Map<String, JsonValue> = buildMap {
        snapshot.videoRecording?.let { put("video_recording", JsonValue.Bool(it)) }
        snapshot.printerTimelapse?.let { put("printer_timelapse", JsonValue.Bool(it)) }
    }

    /** Bambu Studio's video recording switch (command_ipcam_record), sent under "camera". */
    fun videoRecordingCommand(on: Boolean): JsonValue.Obj = JsonValue.Obj(
        linkedMapOf(
            "command" to JsonValue.Str("ipcam_record_set"),
            "control" to JsonValue.Str(if (on) "enable" else "disable"),
        ),
    )

    /** Bambu Studio's air-duct switch (DevFan::command_control_air_duct): [mode] 0 cooling, 1 heating; no sub-mode. */
    fun airductCommand(mode: Int): JsonValue.Obj = JsonValue.Obj(
        linkedMapOf(
            "command" to JsonValue.Str("set_airduct"),
            "modeId" to JsonValue.Num(mode.toString()),
            "submode" to JsonValue.Num("-1"),
        ),
    )

    /**
     * The steps a print goes through before it prints ("changing filament", "vibration compensation"... as
     * Bambu Handy lists them): [plan] in order, done up to [now], which is the one under way. Empty once it prints.
     */
    fun steps(plan: List<Int>, now: Int?): List<PrintStep> {
        if (now == null || now == 0 || now == -1 || now == 255) return emptyList()
        val named = plan.distinct().mapNotNull { id -> stageName(id)?.let { id to it } }
        if (named.isEmpty()) return stageName(now)?.let { listOf(PrintStep(it, PrintStep.State.NOW)) }.orEmpty()
        val at = named.indexOfFirst { it.first == now }
        if (at < 0) return listOfNotNull(stageName(now)?.let { PrintStep(it, PrintStep.State.NOW) }) + named.map { PrintStep(it.second, PrintStep.State.NEXT) }
        return named.mapIndexed { i, (_, name) ->
            PrintStep(name, when { i < at -> PrintStep.State.DONE; i == at -> PrintStep.State.NOW; else -> PrintStep.State.NEXT })
        }
    }

    /** The status field for [Snapshot.homedAxes], shared by both transports. */
    fun motionFields(snapshot: Snapshot): Map<String, JsonValue> = buildMap {
        snapshot.homedAxes?.let { axes -> put("homed_axes", JsonValue.Arr(axes.sorted().map { JsonValue.Str(it.name) })) }
        if (snapshot.motion.motorNoiseCalibration) put("motor_noise_calibration", JsonValue.Bool(true))
        if (snapshot.stagePlan.isNotEmpty()) put("stage_plan", JsonValue.Arr(snapshot.stagePlan.map { JsonValue.Num(it.toString()) }))
        snapshot.stageNow?.let { put("stage_now", JsonValue.Num(it.toString())) }
        // A waiting firmware update (issue #32) and the health messages (issue #25) ride along here, shared by
        // both transports the same way.
        snapshot.firmwareUpdate?.let { put("firmware_update", JsonValue.Bool(it)) }
        snapshot.firmwareNewVersion?.let { put("firmware_new_version", JsonValue.Str(it)) }
        snapshot.alerts?.let { alerts ->
            put(
                "alerts",
                JsonValue.Arr(alerts.map { JsonValue.Obj(linkedMapOf("code" to JsonValue.Str(it.code), "level" to JsonValue.Str(it.level.name))) }),
            )
        }
    }
    /** The status field for [Snapshot.filament], shared by both transports. */
    fun filamentFields(snapshot: Snapshot): Map<String, JsonValue> =
        snapshot.filament?.let { mapOf("filament" to FilamentWire.encodeStatus(it)) }.orEmpty()

    /**
     * The `print` command that sets one fan: Bambu Studio's `set_fan` (percent)
     * on air-duct printers, `M106 P<id> S<0-255>` on the others.
     */
    fun fanCommand(fanId: Int, percent: Int, airduct: Boolean): JsonValue.Obj = if (airduct) {
        JsonValue.Obj(
            linkedMapOf(
                "command" to JsonValue.Str("set_fan"),
                "fan_index" to JsonValue.Num(fanId.toString()),
                "speed" to JsonValue.Num(percent.toString()),
            ),
        )
    } else {
        JsonValue.Obj(
            linkedMapOf(
                "command" to JsonValue.Str("gcode_line"),
                "param" to JsonValue.Str("M106 P$fanId S${(percent * 2.55).roundToLong()}\n"),
            ),
        )
    }

    /** `print.fun` bit 29: set = Developer Mode off (secured), clear = on. */
    private const val DEVELOPER_MODE_OFF_BIT = 29

    /** HMS 0300-400C, "the task was cancelled". Assumed to mean a user stop; not yet verified on a printer. */
    private const val CANCELLED_ERROR = 0x0300400CL

    /** By `print.stg_cur`: Bambu Studio's list in plain words, plus 82. */
    private val STAGES: Map<Int, String> = (
        "Printing|Auto bed levelling|Heatbed preheating|Vibration compensation|Changing filament|M400 pause|" +
            "Paused: filament ran out|Heating hotend|Calibrating extrusion|Scanning bed surface|Inspecting first layer|" +
            "Identifying build plate|Calibrating micro lidar|Homing toolhead|Cleaning nozzle tip|" +
            "Checking extruder temperature|Paused by user|Paused: front cover fell|Calibrating micro lidar|" +
            "Calibrating extrusion flow|Paused: nozzle temperature fault|Paused: bed temperature fault|" +
            "Unloading filament|Paused: skipped step|Loading filament|Calibrating motor noise|Paused: AMS lost|" +
            "Paused: heatbreak fan slow|Paused: chamber temperature fault|Cooling chamber|Paused by G-code|" +
            "Motor noise showoff|Paused: nozzle covered in filament|Paused: cutter error|Paused: first layer error|" +
            "Paused: nozzle clog|Checking accuracy before calibration|Calibrating absolute accuracy|" +
            "Checking accuracy after calibration|Calibrating nozzle offset|Bed levelling at high temperature|" +
            "Checking quick release|Checking door and cover|Calibrating laser|Checking platform|" +
            "Checking bird's-eye camera position|Calibrating bird's-eye camera|Bed levelling, phase 1|" +
            "Bed levelling, phase 2|Heating chamber|Adjusting heatbed temperature|Printing calibration lines|" +
            "Checking material|Calibrating live view camera|Waiting for heatbed temperature|Checking material position|" +
            "Calibrating cutter offset|Measuring surface|Thermal preconditioning|Homing blade holder|" +
            "Calibrating camera offset|Calibrating blade holder position|Hotend pick-and-place test|" +
            "Waiting for chamber temperature to settle|Preparing hotend|Calibrating nozzle clumping detection|" +
            "Purifying chamber air|Measuring rotary attachment|Moving toolhead above purge chute|Cooling nozzle|" +
            "Moving toolhead to the bed centre|Arc fitting|Detecting hotend type|Detecting build plate alignment|" +
            "Checking the heatbed for foreign objects|Checking under the heatbed for foreign objects|Pre-extruding|" +
            "Preparing AMS"
        ).split('|').withIndex().associate { (index, name) -> index to name } + (82 to "Stabilising heatbed")
}
