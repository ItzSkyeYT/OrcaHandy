package dev.skye.orcahandy.app.files

import dev.skye.orcahandy.core.log.logFailure
import dev.skye.orcahandy.app.slicer.ModelParts
import dev.skye.orcahandy.app.slicer.ModelParts.read
import dev.skye.orcahandy.core.lan.PlateDetails
import dev.skye.orcahandy.core.lan.PrintFileDetails
import dev.skye.orcahandy.core.stats.GcodeUsage
import java.io.File
import java.util.zip.ZipFile

/** What a sliced file says it takes to print: its time, and each filament's grams. */
data class FileFacts(val seconds: Long?, val filaments: List<Filament>) {
    data class Filament(val type: String, val grams: Double, /** RRGGBBAA. */ val colour: String?)

    val grams: Double get() = filaments.sumOf { it.grams }

    /** "PLA 120.3 g, PETG 41.2 g"; nothing for one filament, whose grams are the total. */
    fun perFilament(): String? = filaments.takeIf { it.size > 1 }?.joinToString(", ") { "${it.type} ${"%.1f".format(it.grams)} g" }
}

/**
 * A sliced file read here, on the phone, so each file's time and filament are estimated locally: the
 * slicer's own figures (Metadata/slice_info.config), else worked out from the G-code's extrusion.
 */
object PrintedFile {
    fun plates(file: File): List<PlateDetails> = runCatching {
        ZipFile(file).use { zip -> zip.read(PrintFileDetails.SLICE_INFO)?.let { PrintFileDetails.parse(it, null) } }?.plates
    }.logFailure("OrcaFiles", "reading ${file.name}'s plates").getOrNull().orEmpty()

    /** One piece of the 3MF [file], or null. */
    fun piece(file: File, name: String): ByteArray? = runCatching { ZipFile(file).use { it.read(name) } }.logFailure("OrcaFiles", "reading $name from ${file.name}").getOrNull()

    /** The use of each filament by layer, from plate [plate]'s G-code; null when there's none. */
    fun usage(file: File, plate: Int): GcodeUsage? {
        if (!ModelParts.is3mf(file.path)) return file.bufferedReader().useLines(GcodeUsage::read)
        return ZipFile(file).use { zip ->
            zip.getEntry("Metadata/plate_$plate.gcode")?.let { e -> zip.getInputStream(e).bufferedReader().useLines(GcodeUsage::read) }
        }
    }

    fun facts(plate: PlateDetails): FileFacts? {
        val used = plate.filaments.mapNotNull { f -> f.usedGrams?.takeIf { it > 0 }?.let { FileFacts.Filament(f.type, it, f.color) } }
        return FileFacts(plate.predictionSeconds?.takeIf { it > 0 }, used).takeIf { used.isNotEmpty() }
    }

    /** [file]'s facts: what it says, else what its G-code adds up to. Null when it isn't sliced. */
    fun facts(file: File): FileFacts? {
        val plate = plates(file).firstOrNull()
        plate?.let(::facts)?.let { return it }
        val n = plate?.index ?: ModelParts.slicedPlates(file).firstOrNull() ?: 1
        val grams = usage(file, n)?.takeIf { it.layers > 0 }?.gramsAfter(Int.MAX_VALUE).orEmpty()
        if (grams.isEmpty()) return null
        return FileFacts(
            plate?.predictionSeconds?.takeIf { it > 0 },
            grams.map { (index, g) ->
                val known = plate?.filaments?.firstOrNull { it.id == index + 1 }
                FileFacts.Filament(known?.type ?: "Filament ${index + 1}", g, known?.color)
            },
        )
    }
}
