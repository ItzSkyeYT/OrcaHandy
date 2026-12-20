package dev.skye.orcahandy.core.slicer.scene

import dev.skye.orcahandy.core.JsonValue
import dev.skye.orcahandy.core.StrictJsonParser

/**
 * One object of a 3MF: its solid parts as one mesh in its own coordinates, where it stands ([transform]), and the plate
 * it's on (from 1; 1 when the file doesn't say). Copies of an object share [id] and [mesh].
 */
class ThreeMfObject(
    val id: String, val name: String?, val mesh: Mesh, val transform: Mat4, val plate: Int,
    /** What it was to be printed in, when the file says. */
    val filament: FilamentWish? = null,
)

/**
 * What a Bambu Studio or Orca project says about its plates: the bed it was laid out on ([bedMin] to [bedMax], mm), how
 * many plates, and each plate's prime tower (its front left corner on that plate, by plate index from 0).
 */
data class ThreeMfProject(val bedMin: Vec2?, val bedMax: Vec2?, val plates: Int, val towers: List<Vec2?>) {
    val bedCentre: Vec2? get() = if (bedMin != null && bedMax != null) Vec2((bedMin.x + bedMax.x) / 2, (bedMin.y + bedMax.y) / 2) else null

    /** Where plate [index] (from 0) starts: Orca's PartPlateList::compute_origin, plates 1.2 beds apart on a grid. */
    fun plateOrigin(index: Int): Vec2? {
        val min = bedMin ?: return null
        val max = bedMax ?: return null
        val cols = columns(plates.coerceAtLeast(1))
        return Vec2((index % cols) * (max.x - min.x) * 1.2f, -(index / cols) * (max.y - min.y) * 1.2f)
    }

    companion object {
        /** Orca's compute_colum_count: the square root of the plate count, rounded up. */
        fun columns(count: Int): Int {
            val value = kotlin.math.sqrt(count.toFloat())
            val round = kotlin.math.round(value)
            return (if (value > round) round + 1 else round).toInt().coerceAtLeast(1)
        }
    }
}

/** A filament as a file names it: "PLA", "#C12E1F", and the preset it was set up with ("Bambu PLA Basic @BBL P2S"), when it says. */
data class FilamentWish(val type: String, val colour: String, val preset: String? = null)

/**
 * The objects of a 3MF, to slice them or to draw a picture of a file that has none. Bambu Studio's and OrcaSlicer's
 * files keep each mesh in a file of its own (3D/Objects/…, p:path) and say in Metadata/model_settings.config which
 * parts are modifiers (left out here) and which plate an object is on; other programs keep all in 3D/3dmodel.model.
 * Each object's filament is read too (Metadata/project_settings.config); painted colours and supports and the print
 * settings aren't.
 */
object ThreeMfReader {
    const val MAIN = "3D/3dmodel.model"
    const val SETTINGS = "Metadata/model_settings.config"
    const val PROJECT = "Metadata/project_settings.config"

    private class Use(val path: String?, val id: String, val transform: Mat4)
    private class Object(val name: String?, val mesh: Mesh?, val parts: List<Use>)
    private class Model(val objects: Map<String, Object>, val items: List<Use>, val scale: Float)

    /** What model_settings.config says: names by object, parts that aren't solid, plates by object and copy. */
    private class Settings(val names: Map<String, String>, val notSolid: Set<String>, val plates: Map<String, Int>, val extruders: Map<String, Int>)

