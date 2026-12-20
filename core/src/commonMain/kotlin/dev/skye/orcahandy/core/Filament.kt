package dev.skye.orcahandy.core


/*
 * Filament and AMS: what a printer reports about its spools, and the typed,
 * bounded actions on them (issue #10, DECISIONS 2026-12-09). Field meanings
 * follow Bambu Studio's DeviceManager / DeviceCore, which read the same
 * reports; nothing here knows MQTT.
 */

/** Bambu's AMS kinds, from bits 0-3 of a unit's `info` (Bambu Studio's DevAmsType). */
enum class AmsKind {
    AMS,
    AMS_LITE,

    /** Bambu calls it N3F: humidity in percent, drying at 45 to 65 °C. */
    AMS_2_PRO,

    /** Bambu calls it N3S: one spool, drying up to 85 °C. */
    AMS_HT,
    UNKNOWN,
}

/** One place a spool can sit: an AMS unit and its slot, or the external spool holder. */
data class SlotRef(val amsId: Int, val slotId: Int) {
    val isExternal: Boolean get() = FilamentIds.isExternal(amsId)
}

/** Bambu's unit and slot numbering. */
object FilamentIds {
    /** AMS, AMS Lite and AMS 2 Pro units: A to D. */
    val AMS_UNITS: IntRange = 0..3

    /** AMS HT units: HT-A to HT-H. */
    val AMS_HT_UNITS: IntRange = 128..135

    /** The external spool of a one-nozzle printer (P2S, X1...), as newer firmware numbers it. */
    const val EXTERNAL_MAIN = 255

    /** The external spool on older firmware, and the left one on two-nozzle printers. */
    const val EXTERNAL_DEPUTY = 254

    val SLOTS: IntRange = 0..3

    fun isAms(amsId: Int): Boolean = amsId in AMS_UNITS || amsId in AMS_HT_UNITS

    fun isExternal(amsId: Int): Boolean = amsId == EXTERNAL_MAIN || amsId == EXTERNAL_DEPUTY

    fun isValid(slot: SlotRef): Boolean = when {
        slot.amsId in AMS_UNITS -> slot.slotId in SLOTS
        slot.amsId in AMS_HT_UNITS -> slot.slotId == 0
        isExternal(slot.amsId) -> slot.slotId == 0
        else -> false
    }

    /** Bambu's name for a unit: "AMS A", "AMS HT A". */
    fun unitName(amsId: Int): String = when (amsId) {
        in AMS_UNITS -> "AMS ${'A' + amsId}"
        in AMS_HT_UNITS -> "AMS HT ${'A' + (amsId - AMS_HT_UNITS.first)}"
        else -> "External spool"
    }

    /** Bambu's name for a slot: A1 to D4, HT-A, Ext (Ext-L and Ext-R with two external spools). */
    fun slotName(slot: SlotRef, twoExternal: Boolean = false): String = when (slot.amsId) {
        in AMS_UNITS -> "${'A' + slot.amsId}${slot.slotId + 1}"
        in AMS_HT_UNITS -> "HT-${'A' + (slot.amsId - AMS_HT_UNITS.first)}"
        EXTERNAL_MAIN -> if (twoExternal) "Ext-R" else "Ext"
        EXTERNAL_DEPUTY -> if (twoExternal) "Ext-L" else "Ext"
        else -> "?"
    }
}

