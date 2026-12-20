package dev.skye.orcahandy.core

/**
 * The fields of one Bambu filament message, resolved from what the printer
 * last reported. The local-network backend turns them into Bambu's MQTT
 * message itself (lan/BambuFilament); the cloud path hands them to plugin-host
 * (`printer_command`), which builds the same message and checks the same
 * bounds. Every field is typed; there is no text passed through.
 */
data class FilamentParams(
    val amsId: Int? = null,
    val slotId: Int? = null,
    /** Load: the old spool's temperature (to cut it) and the new one's; -1 lets the printer pick. */
    val currentCelsius: Int? = null,
    val targetCelsius: Int? = null,
    /** Set slot: Bambu's ids, the material, RRGGBBAA, the nozzle range. Empty strings and 0 clear the slot. */
    val filamentId: String? = null,
    val settingId: String? = null,
    val trayType: String? = null,
    val color: String? = null,
    val nozzleMinCelsius: Int? = null,
    val nozzleMaxCelsius: Int? = null,
    /** Re-read a tag with the older `M620 R` command (firmware without Bambu's newer protocol). */
    val legacy: Boolean? = null,
    /** Drying. */
    val celsius: Int? = null,
    val hours: Int? = null,
    val filamentType: String? = null,
    val coolingCelsius: Int? = null,
    /** AMS user settings: all three go together in Bambu's message. */
    val readOnInsert: Boolean? = null,
    val readOnStartup: Boolean? = null,
    val estimateRemain: Boolean? = null,
    /** Auto-refill on or off. */
    val on: Boolean? = null,
)

/**
 * Turns a [FilamentCommand] into the message to send, or refuses it with
 * Bambu's own words ([FilamentRules]). Shared by every real backend so the
 * local network and Bambu Cloud send exactly the same thing.
 */
object FilamentPlanner {
    sealed interface Plan {
        /** Send [type] (a plugin-host command name) with [params]. */
        data class Send(val type: String, val params: FilamentParams) : Plan

        /** [staleReport]: refused because the last report is too old; the backend asks for a new one. */
        data class Refuse(val message: String, val staleReport: Boolean = false) : Plan
    }

