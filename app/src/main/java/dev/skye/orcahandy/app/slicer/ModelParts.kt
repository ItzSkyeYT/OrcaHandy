package dev.skye.orcahandy.app.slicer

import dev.skye.orcahandy.core.lan.PrintFileDetails
import dev.skye.orcahandy.core.log.OrcaLog
import dev.skye.orcahandy.core.log.logFailure
import dev.skye.orcahandy.core.slicer.gcode.GcodeSolid
import dev.skye.orcahandy.core.slicer.scene.FilamentWish
import dev.skye.orcahandy.core.slicer.scene.Mat4
import dev.skye.orcahandy.core.slicer.scene.StlWriter
import dev.skye.orcahandy.core.slicer.scene.ThreeMfObject
import dev.skye.orcahandy.core.slicer.scene.ThreeMfPlates
import dev.skye.orcahandy.core.slicer.scene.ThreeMfReader
import dev.skye.orcahandy.core.slicer.scene.Vec2
import java.io.File
import java.util.zip.ZipFile

/**
 * What a model file puts on the plate: an STL or OBJ is one object, a 3MF has one per object in it, each kept as an STL
 * next to it (the slicing engine and the 3D view read those). [source] is what a plate's object remembers it by.
 */
data class ModelPart(
    val source: String,
    val name: String,
    /** From the middle of everything on its plate, as the file had it; null for a single model. */
    val offset: Vec2? = null,
    /** From 1. */
    val plate: Int = 1,
    /** What the file prints it in, when its things are in several. */
    val filament: FilamentWish? = null,
)

object ModelParts {
    private const val TAG = "OrcaSlicer"

    /**
     * One object a line: its STL's number, its plate, its place on it (x, y), its name. Named anew when what's kept
     * changes, so a file unpacked before is read again (places on the bed as designed, towers, presets).
     */
    private const val LIST = "objects-2.txt"
    /** One object a line as in [LIST]: its filament's type, colour and preset. Only in files that use several. */
    private const val FILAMENTS = "filaments-2.txt"
    /** One plate a line: its number, its prime tower's corner from the bed's middle (x, y), as its designer put it. */
    private const val TOWERS = "towers-2.txt"
    /** Unpacked; a phone has a few hundred MB for the whole app. The least allowed, on any phone. */
    private const val MAX_MODEL_BYTES = 160L * 1024 * 1024

    /**
     * How much 3D data this phone may open: 60 % of the app's memory (the reader drops each part's text once it's read,
     * and the meshes are far smaller), never under [MAX_MODEL_BYTES]. On a 512 MB app about 300 MB: a 6-plate
     * MakerWorld model at 179 MB was refused at a flat 160. Running out anyway still
     * ends in "too big for this phone to open", not a crash.
     */
    private fun maxModelBytes(): Long = maxOf(MAX_MODEL_BYTES, Runtime.getRuntime().maxMemory() * 6 / 10)

    fun is3mf(path: String) = path.endsWith(".3mf", ignoreCase = true)

    /** The file of a plate object's [source]: the model's own, or one object's of a 3MF ("<model id>#2"). */
    fun path(modelPath: String, source: String): String {
        val part = source.substringAfter('#', "")
        return if (part.isEmpty()) modelPath else File(File(modelPath).parentFile, "object-$part.stl").path
    }