/** One spool slot as the printer reports it. Text comes from the printer or the spool's tag. */
data class FilamentSlot(
    val slot: SlotRef,
    /** True when the AMS feels a spool in the slot; null when unknown, and always for the external spool. */
    val present: Boolean? = null,
    /** The material, "PLA", "PETG-CF"; null or blank when nothing is set. */
    val type: String? = null,
    /** The product, "PLA Basic"; Bambu's sub-brand for RFID spools. */
    val name: String? = null,
    /** Bambu's filament id, "GFA00" (Bambu PLA Basic), "GFL99" (Generic PLA). */
    val filamentId: String? = null,
    /** RRGGBBAA, upper case. */
    val color: String? = null,
    /** All colours of a multi-colour spool, RRGGBBAA; empty for one colour. */
    val colors: List<String> = emptyList(),
    /** What is left, 0 to 100, when the AMS measures it. */
    val remainPercent: Int? = null,
    val nozzleMinCelsius: Int? = null,
    val nozzleMaxCelsius: Int? = null,
    /** A Bambu spool read from its RFID tag: its details are read-only (Bambu Studio's "is_bbl"). */
    val rfid: Boolean = false,
    /** The spool's own id from its tag, used to recognise it again; null for spools without a tag. */
    val spoolId: String? = null,
    /** The spool's net weight in grams, from its tag. */
    val weightGrams: Int? = null,
    /** The spool's own drying advice, from its tag. */
    val dryingCelsius: Int? = null,
    val dryingHours: Int? = null,
) {
    /** True when the slot has a filament set (by its tag, the printer, or the user). */
    val isSet: Boolean get() = !type.isNullOrBlank()

    /** The middle of the nozzle range, as Bambu Studio picks for loading; null when the range is unknown. */
    val loadCelsius: Int?
        get() {
            val low = nozzleMinCelsius?.takeIf { it > 0 } ?: return null
            val high = nozzleMaxCelsius?.takeIf { it >= low } ?: return null
            return (low + high) / 2
        }
}

/** One AMS unit. */
data class AmsUnit(
    val id: Int,
    val kind: AmsKind,
    /** Relative humidity in percent (AMS 2 Pro and AMS HT). */
    val humidityPercent: Int? = null,
    /** Older units: 1 (dry) to 5 (wet), the way Bambu's apps show it. */
    val humidityLevel: Int? = null,
    val temperatureCelsius: Double? = null,
    /** Minutes of drying left; null or 0 when not drying. */
    val dryingMinutesLeft: Int? = null,
    /** The drying temperature while it dries. */
    val dryingCelsius: Int? = null,
    val slots: List<FilamentSlot> = emptyList(),
) {
    val isDrying: Boolean get() = (dryingMinutesLeft ?: 0) > 0

    /** The temperatures this unit can dry at, or null when it cannot dry. */
    val dryingRange: IntRange?
        get() = when (kind) {
            AmsKind.AMS_2_PRO -> 45..65
            AmsKind.AMS_HT -> 45..85
            else -> null
        }
}

/** The steps of a load or unload, as the printer reports them (Bambu Studio's DevFilamentStep). */
enum class FilamentStep {
    /** Under way, no step reported. */
    WORKING,
    HEATING,
    CUTTING,
    PULLING_BACK,
    PUSHING,
    PURGING,
    CHECKING,
    COOLING,
}

/** A load or unload in progress. */
data class FilamentChange(
    val loading: Boolean,
    /** The slot being loaded; null for an unload or when not reported. */
    val target: SlotRef? = null,
    val step: FilamentStep = FilamentStep.WORKING,
)

/** The AMS settings Bambu's apps offer. [wireName] is the gateway protocol's name. */
enum class AmsOption(val wireName: String) {
    /** Read a spool's RFID tag when it is put in. */
    READ_ON_INSERT("read_on_insert"),

    /** Read every tag when the printer starts. */
    READ_ON_STARTUP("read_on_startup"),

    /** Estimate what is left on spools. */
    ESTIMATE_REMAIN("estimate_remain"),

    /** Carry on from a matching spool when one runs out. */
    AUTO_REFILL("auto_refill"),
    ;

    companion object {
        fun fromWire(name: String): AmsOption? = entries.firstOrNull { it.wireName == name }
    }
}

