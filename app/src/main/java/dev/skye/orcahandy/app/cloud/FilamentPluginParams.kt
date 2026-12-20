package dev.skye.orcahandy.app.cloud

import dev.skye.orcahandy.core.FilamentEcho
import dev.skye.orcahandy.core.FilamentParams
import org.json.JSONObject

/*
 * The filament commands' fields for plugin-host's `printer_command`, kept out of BambuCloud.kt so that file
 * only gains one line per direction. plugin-host checks every bound again.
 */

/** Adds [params] to a `printer_command` request; absent fields stay out. */
internal fun JSONObject.putFilament(params: FilamentParams): JSONObject = apply {
    params.amsId?.let { put("ams_id", it) }
    params.slotId?.let { put("slot_id", it) }
    params.currentCelsius?.let { put("curr_temp", it) }
    params.targetCelsius?.let { put("tar_temp", it) }
    params.filamentId?.let { put("filament_id", it) }
    params.settingId?.let { put("setting_id", it) }
    params.trayType?.let { put("tray_type", it) }
    params.color?.let { put("color", it) }
    params.nozzleMinCelsius?.let { put("nozzle_min", it) }
    params.nozzleMaxCelsius?.let { put("nozzle_max", it) }
    params.legacy?.let { put("legacy", it) }
    params.celsius?.let { put("celsius", it) }
    params.hours?.let { put("hours", it) }
    params.filamentType?.let { put("filament_type", it) }
    params.coolingCelsius?.let { put("cooling_celsius", it) }
    params.readOnInsert?.let { put("read_on_insert", it) }
    params.readOnStartup?.let { put("read_on_startup", it) }
    params.estimateRemain?.let { put("estimate_remain", it) }
    params.on?.let { put("on", it) }
}

/** The printer's own refusal of a filament command in a `command_result` event (errno), in plain words; null otherwise. */
internal fun filamentRefusal(event: JSONObject): String? = FilamentEcho.problem(
    event.optString("command").ifEmpty { null },
    if (event.has("errno")) event.optLong("errno", 0L) else null,
    if (event.has("soft_temp")) event.optInt("soft_temp") else null,
)