    /** Reads (once) what's in [model]. Throws with a reason to show when there's nothing to slice in it. */
    fun of(model: SlicerModel): List<ModelPart> {
        if (!is3mf(model.path)) return listOf(ModelPart(model.id, model.name))
        val dir = File(model.path).parentFile!!
        val list = File(dir, LIST)
        if (!list.isFile) {
            val began = System.currentTimeMillis()
            try {
                unpack(File(model.path), dir, list, model.name)
            } catch (e: Throwable) {
                OrcaLog.w(TAG, "3mf ${model.name} (${model.sizeBytes} bytes) couldn't be unpacked after ${System.currentTimeMillis() - began} ms: ${OrcaLog.describe(e)}")
                throw e
            }
            OrcaLog.i(TAG, "3mf ${model.name} (${model.sizeBytes} bytes) unpacked in ${System.currentTimeMillis() - began} ms: ${list.readLines().size} part(s)")
        }
        val filaments = File(dir, FILAMENTS).takeIf { it.isFile }?.readLines().orEmpty()
        // For checking a project's layout against its designer's.
        runCatching {
            android.util.Log.i("OrcaSlicer", "${model.name}: towers ${File(dir, TOWERS).takeIf { it.isFile }?.readText()?.replace('\n', ';')}")
            list.readLines().forEach { android.util.Log.i("OrcaSlicer", "  part ${it.replace('\t', ' ')}") }
        }
        return list.readLines().mapIndexed { i, line ->
            val (file, plate, dx, dy, name) = line.split('\t', limit = 5)
            val wish = filaments.getOrNull(i)?.split('\t')?.takeIf { it.size >= 2 }?.let { FilamentWish(it[0], it[1], it.getOrNull(2)?.takeIf { p -> p.isNotEmpty() }) }
            ModelPart("${model.id}#$file", name, Vec2(dx.toFloat(), dy.toFloat()), plate.toInt(), wish)
        }
    }

    /** A 3MF's prime towers as its designer put them, by plate number ([of] first). */
    fun towers(model: SlicerModel): Map<Int, Vec2> {
        if (!is3mf(model.path)) return emptyMap()
        return File(File(model.path).parentFile, TOWERS).takeIf { it.isFile }?.readLines().orEmpty().mapNotNull { line ->
            val f = line.split('\t')
            if (f.size != 3) return@mapNotNull null
            val plate = f[0].toIntOrNull() ?: return@mapNotNull null
            val x = f[1].toFloatOrNull() ?: return@mapNotNull null
            val y = f[2].toFloatOrNull() ?: return@mapNotNull null
            plate to Vec2(x, y)
        }.toMap()
    }

    private fun unpack(file: File, dir: File, list: File, modelName: String) {
        var project: dev.skye.orcahandy.core.slicer.scene.ThreeMfProject? = null
        val objects = ZipFile(file).use { zip ->
            val modelBytes = zip.entries().asSequence().filter { it.name.endsWith(".model") }.sumOf { maxOf(it.size, 0) }
            // In the log for "too big" questions; not on the PC's tests, where Android's Log isn't there.
            runCatching { android.util.Log.i("OrcaSlicer", "$modelName: ${modelBytes shr 20} MB of 3D data unpacked, ${java.io.File(file.path).length() shr 20} MB packed") }
            if (modelBytes > maxModelBytes()) {
                error("$modelName is too big for this phone to open.")
            }
            project = runCatching { ThreeMfReader.project { name -> zip.read(name) } }.logFailure(TAG, "reading $modelName's project settings").getOrNull()
            ThreeMfReader.read { name -> zip.read(name) }
        }
        val plates = ThreeMfPlates.of(objects.ifEmpty { fromLayers(file) }.ifEmpty { error("$modelName has no 3D model in it" + if (slicedPlates(file).isEmpty()) "." else ", and none could be made from its layers.") }, project = project.takeIf { objects.isNotEmpty() })
        plates.meshes.forEachIndexed { i, mesh -> File(dir, "object-${i + 1}.stl").writeBytes(StlWriter.write(mesh)) }
        // All in one: that's only the colour its maker had at hand, and the plate's own filament is as good.
        if (plates.parts.mapNotNull { it.filament }.distinct().size > 1) {
            File(dir, FILAMENTS).writeText(plates.parts.joinToString("\n") { p -> p.filament?.let { "${it.type}\t${it.colour}\t${it.preset.orEmpty()}" }.orEmpty() })
        }
        File(dir, TOWERS).writeText(plates.towers.entries.joinToString("\n") { (plate, t) -> "$plate\t${t.x}\t${t.y}" })
        // For checking a project's layout against its designer's.
        runCatching {
            android.util.Log.i("OrcaSlicer", "$modelName: ${project?.plates} plate(s), bed ${project?.bedMin}..${project?.bedMax}, towers ${project?.towers}, " +
                "placed ${if (plates.towers.isNotEmpty()) "as designed" else "around the middle"}")
            plates.parts.forEach { p -> android.util.Log.i("OrcaSlicer", "  plate ${p.plate} ${p.name}: ${"%.1f".format(p.dx)}, ${"%.1f".format(p.dy)} from the middle") }
        }
        // Written last: with it there, the objects are.
        list.writeText(
            plates.parts.joinToString("\n") { p ->
                // Slicers name an object after the file it came from.
                val name = p.name?.replace(Regex("\\.(stl|obj|stp|step|3mf)$", RegexOption.IGNORE_CASE), "")?.replace(Regex("\\s+"), " ") ?: modelName
                listOf(p.mesh + 1, p.plate, p.dx, p.dy, name).joinToString("\t")
            },
        )
    }

