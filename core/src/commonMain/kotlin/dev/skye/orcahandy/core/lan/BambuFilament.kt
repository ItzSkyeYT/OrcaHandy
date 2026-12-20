package dev.skye.orcahandy.core.lan

import dev.skye.orcahandy.core.HexBits
import dev.skye.orcahandy.core.AmsKind
import dev.skye.orcahandy.core.AmsOption
import dev.skye.orcahandy.core.AmsUnit
import dev.skye.orcahandy.core.FilamentChange
import dev.skye.orcahandy.core.FilamentEcho
import dev.skye.orcahandy.core.FilamentIds
import dev.skye.orcahandy.core.FilamentLimits
import dev.skye.orcahandy.core.FilamentPlanner
import dev.skye.orcahandy.core.FilamentRules
import dev.skye.orcahandy.core.FilamentSlot
import dev.skye.orcahandy.core.FilamentStatus
import dev.skye.orcahandy.core.FilamentStep
import dev.skye.orcahandy.core.JsonValue
import dev.skye.orcahandy.core.SlotRef

/**
 * Bambu's filament reports and messages, read and written the way Bambu
 * Studio does (DeviceCore/DevFilaSystem.cpp, DevExtruderSystem.cpp,
 * DeviceManager.cpp's command_ams_*), for both transports: the local network
 * sends [message] itself; plugin-host builds the same messages for the cloud.
 *
 * Newer firmware (P2S, H2D, X1 and P1 on recent firmware; Bambu Studio's
 * "np") says what is loaded per nozzle in `device.extruder.info[].snow` and
 * keeps its settings in the `cfg` bits; older firmware uses `ams.tray_now`,
 * `ams_status` and `home_flag`.
 */
internal object BambuFilament {
    /** What the merged `print` object says about filament; null when it says nothing. */
    fun read(fields: Map<String, JsonValue>): FilamentStatus? {
        val ams = fields["ams"] as? JsonValue.Obj
        val extruder = ((fields["device"] as? JsonValue.Obj)?.fields?.get("extruder") as? JsonValue.Obj)
        val nozzles = (extruder?.fields?.get("info") as? JsonValue.Arr)?.items?.filterIsInstance<JsonValue.Obj>().orEmpty()
        val externals = externalTrays(fields)
        if (ams == null && externals.isEmpty() && nozzles.none { it.fields.containsKey("snow") }) return null

        val legacy = !fields.containsKey("cfg") && nozzles.none { it.fields.containsKey("snow") }
        val existBits = ams?.fields?.get("tray_exist_bits")?.let(::hexBits)
        val units = (ams?.fields?.get("ams") as? JsonValue.Arr)?.items?.filterIsInstance<JsonValue.Obj>().orEmpty()
            .mapNotNull { unit(it, existBits) }
            .sortedBy { it.id }
        val external = externals.mapNotNull { tray ->
            val id = int(tray.fields["id"])?.takeIf(FilamentIds::isExternal) ?: FilamentIds.EXTERNAL_MAIN
            slot(SlotRef(id, 0), tray, present = null)
        }.distinctBy { it.slot }

        // The nozzle in use: bits 4-7 of extruder.state on two-nozzle printers; the first otherwise.
        val state = long(extruder?.fields?.get("state"))
        val current = state?.let { ((it ushr 4) and 0xF).toInt() }
        val nozzle = nozzles.firstOrNull { int(it.fields["id"]) == current } ?: nozzles.firstOrNull()
        val newProtocol = nozzle != null && nozzle.fields.containsKey("snow")

        val loaded: SlotRef?
        val hasFilament: Boolean?
        val change: FilamentChange?
        if (newProtocol) {
            loaded = packedSlot(long(nozzle.fields["snow"]))
            hasFilament = long(nozzle.fields["info"])?.let { (it ushr 1) and 1L == 1L }
            // Bambu Studio counts either: extruder.state bit 19, or ams_status's main status 1 (changing filament).
            val amsChanging = long(fields["ams_status"])?.let { ((it and 0xFF00) ushr 8) == 1L } == true
            val busy = amsChanging || (state != null && (state ushr 19) and 1L == 1L)
            change = if (!busy) {
                null
            } else {
                // The nozzle loading (bits 15-18), its target (star) and step (stat bits 0-7).
                val loadingId = state?.let { ((it ushr 15) and 0xF).toInt() }
                val loading = nozzles.firstOrNull { int(it.fields["id"]) == loadingId } ?: nozzle
                val star = long(loading.fields["star"])
                val target = packedSlot(star)
                FilamentChange(
                    loading = target != null,
                    target = target,
                    step = step(long(loading.fields["stat"])?.and(0xFF)?.toInt()),
                )
            }
        } else {
            loaded = trayNumber((ams?.fields?.get("tray_now") as? JsonValue.Str)?.value ?: ams?.fields?.get("tray_now")?.let { int(it)?.toString() })
            hasFilament = int(fields["hw_switch_state"])?.let { it == 1 }
            val amsStatus = long(fields["ams_status"])
            change = if (amsStatus != null && ((amsStatus and 0xFF00) ushr 8) == 1L) {
                val target = trayNumber((ams?.fields?.get("tray_tar") as? JsonValue.Str)?.value)
                FilamentChange(loading = target != null, target = target, step = legacyStep((amsStatus and 0xFF).toInt()))
            } else {
                null
            }
        }

        return FilamentStatus(
            units = units,
            external = external,
            loaded = loaded?.takeIf(FilamentIds::isValid),
            nozzleHasFilament = hasFilament,
            change = change,
            options = options(fields, ams),
            legacyProtocol = legacy,
        )
    }

