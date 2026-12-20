package dev.skye.orcahandy.core.lan

import java.io.ByteArrayInputStream
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element

/** PrintFileDetails' plate reading as it was with Java's DOM (until 12 Dec): the reference MiniXmlTest compares with. */
internal object DomPlates {
    private const val MAX_XML_BYTES = 1_000_000
    private const val MAX_PLATES = 64
    private const val MAX_FILAMENTS = 64
    private fun rgba(text: String?) = PrintFileDetails.rgba(text)

    fun parsePlates(xml: ByteArray): List<PlateDetails> {
        if (xml.size > MAX_XML_BYTES) return emptyList()
        val document = runCatching {
            val factory = DocumentBuilderFactory.newInstance().apply {
                // A file from a printer, read like any untrusted XML: no DTDs, no outside entities.
                runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
                runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
                runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
                isExpandEntityReferences = false
                isNamespaceAware = false
            }
            factory.newDocumentBuilder().parse(ByteArrayInputStream(xml))
        }.getOrNull() ?: return emptyList()
        val plates = document.getElementsByTagName("plate")
        return (0 until minOf(plates.length, MAX_PLATES)).mapNotNull { i ->
            val plate = plates.item(i) as? Element ?: return@mapNotNull null
            val meta = HashMap<String, String>()
            val filaments = ArrayList<PlateFilament>()
            val children = plate.childNodes
            for (c in 0 until children.length) {
                val child = children.item(c) as? Element ?: continue
                when (child.tagName) {
                    "metadata" -> meta[child.getAttribute("key")] = child.getAttribute("value")
                    "filament" -> {
                        val id = child.getAttribute("id").toIntOrNull()?.takeIf { it in 1..MAX_FILAMENTS } ?: continue
                        filaments += PlateFilament(
                            id = id,
                            type = child.getAttribute("type").trim().ifEmpty { "?" }.take(24),
                            color = rgba(child.getAttribute("color")),
                            filamentId = child.getAttribute("tray_info_idx").trim().takeIf { it.isNotEmpty() }?.take(16),
                            usedGrams = child.getAttribute("used_g").toDoubleOrNull()?.takeIf { it >= 0 },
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
}
