package dev.skye.orcahandy.core

/**
 * Gateway protocol v1 for filament and AMS: the `filament` object of `status_changed` and the eight
 * filament request types. Encoding and decoding live here so every backend
 * (local network, Bambu Cloud, the simulator) and the app share one shape.
 */
internal object FilamentWire {
    /** A spool has a few colours at most (Bambu's multi-colour spools); more is a broken payload. */
    private const val MAX_COLORS = 16

    /** The allow-listed request types, in the order the protocol document lists them. */
    val REQUEST_TYPES: List<String> = listOf(
        "load_filament",
        "unload_filament",
        "set_slot_filament",
        "clear_slot_filament",
        "read_slot_rfid",
        "start_drying",
        "stop_drying",
        "set_ams_option",
    )

    fun requestType(command: FilamentCommand): String = when (command) {
        is FilamentCommand.Load -> "load_filament"
        is FilamentCommand.Unload -> "unload_filament"
        is FilamentCommand.SetSlot -> "set_slot_filament"
        is FilamentCommand.ClearSlot -> "clear_slot_filament"
        is FilamentCommand.ReadRfid -> "read_slot_rfid"
        is FilamentCommand.StartDrying -> "start_drying"
        is FilamentCommand.StopDrying -> "stop_drying"
        is FilamentCommand.SetOption -> "set_ams_option"
    }

    /** The request payload fields after `printer_id`. */
    fun requestFields(command: FilamentCommand): Map<String, JsonValue> = buildMap {
        when (command) {
            is FilamentCommand.Load -> putSlot(command.slot)
            is FilamentCommand.Unload -> Unit
            is FilamentCommand.SetSlot -> {
                putSlot(command.slot)
                put("filament_id", JsonValue.Str(command.setting.filamentId))
                put("setting_id", JsonValue.Str(command.setting.settingId))
                put("type", JsonValue.Str(command.setting.type))
                put("color", JsonValue.Str(command.setting.color))
                put("nozzle_min_celsius", num(command.setting.nozzleMinCelsius))
                put("nozzle_max_celsius", num(command.setting.nozzleMaxCelsius))
            }
            is FilamentCommand.ClearSlot -> putSlot(command.slot)
            is FilamentCommand.ReadRfid -> putSlot(command.slot)
            is FilamentCommand.StartDrying -> {
                put("ams_id", num(command.amsId))
                put("celsius", num(command.celsius))
                put("hours", num(command.hours))
                put("filament_type", JsonValue.Str(command.filamentType))
                put("cooling_celsius", num(command.coolingCelsius))
            }
            is FilamentCommand.StopDrying -> put("ams_id", num(command.amsId))
            is FilamentCommand.SetOption -> {
                put("option", JsonValue.Str(command.option.wireName))
                put("on", JsonValue.Bool(command.on))
                if (command.others.isNotEmpty()) {
                    put("others", JsonValue.Obj(command.others.entries.associate { (option, on) -> option.wireName to JsonValue.Bool(on) }))
                }
            }
        }
    }

    /**
     * The typed command in a filament request, for the backends. Returns null
     * when [request] is no filament request; throws [GatewayProtocolException]
     * when it is one but malformed or out of bounds (the message is safe to show).
     */
    fun command(request: GatewayEnvelope): FilamentCommand? {
        if (request.type !in REQUEST_TYPES) return null
        val fields = request.payload.fields
        val printer = PrinterId((fields["printer_id"] as? JsonValue.Str)?.value?.takeIf { it.isNotEmpty() } ?: bad("Which printer?"))
        val command = when (request.type) {
            "load_filament" -> FilamentCommand.Load(printer, slotOf(fields))
            "unload_filament" -> FilamentCommand.Unload(printer)
            "set_slot_filament" -> FilamentCommand.SetSlot(
                printer,
                slotOf(fields),
                FilamentSetting(
                    filamentId = str(fields, "filament_id"),
                    settingId = str(fields, "setting_id"),
                    type = str(fields, "type"),
                    color = str(fields, "color"),
                    nozzleMinCelsius = int(fields, "nozzle_min_celsius"),
                    nozzleMaxCelsius = int(fields, "nozzle_max_celsius"),
                ),
            )
            "clear_slot_filament" -> FilamentCommand.ClearSlot(printer, slotOf(fields))
            "read_slot_rfid" -> FilamentCommand.ReadRfid(printer, slotOf(fields))
            "start_drying" -> FilamentCommand.StartDrying(
                printer,
                amsId = int(fields, "ams_id"),
                celsius = int(fields, "celsius"),
                hours = int(fields, "hours"),
                filamentType = str(fields, "filament_type"),
                coolingCelsius = int(fields, "cooling_celsius"),
            )
            "stop_drying" -> FilamentCommand.StopDrying(printer, int(fields, "ams_id"))
            "set_ams_option" -> FilamentCommand.SetOption(
                printer,
                AmsOption.fromWire(str(fields, "option")) ?: bad("That AMS setting isn't one this app knows."),
                (fields["on"] as? JsonValue.Bool)?.value ?: bad("On or off?"),
                (fields["others"] as? JsonValue.Obj)?.fields.orEmpty().mapNotNull { (name, value) ->
                    val option = AmsOption.fromWire(name) ?: return@mapNotNull null
                    (value as? JsonValue.Bool)?.value?.let { option to it }
                }.toMap(),
            )
            else -> return null
        }
        command.validationProblem()?.let(::bad)
        return command
    }

