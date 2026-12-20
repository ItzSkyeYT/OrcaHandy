package dev.skye.orcahandy.core.lan

import dev.skye.orcahandy.core.JsonValue
import dev.skye.orcahandy.core.StrictJsonParser
import dev.skye.orcahandy.core.log.LogWords
import dev.skye.orcahandy.core.log.logFailure

/**
 * What the Start print screen needs from a file on the printer, read from two pieces of the 3MF (Bambu
 * Studio's file browser reads the same ones): the sliced plates and how many filaments the project has,
 * which sizes the spool mapping (one entry per project filament, -1 for the ones a plate doesn't use).
 */
data class PrintFileDetails(val plates: List<PlateDetails>, val projectFilaments: Int) {
    companion object {
        const val SLICE_INFO = "Metadata/slice_info.config"
        const val PROJECT_SETTINGS = "Metadata/project_settings.config"

        /** Reads [sliceInfo] (XML) and, when given, [projectSettings] (JSON); null when there are no sliced plates. */
        fun parse(sliceInfo: ByteArray, projectSettings: ByteArray?): PrintFileDetails? {
            val plates = parsePlates(sliceInfo)
            if (plates.isEmpty()) return null
            val fromPlates = plates.flatMap { it.filaments }.maxOfOrNull { it.id } ?: 0
            val fromProject = projectSettings?.let(::projectFilamentCount) ?: 0
            return PrintFileDetails(plates, maxOf(fromPlates, fromProject, 1))
        }

        internal fun parsePlates(xml: ByteArray): List<PlateDetails> {
            if (xml.size > MAX_XML_BYTES) return emptyList()
            // A file from a printer, read like any untrusted XML: MiniXml takes no DTDs and no outside entities.
            val document = runCatching { MiniXml.parse(xml) }.logFailure(LogWords.PRINTER, "files: reading a file's plates (${xml.size} bytes of XML)").getOrNull() ?: return emptyList()
            val plates = document.elementsNamed("plate")
            return (0 until minOf(plates.size, MAX_PLATES)).mapNotNull { i ->
                val plate = plates[i]
                val meta = HashMap<String, String>()
                val filaments = ArrayList<PlateFilament>()
                for (child in plate.children) {
                    when (child.name) {
                        "metadata" -> meta[child.attribute("key")] = child.attribute("value")
                        "filament" -> {
                            val id = child.attribute("id").toIntOrNull()?.takeIf { it in 1..MAX_FILAMENTS } ?: continue
                            filaments += PlateFilament(
                                id = id,
                                type = child.attribute("type").trim().ifEmpty { "?" }.take(24),
                                color = rgba(child.attribute("color")),
                                filamentId = child.attribute("tray_info_idx").trim().takeIf { it.isNotEmpty() }?.take(16),
                                usedGrams = child.attribute("used_g").toDoubleOrNull()?.takeIf { it >= 0 },
                            )
                        }
                    }
                }
                val index = meta["index"]?.toIntOrNull()?.takeIf { it in 1..MAX_PLATES } ?: return@mapNotNull null
                PlateDetails(
                    index = index,
                    name = meta["plater_name"]?.trim()?.takeIf { it.isNotEmpty() }?.take(80)
                        ?: meta["plate_name"]?.trim()?.takeIf { it.isNotEmpty() }?.take(80),
                    predictionSeconds = meta["prediction"]?.toDoubleOrNull()?.toLong()?.takeIf { it >= 0 },
                    weightGrams = meta["weight"]?.toDoubleOrNull()?.takeIf { it >= 0 },
                    filaments = filaments.sortedBy { it.id },
                    thumbnailPath = "Metadata/plate_$index.png",
                )
            }.sortedBy { it.index }
        }

        /** The number of filaments in the project ("filament_colour" or "filament_type" in the settings). */
        internal fun projectFilamentCount(json: ByteArray): Int? {
            if (json.size > MAX_JSON_BYTES) return null
            val root = runCatching { StrictJsonParser.parse(json.decodeToString(), maxDepth = 16) }
                .logFailure(LogWords.PRINTER, "files: reading a file's project settings (${json.size} bytes)").getOrNull() as? JsonValue.Obj
                ?: return null
            val list = (root.fields["filament_colour"] ?: root.fields["filament_type"]) as? JsonValue.Arr ?: return null
            return list.items.size.takeIf { it in 1..MAX_FILAMENTS }
        }

        /** "#FFAA00" or "#FFAA00FF" as RRGGBBAA upper case; null otherwise. */
        internal fun rgba(text: String?): String? {
            val hex = text?.trim()?.removePrefix("#")?.uppercase() ?: return null
            if (!hex.all { it in '0'..'9' || it in 'A'..'F' }) return null
            return when (hex.length) {
                6 -> hex + "FF"
                8 -> hex
                else -> null
            }
        }

        private const val MAX_XML_BYTES = 1_000_000
        private const val MAX_JSON_BYTES = 4_000_000
        private const val MAX_PLATES = 64
        private const val MAX_FILAMENTS = 64
    }
}
