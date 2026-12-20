package dev.skye.orcahandy.app.slicer

import kotlinx.coroutines.flow.update
import dev.skye.orcahandy.core.slicer.scene.joined
import android.util.Log
import dev.skye.orcahandy.core.log.OrcaLog
import dev.skye.orcahandy.core.log.logFailure
import dev.skye.orcahandy.core.slicer.scene.FilamentWish
import dev.skye.orcahandy.core.slicer.scene.ArrangeItem
import dev.skye.orcahandy.core.slicer.scene.Arrange
import dev.skye.orcahandy.core.slicer.scene.BedShape
import dev.skye.orcahandy.core.slicer.scene.History
import dev.skye.orcahandy.core.slicer.scene.Mesh
import dev.skye.orcahandy.core.slicer.scene.ObjReader
import dev.skye.orcahandy.core.slicer.scene.Plate
import dev.skye.orcahandy.core.slicer.scene.PlateObject
import dev.skye.orcahandy.core.slicer.scene.PlateProject
import dev.skye.orcahandy.core.slicer.scene.Quat
import dev.skye.orcahandy.core.slicer.scene.StlReader
import dev.skye.orcahandy.core.slicer.scene.Vec2
import dev.skye.orcahandy.core.slicer.scene.Vec3
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Where an opened model goes when the plate already has objects (asked each time). */
enum class AddMode { THIS_PLATE, NEW_PLATE, REPLACE }

/**
 * The plates being prepared: their objects and transforms, the selection, undo and redo, and the
 * meshes read from the model files. Saved to project.json after each change, so the plate is still
 * there after the app restarts.
 */
class PlateEditor(private val scope: CoroutineScope, private val file: File, private val modelPath: (String) -> String?) {
    data class State(
        val project: PlateProject = PlateProject(),
        val selection: Set<Long> = emptySet(),
        val canUndo: Boolean = false,
        val canRedo: Boolean = false,
        /** Model id → its mesh, once read. */
        val meshes: Map<String, Mesh> = emptyMap(),
        val loading: Boolean = false,
        val problem: String? = null,
    ) {
        val plate: Plate get() = project.currentPlate()
        val selected: List<PlateObject> get() = plate.objects.filter { it.id in selection }
        fun meshOf(o: PlateObject): Mesh? = meshes[o.source]
    }

    private var history = History(PlateProject())
    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    /** Called after every change to the plates (a slice of them is out of date). */
    var onEdited: () -> Unit = {}

    /** Called when another plate is on screen, which isn't an edit: the Slicer shows that plate's slice. */
    var onShown: () -> Unit = {}

    private var saveJob: Job? = null

    /** Reads the saved project and its meshes; gives what its spool numbers meant. */
    fun load(): List<FilamentChoice> {
        val json = runCatching { if (file.isFile) JSONObject(file.readText()) else null }.onFailure { Log.w(TAG, "project.json", it) }.getOrNull()
        val project = json?.let { runCatching { parse(it) }.onFailure { e -> Log.w(TAG, "project.json", e) }.getOrNull() } ?: PlateProject()
        val meshes = HashMap<String, Mesh>()
        val kept = project.plates.map { plate ->
            plate.copy(objects = plate.objects.filter { o ->
                val mesh = meshes[o.source] ?: readMesh(o.source)?.also { meshes[o.source] = it }
                mesh != null
            })
        }
        val clean = project.copy(plates = kept.ifEmpty { listOf(Plate()) }, current = project.current.coerceIn(0, maxOf(kept.size - 1, 0)))
        history = History(clean)
        _state.value = State(project = clean, meshes = meshes)
        return json?.optJSONArray("spools")?.let { all -> (0 until all.length()).map { FilamentChoice.of(all.getJSONObject(it)) } }.orEmpty()
    }

    private fun readMesh(source: String): Mesh? {
        val path = modelPath(source) ?: return null
        val f = File(path)
        if (!f.isFile) return null
        return runCatching {
            when (f.extension.lowercase()) {
                "stl" -> StlReader.read(f.readBytes())
                "obj" -> ObjReader.read(f.readText())
                else -> null
            }?.also { it.prepare() } // hull, picking hierarchy: worked out here, off the main thread
        }.onFailure { Log.w(TAG, "mesh ${f.name}", it) }.logFailure(TAG, "reading the mesh ${f.name} (${f.length()} bytes)").getOrNull()
    }