    // ---------------------------------------------------------------- status

    fun encodeStatus(status: FilamentStatus): JsonValue.Obj = JsonValue.Obj(
        buildMap {
            put("units", JsonValue.Arr(status.units.map(::encodeUnit)))
            put("external", JsonValue.Arr(status.external.map(::encodeSlot)))
            status.loaded?.let { put("loaded", slotRef(it)) }
            status.nozzleHasFilament?.let { put("nozzle_has_filament", JsonValue.Bool(it)) }
            status.change?.let { change ->
                put(
                    "change",
                    JsonValue.Obj(
                        buildMap {
                            put("loading", JsonValue.Bool(change.loading))
                            put("step", JsonValue.Str(change.step.name))
                            change.target?.let { put("target", slotRef(it)) }
                        },
                    ),
                )
            }
            if (status.legacyProtocol) put("legacy_protocol", JsonValue.Bool(true))
            if (status.options.isNotEmpty()) {
                put("options", JsonValue.Obj(status.options.entries.associate { (option, on) -> option.wireName to JsonValue.Bool(on) }))
            }
        },
    )

    private fun encodeUnit(unit: AmsUnit): JsonValue.Obj = JsonValue.Obj(
        buildMap {
            put("id", num(unit.id))
            put("kind", JsonValue.Str(unit.kind.name))
            unit.humidityPercent?.let { put("humidity_percent", num(it)) }
            unit.humidityLevel?.let { put("humidity_level", num(it)) }
            unit.temperatureCelsius?.let { put("temperature_celsius", JsonValue.Num(it.fixed(1))) }
            unit.dryingMinutesLeft?.let { put("drying_minutes_left", num(it)) }
            unit.dryingCelsius?.let { put("drying_celsius", num(it)) }
            put("slots", JsonValue.Arr(unit.slots.map(::encodeSlot)))
        },
    )

    private fun encodeSlot(slot: FilamentSlot): JsonValue.Obj = JsonValue.Obj(
        buildMap {
            put("ams_id", num(slot.slot.amsId))
            put("slot_id", num(slot.slot.slotId))
            slot.present?.let { put("present", JsonValue.Bool(it)) }
            slot.type?.let { put("type", JsonValue.Str(it)) }
            slot.name?.let { put("name", JsonValue.Str(it)) }
            slot.filamentId?.let { put("filament_id", JsonValue.Str(it)) }
            slot.color?.let { put("color", JsonValue.Str(it)) }
            if (slot.colors.isNotEmpty()) put("colors", JsonValue.Arr(slot.colors.map { JsonValue.Str(it) }))
            slot.remainPercent?.let { put("remain_percent", num(it)) }
            slot.nozzleMinCelsius?.let { put("nozzle_min_celsius", num(it)) }
            slot.nozzleMaxCelsius?.let { put("nozzle_max_celsius", num(it)) }
            if (slot.rfid) put("rfid", JsonValue.Bool(true))
            slot.spoolId?.let { put("spool_id", JsonValue.Str(it)) }
            slot.weightGrams?.let { put("weight_grams", num(it)) }
            slot.dryingCelsius?.let { put("drying_celsius", num(it)) }
            slot.dryingHours?.let { put("drying_hours", num(it)) }
        },
    )