    /**
     * Bambu's message (the `print` object without its sequence id) for a
     * planned filament action, as Bambu Studio sends it.
     */
    fun message(send: FilamentPlanner.Plan.Send): JsonValue.Obj {
        val p = send.params
        val body = linkedMapOf<String, JsonValue>()
        fun num(value: Int) = JsonValue.Num(value.toString())
        when (send.type) {
            FilamentPlanner.LOAD -> {
                val ams = p.amsId!!
                val slot = p.slotId!!
                // Studio: AMS slots are numbered ams * 4 + slot; the first slot, HT units and the external spool use the unit id.
                val tray = if (ams < 16) ams * 4 + slot else 0
                body["command"] = JsonValue.Str("ams_change_filament")
                body["curr_temp"] = num(p.currentCelsius ?: -1)
                body["tar_temp"] = num(p.targetCelsius ?: -1)
                body["ams_id"] = num(ams)
                body["target"] = num(if (tray == 0) ams else tray)
                body["slot_id"] = num(slot)
            }
            FilamentPlanner.UNLOAD -> {
                body["command"] = JsonValue.Str("ams_change_filament")
                body["curr_temp"] = num(FilamentRules.UNLOAD_CELSIUS)
                body["tar_temp"] = num(FilamentRules.UNLOAD_CELSIUS)
                body["ams_id"] = num(p.amsId!!)
                body["target"] = num(255)
                body["slot_id"] = num(255)
            }
            FilamentPlanner.SET_SLOT -> {
                val ams = p.amsId!!
                body["command"] = JsonValue.Str("ams_filament_setting")
                body["ams_id"] = num(ams)
                body["slot_id"] = num(p.slotId!!)
                body["tray_id"] = num(if (FilamentIds.isExternal(ams)) FilamentIds.EXTERNAL_DEPUTY else p.slotId)
                body["tray_info_idx"] = JsonValue.Str(p.filamentId!!)
                body["setting_id"] = JsonValue.Str(p.settingId!!)
                body["tray_color"] = JsonValue.Str(p.color!!)
                body["nozzle_temp_min"] = num(p.nozzleMinCelsius!!)
                body["nozzle_temp_max"] = num(p.nozzleMaxCelsius!!)
                body["tray_type"] = JsonValue.Str(p.trayType!!)
            }
            FilamentPlanner.READ_RFID -> if (p.legacy == true) {
                body["command"] = JsonValue.Str("gcode_line")
                body["param"] = JsonValue.Str("M620 R${p.amsId!! * 4 + p.slotId!!} \n")
            } else {
                body["command"] = JsonValue.Str("ams_get_rfid")
                body["ams_id"] = num(p.amsId!!)
                body["slot_id"] = num(p.slotId!!)
                body["mode"] = num(0)
            }
            FilamentPlanner.START_DRYING, FilamentPlanner.STOP_DRYING -> {
                val start = send.type == FilamentPlanner.START_DRYING
                body["command"] = JsonValue.Str("ams_filament_drying")
                body["ams_id"] = num(p.amsId!!)
                if (start) body["zone_id"] = num(0)
                body["mode"] = num(if (start) 1 else 0)
                body["filament"] = JsonValue.Str(if (start) p.filamentType.orEmpty() else "")
                body["temp"] = num(if (start) p.celsius!! else 0)
                body["duration"] = num(if (start) p.hours!! else 0)
                body["humidity"] = num(0)
                body["rotate_tray"] = JsonValue.Bool(false)
                body["cooling_temp"] = num(if (start) p.coolingCelsius ?: DEFAULT_COOLING_CELSIUS else 0)
                body["close_power_conflict"] = JsonValue.Bool(false)
            }
            FilamentPlanner.USER_SETTING -> {
                body["command"] = JsonValue.Str("ams_user_setting")
                body["ams_id"] = num(-1)
                body["startup_read_option"] = JsonValue.Bool(p.readOnStartup!!)
                body["tray_read_option"] = JsonValue.Bool(p.readOnInsert!!)
                body["calibrate_remain_flag"] = JsonValue.Bool(p.estimateRemain!!)
            }
            FilamentPlanner.AUTO_REFILL -> {
                body["command"] = JsonValue.Str("print_option")
                body["auto_switch_filament"] = JsonValue.Bool(p.on!!)
            }
            else -> error("not a filament message")
        }
        return JsonValue.Obj(body)
    }