/** Everything a printer reports about its filament. */
data class FilamentStatus(
    val units: List<AmsUnit> = emptyList(),
    /** The external spool holder (two on two-nozzle printers). */
    val external: List<FilamentSlot> = emptyList(),
    /** The slot feeding the nozzle; null when nothing is loaded or it isn't known. */
    val loaded: SlotRef? = null,
    /** True when the extruder senses filament, whatever slot it came from; null when not reported. */
    val nozzleHasFilament: Boolean? = null,
    /** A load or unload in progress. */
    val change: FilamentChange? = null,
    /** The AMS settings, those the printer reported. */
    val options: Map<AmsOption, Boolean> = emptyMap(),
    /** Older firmware, without Bambu's newer report (Bambu Studio's is_enable_np): a tag is re-read with `M620 R`. */
    val legacyProtocol: Boolean = false,
) {
    fun slot(ref: SlotRef): FilamentSlot? =
        if (ref.isExternal) external.firstOrNull { it.slot == ref } else units.firstOrNull { it.id == ref.amsId }?.slots?.firstOrNull { it.slot == ref }

    fun unit(amsId: Int): AmsUnit? = units.firstOrNull { it.id == amsId }

    /** The slot to name in an unload: the loaded one, or the external spool when filament is in the nozzle without a known slot. */
    val unloadFrom: SlotRef?
        get() = loaded ?: if (nozzleHasFilament == true) (external.firstOrNull()?.slot ?: SlotRef(FilamentIds.EXTERNAL_MAIN, 0)) else null
}

/** What a third-party spool is set to: one entry of the filament list plus a colour. */
data class FilamentSetting(
    /** Bambu's filament id, "GFL99". */
    val filamentId: String,
    /** The preset's setting id, "GFSL99"; empty when the list has none. */
    val settingId: String,
    /** The material, "PLA". */
    val type: String,
    /** RRGGBBAA. */
    val color: String,
    val nozzleMinCelsius: Int,
    val nozzleMaxCelsius: Int,
)

/**
 * Typed filament and AMS actions. They are [PrinterCommand]s like the rest,
 * kept in one group so every place that handles commands needs one line for
 * them all.
 */
sealed interface FilamentCommand : PrinterCommand {
    /** Loads a slot's filament into the nozzle (unloading what is there first). */
    data class Load(override val printerId: PrinterId, val slot: SlotRef) : FilamentCommand

    /** Unloads what is in the nozzle. */
    data class Unload(override val printerId: PrinterId) : FilamentCommand

    /** Sets a third-party spool's filament and colour. */
    data class SetSlot(override val printerId: PrinterId, val slot: SlotRef, val setting: FilamentSetting) : FilamentCommand

    /** Clears what a slot is set to (also a Bambu spool's tag details, as Bambu's apps allow). */
    data class ClearSlot(override val printerId: PrinterId, val slot: SlotRef) : FilamentCommand

    /** Asks the AMS to read a spool's RFID tag again. */
    data class ReadRfid(override val printerId: PrinterId, val slot: SlotRef) : FilamentCommand

    /** Starts drying in an AMS that can dry. */
    data class StartDrying(
        override val printerId: PrinterId,
        val amsId: Int,
        val celsius: Int,
        val hours: Int,
        /** The material being dried, "PLA"; Bambu's firmware uses it for its own checks. */
        val filamentType: String,
        /** Where the spools soften, so the AMS cools down before they would. */
        val coolingCelsius: Int,
    ) : FilamentCommand

    data class StopDrying(override val printerId: PrinterId, val amsId: Int) : FilamentCommand

    /**
     * Switches one AMS setting. [others]: the other settings as the app shows them now, a change
     * still on its way included; Bambu's message sets three of them at once.
     */
    data class SetOption(
        override val printerId: PrinterId,
        val option: AmsOption,
        val on: Boolean,
        val others: Map<AmsOption, Boolean> = emptyMap(),
    ) : FilamentCommand
}

/** The same action for another printer id (the account's copy of a printer added by IP). */
fun FilamentCommand.forPrinter(id: PrinterId): FilamentCommand = when (this) {
    is FilamentCommand.Load -> copy(printerId = id)
    is FilamentCommand.Unload -> copy(printerId = id)
    is FilamentCommand.SetSlot -> copy(printerId = id)
    is FilamentCommand.ClearSlot -> copy(printerId = id)
    is FilamentCommand.ReadRfid -> copy(printerId = id)
    is FilamentCommand.StartDrying -> copy(printerId = id)
    is FilamentCommand.StopDrying -> copy(printerId = id)
    is FilamentCommand.SetOption -> copy(printerId = id)
}