    /** [file] gives a file inside the 3MF by its path (no leading slash), or null. */
    fun read(file: (String) -> ByteArray?): List<ThreeMfObject> {
        val models = HashMap<String, Model>()
        fun model(path: String) = models.getOrPut(path) { file(path)?.let(::parse) ?: Model(emptyMap(), emptyList(), 1f) }
        val settings = file(SETTINGS)?.let(::settings) ?: Settings(emptyMap(), emptySet(), emptyMap(), emptyMap())
        val filaments = file(PROJECT)?.let(::filaments).orEmpty()

        fun collect(path: String, id: String, at: Mat4, top: String, depth: Int, into: MutableList<Pair<Mesh, Mat4>>) {
            val found = model(path).objects[id] ?: return
            found.mesh?.takeIf { it.triangleCount > 0 }?.let { into += it to at }
            if (depth > 8) return
            for (part in found.parts) {
                if (depth == 0 && "$top/${part.id}" in settings.notSolid) continue
                collect(part.path?.removePrefix("/") ?: path, part.id, at * part.transform, top, depth + 1, into)
            }
        }

        val main = model(MAIN)
        val size = Mat4.scale(main.scale, main.scale, main.scale)
        val meshes = HashMap<String, Mesh?>()
        val copies = HashMap<String, Int>()
        return main.items.mapNotNull { item ->
            val path = item.path?.removePrefix("/") ?: MAIN
            val mesh = meshes.getOrPut("$path/${item.id}") {
                val pieces = ArrayList<Pair<Mesh, Mat4>>()
                collect(path, item.id, Mat4.identity(), item.id, 0, pieces)
                merge(pieces)
            }
            val copy = copies[item.id] ?: 0
            copies[item.id] = copy + 1
            mesh ?: return@mapNotNull null
            ThreeMfObject(
                item.id, settings.names[item.id] ?: model(path).objects[item.id]?.name,
                mesh, size * item.transform, settings.plates["${item.id}/$copy"] ?: 1,
                filaments.getOrNull((settings.extruders[item.id] ?: 1) - 1),
            )
        }
    }

    private fun merge(pieces: List<Pair<Mesh, Mat4>>): Mesh? {
        if (pieces.isEmpty()) return null
        if (pieces.size == 1 && pieces[0].second == Mat4.identity()) return pieces[0].first
        val out = FloatArray(pieces.sumOf { it.first.positions.size })
        var o = 0
        for ((mesh, at) in pieces) o = mesh.copyInto(out, o, at)
        return Mesh(out)
    }

    /** This mesh's corners moved by [at] into [out] from [from]; a mirrored one's triangles are turned to face out again. */
    internal fun Mesh.copyInto(out: FloatArray, from: Int, at: Mat4): Int {
        val m = at.m
        val p = positions
        val mirrored = at.determinant3() < 0f
        var o = from
        for (t in 0 until triangleCount) for (k in 0 until 3) {
            val i = t * 9 + (if (mirrored && k > 0) 3 - k else k) * 3
            val x = p[i]; val y = p[i + 1]; val z = p[i + 2]
            out[o++] = m[0] * x + m[4] * y + m[8] * z + m[12]
            out[o++] = m[1] * x + m[5] * y + m[9] * z + m[13]
            out[o++] = m[2] * x + m[6] * y + m[10] * z + m[14]
        }
        return o
    }

    private fun parse(bytes: ByteArray): Model {
        val objects = HashMap<String, Object>()
        val items = ArrayList<Use>()
        var scale = 1f
        var id = ""
        var name: String? = null
        var vertices = Floats()
        var triangles = Floats()
        var parts = ArrayList<Use>()
        val tag = Tag(bytes)
        while (tag.next()) {
            when {
                tag.isNamed("vertex") -> { vertices.add(tag.float("x")); vertices.add(tag.float("y")); vertices.add(tag.float("z")) }
                tag.isNamed("triangle") -> {
                    val a = tag.int("v1"); val b = tag.int("v2"); val c = tag.int("v3")
                    val count = vertices.size / 3
                    if (a in 0 until count && b in 0 until count && c in 0 until count) {
                        triangles.copy(vertices, a * 3); triangles.copy(vertices, b * 3); triangles.copy(vertices, c * 3)
                    }
                }
                tag.isNamed("object") -> {
                    id = tag.text("id").orEmpty(); name = tag.text("name")?.takeIf { it.isNotBlank() }
                    vertices = Floats(); triangles = Floats(); parts = ArrayList()
                }
                tag.isNamed("/object") -> {
                    objects[id] = Object(name, if (triangles.size > 0) Mesh(triangles.toArray()) else null, parts)
                    vertices = Floats(); triangles = Floats()
                }
                tag.isNamed("component") -> parts.add(use(tag))
                tag.isNamed("item") -> if (tag.text("printable") != "0") items.add(use(tag))
                tag.isNamed("model") -> scale = when (tag.text("unit")) {
                    "micron" -> 0.001f
                    "centimeter" -> 10f
                    "inch" -> 25.4f
                    "foot" -> 304.8f
                    "meter" -> 1000f
                    else -> 1f
                }
            }
        }
        return Model(objects, items, scale)
    }