    /**
     * [reportAgeMs]: how long ago the printer last reported (null when the backend's connection
     * keeps the report current). A load or unload is planned from the loaded slot and the
     * temperatures, so it is refused on a report older than [FRESH_REPORT_MS].
     */
    fun plan(command: FilamentCommand, state: PrinterState, filament: FilamentStatus?, reportAgeMs: Long? = null): Plan {
        command.validationProblem()?.let { return Plan.Refuse(it) }
        if ((command is FilamentCommand.Load || command is FilamentCommand.Unload) && reportAgeMs != null && reportAgeMs > FRESH_REPORT_MS) {
            return Plan.Refuse(STALE_REPORT, staleReport = true)
        }
        return when (command) {
            is FilamentCommand.Load -> FilamentRules.loadProblem(state, filament, command.slot)?.let(Plan::Refuse) ?: run {
                val (current, target) = FilamentRules.loadTemperatures(filament!!, command.slot)
                Plan.Send(
                    LOAD,
                    FilamentParams(amsId = command.slot.amsId, slotId = command.slot.slotId, currentCelsius = current, targetCelsius = target),
                )
            }
            is FilamentCommand.Unload -> FilamentRules.unloadProblem(state, filament)?.let(Plan::Refuse)
                ?: Plan.Send(UNLOAD, FilamentParams(amsId = filament!!.unloadFrom!!.amsId))
            is FilamentCommand.SetSlot -> FilamentRules.editProblem(state, filament, command.slot)?.let(Plan::Refuse) ?: Plan.Send(
                SET_SLOT,
                FilamentParams(
                    amsId = command.slot.amsId,
                    slotId = command.slot.slotId,
                    filamentId = command.setting.filamentId,
                    settingId = command.setting.settingId,
                    trayType = command.setting.type,
                    color = command.setting.color,
                    nozzleMinCelsius = command.setting.nozzleMinCelsius,
                    nozzleMaxCelsius = command.setting.nozzleMaxCelsius,
                ),
            )
            // Bambu Studio's reset: empty ids and type, white with no opacity, no range.
            is FilamentCommand.ClearSlot -> FilamentRules.clearProblem(state, filament, command.slot)?.let(Plan::Refuse) ?: Plan.Send(
                SET_SLOT,
                FilamentParams(
                    amsId = command.slot.amsId,
                    slotId = command.slot.slotId,
                    filamentId = "",
                    settingId = "",
                    trayType = "",
                    color = CLEARED_COLOR,
                    nozzleMinCelsius = 0,
                    nozzleMaxCelsius = 0,
                ),
            )
            is FilamentCommand.ReadRfid -> FilamentRules.rfidProblem(state, filament, command.slot)?.let(Plan::Refuse) ?: Plan.Send(
                READ_RFID,
                FilamentParams(amsId = command.slot.amsId, slotId = command.slot.slotId, legacy = filament!!.legacyProtocol),
            )
            is FilamentCommand.StartDrying ->
                FilamentRules.dryingProblem(filament, command.amsId, command.celsius, command.hours)?.let(Plan::Refuse) ?: Plan.Send(
                    START_DRYING,
                    FilamentParams(
                        amsId = command.amsId,
                        celsius = command.celsius,
                        hours = command.hours,
                        filamentType = command.filamentType,
                        coolingCelsius = command.coolingCelsius,
                    ),
                )
            is FilamentCommand.StopDrying -> when {
                filament?.unit(command.amsId) == null -> Plan.Refuse("That AMS isn't there.")
                else -> Plan.Send(STOP_DRYING, FilamentParams(amsId = command.amsId))
            }
            is FilamentCommand.SetOption -> when {
                filament == null -> Plan.Refuse("The printer hasn't reported its filament yet.")
                command.option == AmsOption.AUTO_REFILL -> Plan.Send(AUTO_REFILL, FilamentParams(on = command.on))
                else -> {
                    // Bambu's message sets all three together: the other two keep what the app shows (a change
                    // still on its way included), else what the printer reported.
                    fun value(option: AmsOption, fallback: Boolean) =
                        if (command.option == option) command.on else command.others[option] ?: filament.options[option] ?: fallback
                    Plan.Send(
                        USER_SETTING,
                        FilamentParams(
                            readOnInsert = value(AmsOption.READ_ON_INSERT, true),
                            readOnStartup = value(AmsOption.READ_ON_STARTUP, false),
                            estimateRemain = value(AmsOption.ESTIMATE_REMAIN, true),
                        ),
                    )
                }
            }
        }
    }

    /** The plugin-host `printer_command` names. */
    const val LOAD = "load_filament"
    const val UNLOAD = "unload_filament"
    const val SET_SLOT = "set_slot_filament"
    const val READ_RFID = "read_slot_rfid"
    const val START_DRYING = "start_drying"
    const val STOP_DRYING = "stop_drying"
    const val USER_SETTING = "set_ams_user_setting"
    const val AUTO_REFILL = "set_auto_refill"

    /** A load or unload needs a report at most this old. */
    const val FRESH_REPORT_MS = 30_000L

    const val STALE_REPORT = "No recent report. Try again in a few seconds."

    /** What a cleared slot's colour reads as (Bambu Studio's reset). */
    const val CLEARED_COLOR = "FFFFFF00"
}

/**
 * A printer's refusal in the echo of a filament command, in plain words, or
 * null. Bambu Studio shows these for `ams_change_filament` (errno -2: the
 * chamber is too warm for PLA, PETG or TPU; -4: the AMS is). Shared by the
 * local network and the cloud path (plugin-host passes `errno` and `soft_temp` on).
 */
object FilamentEcho {
    fun problem(command: String?, errno: Long?, softCelsius: Int?): String? {
        if (errno == null || errno == 0L) return null
        return when {
            command == "ams_change_filament" && errno == -2L && softCelsius != null ->
                "Chamber too warm. Open the door or run the fans until it's under $softCelsius °C."
            command == "ams_change_filament" && errno == -2L -> "The chamber is above 45 °C, too warm to load PLA, PETG or TPU."
            command == "ams_change_filament" && errno == -4L && softCelsius != null ->
                "AMS too warm. Wait until it's under $softCelsius °C."
            else -> "The printer refused (error $errno)."
        }
    }
}
