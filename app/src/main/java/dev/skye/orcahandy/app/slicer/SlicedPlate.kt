package dev.skye.orcahandy.app.slicer

import dev.skye.orcahandy.core.slicer.scene.Plate
import dev.skye.orcahandy.core.slicer.scene.PlateProject
import dev.skye.orcahandy.core.log.OrcaLog
import dev.skye.orcahandy.core.log.logFailure
import org.json.JSONObject
import java.io.File

/**
 * The plate a slice was made from, and its settings, kept beside it: Edit then opens it as it was, not just its shape
 * (from a sliced file back to something you can change). The models themselves are in Files.
 */
class SlicedPlate(
    val plate: Plate,
    val process: String,
    val bedType: String,
    val overrides: Map<String, String>,
    /** What each spool number on the plate was. */
    val spools: Map<Int, FilamentChoice>,
    /** Which of [overrides] were the file's designer's: Edit shows them so again. */
    val designer: Map<String, String> = emptyMap(),
) {
    fun keep(folder: File) {
        File(folder, NAME).writeText(
            JSONObject().put("project", PlateEditor.toJson(PlateProject(listOf(plate)))).put("process", process).put("bed", bedType)
                .put("overrides", JSONObject(overrides as Map<*, *>))
                .put("spools", JSONObject(spools.entries.associate { (n, f) -> "$n" to f.toJson() } as Map<*, *>))
                .put("designer", JSONObject(designer as Map<*, *>))
                .toString(),
        )
    }

    companion object {
        private const val NAME = "plate.json"

        fun of(record: SliceRecord): SlicedPlate? = runCatching {
            val json = JSONObject(File(File(record.file3mf).parentFile, NAME).takeIf { it.isFile }?.readText() ?: return null)
            val changes = json.getJSONObject("overrides")
            SlicedPlate(
                PlateEditor.parse(json.getJSONObject("project")).currentPlate(), json.getString("process"), json.getString("bed"),
                changes.keys().asSequence().associateWith(changes::getString),
                json.optJSONObject("spools")?.let { all ->
                    all.keys().asSequence().associate { n -> n.toInt() to FilamentChoice.of(all.getJSONObject(n)) }
                }.orEmpty(),
                json.optJSONObject("designer")?.let { d -> d.keys().asSequence().associateWith(d::getString) }.orEmpty(),
            )
        }.logFailure("OrcaSlicer", "reading a slice's plate file").getOrNull()
    }
}