    /**
     * The refusal in a filament command's echo, in plain words, or null.
     * Bambu Studio shows these for `ams_change_filament` (errno -2: the chamber
     * is too warm for PLA, PETG or TPU; -4: the AMS is).
     */
    fun echoProblem(echo: JsonValue.Obj): String? = FilamentEcho.problem(
        (echo.fields["command"] as? JsonValue.Str)?.value,
        long(echo.fields["errno"]),
        int(echo.fields["soft_temp"]),
    )

    /** Bambu Studio's cooling temperature when a filament's softening point is unknown. */
    const val DEFAULT_COOLING_CELSIUS = 50

    // ---------------------------------------------------------------- reading

    private fun unit(json: JsonValue.Obj, existBits: HexBits?): AmsUnit? {
        val id = int(json.fields["id"])?.takeIf(FilamentIds::isAms) ?: return null
        val info = (json.fields["info"] as? JsonValue.Str)?.value?.let(::hexBits)
        val kind = when (info?.toInt()?.and(0xF)) {
            null -> if (id in FilamentIds.AMS_HT_UNITS) AmsKind.AMS_HT else AmsKind.AMS
            1 -> AmsKind.AMS
            2 -> AmsKind.AMS_LITE
            3 -> AmsKind.AMS_2_PRO
            4 -> AmsKind.AMS_HT
            else -> AmsKind.UNKNOWN
        }
        val dryingLeft = int(json.fields["dry_time"])?.takeIf { it > 0 }
        val drySetting = json.fields["dry_setting"] as? JsonValue.Obj
        val slots = (json.fields["tray"] as? JsonValue.Arr)?.items?.filterIsInstance<JsonValue.Obj>().orEmpty().mapNotNull { tray ->
            val slotId = int(tray.fields["id"]) ?: return@mapNotNull null
            val ref = SlotRef(id, slotId).takeIf(FilamentIds::isValid) ?: return@mapNotNull null
            val bit = if (id in FilamentIds.AMS_HT_UNITS) 16 + (id - FilamentIds.AMS_HT_UNITS.first) + slotId else id * 4 + slotId
            slot(ref, tray, present = existBits?.testBit(bit))
        }.distinctBy { it.slot }.sortedBy { it.slot.slotId }
        return AmsUnit(
            id = id,
            kind = kind,
            humidityPercent = int(json.fields["humidity_raw"])?.takeIf { it in 1..100 },
            // The printer sends 5 for dry; Bambu's apps show 1 for dry.
            humidityLevel = int(json.fields["humidity"])?.takeIf { it in 1..5 }?.let { 6 - it },
            temperatureCelsius = double(json.fields["temp"])?.takeIf { it in -50.0..150.0 },
            dryingMinutesLeft = dryingLeft,
            dryingCelsius = dryingLeft?.let { int(drySetting?.fields?.get("dry_temperature"))?.takeIf { it > 0 } },
            slots = slots,
        )
    }