    fun decodeStatus(reader: GatewayEnvelopeDecoder.PayloadReader): FilamentStatus = FilamentStatus(
        units = reader.optionalObjectList("units").map { unit ->
            AmsUnit(
                id = unit.int("id", 0..255),
                kind = unit.lenientEnum("kind", AmsKind.entries, AmsKind.UNKNOWN),
                humidityPercent = unit.optionalInt("humidity_percent", 0..100),
                humidityLevel = unit.optionalInt("humidity_level", 1..5),
                temperatureCelsius = unit.optionalDouble("temperature_celsius", -50.0..150.0),
                dryingMinutesLeft = unit.optionalInt("drying_minutes_left", 0..10_000),
                dryingCelsius = unit.optionalInt("drying_celsius", 0..150),
                slots = unit.optionalObjectList("slots").map(::decodeSlot),
            )
        },
        external = reader.optionalObjectList("external").map(::decodeSlot),
        loaded = reader.optionalObject("loaded")?.let(::decodeRef),
        nozzleHasFilament = reader.optionalBoolean("nozzle_has_filament"),
        change = reader.optionalObject("change")?.let { change ->
            FilamentChange(
                loading = change.boolean("loading"),
                target = change.optionalObject("target")?.let(::decodeRef),
                step = change.lenientEnum("step", FilamentStep.entries, FilamentStep.WORKING),
            )
        },
        options = reader.optionalObject("options")?.let { options ->
            AmsOption.entries.mapNotNull { option -> options.optionalBoolean(option.wireName)?.let { option to it } }.toMap()
        }.orEmpty(),
        legacyProtocol = reader.optionalBoolean("legacy_protocol") ?: false,
    )

    private fun decodeSlot(slot: GatewayEnvelopeDecoder.PayloadReader): FilamentSlot = FilamentSlot(
        slot = decodeRef(slot),
        present = slot.optionalBoolean("present"),
        type = slot.optionalString("type"),
        name = slot.optionalString("name"),
        filamentId = slot.optionalString("filament_id"),
        color = slot.optionalColor("color"),
        colors = slot.optionalStringList("colors", maxItems = MAX_COLORS).orEmpty().onEach { if (!FilamentLimits.isColor(it)) slot.fail("colors", "must be RRGGBBAA") },
        remainPercent = slot.optionalInt("remain_percent", 0..100),
        nozzleMinCelsius = slot.optionalInt("nozzle_min_celsius", 0..500),
        nozzleMaxCelsius = slot.optionalInt("nozzle_max_celsius", 0..500),
        rfid = slot.optionalBoolean("rfid") ?: false,
        spoolId = slot.optionalString("spool_id"),
        weightGrams = slot.optionalInt("weight_grams", 0..100_000),
        dryingCelsius = slot.optionalInt("drying_celsius", 0..150),
        dryingHours = slot.optionalInt("drying_hours", 0..100),
    )

    private fun decodeRef(reader: GatewayEnvelopeDecoder.PayloadReader): SlotRef {
        val ref = SlotRef(reader.int("ams_id", 0..255), reader.int("slot_id", 0..255))
        if (!FilamentIds.isValid(ref)) reader.fail("slot_id", "is not a slot of that unit")
        return ref
    }

    private fun GatewayEnvelopeDecoder.PayloadReader.optionalColor(name: String): String? =
        optionalString(name)?.also { if (!FilamentLimits.isColor(it)) fail(name, "must be RRGGBBAA") }

    // ---------------------------------------------------------------- helpers

    private fun MutableMap<String, JsonValue>.putSlot(slot: SlotRef) {
        put("ams_id", num(slot.amsId))
        put("slot_id", num(slot.slotId))
    }

    private fun slotRef(slot: SlotRef) = JsonValue.Obj(linkedMapOf("ams_id" to num(slot.amsId), "slot_id" to num(slot.slotId)))

    private fun slotOf(fields: Map<String, JsonValue>) = SlotRef(int(fields, "ams_id"), int(fields, "slot_id"))

    private fun num(value: Int) = JsonValue.Num(value.toString())

    private fun str(fields: Map<String, JsonValue>, name: String): String =
        (fields[name] as? JsonValue.Str)?.value ?: bad("The request is missing $name.")

    private fun int(fields: Map<String, JsonValue>, name: String): Int =
        (fields[name] as? JsonValue.Num)?.asLongOrNull()?.takeIf { it in Int.MIN_VALUE..Int.MAX_VALUE }?.toInt()
            ?: bad("The request is missing $name.")

    private fun bad(message: String): Nothing = throw GatewayProtocolException(message)
}