    /** The project's plates as Bambu Studio and Orca keep them (model_settings.config, project_settings.config). */
    fun project(file: (String) -> ByteArray?): ThreeMfProject {
        val plates = file("Metadata/model_settings.config")?.decodeToString()?.let { Regex("<plate>").findAll(it).count() } ?: 0
        val json = file("Metadata/project_settings.config")?.takeIf { it.size <= 2_000_000 }
        val fields = json?.let { (runCatching { StrictJsonParser.parse(it.decodeToString(), maxDepth = 16) }.getOrNull() as? JsonValue.Obj)?.fields }.orEmpty()
        fun numbers(name: String): List<Float?> = (fields[name] as? JsonValue.Arr)?.items.orEmpty().map { v ->
            when (v) {
                is JsonValue.Str -> v.value.trim().toFloatOrNull()
                is JsonValue.Num -> v.literal.toFloatOrNull()
                else -> null
            }
        }
        val area = (fields["printable_area"] as? JsonValue.Arr)?.items.orEmpty().mapNotNull { v ->
            val p = (v as? JsonValue.Str)?.value?.split('x')?.takeIf { it.size == 2 } ?: return@mapNotNull null
            val x = p[0].trim().toFloatOrNull() ?: return@mapNotNull null
            val y = p[1].trim().toFloatOrNull() ?: return@mapNotNull null
            Vec2(x, y)
        }
        val ok = area.size >= 3 && area.maxOf { it.x } - area.minOf { it.x } > 10f && area.maxOf { it.y } - area.minOf { it.y } > 10f
        val xs = numbers("wipe_tower_x")
        val ys = numbers("wipe_tower_y")
        val towers = (0 until maxOf(xs.size, ys.size)).map { i -> xs.getOrNull(i)?.let { x -> ys.getOrNull(i)?.let { y -> Vec2(x, y) } } }
        return ThreeMfProject(
            if (ok) Vec2(area.minOf { it.x }, area.minOf { it.y }) else null,
            if (ok) Vec2(area.maxOf { it.x }, area.maxOf { it.y }) else null,
            plates, towers,
        )
    }

    /** The project's filaments, in order. */
    internal fun filaments(json: ByteArray): List<FilamentWish> {
        if (json.size > 2_000_000) return emptyList()
        val fields = (runCatching { StrictJsonParser.parse(json.decodeToString(), maxDepth = 16) }.getOrNull() as? JsonValue.Obj)?.fields ?: return emptyList()
        fun list(name: String) = (fields[name] as? JsonValue.Arr)?.items.orEmpty().map { (it as? JsonValue.Str)?.value.orEmpty() }
        val types = list("filament_type")
        val presets = list("filament_settings_id")
        return list("filament_colour").mapIndexed { i, colour ->
            FilamentWish(types.getOrElse(i) { "" }, colour.take(7).uppercase(), presets.getOrNull(i)?.trim()?.takeIf { it.isNotEmpty() })
        }
    }

    private fun settings(bytes: ByteArray): Settings {
        val names = HashMap<String, String>()
        val notSolid = HashSet<String>()
        val plates = HashMap<String, Int>()
        val extruders = HashMap<String, Int>()
        var obj = ""
        var inPart = false
        var plate = 0
        var instance: String? = null
        val tag = Tag(bytes)
        while (tag.next()) {
            when {
                tag.isNamed("object") -> { obj = tag.text("id").orEmpty(); inPart = false }
                tag.isNamed("/object") -> obj = ""
                tag.isNamed("part") -> {
                    inPart = true
                    val kind = tag.text("subtype")
                    if (kind != null && kind != "normal_part") notSolid += "$obj/${tag.text("id")}"
                }
                tag.isNamed("/part") -> inPart = false
                tag.isNamed("plate") -> plate++
                tag.isNamed("model_instance") -> instance = null
                tag.isNamed("metadata") -> {
                    val key = tag.text("key")
                    val value = tag.text("value").orEmpty()
                    when {
                        key == "name" && obj.isNotEmpty() && !inPart && value.isNotBlank() -> names[obj] = value
                        // 0 is "as the object", on a part.
                        key == "extruder" && obj.isNotEmpty() && !inPart -> value.toIntOrNull()?.takeIf { it > 0 }?.let { extruders[obj] = it }
                        key == "plater_id" -> value.toIntOrNull()?.let { plate = it }
                        key == "object_id" -> instance = value
                        key == "instance_id" && instance != null -> plates["$instance/$value"] = plate
                    }
                }
            }
        }
        return Settings(names, notSolid, plates, extruders)
    }