    private fun slot(ref: SlotRef, tray: JsonValue.Obj, present: Boolean?): FilamentSlot {
        fun text(name: String) = (tray.fields[name] as? JsonValue.Str)?.value?.trim()?.takeIf { it.isNotEmpty() }
        val type = text("tray_type")
        val tag = text("tag_uid")
        val rfid = tag != null && tag.any { it != '0' }
        val color = text("tray_color")?.uppercase()?.takeIf(FilamentLimits::isColor)
            // An unset slot reads white with no opacity; that is no colour.
            ?.takeUnless { type == null && it.endsWith("00") }
        val colors = (tray.fields["cols"] as? JsonValue.Arr)?.items.orEmpty()
            .mapNotNull { (it as? JsonValue.Str)?.value?.uppercase()?.takeIf(FilamentLimits::isColor) }
        return FilamentSlot(
            slot = ref,
            present = present,
            type = type,
            name = text("tray_sub_brands"),
            filamentId = text("tray_info_idx"),
            color = color,
            colors = if (colors.size > 1) colors else emptyList(),
            // An unset slot reports 0 % left, which means nothing; nothing measures an external spool.
            remainPercent = int(tray.fields["remain"])?.takeIf { it >= 0 && type != null && !ref.isExternal }?.coerceAtMost(100),
            nozzleMinCelsius = int(tray.fields["nozzle_temp_min"])?.takeIf { it > 0 },
            nozzleMaxCelsius = int(tray.fields["nozzle_temp_max"])?.takeIf { it > 0 },
            rfid = rfid,
            spoolId = text("tray_uuid")?.takeIf { rfid && it.any { c -> c != '0' } },
            weightGrams = int(tray.fields["tray_weight"])?.takeIf { it > 0 },
            dryingCelsius = int(tray.fields["drying_temp"])?.takeIf { it > 0 },
            dryingHours = int(tray.fields["drying_time"])?.takeIf { it > 0 },
        )
    }

    /** Newer firmware lists external spools in `vir_slot`; older in one `vt_tray`. */
    private fun externalTrays(fields: Map<String, JsonValue>): List<JsonValue.Obj> =
        (fields["vir_slot"] as? JsonValue.Arr)?.items?.filterIsInstance<JsonValue.Obj>()?.takeIf { it.isNotEmpty() }
            ?: listOfNotNull(fields["vt_tray"] as? JsonValue.Obj)

    /** `snow`/`star`: the unit in bits 8-15, the slot in bits 0-7; slot 0xFF means none. */
    private fun packedSlot(value: Long?): SlotRef? {
        if (value == null) return null
        val slot = (value and 0xFF).toInt()
        val ams = ((value ushr 8) and 0xFF).toInt()
        if (slot == 0xFF) return null
        return SlotRef(ams, if (FilamentIds.isExternal(ams)) 0 else slot).takeIf(FilamentIds::isValid)
    }