    // --- Changes ------------------------------------------------------------------------------

    /** One undoable change. Edits come from the main thread and from loading models, hence the lock. */
    @Synchronized
    fun edit(change: (PlateProject) -> PlateProject) {
        val next = change(history.current)
        if (next == history.current) return
        history.push(next)
        publish()
    }

    /** A drag in progress: the first call makes the undo step, later ones update it. */
    @Synchronized
    fun drag(started: Boolean, change: (PlateProject) -> PlateProject) {
        val next = change(history.current)
        if (started) history.push(next) else history.replace(next)
        publish(save = false)
    }

    @Synchronized
    fun endDrag() = publish()

    /** The spools' numbers changed, not what anything prints in: in the undo steps too, and none of its own. */
    @Synchronized
    fun renumber(spools: Map<Int, Int>) {
        history.changeAll { project ->
            project.copy(plates = project.plates.map { p -> p.copy(objects = p.objects.map { o -> o.copy(extruder = spools[o.extruder] ?: o.extruder) }) })
        }
        publish()
    }

    /** The spool numbers anything uses, here or in an undo step. */
    @Synchronized
    fun spoolsInUse(): Set<Int> = history.all.flatMap { project -> project.plates.flatMap { p -> p.objects.map { it.extruder } } }.toSet()

    /** [source]'s file is deleted: the undo steps that had it go too, as they couldn't be sliced any more. */
    @Synchronized
    fun forget(source: String) {
        history.drop { project -> project.plates.any { p -> p.objects.any { it.source.substringBefore('#') == source } } }
        _state.update { it.copy(canUndo = history.canUndo, canRedo = history.canRedo) }
    }

    /** What the numbers mean, saved with the plates ([Slicer] says). */
    var spools: () -> List<FilamentChoice> = { emptyList() }

    fun spoolsChanged() = scheduleSave()

    @Synchronized
    fun undo() { if (history.canUndo) { history.undo(); publish() } }

    @Synchronized
    fun redo() { if (history.canRedo) { history.redo(); publish() } }

    private fun publish(save: Boolean = true) {
        val project = history.current
        val ids = project.currentPlate().objects.map { it.id }.toSet()
        _state.update { s -> s.copy(project = project, selection = s.selection.filter { it in ids }.toSet(), canUndo = history.canUndo, canRedo = history.canRedo) }
        onEdited()
        if (save) scheduleSave()
    }

    // --- Selection ----------------------------------------------------------------------------

    fun select(ids: Set<Long>) { _state.update { it.copy(selection = ids) } }

    fun toggle(id: Long) {
        val s = _state.value.selection
        select(if (id in s) s - id else s + id)
    }

    fun selectAll() = select(_state.value.plate.objects.map { it.id }.toSet())

    fun deleteSelected() {
        val gone = _state.value.selection
        if (gone.isEmpty()) return
        edit { p -> p.withPlate(p.current, p.currentPlate().copy(objects = p.currentPlate().objects.filterNot { it.id in gone })) }
        select(emptySet())
    }

    // --- Plates -------------------------------------------------------------------------------

    @Synchronized
    fun showPlate(index: Int) {
        val p = history.current
        if (index !in p.plates.indices || index == p.current) return
        // Changing plate isn't an undo step (Orca doesn't undo plate switches either).
        history.replace(p.copy(current = index))
        _state.update { it.copy(project = history.current, selection = emptySet()) }
        scheduleSave()
        onShown()
    }

    fun addPlate() = edit { p -> p.copy(plates = p.plates + Plate(), current = p.plates.size) }

    fun deletePlate(index: Int) = edit { p ->
        if (p.plates.size <= 1) p.copy(plates = listOf(Plate()), current = 0)
        else p.copy(plates = p.plates.filterIndexed { i, _ -> i != index }, current = p.current.coerceAtMost(p.plates.size - 2))
    }

    fun problemShown() { _state.update { it.copy(problem = null) } }

    // --- Adding models ------------------------------------------------------------------------

