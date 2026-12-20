package dev.skye.orcahandy.core.sources.makerworld

import dev.skye.orcahandy.core.JsonValue
import dev.skye.orcahandy.core.StrictJsonParser

/**
 * What a 3MF says about where it came from and what it was made for, read from three of its parts:
 * `3D/3dmodel.model`'s metadata (MakerWorld's design and profile ids, title, designer, licence, the profile's
 * own name), `Metadata/project_settings.config` (the presets it started from and the keys the designer changed), and
 * `Metadata/slice_info.config` when it has been sliced (the printer's code, time and grams).
 */
data class MakerWorldFile(
    val title: String? = null,
    val designer: String? = null,
    val licence: String? = null,
    /** The profile's own name, e.g. "0.2mm layer, 4 walls, 40% infill". */
    val profile: String? = null,
    /** The design's id on MakerWorld as the file has it (`modelId`, e.g. `US3314c0027256ef`). */
    val designModelId: String? = null,
    val profileId: String? = null,
    /** The printer it was made for, as Bambu's code (`N7` is a P2S), when the file says. */
    val printerCode: String? = null,
    /** The presets it started from: "Bambu Lab P2S 0.4 nozzle", "0.20mm Standard @BBL P2S". */
    val printerPreset: String? = null,
    val processPreset: String? = null,
    /** The process settings the designer changed from [processPreset] (`different_settings_to_system`'s first part). */
    val changedProcess: List<String> = emptyList(),
    val plates: Int? = null,
    val seconds: Long? = null,
    val grams: Double? = null,
) {
    /** It names MakerWorld's own ids: it came from there, however it got here. */
    val fromMakerWorld: Boolean get() = designModelId != null || profileId != null

    /** The printer's name, from its code or else from its preset ("Bambu Lab P2S 0.4 nozzle" → "P2S"). */
    val printer: String?
        get() = printerCode?.let(BambuPrinterCodes::nameOf)
            ?: printerPreset?.removePrefix("Bambu Lab ")?.substringBefore(" 0.")?.substringBefore(" nozzle")?.trim()?.takeIf { it.isNotEmpty() }

    companion object {
        /** Each part as text, or null when the file hasn't got it. Anything unreadable is left out, never thrown. */
        fun read(model: String?, projectSettings: String?, sliceInfo: String?): MakerWorldFile {
            val meta = model?.let(::metadata).orEmpty()
            val settings = projectSettings?.let { runCatching { StrictJsonParser.parse(it, 16) }.getOrNull() as? JsonValue.Obj }?.fields.orEmpty()
            fun text(key: String) = (settings[key] as? JsonValue.Str)?.value?.takeIf { it.isNotBlank() }
            val changed = ((settings["different_settings_to_system"] as? JsonValue.Arr)?.items?.firstOrNull() as? JsonValue.Str)?.value
                ?.split(';')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
            val slice = sliceInfo.orEmpty()
            val plates = Regex("<plate>").findAll(slice).count().takeIf { it > 0 }
            fun sliced(key: String) = Regex("""<metadata key="$key" value="([^"]*)"""").find(slice)?.groupValues?.get(1)?.takeIf { it.isNotBlank() }
            return MakerWorldFile(
                title = meta["Title"], designer = meta["Designer"] ?: meta["ProfileUserName"], licence = meta["License"],
                profile = meta["ProfileTitle"], designModelId = meta["DesignModelId"], profileId = meta["DesignProfileId"],
                printerCode = sliced("printer_model_id"), printerPreset = text("printer_settings_id"), processPreset = text("print_settings_id"),
                changedProcess = changed, plates = plates,
                seconds = sliced("prediction")?.toLongOrNull()?.takeIf { it > 0 }, grams = sliced("weight")?.toDoubleOrNull()?.takeIf { it > 0 },
            )
        }

        /** `<metadata name="X">value</metadata>` pairs, the XML's five escapes undone. */
        private fun metadata(xml: String): Map<String, String> =
            Regex("""<metadata\s+name="([^"]+)"\s*>([^<]*)</metadata>""").findAll(xml.take(200_000)).associate { m ->
                m.groupValues[1] to m.groupValues[2].replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&").trim()
            }.filterValues { it.isNotEmpty() }
    }
}

/** Bambu's printer codes as MakerWorld and the slicers use them (§2.1, from MakerWorld's own filter list). */
object BambuPrinterCodes {
    private val NAMES = mapOf(
        "BL-P001" to "X1 Carbon", "BL-P002" to "X1", "C13" to "X1E", "C11" to "P1P", "C12" to "P1S", "N7" to "P2S",
        "N1" to "A1 mini", "N2S" to "A1", "N9" to "A2L", "O1D" to "H2D", "O1E" to "H2D Pro", "O1S" to "H2S", "O1C2" to "H2C",
        "N6" to "X2D", "N10" to "H3C", "N11" to "P3C",
    )

    fun nameOf(code: String): String? = NAMES[code.trim()]

    /** "P2S" → "N7"; null for a printer MakerWorld doesn't know by that name. */
    fun codeOf(name: String): String? = NAMES.entries.firstOrNull { it.value.equals(name.trim(), ignoreCase = true) }?.key
}