/** Contract bounds for filament actions; the per-unit drying range comes from [AmsUnit.dryingRange]. */
object FilamentLimits {
    val NOZZLE_CELSIUS: IntRange = 100..350
    val DRYING_CELSIUS: IntRange = 40..90
    val DRYING_HOURS: IntRange = 1..24
    val COOLING_CELSIUS: IntRange = 0..120
    private val ID = Regex("[A-Za-z0-9_-]{1,32}")
    private val TYPE = Regex("[A-Za-z0-9+ ./-]{1,24}")
    private val COLOR = Regex("[0-9A-F]{8}")

    fun isFilamentId(value: String): Boolean = ID.matches(value)
    fun isSettingId(value: String): Boolean = value.isEmpty() || ID.matches(value)
    fun isType(value: String): Boolean = TYPE.matches(value)
    fun isColor(value: String): Boolean = COLOR.matches(value)
}

/** A user-facing reason this filament action is malformed, or null. Bambu's own refusals are [FilamentRules]. */
fun FilamentCommand.validationProblem(): String? = when (this) {
    is FilamentCommand.Load -> if (FilamentIds.isValid(slot)) null else "That slot doesn't exist."
    is FilamentCommand.Unload -> null
    is FilamentCommand.SetSlot -> when {
        !FilamentIds.isValid(slot) -> "That slot doesn't exist."
        !FilamentLimits.isFilamentId(setting.filamentId) || !FilamentLimits.isSettingId(setting.settingId) -> "Pick a filament from the list."
        !FilamentLimits.isType(setting.type) -> "That filament type isn't one the printer takes."
        !FilamentLimits.isColor(setting.color) -> "Pick a colour."
        setting.nozzleMinCelsius !in FilamentLimits.NOZZLE_CELSIUS || setting.nozzleMaxCelsius !in FilamentLimits.NOZZLE_CELSIUS ||
            setting.nozzleMinCelsius > setting.nozzleMaxCelsius -> "The nozzle range must be between 100 and 350 °C."
        else -> null
    }
    is FilamentCommand.ClearSlot -> if (FilamentIds.isValid(slot)) null else "That slot doesn't exist."
    is FilamentCommand.ReadRfid -> if (FilamentIds.isValid(slot) && FilamentIds.isAms(slot.amsId)) null else "Only AMS slots have a tag reader."
    is FilamentCommand.StartDrying -> when {
        !FilamentIds.isAms(amsId) -> "Only an AMS can dry."
        celsius !in FilamentLimits.DRYING_CELSIUS -> "Drying must be between ${FilamentLimits.DRYING_CELSIUS.first} and ${FilamentLimits.DRYING_CELSIUS.last} °C."
        hours !in FilamentLimits.DRYING_HOURS -> "Drying lasts 1 to 24 hours."
        filamentType.isNotEmpty() && !FilamentLimits.isType(filamentType) -> "That filament type isn't one the printer takes."
        coolingCelsius !in FilamentLimits.COOLING_CELSIUS -> "That cooling temperature is out of range."
        else -> null
    }
    is FilamentCommand.StopDrying -> if (FilamentIds.isAms(amsId)) null else "Only an AMS can dry."
    is FilamentCommand.SetOption -> null
}

/**
 * Bambu's own rules for filament actions, from Bambu Studio (StatusPanel's
 * sGetSwitchInfo, AMSMaterialsSetting, the RFID button). The app greys its
 * buttons out with these words, and every backend refuses with them before
 * anything is sent. Null means allowed.
 */
object FilamentRules {
    private val PRINTING = setOf(PrinterState.PREPARING, PrinterState.PRINTING)
    private val IN_A_PRINT = setOf(PrinterState.PREPARING, PrinterState.PRINTING, PrinterState.PAUSED)

    fun loadProblem(state: PrinterState, filament: FilamentStatus?, slot: SlotRef): String? {
        common(state, filament, slot)?.let { return it }
        val spool = filament!!.slot(slot) ?: return "That slot isn't there."
        if (!slot.isExternal && spool.present == false) return "That slot is empty."
        if (filament.loaded == slot) return "That spool is already loaded."
        return null
    }