    private fun use(tag: Tag) = Use(tag.text("p:path"), tag.text("objectid").orEmpty(), transform(tag.text("transform")))

    /** A 3MF's twelve numbers, for points written as rows, in our columns. */
    private fun transform(text: String?): Mat4 {
        val n = text?.trim()?.split(' ')?.filter { it.isNotEmpty() }?.map { it.toFloatOrNull() ?: return Mat4.identity() }
            ?.takeIf { it.size == 12 } ?: return Mat4.identity()
        return Mat4(floatArrayOf(n[0], n[1], n[2], 0f, n[3], n[4], n[5], 0f, n[6], n[7], n[8], 0f, n[9], n[10], n[11], 1f))
    }

    private class Floats {
        private var data = FloatArray(1024)
        var size = 0
            private set
        fun add(v: Float) { if (size == data.size) data = data.copyOf(size * 2); data[size++] = v }
        fun copy(from: Floats, at: Int) { add(from.data[at]); add(from.data[at + 1]); add(from.data[at + 2]) }
        fun toArray() = data.copyOf(size)
    }

    /** One XML tag after another straight from the bytes: a big model has millions, so no tree is built. */
    private class Tag(private val b: ByteArray) {
        private var from = 0
        private var to = 0

        fun next(): Boolean {
            var i = to
            while (i < b.size && b[i].toInt() != '<'.code) i++
            if (i >= b.size) return false
            from = i + 1
            var quote = 0
            i = from
            while (i < b.size) {
                val c = b[i].toInt()
                if (quote != 0) { if (c == quote) quote = 0 } else if (c == '"'.code || c == '\''.code) quote = c else if (c == '>'.code) break
                i++
            }
            to = i
            return true
        }

        fun isNamed(name: String): Boolean {
            if (from + name.length > to) return false
            for (k in name.indices) if (b[from + k].toInt() != name[k].code) return false
            if (from + name.length == to) return true
            val after = b[from + name.length].toInt()
            return after <= ' '.code || after == '/'.code
        }

        /** Where attribute [name]'s value starts; -1 when it isn't there. [end] is where it stops. */
        private var end = 0
        private fun find(name: String): Int {
            var i = from
            while (i + name.length + 2 < to) {
                if (b[i] <= SPACE && b[i + 1].toInt() == name[0].code) {
                    var k = 1
                    while (k < name.length && b[i + 1 + k].toInt() == name[k].code) k++
                    val eq = i + 1 + name.length
                    if (k == name.length && b[eq].toInt() == '='.code) {
                        val quote = b[eq + 1]
                        end = eq + 2
                        while (end < to && b[end] != quote) end++
                        return eq + 2
                    }
                }
                i++
            }
            return -1
        }

        fun text(name: String): String? {
            val at = find(name)
            if (at < 0) return null
            val raw = b.decodeToString(at, end)
            return if ('&' !in raw) raw else raw.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'")
                .replace("&#34;", "\"").replace("&#39;", "'").replace("&amp;", "&")
        }

        fun float(name: String): Float = text(name)?.toFloatOrNull() ?: 0f

        fun int(name: String): Int {
            val at = find(name)
            if (at < 0 || at == end) return -1
            var n = 0
            for (i in at until end) { val d = b[i] - '0'.code; if (d !in 0..9) return -1; n = n * 10 + d }
            return n
        }

        private companion object {
            const val SPACE: Byte = 32
        }
    }
}

/**
 * A 3MF's objects made ready for the Slicer, whose plate puts each model's middle somewhere and turns it from there:
 * the file's own turning and sizing is worked into the meshes, copies share one, and what is left is where each
 * stands next to the others on its plate.
 */