    /** Older firmware's `tray_now`/`tray_tar`: 255 none, 254 the external spool, 128-135 HT units, else unit * 4 + slot. */
    private fun trayNumber(text: String?): SlotRef? {
        val value = text?.trim()?.toIntOrNull() ?: return null
        return when (value) {
            255 -> null
            254 -> SlotRef(FilamentIds.EXTERNAL_DEPUTY, 0)
            in FilamentIds.AMS_HT_UNITS -> SlotRef(value, 0)
            in 0..15 -> SlotRef(value shr 2, value and 3)
            else -> null
        }
    }

    /** Bambu Studio's DevFilamentStep. */
    private fun step(code: Int?): FilamentStep = when (code) {
        0x02 -> FilamentStep.HEATING
        0x03 -> FilamentStep.CUTTING
        0x04, 0x0D, 0x0F -> FilamentStep.PULLING_BACK
        0x05, 0x06, 0x0C -> FilamentStep.PUSHING
        0x07, 0x11, 0x12 -> FilamentStep.PURGING
        0x08 -> FilamentStep.CHECKING
        0x0B -> FilamentStep.COOLING
        else -> FilamentStep.WORKING
    }

    /** Older firmware: the sub-status of `ams_status` while changing filament (Bambu Studio's StatusPanel). */
    private fun legacyStep(sub: Int): FilamentStep = when (sub) {
        0x02 -> FilamentStep.HEATING
        0x03 -> FilamentStep.CUTTING
        0x04 -> FilamentStep.PULLING_BACK
        0x05, 0x06 -> FilamentStep.PUSHING
        0x07 -> FilamentStep.PURGING
        0x08, 0x0B -> FilamentStep.CHECKING
        else -> FilamentStep.WORKING
    }

    /** Newer firmware: the `cfg` bits (0 read on insert, 1 at start-up, 17 remaining estimate, 18 auto-refill); older: `ams` flags and `home_flag`. */
    private fun options(fields: Map<String, JsonValue>, ams: JsonValue.Obj?): Map<AmsOption, Boolean> {
        val cfg = (fields["cfg"] as? JsonValue.Str)?.value?.let(::hexBits)
        if (cfg != null) {
            return mapOf(
                AmsOption.READ_ON_INSERT to cfg.testBit(0),
                AmsOption.READ_ON_STARTUP to cfg.testBit(1),
                AmsOption.ESTIMATE_REMAIN to cfg.testBit(17),
                AmsOption.AUTO_REFILL to cfg.testBit(18),
            )
        }
        return buildMap {
            (ams?.fields?.get("insert_flag") as? JsonValue.Bool)?.let { put(AmsOption.READ_ON_INSERT, it.value) }
            (ams?.fields?.get("power_on_flag") as? JsonValue.Bool)?.let { put(AmsOption.READ_ON_STARTUP, it.value) }
            long(fields["home_flag"])?.let { flag ->
                put(AmsOption.ESTIMATE_REMAIN, (flag ushr 7) and 1L == 1L)
                put(AmsOption.AUTO_REFILL, (flag ushr 10) and 1L == 1L)
            }
        }
    }

    private fun hexBits(value: JsonValue): HexBits? = when (value) {
        is JsonValue.Str -> hexBits(value.value)
        else -> null
    }

    private fun hexBits(text: String): HexBits? =
        text.trim().takeIf { it.isNotEmpty() && it.length <= 64 }?.let { runCatching { HexBits.parse(it) }.getOrNull() }

    private fun long(value: JsonValue?): Long? = when (value) {
        is JsonValue.Num -> value.asLongOrNull() ?: value.literal.toDoubleOrNull()?.takeIf { it.isFinite() }?.toLong()
        is JsonValue.Str -> value.value.trim().toLongOrNull()
        else -> null
    }

    private fun int(value: JsonValue?): Int? = long(value)?.takeIf { it in Int.MIN_VALUE..Int.MAX_VALUE }?.toInt()

    private fun double(value: JsonValue?): Double? = when (value) {
        is JsonValue.Num -> value.literal.toDoubleOrNull()?.takeIf { it.isFinite() }
        is JsonValue.Str -> value.value.trim().toDoubleOrNull()?.takeIf { it.isFinite() }
        else -> null
    }
}