    /**
     * Reads [model]'s meshes and puts them on the plate: in the middle of an empty plate, else in free
     * spots found by arranging around the objects already there (they don't move). A 3MF's objects keep
     * their places next to each other, and its other plates become plates after these.
     */
    fun add(
        model: SlicerModel, mode: AddMode, extruder: Int, bed: BedShape,
        /** The spool to print a file's own filament in, when there's one like it. */
        spoolLike: (FilamentWish) -> Int? = { null },
        /** A clear spot for a plate's prime tower when the file's own spot is on its parts (Orca's tower is bigger than Bambu's). */
        clearTower: (Plate) -> Vec2? = { null },
        onDone: (String?) -> Unit = {},
    ) {
        _state.update { it.copy(loading = true, problem = null) }
        scope.launch {
            val began = System.currentTimeMillis()
            fun fail(why: String) {
                // Said on screen only for a moment: kept in the log too.
                Log.i(TAG, "not added: $why")
                OrcaLog.w(TAG, "model not added: $why")
                _state.update { it.copy(loading = false, problem = why) }
                onDone(why)
            }
            val unreadable = "${model.name} couldn't be read as a 3D model."
            val parts = try {
                ModelParts.of(model)
            } catch (e: IllegalStateException) {
                return@launch fail(e.message ?: unreadable)
            } catch (e: Exception) {
                Log.w(TAG, "opening a 3mf", e)
                OrcaLog.failed(TAG, "opening ${model.name} (${model.sizeBytes} bytes)", e, OrcaLog.Level.ERROR)
                return@launch fail(unreadable)
            } catch (e: OutOfMemoryError) {
                OrcaLog.e(TAG, "out of memory opening ${model.name} (${model.sizeBytes} bytes)")
                return@launch fail("${model.name} is too big for this phone to open.")
            }
            val towers = runCatching { ModelParts.towers(model) }.logFailure(TAG, "reading ${model.name}'s prime towers").getOrDefault(emptyMap())
            val read = parts.map { it.source }.distinct().associateWith { source -> _state.value.meshes[source] ?: readMesh(source) ?: return@launch fail(unreadable) }
            val meshes = _state.value.meshes + read
            _state.update { it.copy(meshes = it.meshes + read, loading = false) }
            val newIds = LinkedHashSet<Long>()
            edit { p0 ->
                var p = when (mode) {
                    AddMode.THIS_PLATE -> p0
                    AddMode.NEW_PLATE -> if (p0.currentPlate().objects.isEmpty()) p0 else p0.copy(plates = p0.plates + Plate(), current = p0.plates.size)
                    AddMode.REPLACE -> p0.withPlate(p0.current, p0.currentPlate().copy(objects = emptyList()))
                }
                val centre = Vec2(bed.outline.map { it.x }.average().toFloat(), bed.outline.map { it.y }.average().toFloat())
                val first = p.current
                newIds.clear()
                parts.groupBy { it.plate }.toSortedMap().values.forEachIndexed { n, group ->
                    if (n > 0) p = p.copy(plates = p.plates + Plate(), current = p.plates.size)
                    val asInFile = p.currentPlate().objects.isEmpty()
                    for (part in group) {
                        val id = p.nextId()
                        val at = part.offset?.takeIf { asInFile }?.let { Vec2(centre.x + it.x, centre.y + it.y) } ?: centre
                        val obj = PlateObject(id = id, name = part.name, source = part.source, position = at, extruder = part.filament?.let(spoolLike) ?: extruder)
                        val placed = if (asInFile) obj else place(obj, meshes.getValue(part.source), p.currentPlate(), meshes, bed)
                        p = p.withPlate(p.current, p.currentPlate().copy(objects = p.currentPlate().objects + placed))
                        if (n == 0) newIds += id
                    }
                    // The prime tower where its designer put it, when the plate is as in the file.
                    if (asInFile) towers[group.first().plate]?.let { t ->
                        val there = p.currentPlate().copy(wipeTower = Vec2(centre.x + t.x, centre.y + t.y))
                        p = p.withPlate(p.current, clearTower(there)?.let { there.copy(wipeTower = it) } ?: there)
                    }
                }
                p.copy(current = first)
            }
            OrcaLog.i(TAG, "model ${model.name} (${model.sizeBytes} bytes) put on the plate: ${parts.size} part(s), ${read.values.sumOf { it.triangleCount }} triangles, in ${System.currentTimeMillis() - began} ms, mode ${mode.name}")
            select(newIds)
            onDone(null)
        }
    }