class ThreeMfPlates(val meshes: List<Mesh>, val parts: List<Part>, val towers: Map<Int, Vec2> = emptyMap()) {
    /**
     * [mesh] is an index into [meshes]; [dx], [dy] from the middle of the bed it was laid out on (a Bambu or Orca project:
     * exactly where its designer put it), else from the middle of everything on [plate] (from 1, none skipped).
     * [towers]: a plate's prime tower corner, from the bed's middle likewise.
     */
    class Part(val mesh: Int, val name: String?, val dx: Float, val dy: Float, val plate: Int, val filament: FilamentWish? = null)

    companion object {
        /** How far over its bed's edge a designer's object may stand and still count as on it, mm. */
        private const val SLACK = 2f

        fun of(objects: List<ThreeMfObject>, project: ThreeMfProject? = null): ThreeMfPlates {
            val meshes = ArrayList<Mesh>()
            val known = HashMap<String, Int>()
            class Placed(val o: ThreeMfObject, val mesh: Int, val box: Box3)
            val placed = objects.map { o ->
                val m = o.transform.m
                // Copies turned and sized alike are the same shape.
                val key = o.id + (0..10).joinToString(",", prefix = ":") { ((m[it] * 1000).toInt()).toString() }
                val index = known.getOrPut(key) {
                    val turned = Mat4(m.copyOf().also { it[12] = 0f; it[13] = 0f; it[14] = 0f })
                    val out = FloatArray(o.mesh.positions.size)
                    with(ThreeMfReader) { o.mesh.copyInto(out, 0, turned) }
                    meshes += Mesh(out)
                    meshes.size - 1
                }
                val b = meshes[index].bounds
                val move = Vec3(m[12], m[13], m[14])
                Placed(o, index, Box3(b.min + move, b.max + move))
            }
            val plates = placed.map { it.o.plate }.distinct().sorted()
            // Where its designer put each thing, on its own plate (Orca's grid of plates): when every one of them is
            // then on its bed. Else (another program's file, or plates that don't add up) each plate's things are
            // kept together around the bed's middle, as before.
            val centre = project?.bedCentre
            val exact = project != null && centre != null && project.plates >= (plates.maxOrNull() ?: 0) && placed.all { p ->
                val origin = project.plateOrigin(p.o.plate - 1) ?: return@all false
                val min = project.bedMin!!
                val max = project.bedMax!!
                p.box.min.x - origin.x >= min.x - SLACK && p.box.max.x - origin.x <= max.x + SLACK &&
                    p.box.min.y - origin.y >= min.y - SLACK && p.box.max.y - origin.y <= max.y + SLACK
            }
            val parts = plates.flatMapIndexed { n, plate ->
                val here = placed.filter { it.o.plate == plate }
                if (exact) {
                    val origin = project!!.plateOrigin(plate - 1)!!
                    here.map { Part(it.mesh, it.o.name, it.box.center.x - origin.x - centre!!.x, it.box.center.y - origin.y - centre.y, n + 1, it.o.filament) }
                } else {
                    val cx = (here.minOf { it.box.min.x } + here.maxOf { it.box.max.x }) / 2
                    val cy = (here.minOf { it.box.min.y } + here.maxOf { it.box.max.y }) / 2
                    here.map { Part(it.mesh, it.o.name, it.box.center.x - cx, it.box.center.y - cy, n + 1, it.o.filament) }
                }
            }
            // Its prime tower where the designer put it (it was at a corner of our own, over their parts).
            val towers = if (!exact) emptyMap() else plates.withIndex().mapNotNull { (n, plate) ->
                project!!.towers.getOrNull(plate - 1)?.let { t -> (n + 1) to Vec2(t.x - centre!!.x, t.y - centre.y) }
            }.toMap()
            return ThreeMfPlates(meshes, parts, towers)
        }
    }
}

object StlWriter {
    /** Binary STL; the normals are left zero, as readers work them out from the corners. */
    fun write(mesh: Mesh): ByteArray {
        val p = mesh.positions
        val out = ByteArray(84 + mesh.triangleCount * 50)
        fun int(v: Int, at: Int) { for (k in 0 until 4) out[at + k] = (v ushr (8 * k)).toByte() }
        int(mesh.triangleCount, 80)
        for (t in 0 until mesh.triangleCount) for (k in 0 until 9) int(p[t * 9 + k].toRawBits(), 84 + t * 50 + 12 + k * 4)
        return out
    }
}
