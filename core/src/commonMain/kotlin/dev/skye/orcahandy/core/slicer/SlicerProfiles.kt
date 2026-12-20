package dev.skye.orcahandy.core.slicer

import dev.skye.orcahandy.core.JsonValue
import dev.skye.orcahandy.core.StrictJsonParser

/** One printer's flattened OrcaSlicer presets (index.json from tools/slicer/flatten_profiles.py). */
data class SlicerMachine(
    val name: String,
    val file: String,
    val printerModel: String,
    val nozzleDiameter: String,
    val bedWidth: Double,
    val bedDepth: Double,
    val maxHeight: Double,
    val processes: List<SlicerPreset>,
    val filaments: List<SlicerFilament>,
    private val defaultProcessName: String,
    private val defaultFilamentName: String,
) {
    val defaultProcess: SlicerPreset get() = processes.firstOrNull { it.name == defaultProcessName } ?: processes.first()
    val defaultFilament: SlicerFilament get() = filaments.firstOrNull { it.name == defaultFilamentName } ?: filaments.first()

    fun process(name: String): SlicerPreset? = processes.firstOrNull { it.name == name }
    fun filament(name: String): SlicerFilament? = filaments.firstOrNull { it.name == name }

    /**
     * The preset for a spool the AMS reports: by Bambu's filament id (the AMS's tray_info_idx,
     * "GFA00"; OrcaSlicer's own ids are "OF…", mapped by [SlicerFilament.bambuId]), then by
     * Bambu's product name ("PLA Basic" is "Bambu PLA Basic"), else the first preset of its type,
     * Bambu's own first.
     */
    fun filamentFor(trayInfoIdx: String, type: String, name: String = ""): SlicerFilament? =
        filaments.firstOrNull { trayInfoIdx.isNotEmpty() && it.bambuId == trayInfoIdx }
            ?: filaments.firstOrNull { trayInfoIdx.isNotEmpty() && it.filamentId == trayInfoIdx }
            ?: filaments.firstOrNull { name.isNotEmpty() && SlicerProfiles.shortName(it.name).equals("Bambu $name", ignoreCase = true) }
            ?: filaments.firstOrNull { name.isNotEmpty() && SlicerProfiles.shortName(it.name).equals(name, ignoreCase = true) }
            ?: filaments.firstOrNull { type.isNotEmpty() && it.type.equals(type, ignoreCase = true) }
}

data class SlicerPreset(val name: String, val file: String, val layerHeight: Double)

data class SlicerFilament(
    val name: String,
    val file: String,
    /** OrcaSlicer's id ("OFoiVqVM"). */
    val filamentId: String,
    /** Bambu's id for the same filament ("GFA00"), as the AMS and Bambu's print files use; may be empty. */
    val bambuId: String = "",
    val type: String,
    val vendor: String,
    val colour: String,
)

data class SlicerProfiles(val profileVersion: String, val machines: List<SlicerMachine>) {
    fun machine(name: String): SlicerMachine? = machines.firstOrNull { it.name == name }

    companion object {
        fun parse(text: String): SlicerProfiles {
            val root = (StrictJsonParser.parse(text, 8) as? JsonValue.Obj)?.fields ?: error("index.json is not an object")
            val machines = (root["machines"] as? JsonValue.Arr)?.items.orEmpty().mapNotNull { item ->
                val m = (item as? JsonValue.Obj)?.fields ?: return@mapNotNull null
                val area = (m["printable_area"] as? JsonValue.Arr)?.items.orEmpty()
                    .mapNotNull { (it as? JsonValue.Str)?.value?.split('x')?.mapNotNull(String::toDoubleOrNull) }
                    .filter { it.size == 2 }
                SlicerMachine(
                    name = m.str("name") ?: return@mapNotNull null,
                    file = m.str("file") ?: return@mapNotNull null,
                    printerModel = m.str("printer_model").orEmpty(),
                    nozzleDiameter = m.str("nozzle_diameter").orEmpty(),
                    bedWidth = (area.maxOfOrNull { it[0] } ?: 0.0) - (area.minOfOrNull { it[0] } ?: 0.0),
                    bedDepth = (area.maxOfOrNull { it[1] } ?: 0.0) - (area.minOfOrNull { it[1] } ?: 0.0),
                    maxHeight = m.num("printable_height") ?: 0.0,
                    processes = (m["processes"] as? JsonValue.Arr)?.items.orEmpty().mapNotNull { p ->
                        val f = (p as? JsonValue.Obj)?.fields ?: return@mapNotNull null
                        SlicerPreset(f.str("name") ?: return@mapNotNull null, f.str("file") ?: return@mapNotNull null, f.num("layer_height") ?: 0.0)
                    },
                    filaments = (m["filaments"] as? JsonValue.Arr)?.items.orEmpty().mapNotNull { p ->
                        val f = (p as? JsonValue.Obj)?.fields ?: return@mapNotNull null
                        SlicerFilament(
                            name = f.str("name") ?: return@mapNotNull null,
                            file = f.str("file") ?: return@mapNotNull null,
                            filamentId = f.str("filament_id").orEmpty(),
                            bambuId = f.str("bambu_id").orEmpty(),
                            type = f.str("type").orEmpty(),
                            vendor = f.str("vendor").orEmpty(),
                            colour = f.str("colour").orEmpty(),
                        )
                    },
                    defaultProcessName = m.str("default_process").orEmpty(),
                    defaultFilamentName = m.str("default_filament").orEmpty(),
                ).takeIf { it.processes.isNotEmpty() && it.filaments.isNotEmpty() }
            }
            return SlicerProfiles(root.str("profile_version").orEmpty(), machines)
        }

        /** "0.20mm Standard @BBL P2S" -> "0.20mm Standard". */
        fun shortName(name: String): String = name.substringBefore(" @").trim()
    }
}