    /**
     * The objects [ids] become one, where they are ([into] gets its mesh, in the plate's own places, and gives the new
     * model's key). It prints as the first of them that's a model, not a shape put to it, on that one's spool. Undo takes
     * them apart again. False when there's nothing to join.
     */
    fun join(ids: Set<Long>, isShape: (PlateObject) -> Boolean, into: (String, Mesh) -> String): Boolean {
        val s = _state.value
        val things = s.plate.objects.filter { it.id in ids }
        if (things.size < 2) return false
        _state.update { it.copy(loading = true, problem = null) }
        val mesh: Mesh
        val source: String
        val main = things.firstOrNull { !isShape(it) } ?: things.first()
        try {
            mesh = joined(things.map { o -> (s.meshOf(o) ?: error("${o.name} isn't loaded")).let { it to o.transform(it) } }).also { it.prepare() }
            source = into(main.name, mesh)
        } catch (e: Throwable) { // too much for the memory, or no room for the file
            Log.w(TAG, "joining", e)
            OrcaLog.failed(TAG, "joining ${things.size} objects", e, OrcaLog.Level.ERROR)
            _state.update { it.copy(loading = false, problem = "They couldn't be joined: ${if (e is OutOfMemoryError) "too much for this phone's memory" else "no room for the new model"}.") }
            return false
        }
        _state.update { it.copy(meshes = it.meshes + (source to mesh), loading = false) }
        val box = mesh.bounds
        var made: Long? = null
        edit { p ->
            // While it was worked out something was moved, deleted or undone: what's there now is not what was joined.
            val at = p.plates.indexOfFirst { plate -> things.all { t -> plate.objects.any { it == t } } }
            if (at < 0) return@edit p
            val one = PlateObject(
                id = p.nextId(), name = main.name, source = source, position = Vec2(box.center.x, box.center.y),
                extruder = main.extruder, overrides = main.overrides, raised = box.min.z.takeIf { it > 0.01f } ?: 0f,
            )
            made = one.id
            p.withPlate(at, p.plates[at].copy(objects = p.plates[at].objects.filterNot { it.id in ids } + one))
        }
        val id = made ?: return false
        if (_state.value.plate.objects.any { it.id == id }) select(setOf(id))
        return true
    }

    /** A slice's own plate, back as it was: shown when it's still there, else in the place of an empty one or after the others. False when a model of it is gone. */
    fun open(plate: Plate): Boolean {
        val read = plate.objects.map { it.source }.distinct().associateWith { source -> _state.value.meshes[source] ?: readMesh(source) ?: return false }
        if (read.isEmpty()) return false
        _state.update { it.copy(meshes = it.meshes + read, loading = false, problem = null) }
        // Already there, untouched since: that one, not a second.
        fun things(p: Plate) = p.objects.map { it.copy(id = 0) }
        history.current.plates.indexOfFirst { things(it) == things(plate) }.takeIf { it >= 0 }?.let { same ->
            showPlate(same)
            return true
        }
        edit { p0 ->
            val at = if (p0.currentPlate().objects.isEmpty()) p0.current else p0.plates.size
            var p = p0.withPlate(at, plate.copy(objects = emptyList())).copy(current = at)
            for (o in plate.objects) p = p.withPlate(at, p.currentPlate().copy(objects = p.currentPlate().objects + o.copy(id = p.nextId())))
            p
        }
        return true
    }

    /** Where a new object goes with Arrange's own rules (Orca's spacing, the purge tower): set by [Slicer]; null if it can't say. */
    var placer: ((PlateObject, Mesh, Plate, Map<String, Mesh>, BedShape) -> PlateObject?)? = null

    /** A free spot for [obj] next to the plate's objects, which stay where they are. */
    private fun place(obj: PlateObject, mesh: Mesh, plate: Plate, meshes: Map<String, Mesh>, bed: BedShape): PlateObject {
        if (plate.objects.isEmpty()) return obj
        runCatching { placer?.invoke(obj, mesh, plate, meshes, bed) }.onFailure { Log.w(TAG, "placing", it) }.getOrNull()?.let { return it }
        val items = plate.objects.mapNotNull { o ->
            val m = meshes[o.source] ?: return@mapNotNull null
            ArrangeItem(o.id, centred(m.footprint(o.transform(m)), o.position), fixed = true, position = o.position)
        } + ArrangeItem(obj.id, centred(mesh.footprint(obj.transform(mesh)), obj.position))
        val result = runCatching { Arrange.arrange(items, bed) }.getOrNull()?.firstOrNull { it.id == obj.id } ?: return obj
        return if (result.plate == 0) obj.copy(position = result.position) else obj
    }

    // --- Saving -------------------------------------------------------------------------------

    private fun scheduleSave() {
        saveJob?.cancel()
        saveJob = scope.launch {
            delay(400)
            runCatching {
                file.parentFile?.mkdirs()
                val tmp = File(file.path + ".tmp")
                tmp.writeText(toJson(history.current).put("spools", JSONArray(spools().map { it.toJson() })).toString())
                tmp.renameTo(file)
            }.onFailure { Log.w(TAG, "saving project.json", it) }
        }
    }

    companion object {
        private const val TAG = "OrcaSlicer"

        /** A footprint relative to the object's position (Arrange's convention). */
        fun centred(footprint: List<Vec2>, at: Vec2): List<Vec2> = footprint.map { Vec2(it.x - at.x, it.y - at.y) }

        fun toJson(p: PlateProject): JSONObject = JSONObject().put("current", p.current).put(
            "plates",
            JSONArray().apply {
                p.plates.forEach { plate ->
                    put(
                        JSONObject()
                            .put("objects", JSONArray().apply { plate.objects.forEach { put(objectJson(it)) } })
                            .apply { plate.wipeTower?.let { put("tower", JSONArray().put(it.x.toDouble()).put(it.y.toDouble())) } },
                    )
                }
            },
        )

        private fun objectJson(o: PlateObject) = JSONObject()
            .put("id", o.id).put("name", o.name).put("source", o.source)
            .put("pos", JSONArray().put(o.position.x.toDouble()).put(o.position.y.toDouble()))
            .put("rot", JSONArray().put(o.rotation.x.toDouble()).put(o.rotation.y.toDouble()).put(o.rotation.z.toDouble()).put(o.rotation.w.toDouble()))
            .put("scale", JSONArray().put(o.scale.x.toDouble()).put(o.scale.y.toDouble()).put(o.scale.z.toDouble()))
            .put("extruder", o.extruder).put("printable", o.printable).apply { if (o.raised != 0f) put("raised", o.raised.toDouble()) }
            .put("overrides", JSONObject(o.overrides as Map<*, *>))

        fun parse(json: JSONObject): PlateProject {
            val plates = json.optJSONArray("plates") ?: JSONArray()
            val list = (0 until plates.length()).map { i ->
                val pj = plates.getJSONObject(i)
                val objs = pj.optJSONArray("objects") ?: JSONArray()
                Plate(
                    objects = (0 until objs.length()).map { k -> parseObject(objs.getJSONObject(k)) },
                    wipeTower = pj.optJSONArray("tower")?.let { Vec2(it.getDouble(0).toFloat(), it.getDouble(1).toFloat()) },
                )
            }
            return PlateProject(plates = list.ifEmpty { listOf(Plate()) }, current = json.optInt("current").coerceIn(0, maxOf(list.size - 1, 0)))
        }

        private fun parseObject(o: JSONObject): PlateObject {
            fun f(a: JSONArray?, i: Int, d: Float) = a?.optDouble(i, d.toDouble())?.toFloat() ?: d
            val pos = o.optJSONArray("pos")
            val rot = o.optJSONArray("rot")
            val scale = o.optJSONArray("scale")
            val ov = o.optJSONObject("overrides")
            return PlateObject(
                id = o.getLong("id"), name = o.optString("name"), source = o.getString("source"),
                position = Vec2(f(pos, 0, 128f), f(pos, 1, 128f)),
                rotation = Quat(f(rot, 0, 0f), f(rot, 1, 0f), f(rot, 2, 0f), f(rot, 3, 1f)),
                scale = Vec3(f(scale, 0, 1f), f(scale, 1, 1f), f(scale, 2, 1f)),
                extruder = o.optInt("extruder", 1), printable = o.optBoolean("printable", true), raised = o.optDouble("raised", 0.0).toFloat(),
                overrides = ov?.keys()?.asSequence()?.associateWith { ov.getString(it) }.orEmpty(),
            )
        }
    }
}