    fun unloadProblem(state: PrinterState, filament: FilamentStatus?): String? {
        val from = filament?.unloadFrom ?: return if (filament == null) NOT_REPORTED else "Nothing is loaded."
        return common(state, filament, from)
    }

    /** Setting a third-party spool's filament and colour. */
    fun editProblem(state: PrinterState, filament: FilamentStatus?, slot: SlotRef): String? {
        settingsProblem(state, filament)?.let { return it }
        val spool = filament!!.slot(slot) ?: return "That slot isn't there."
        if (spool.rfid) return "Set by its tag. Clear it to edit by hand."
        return null
    }

    fun clearProblem(state: PrinterState, filament: FilamentStatus?, slot: SlotRef): String? {
        settingsProblem(state, filament)?.let { return it }
        if (filament!!.slot(slot) == null) return "That slot isn't there."
        return null
    }

    fun rfidProblem(state: PrinterState, filament: FilamentStatus?, slot: SlotRef): String? {
        if (!FilamentIds.isAms(slot.amsId)) return "Only AMS slots have a tag reader."
        settingsProblem(state, filament)?.let { return it }
        val spool = filament!!.slot(slot) ?: return "That slot isn't there."
        if (spool.present == false) return "That slot is empty."
        if (filament.nozzleHasFilament == true || filament.loaded != null) {
            return "Unload the filament first."
        }
        return null
    }

    /** Drying: the unit must dry, the temperature must suit it; Bambu allows it during a print and refuses itself if a spool would soften. */
    fun dryingProblem(filament: FilamentStatus?, amsId: Int, celsius: Int, hours: Int): String? {
        val unit = filament?.unit(amsId) ?: return "That AMS isn't there."
        val range = unit.dryingRange ?: return "${FilamentIds.unitName(amsId)} can't dry filament."
        if (celsius !in range) return "${FilamentIds.unitName(amsId)} dries at ${range.first} to ${range.last} °C."
        if (hours !in FilamentLimits.DRYING_HOURS) return "Drying lasts 1 to 24 hours."
        return null
    }

    /** Nozzle temperatures for a load, as Bambu Studio sends them: the old spool's middle (to cut it) and the new one's. -1 lets the printer pick. */
    fun loadTemperatures(filament: FilamentStatus, slot: SlotRef): Pair<Int, Int> {
        val target = filament.slot(slot)?.loadCelsius
        if (slot.isExternal) return (target ?: -1) to (target ?: -1)
        val current = filament.loaded?.let { filament.slot(it) }?.loadCelsius
        return if (current != null && target != null) current to target else -1 to -1
    }

    /** Bambu Studio sends 210 °C both ways for an unload. */
    const val UNLOAD_CELSIUS = 210

    private fun common(state: PrinterState, filament: FilamentStatus?, slot: SlotRef): String? {
        if (filament == null) return NOT_REPORTED
        if (state == PrinterState.UNKNOWN) return "Waiting for the printer."
        if (state in PRINTING) return "Not while it's printing."
        if (state == PrinterState.PAUSED && !slot.isExternal) return "Paused: only the external spool can change."
        if (filament.change != null) return "The printer is changing filament right now."
        return null
    }

    private fun settingsProblem(state: PrinterState, filament: FilamentStatus?): String? = when {
        filament == null -> NOT_REPORTED
        state in IN_A_PRINT -> "Not during a print."
        filament.change != null -> "The printer is changing filament right now."
        else -> null
    }

    private const val NOT_REPORTED = "The printer hasn't reported its filament yet."
}

// ---------------------------------------------------------------- AMS settings as queued settings

/** Setting keys for the AMS options ([CommandQueue.keyOf], [wantedValue]): "ams:read_on_insert"... */
internal const val AMS_OPTION_KEY = "ams:"

/** Only the AMS options are settings (shown at once, merged while waiting); every other filament action is a one-off. */
internal fun filamentSettingKey(command: FilamentCommand): String? =
    (command as? FilamentCommand.SetOption)?.let { AMS_OPTION_KEY + it.option.wireName }