    /** A sliced file that carries no model: one made from its G-code's outer walls ([GcodeSolid]), standing as it was printed. */
    private fun fromLayers(file: File): List<ThreeMfObject> {
        val names = runCatching { ZipFile(file).use { zip -> zip.read(PrintFileDetails.SLICE_INFO) }?.let(::namesOf) }.logFailure(TAG, "reading ${file.name}'s object names").getOrNull().orEmpty()
        return slicedPlates(file).flatMap { plate ->
            val solid = GcodeSolid()
            SliceFiles.readGcode(file, plate, solid)
            solid.build().mapIndexed { i, part ->
                val label = part.name.replace(Regex(" id:\\d+ copy \\d+$"), "")
                val name = if (label.startsWith("#")) names[label.drop(1)] else label.ifEmpty { null }
                ThreeMfObject("$plate/$i", name, part.mesh, Mat4.identity(), plate, part.filament)
            }
        }
    }

    /** The plate's things by the number Bambu Studio gives them: `<object identify_id="45" name="lid.stl" …/>`. */
    internal fun namesOf(sliceInfo: ByteArray): Map<String, String> =
        Regex("""<object\s+identify_id="(\d+)"\s+name="([^"]*)"""").findAll(sliceInfo.decodeToString()).associate { it.groupValues[1] to unescape(it.groupValues[2]) }

    private fun unescape(text: String) = text.replace("&quot;", "\"").replace("&apos;", "'").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")

    /** The design a file was made from, when it came from MakerWorld: its title and who drew it. */
    data class Design(val title: String, val designer: String?)

    fun design(file: File): Design? = runCatching { ZipFile(file).use { zip -> zip.read(ThreeMfReader.MAIN)?.let(::design) } }.logFailure(TAG, "reading ${file.name}'s design").getOrNull()

    /** From the main model file alone; the meshes in it (a small print has them there) aren't looked through. */
    internal fun design(main: ByteArray): Design? {
        val head = main.decodeToString(0, minOf(main.size, 20_000))
        fun said(name: String) = Regex("""<metadata name="$name">([^<]*)</metadata>""").find(head)?.groupValues?.get(1)?.let(::unescape)?.trim()?.takeIf { it.isNotEmpty() }
        said("DesignModelId") ?: return null
        return Design(said("Title") ?: return null, said("Designer"))
    }

    /** Whether [file] (a .3mf) has shapes in it that can be sliced: some sliced files carry only their G-code. */
    fun hasModel(file: File): Boolean = runCatching {
        ZipFile(file).use { zip -> zip.read(ThreeMfReader.MAIN)?.let(::hasModel) == true }
    }.logFailure(TAG, "looking for a model in ${file.name}").getOrDefault(false)

    /** The same from its main model file alone: something stands on the plate. */
    fun hasModel(main: ByteArray): Boolean = main.decodeToString().let { "<item" in it && ("<component" in it || "<triangle" in it) }

    /** The plates sliced in [file], lowest first ("Metadata/plate_2.gcode" is 2); none in a file that's only a model. */
    fun slicedPlates(file: File): List<Int> = runCatching {
        ZipFile(file).use { zip ->
            zip.entries().asSequence().mapNotNull { GCODE.matchEntire(it.name)?.groupValues?.get(1)?.toIntOrNull() }.sorted().toList()
        }
    }.logFailure(TAG, "listing the plates sliced in ${file.name}").getOrDefault(emptyList())

    private val GCODE = Regex("""Metadata/plate_(\d+)\.gcode""")

    fun ZipFile.read(name: String): ByteArray? = getEntry(name)?.let { entry -> getInputStream(entry).use { it.readBytes() } }
}
