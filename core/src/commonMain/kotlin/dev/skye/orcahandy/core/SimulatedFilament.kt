package dev.skye.orcahandy.core

/**
 * The demo backend's AMS: a pretend AMS 2 Pro and external spool that obey
 * the same rules as a real printer ([FilamentPlanner]), go through a load's
 * steps over simulated time, dry, and keep their settings.
 */
internal class SimulatedFilament(var status: FilamentStatus) {
    private var plan: List<FilamentStep> = emptyList()
    private var stepSeconds = 0.0
    private var dryingSeconds = 0.0

    /** Moves a load or unload along its steps, and the drying clock down. */
    fun advance(seconds: Double) {
        status.units.firstOrNull { it.isDrying }?.let {
            dryingSeconds += seconds
            val minutes = (dryingSeconds / 60).toInt()
            if (minutes > 0) {
                dryingSeconds -= minutes * 60
                status = status.copy(
                    units = status.units.map { unit ->
                        if (!unit.isDrying) unit else {
                            val left = (unit.dryingMinutesLeft ?: 0) - minutes
                            if (left > 0) unit.copy(dryingMinutesLeft = left) else unit.copy(dryingMinutesLeft = null, dryingCelsius = null)
                        }
                    },
                )
            }
        }
        val change = status.change ?: return
        stepSeconds += seconds
        while (stepSeconds >= STEP_SECONDS && status.change != null) {
            stepSeconds -= STEP_SECONDS
            val next = plan.indexOf(status.change!!.step) + 1
            status = if (next < plan.size) {
                status.copy(change = status.change!!.copy(step = plan[next]))
            } else {
                // Done: the target is in the nozzle (or nothing after an unload).
                status.copy(change = null, loaded = change.target, nozzleHasFilament = change.target != null)
            }
        }
    }

    /** Applies [command] for a printer in [state]: the outcome to say, or a refusal. */
    fun apply(command: FilamentCommand, state: PrinterState): CommandResult {
        val send = when (val planned = FilamentPlanner.plan(command, state, status)) {
            is FilamentPlanner.Plan.Refuse -> return CommandResult(accepted = false, message = planned.message)
            is FilamentPlanner.Plan.Send -> planned
        }
        val message = when (command) {
            is FilamentCommand.Load -> {
                plan = buildList {
                    add(FilamentStep.HEATING)
                    if (status.loaded != null || status.nozzleHasFilament == true) {
                        add(FilamentStep.CUTTING)
                        add(FilamentStep.PULLING_BACK)
                    }
                    addAll(listOf(FilamentStep.PUSHING, FilamentStep.PURGING, FilamentStep.CHECKING))
                }
                start(FilamentChange(loading = true, target = command.slot, step = plan.first()))
                "Loading ${FilamentIds.slotName(command.slot)}"
            }
            is FilamentCommand.Unload -> {
                plan = listOf(FilamentStep.HEATING, FilamentStep.CUTTING, FilamentStep.PULLING_BACK)
                start(FilamentChange(loading = false, step = plan.first()))
                "Unloading"
            }
            is FilamentCommand.SetSlot -> {
                update(command.slot) {
                    it.copy(
                        type = command.setting.type,
                        name = null,
                        filamentId = command.setting.filamentId,
                        color = command.setting.color,
                        colors = emptyList(),
                        nozzleMinCelsius = command.setting.nozzleMinCelsius,
                        nozzleMaxCelsius = command.setting.nozzleMaxCelsius,
                    )
                }
                "${FilamentIds.slotName(command.slot)} set to ${command.setting.type}"
            }
            is FilamentCommand.ClearSlot -> {
                update(command.slot) { FilamentSlot(it.slot, present = it.present) }
                "${FilamentIds.slotName(command.slot)} cleared"
            }
            is FilamentCommand.ReadRfid -> "Reading ${FilamentIds.slotName(command.slot)}'s tag"
            is FilamentCommand.StartDrying -> {
                dryingSeconds = 0.0
                status = status.copy(
                    units = status.units.map {
                        if (it.id == command.amsId) it.copy(dryingMinutesLeft = command.hours * 60, dryingCelsius = command.celsius) else it
                    },
                )
                "Drying at ${command.celsius} °C for ${command.hours} h"
            }
            is FilamentCommand.StopDrying -> {
                status = status.copy(
                    units = status.units.map { if (it.id == command.amsId) it.copy(dryingMinutesLeft = null, dryingCelsius = null) else it },
                )
                "Drying stopped"
            }
            is FilamentCommand.SetOption -> {
                status = status.copy(options = status.options + (command.option to command.on))
                "AMS setting changed"
            }
        }
        check(send.type.isNotEmpty())
        return CommandResult(accepted = true, message = message)
    }

    private fun start(change: FilamentChange) {
        stepSeconds = 0.0
        status = status.copy(change = change)
    }

    private fun update(ref: SlotRef, change: (FilamentSlot) -> FilamentSlot) {
        status = if (ref.isExternal) {
            status.copy(external = status.external.map { if (it.slot == ref) change(it) else it })
        } else {
            status.copy(units = status.units.map { unit -> unit.copy(slots = unit.slots.map { if (it.slot == ref) change(it) else it }) })
        }
    }

    companion object {
        /** Simulated seconds per step of a load or unload. */
        const val STEP_SECONDS = 8.0

        /** An AMS 2 Pro with four spools and an empty external spool, made up for the demo. */
        fun demo(loaded: SlotRef? = null): SimulatedFilament {
            fun spool(slot: Int, type: String, name: String, color: String, remain: Int, low: Int, high: Int, drying: Int) = FilamentSlot(
                slot = SlotRef(0, slot),
                present = true,
                type = type,
                name = name,
                filamentId = if (type == "PLA") "GFA00" else "GFG00",
                color = color,
                remainPercent = remain,
                nozzleMinCelsius = low,
                nozzleMaxCelsius = high,
                rfid = true,
                spoolId = "DEMO-SPOOL-$slot",
                weightGrams = 1000,
                dryingCelsius = drying,
                dryingHours = 8,
            )
            return SimulatedFilament(
                FilamentStatus(
                    units = listOf(
                        AmsUnit(
                            id = 0,
                            kind = AmsKind.AMS_2_PRO,
                            humidityPercent = 43,
                            temperatureCelsius = 24.7,
                            slots = listOf(
                                spool(0, "PLA", "PLA Basic", "000000FF", 100, 190, 230, 55),
                                spool(1, "PLA", "PLA Basic", "0A2989FF", 21, 190, 230, 55),
                                spool(2, "PLA", "PLA Basic", "C12E1FFF", 89, 190, 230, 55),
                                spool(3, "PETG", "PETG Basic", "000000FF", 100, 230, 260, 65),
                            ),
                        ),
                    ),
                    external = listOf(FilamentSlot(SlotRef(FilamentIds.EXTERNAL_MAIN, 0))),
                    loaded = loaded,
                    nozzleHasFilament = loaded != null,
                    options = mapOf(
                        AmsOption.READ_ON_INSERT to true,
                        AmsOption.READ_ON_STARTUP to false,
                        AmsOption.ESTIMATE_REMAIN to true,
                        AmsOption.AUTO_REFILL to true,
                    ),
                ),
            )
        }
    }
}