internal fun filamentWantedValue(command: FilamentCommand): Int? =
    (command as? FilamentCommand.SetOption)?.let { if (it.on) 1 else 0 }

internal fun PrinterStatus.reportedAmsOption(key: String): Int? =
    AmsOption.fromWire(key.removePrefix(AMS_OPTION_KEY))?.let { option -> filament?.options?.get(option)?.let { if (it) 1 else 0 } }

internal fun FilamentStatus.withWantedOptions(wanted: Map<String, Int>): FilamentStatus {
    val changed = AmsOption.entries.mapNotNull { option -> wanted[AMS_OPTION_KEY + option.wireName]?.let { option to (it == 1) } }
    return if (changed.isEmpty()) this else copy(options = options + changed)
}

// ---------------------------------------------------------------- the filament list and drying advice

/** One filament of Bambu Studio's list ([FilamentPresets]). */
data class FilamentPreset(
    /** "Bambu PLA Basic", "Generic PETG", "Polymaker PolyLite PLA"... */
    val name: String,
    val vendor: String,
    /** Bambu's filament id, what the AMS stores ("GFA00"). */
    val filamentId: String,
    /** The material ("PLA", "TPU-AMS"). */
    val type: String,
    val nozzleMinCelsius: Int,
    val nozzleMaxCelsius: Int,
    /** Bambu Studio's drying advice in an AMS 2 Pro, and in an AMS HT. */
    val ams2Pro: DryingAdvice,
    val amsHt: DryingAdvice,
) {
    /** What a slot is set to with this filament in [color] (RRGGBBAA). Bambu's setting id stays empty: it depends on the printer model. */
    fun setting(color: String): FilamentSetting = FilamentSetting(filamentId, "", type, color, nozzleMinCelsius, nozzleMaxCelsius)

    fun dryingAdvice(kind: AmsKind): DryingAdvice? = when (kind) {
        AmsKind.AMS_2_PRO -> ams2Pro
        AmsKind.AMS_HT -> amsHt
        else -> null
    }
}

/** Bambu Studio's drying advice for one filament in one dryer. */
data class DryingAdvice(
    val idleCelsius: Int?,
    val idleHours: Int?,
    val printCelsius: Int?,
    val printHours: Int?,
    /** Where the filament softens: the AMS cools down to this when it stops. */
    val softeningCelsius: Int?,
    val heatDistortionCelsius: Int?,
) {
    /** Bambu Studio's GetRecommendedTemp: idle, its own figure; during a print, never above where the spool softens or bends. */
    fun celsius(printing: Boolean): Int? =
        if (printing) listOfNotNull(printCelsius, softeningCelsius, heatDistortionCelsius).minOrNull() else idleCelsius

    fun hours(printing: Boolean): Int? = if (printing) printHours else idleHours
}

/** Looks filaments up in Bambu Studio's list. */
object FilamentCatalog {
    fun byId(filamentId: String?): FilamentPreset? = filamentId?.let { id -> FilamentPresets.ALL.firstOrNull { it.filamentId == id } }

    /** Every filament whose name, vendor or material contains each word of [query], Bambu's and the generic ones first. */
    fun search(query: String): List<FilamentPreset> {
        val words = query.lowercase().split(' ').filter { it.isNotBlank() }
        return FilamentPresets.ALL
            .filter { preset -> words.all { word -> "${preset.name} ${preset.vendor} ${preset.type}".lowercase().contains(word) } }
            .sortedWith(compareBy({ vendorRank(it.vendor) }, { it.name }))
    }

    private fun vendorRank(vendor: String): Int = when (vendor) {
        "Bambu Lab" -> 0
        "Generic" -> 1
        else -> 2
    }
}

/** What the drying sheet starts with. */
data class DryingSuggestion(val celsius: Int, val hours: Int, val filamentType: String, val coolingCelsius: Int)

object DryingAdviser {
    /**
     * Prefilled from the spools' own advice (their tag, or Bambu Studio's list), the
     * lowest temperature when types differ, kept within what the unit can do. Null when the unit can't dry.
     */
    fun suggest(unit: AmsUnit, printing: Boolean): DryingSuggestion? {
        val range = unit.dryingRange ?: return null
        val advice = unit.slots.filter { it.isSet }.map { slot ->
            val preset = FilamentCatalog.byId(slot.filamentId)?.dryingAdvice(unit.kind)
            // The tag's own figure is for drying idle; during a print Bambu's lower figure counts.
            val celsius = (if (printing) null else slot.dryingCelsius) ?: preset?.celsius(printing) ?: slot.dryingCelsius
            val hours = (if (printing) null else slot.dryingHours) ?: preset?.hours(printing) ?: slot.dryingHours
            Triple(slot, celsius, hours) to (preset?.softeningCelsius)
        }.filter { (triple, _) -> triple.second != null }
        val lowest = advice.minByOrNull { (triple, _) -> triple.second!! }
            ?: return DryingSuggestion(range.first, DEFAULT_HOURS, "", DEFAULT_COOLING)
        val (slot, celsius, hours) = lowest.first
        return DryingSuggestion(
            celsius = celsius!!.coerceIn(range),
            hours = (hours ?: DEFAULT_HOURS).coerceIn(FilamentLimits.DRYING_HOURS),
            filamentType = slot.type.orEmpty().takeIf(FilamentLimits::isType).orEmpty(),
            coolingCelsius = (advice.mapNotNull { it.second }.minOrNull() ?: DEFAULT_COOLING).coerceIn(FilamentLimits.COOLING_CELSIUS),
        )
    }

    /** One filament type in a unit, and the warmest its spools should be dried at (their lowest advice). */
    data class TypeHeat(val type: String, val celsius: Int)

    /** What drying a unit of mixed filaments at a temperature means; [serious] when a spool can soften. */
    data class MixedWarning(val text: String, val serious: Boolean)

    /**
     * The filament types in [unit] with the temperature each dries at, coolest first; empty unless
     * there are at least two (drying an assortment warns).
     */
    fun mixedTypes(unit: AmsUnit, printing: Boolean): List<TypeHeat> {
        val types = unit.slots.filter { it.isSet }.mapNotNull { slot ->
            val type = slot.type?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val preset = FilamentCatalog.byId(slot.filamentId)?.dryingAdvice(unit.kind)
            val celsius = (if (printing) null else slot.dryingCelsius) ?: preset?.celsius(printing) ?: slot.dryingCelsius
                ?: return@mapNotNull null
            type to celsius
        }.groupBy({ it.first.uppercase() }) { it }
            .map { (_, spools) -> TypeHeat(spools.first().first, spools.minOf { it.second }) }
            .sortedBy { it.celsius }
        return if (types.size >= 2) types else emptyList()
    }

    /** The warning for drying [unit] at [celsius]: null when it holds one type (or none is known). */
    fun mixedWarning(unit: AmsUnit, printing: Boolean, celsius: Int): MixedWarning? {
        val types = mixedTypes(unit, printing).takeIf { it.isNotEmpty() } ?: return null
        val coolest = types.first()
        val listed = types.joinToList { "${it.type} (${it.celsius} °C)" }
        if (celsius > coolest.celsius) {
            val soft = types.filter { it.celsius < celsius }.joinToList { it.type }
            return MixedWarning(
                "$soft can soften at $celsius °C. Take it out, or dry at ${coolest.celsius} °C.",
                serious = true,
            )
        }
        val under = types.filter { it.celsius > celsius }
        return if (under.isEmpty()) {
            MixedWarning("This AMS holds $listed; they all dry at $celsius °C.", serious = false)
        } else {
            MixedWarning(
                "At $celsius °C the ${under.joinToList { it.type }} won't dry fully.",
                serious = false,
            )
        }
    }

    /** "a", "a and b", "a, b and c". */
    private fun <T> List<T>.joinToList(name: (T) -> String): String {
        val names = map(name).distinct()
        return if (names.size <= 1) names.joinToString() else names.dropLast(1).joinToString(", ") + " and " + names.last()
    }

    private const val DEFAULT_HOURS = 8

    /** Bambu Studio's cooling temperature when nothing better is known. */
    private const val DEFAULT_COOLING = 50
}
