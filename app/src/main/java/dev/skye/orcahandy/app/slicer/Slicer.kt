package dev.skye.orcahandy.app.slicer

import dev.skye.orcahandy.core.slicer.scene.StlReader
import dev.skye.orcahandy.core.slicer.scene.Mesh
import dev.skye.orcahandy.core.slicer.scene.StlWriter
import dev.skye.orcahandy.core.slicer.scene.Shape
import dev.skye.orcahandy.core.slicer.scene.FilamentWish
import dev.skye.orcahandy.core.slicer.scene.Plate
import dev.skye.orcahandy.core.slicer.scene.PlateObject
import dev.skye.orcahandy.core.slicer.scene.PicturePart
import dev.skye.orcahandy.app.slicer.gl.PreviewPrep
import dev.skye.orcahandy.app.files.SlicePicture
import dev.skye.orcahandy.app.files.FilePictures
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.util.Log
import dev.skye.orcahandy.core.log.LogWords
import dev.skye.orcahandy.core.log.OrcaLog
import dev.skye.orcahandy.core.log.logFailure
import dev.skye.orcahandy.core.slicer.DesignerPlan
import dev.skye.orcahandy.core.slicer.DesignerSettings
import dev.skye.orcahandy.core.slicer.ProjectSettings
import dev.skye.orcahandy.core.slicer.SliceEvent
import dev.skye.orcahandy.core.slicer.SliceFilament
import dev.skye.orcahandy.core.slicer.SliceObject
import dev.skye.orcahandy.core.slicer.SliceProblems
import dev.skye.orcahandy.core.slicer.SliceRequest
import dev.skye.orcahandy.core.slicer.scene.ArrangeSettings
import dev.skye.orcahandy.core.slicer.SlicerMachine
import dev.skye.orcahandy.core.slicer.SlicerProfiles
import dev.skye.orcahandy.core.lan.PrintFileDetails
import dev.skye.orcahandy.core.sources.makerworld.MakerWorldFile
import dev.skye.orcahandy.core.slicer.preview.Preview
import dev.skye.orcahandy.core.slicer.scene.BedShape
import dev.skye.orcahandy.core.slicer.scene.FlushVolumes
import dev.skye.orcahandy.core.slicer.scene.Vec2
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.UUID

/** A model the slicer has opened: copied into the app, so it stays when the original goes. */
data class SlicerModel(val id: String, val name: String, val path: String, val sizeBytes: Long, val openedAt: Long)

/** A finished slice kept on the phone. */
data class SliceRecord(
    val id: String,
    val modelName: String,
    val file3mf: String,
    val gcode: String,
    val printSeconds: Long,
    val weightGrams: Double,
    val filamentMm: Double,
    val layers: Int,
    val process: String,
    val filament: String,
    val filamentColour: String?,
    val bedType: String,
    val createdAt: Long,
    val savedAs: String? = null,
    val warnings: List<String> = emptyList(),
    /** The plate it was sliced from (0-based) and its layer preview file. */
    val plate: Int = 0,
    val preview: String? = null,
    /** What it was sliced from and with ([SliceKey]), and how long that took in seconds. */
    val key: String? = null,
    val took: Double = 0.0,
) {
    /** "3DBenchy.gcode.3mf": the name the file gets when saved or shared. */
    val fileName: String get() = File(file3mf).name
}

sealed interface SliceJob {
    data object Idle : SliceJob
    data class Running(val percent: Int, val text: String, val startedAt: Long, val plate: Int = 0, val plateNumber: Int = 1, val plateCount: Int = 1) : SliceJob
    /** [current] is false when something changed while it was sliced: it's in Files, not what's on the plate now. */
    data class Done(val record: SliceRecord, val seconds: Double, val current: Boolean = true) : SliceJob
    data class Failed(val stage: String, val error: String) : SliceJob
}

/**
 * The bar once a run of plates ends. Stopped before its last plate was done: back to Slice, with its plate
 * menu and the settings as they were, never "didn't work". A slice of what's no longer on the plate isn't shown either.
 */
internal fun barAfter(last: SliceJob, sliced: Int, asked: Int, stopped: Boolean): SliceJob = when {
    stopped && sliced < asked -> SliceJob.Idle
    (last as? SliceJob.Done)?.current == false -> SliceJob.Idle
    else -> last
}

/**
 * The bar for the plate on screen, from the slice kept under its number and the plate's key as it is now: that slice
 * while it's still of what's on it, else Slice with its plate menu. Null while slicing: the bar stays as it is.
 */
internal fun plateBar(job: SliceJob, kept: SliceRecord?, keyNow: String?): SliceJob? = when {
    job is SliceJob.Running -> null
    kept?.key != null && kept.key == keyNow -> SliceJob.Done(kept, kept.took)
    else -> SliceJob.Idle
}

/**
 * The filament chosen for the slice; [slot] is the AMS slot it came from ("A1"), if any. [missing]: a colour a file asked
 * for that the printer doesn't have loaded (or a spool taken out while still used): its objects are drawn a bit see-through
 * until a spool is picked for it.
 */
data class FilamentChoice(val preset: String, val colour: String?, val slot: String?, val missing: Boolean = false) {
    fun toJson(): JSONObject = JSONObject().put("preset", preset).put("colour", colour.orEmpty()).put("slot", slot.orEmpty())
        .apply { if (missing) put("missing", true) }

    companion object {
        fun of(json: JSONObject) = FilamentChoice(
            json.getString("preset"), json.optString("colour").ifEmpty { null }, json.optString("slot").ifEmpty { null }, json.optBoolean("missing"),
        )
    }
}

/** One spool loaded in a printer's AMS, offered as the slice's filament. */
data class AmsChoice(val printerName: String, val slot: String, val label: String, val preset: String, val colour: String?, val loaded: Boolean)

/**
 * The parts of a zip just opened (a model site's raw files, a Printables or Thingiverse download): all of them already in
 * Files; the screen asks which goes on the plate. [stepsLeftOut]: STEP files in it, not kept (no slicing of those yet).
 */
data class ZipChoice(val zipName: String, val models: List<SlicerModel>, val slices: List<SliceRecord>, val stepsLeftOut: Int)

data class SlicerState(
    val engine: SlicerEngine.Mode? = null,
    val machine: SlicerMachine? = null,
    val model: SlicerModel? = null,
    val recent: List<SlicerModel> = emptyList(),
    val processName: String = "",
    val filament: FilamentChoice? = null,
    /** True once the filament was picked by hand: the AMS default no longer replaces it. */
    val filamentPicked: Boolean = false,
    val bedType: String = DEFAULT_BED,
    /** The chosen process preset's own values for the Simple view's settings. */
    val defaults: Map<String, String> = emptyMap(),
    /** Settings changed here, as OrcaSlicer text values. */
    val overrides: Map<String, String> = emptyMap(),
    val job: SliceJob = SliceJob.Idle,
    val slices: List<SliceRecord> = emptyList(),
    val folderName: String? = null,
    val problem: String? = null,
    /**
     * The plate's spools, numbered from 1 like Orca's filaments: what the printer's AMS holds (else the
     * chosen filament alone). An object's extruder picks one.
     */
    val filaments: List<FilamentChoice> = emptyList(),
    /** A model just opened while the plate has objects: the screen asks where it goes. */
    val pendingModels: List<SlicerModel> = emptyList(),
    /** A file just came with colours the printer hasn't got loaded: ask which spool prints each. */
    val askColours: Boolean = false,
    /** A zip just opened with several models in it: the screen asks which goes on the plate. */
    val zipChoice: ZipChoice? = null,
    /** The last slice of each plate since it last changed (plate index -> slice). */
    val results: Map<Int, SliceRecord> = emptyMap(),
    /** Their layer previews, read from preview.bin. */
    val previews: Map<Int, Preview> = emptyMap(),
    /** Flushing volumes typed in Orca's table; null = Orca's automatic values. */
    val flushVolumes: List<Float>? = null,
    /** Orca's own default is 0.3 (the engine's definitions); the table's values are multiplied by it. */
    val flushMultiplier: Float = 0.3f,
    /** A file that's already sliced, shown instead of the plates until it's closed. */
    val opened: OpenedSlice? = null,
    /**
     * The changes in [overrides] that came from the designer of the model on the plates, with
     * their values: one the owner changes again is the owner's.
     */
    val designer: Map<String, String> = emptyMap(),
    /** A MakerWorld profile's plates, sliced to print as published (§5.3): the app opens their print setup, then [Slicer.printShown]. */
    val toPrint: List<SliceRecord>? = null,
) {
    fun value(key: String): String = overrides[key] ?: defaults[key].orEmpty()

    /** [key] is as the file's designer set it ("by the designer" under it). */
    fun byDesigner(key: String): Boolean = designer[key]?.let { it == overrides[key] } == true

    /** The bar once something changed: a finished slice goes, one still running stays. */
    internal val settled: SliceJob get() = if (job is SliceJob.Running) job else SliceJob.Idle

    /** The extruder new objects get: the chosen filament's place among the plate's spools. */
    val defaultExtruder: Int
        get() = (filaments.indexOfFirst { it.preset == filament?.preset && it.slot == filament.slot } + 1).takeIf { it > 0 } ?: 1

    companion object {
        /** The plate usually on the printer. */
        const val DEFAULT_BED = "Textured PEI Plate"
    }
}

/**
 * The phone's slicer: one model, one plate, the P2S presets.
 * Lives as long as the app process, so a slice keeps going while the app is off screen (SliceService
 * holds the process with a notification).
 */
class Slicer(context: Context) {
    private val app = context.applicationContext
    private val root = File(app.filesDir, "slicer")
    private val profilesDir = File(root, "profiles")
    private val modelsDir = File(root, "models")
    private val slicesDir = File(root, "slices")
    private val workDir = File(app.cacheDir, "slicer-work")
    private val resourcesDir = File(root, "resources")
    private val prefs = app.getSharedPreferences("slicer", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val engine = SlicerEngine(app)

    /** The plate's rules with the presets in use: the purge tower, Arrange's spacing (PlateRules.kt). */
    val rules = PlateRules(profilesDir)

    /** Arrange's options (Orca's arrange menu), one set for printing by layer and one for by object, as Orca keeps them. */
    val arrangeChoices: StateFlow<ArrangeChoices> get() = _arrangeChoices
    private val _arrangeChoices = MutableStateFlow(ArrangeChoices.read(prefs))

    private val _state = MutableStateFlow(SlicerState())
    val state: StateFlow<SlicerState> = _state.asStateFlow()

    /** What the owner should know about something the Slicer did by itself, said once. */
    private val _notes = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val notes: SharedFlow<String> = _notes

    /** The plates in the 3D view. */
    val plates = PlateEditor(scope, File(root, "project.json"), ::pathOf)

    /** The file behind a plate object's source: its model's, or that object's of a 3MF ([ModelParts]). */
    private fun pathOf(source: String): String? =
        _state.value.recent.firstOrNull { it.id == source.substringBefore('#') }?.let { ModelParts.path(it.path, source) }

    /** Orca's bed under the plate, read once. */
    val bedModel: StateFlow<Mesh?> get() = _bedModel
    private val _bedModel = MutableStateFlow<Mesh?>(null)

    init {
        scope.launch {
            _bedModel.value = runCatching { app.assets.open("slicer/bed/bbl-3dp-X1.stl").use { StlReader.read(it.readBytes()) }.also { it.welded } }
                .onFailure { Log.w(TAG, "the bed's model", it) }.getOrNull()
        }
        // A model added to a plate with objects goes where Arrange would put it (PlateArranging.kt).
        plates.placer = { o, mesh, plate, meshes, bed -> placeNew(o, mesh, plate, meshes, bed) }
        // Orca: editing a plate after slicing it goes back to the plate; its slice is out of date.
        plates.onEdited = {
            val plate = plates.state.value.project.current
            _state.update { s ->
                // The bar's finished slice goes with it, also when it was another plate's that an undo took away.
                val job = if (s.job is SliceJob.Running) s.job else SliceJob.Idle
                s.copy(results = s.results - plate, previews = s.previews - plate, job = job)
            }
            // Back to a plate already sliced (an undo, say): its slice comes back without slicing again.
            restoreFromCache()
        }
        // Another plate on screen: the bar is that plate's, never the last one's.
        plates.onShown = { showPlateSlice() }
        scope.launch {
            val hadProject = File(root, "project.json").isFile
            load()
            plates.spools = { _state.value.filaments }
            val saved = plates.load()
            // Closed and opened again: the numbers on the plates are from the spools there were then.
            if (saved.isNotEmpty()) synchronized(spoolLock) {
                val now = _state.value.filaments
                if (now.isEmpty()) _state.update { it.copy(filaments = saved) } else changeSpools(now, before = saved)
            }
            // From milestone 1 (one model, no plates): the model that was open goes on the plate.
            val model = _state.value.model
            if (!hadProject && model != null && plates.state.value.plate.objects.isEmpty()) addToPlate(model, AddMode.THIS_PLATE)
            // Opened again after the app was closed: a MakerWorld model alone on the plates comes back with its designer's
            // settings (the Slicer's own changes aren't kept between runs).
            soleModel()?.let { id -> _state.value.recent.firstOrNull { it.id == id } }?.let { m -> designerOf(m)?.let(::useDesigner) }
        }
    }

    /** The printable area as the arrange and edge checks see it, with the machine preset's excluded area if it has one. */
    fun bedShape(): BedShape {
        val m = _state.value.machine
        val w = m?.bedWidth?.toFloat() ?: 256f
        val d = m?.bedDepth?.toFloat() ?: 256f
        val excluded = m?.let { rules.excludedAreas(it) }.orEmpty()
        return BedShape(listOf(Vec2(0f, 0f), Vec2(w, 0f), Vec2(w, d), Vec2(0f, d)), excluded, m?.maxHeight?.toFloat() ?: 256f)
    }

    /**
     * The purge tower Orca shows on [plate] (the one on screen by default), or null when it has none. Worked out once for
     * what it depends on: the 3D view asked for it at each tap and frame, and the bar at each change (6 s a tap by two
     * big spools, then "not responding").
     */
    fun towerPlan(plate: Plate = plates.state.value.plate): TowerPlan? {
        val s = _state.value
        val machine = s.machine ?: return null
        val meshes = plates.state.value.meshes
        val key = towerKey(plate, s, meshes) ?: return null
        synchronized(towers) { towers[key] }?.let { return it.plan }
        val started = System.nanoTime()
        val plan = runCatching { rules.tower(plate, { meshes[it.source] }, s, machine, bedShape()) }.onFailure { Log.w(TAG, "the purge tower", it) }.getOrNull()
        val ms = (System.nanoTime() - started) / 1_000_000
        if (ms >= SLOW_TOWER_MS) OrcaLog.w(TAG, "purge tower worked out in $ms ms: ${plate.objects.size} object(s), ${plan?.let { "at ${it.position}" } ?: "none"}")
        synchronized(towers) { towers[key] = KnownTower(plan) }
        return plan
    }

    private fun towerKey(plate: Plate, s: SlicerState = _state.value, meshes: Map<String, Mesh> = plates.state.value.meshes): TowerKey? {
        val machine = s.machine ?: return null
        return TowerKey(plate, plate.objects.map { o -> meshes[o.source]?.let(System::identityHashCode) ?: 0 }, machine.file, s.processName, s.overrides, s.filaments, s.filament)
    }

    /** Counts the towers worked out for the screen: the 3D view and the bar look again when it changes. */
    private val _towersDone = MutableStateFlow(0)
    val towersDone: StateFlow<Int> = _towersDone.asStateFlow()

    /** The newest plate the screen asked a tower for that wasn't worked out yet. */
    private val towerWanted = MutableStateFlow<Plate?>(null)
    private val towerWorker = java.util.concurrent.atomic.AtomicBoolean()

    /** The tower shown last, with the objects of the plate it was for. */
    private class ShownTower(val ids: List<Long>, val plan: TowerPlan?)

    @Volatile
    private var shownTower: ShownTower? = null

    /**
     * The tower for the screen, never waited for (a tower by two big spools froze the phone): [plate]'s once
     * it's worked out; until then the one shown last, for the same objects only and where [plate] puts it, while
     * [plate]'s is worked out on another thread. A drag changes the plate at every frame.
     */
    fun towerOnScreen(plate: Plate): TowerPlan? {
        if (towerWorker.compareAndSet(false, true)) scope.launch(Dispatchers.Default) {
            // One at a time, the newest ask first: those made while one was worked out are let go but the last.
            towerWanted.collect { wanted ->
                if (wanted == null) return@collect
                val plan = towerPlan(wanted)
                shownTower = ShownTower(wanted.objects.map { it.id }, plan)
                _towersDone.update { it + 1 }
            }
        }
        val ids = plate.objects.map { it.id }
        val key = towerKey(plate) ?: return null
        synchronized(towers) { towers[key] }?.let { known -> shownTower = ShownTower(ids, known.plan); return known.plan }
        towerWanted.value = plate
        val last = shownTower?.takeIf { it.ids == ids }?.plan ?: return null
        return plate.wipeTower?.let { last.copy(position = it) } ?: last
    }

    /** What a purge tower is worked out from; its objects' meshes by which ones they are, so none is kept alive by it. */
    private data class TowerKey(
        val plate: Plate, val meshes: List<Int>, val machine: String, val process: String,
        val overrides: Map<String, String>, val filaments: List<FilamentChoice>, val filament: FilamentChoice?,
    )

    private class KnownTower(val plan: TowerPlan?)

    /** The last few plates' towers: the one on screen, and those of a Slice all. */
    private val towers = object : LinkedHashMap<TowerKey, KnownTower>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<TowerKey, KnownTower>?) = size > 8
    }

    /** Arrange's options for [byObject] are now [settings], remembered. */
    fun setArrangeSettings(byObject: Boolean, settings: ArrangeSettings) {
        _arrangeChoices.update { it.with(byObject, settings).also { c -> c.write(prefs) } }
    }

    private fun load() {
        val machine = runCatching { installProfiles() }.onFailure { Log.w(TAG, "profiles", it) }.getOrNull()
        val recent = readModels()
        val slices = readSlices()
        val process = machine?.let { m -> prefs.getString(KEY_PROCESS, null)?.let { m.process(it) } ?: m.defaultProcess }
        _state.update {
            it.copy(
                engine = engine.mode,
                machine = machine,
                recent = recent,
                model = recent.firstOrNull { m -> m.id == prefs.getString(KEY_MODEL, null) },
                processName = process?.name.orEmpty(),
                filament = machine?.defaultFilament?.let { f -> FilamentChoice(f.name, null, null) },
                defaults = process?.let { p -> readDefaults(p.file) }.orEmpty(),
                bedType = prefs.getString(KEY_BED, null) ?: SlicerState.DEFAULT_BED,
                slices = slices,
                folderName = prefs.getString(KEY_FOLDER_NAME, null),
                problem = if (machine == null) "The printer profiles couldn't be read." else null,
            )
        }
        // The presets the plate's rules read (the purge tower, Arrange): here, not on the 3D view's first frame.
        machine?.let { m -> rules.preset(m.file); process?.let { rules.preset(it.file) } }
    }

    /** Copies the flattened presets out of the APK when they changed: the engine reads files. */
    private fun installProfiles(): SlicerMachine? {
        val index = app.assets.open("slicer/profiles/index.json").use { it.readBytes() }
        val version = MessageDigest.getInstance("SHA-256").digest(index).joinToString("") { "%02x".format(it) }
        val marker = File(profilesDir, ".version")
        if (!marker.isFile || marker.readText() != version) {
            profilesDir.deleteRecursively()
            copyAssets("slicer/profiles", profilesDir)
            marker.writeText(version)
        }
        // Orca's measured flushes for Bambu's colours (resources/flush), which its flushing calculation reads.
        runCatching { copyAssets("slicer/resources", resourcesDir) }.onFailure { Log.w(TAG, "resources", it) }
        resourcesDir.mkdirs()
        return SlicerProfiles.parse(String(index)).machines.firstOrNull()
    }

    private fun copyAssets(path: String, target: File) {
        val children = app.assets.list(path).orEmpty()
        if (children.isEmpty()) {
            target.parentFile?.mkdirs()
            app.assets.open(path).use { input -> target.outputStream().use { input.copyTo(it) } }
            return
        }
        target.mkdirs()
        children.forEach { copyAssets("$path/$it", File(target, it)) }
    }

    /** The process preset's own values for the settings the Simple view shows. */
    private fun readDefaults(file: String): Map<String, String> = runCatching {
        val json = JSONObject(File(profilesDir, file).readText())
        SIMPLE_KEYS.mapNotNull { key ->
            val value = json.opt(key) ?: return@mapNotNull null
            key to when (value) {
                is JSONArray -> value.optString(0)
                else -> value.toString()
            }
        }.toMap()
    }.logFailure(TAG, "reading the process preset's values ($file)").getOrDefault(emptyMap())

    // --- Models ---------------------------------------------------------------------------

    /**
     * Copies picked or shared files into the app, where they stay (Files), and opens them: models go on the plate, a
     * file that's already sliced opens in the layer view. [onDone] gets what went wrong, if anything.
     */
    fun open(uris: List<Uri>, onDone: (String?) -> Unit = {}) {
        scope.launch {
            val problems = uris.mapNotNull { uri ->
                val began = System.currentTimeMillis()
                runCatching { openOne(uri) }.onFailure { Log.w(TAG, "open", it) }
                    .onSuccess { OrcaLog.i(TAG, "opened a file in ${System.currentTimeMillis() - began} ms") }
                    .logFailure(TAG, "opening a file (${System.currentTimeMillis() - began} ms)", OrcaLog.Level.ERROR).exceptionOrNull()
            }
            onDone(problems.firstOrNull()?.let { it.takeIf { e -> e is IllegalStateException }?.message ?: "The file couldn't be read" })
        }
    }

    fun open(uri: Uri, onDone: (String?) -> Unit = {}) = open(listOf(uri), onDone)

    private fun openOne(uri: Uri) {
        val named = displayName(uri) ?: "model.stl"
        // Some apps share a zip without a name that says so: its type does.
        val zipType = runCatching { app.contentResolver.getType(uri) }.logFailure(TAG, "asking a file's type").getOrNull()?.lowercase() in setOf("application/zip", "application/x-zip-compressed", "application/x-zip")
        // Only when its name says nothing: a 3MF is a zip too, and some apps share it as one.
        val name = if (zipType && kindOf(named) == null && !isZip(named)) "$named.zip" else named
        if (isZip(name)) {
            val temp = File(app.cacheDir, "opening-" + System.nanoTime() + ".zip")
            try {
                app.contentResolver.openInputStream(uri)?.use { input ->
                    temp.outputStream().use { out ->
                        copyCapped(input, out, 0L, MAX_ZIP_BYTES) { "$name is over ${MAX_ZIP_BYTES shr 20} MB. Unzip it first." }
                    }
                } ?: error("The file couldn't be read")
                openZip(temp, name, open = true, note = null)
            } finally {
                temp.delete()
            }
            return
        }
        if (kindOf(name) == null) {
            OrcaLog.w(TAG, "open refused: ${name.take(60)} isn't a 3D file (STL, OBJ, 3MF or zip)")
            error("${name.take(60)} isn't a 3D file. Open STL, OBJ, 3MF or a zip.")
        }
        val id = UUID.randomUUID().toString().take(8)
        val target = File(File(modelsDir, id).apply { mkdirs() }, safeName(name))
        try {
            app.contentResolver.openInputStream(uri)?.use { input -> target.outputStream().use { input.copyTo(it) } } ?: error("The file couldn't be read")
            OrcaLog.i(TAG, "copied ${name.take(60)} (${name.substringAfterLast('.', "?").lowercase()}, ${LogWords.size(target.length())}) into the app")
            if (!openKept(target)) take(id, name, target) else target.parentFile?.deleteRecursively()
        } catch (e: Exception) {
            OrcaLog.w(TAG, "open failed for ${name.take(60)}: ${OrcaLog.describe(e)}")
            if (_state.value.recent.none { it.id == id }) target.parentFile?.deleteRecursively()
            throw e
        }
    }

    /** Opened before, to the last byte: that one again, not a second copy of it in Files. */
    private fun openKept(file: File): Boolean {
        _state.value.slices.firstOrNull { sameFile(File(it.file3mf), file) }?.let { openSlice(it); return true }
        _state.value.recent.firstOrNull { sameFile(File(it.path), file) }?.let { select(it); return true }
        return false
    }

    /**
     * A zip of models (a model site's "raw files", a Printables or Thingiverse download): every STL, OBJ and 3MF in it is
     * kept in Files on its own; STEP files are counted, not kept. [open]: one part goes on the plate, several are asked
     * about ([SlicerState.zipChoice]). Only file names are taken from the zip (no folders: nothing lands outside the
     * app's own), and what it unpacks to is capped, so a zip can't fill the phone.
     */
    private fun openZip(zip: File, zipName: String, open: Boolean, note: MakerWorldNote?) {
        // Keeping each part makes it the Slicer's current model in turn: what was current comes back after.
        val before = _state.value.model
        val models = mutableListOf<SlicerModel>()
        val slices = mutableListOf<SliceRecord>()
        var steps = 0
        var total = 0L
        fun restore() {
            _state.update { it.copy(model = before) }
            prefs.edit().apply { if (before != null) putString(KEY_MODEL, before.id) else remove(KEY_MODEL) }.apply()
        }
        try { java.util.zip.ZipFile(zip).use { z ->
            val (entries, stepFiles) = zipModelEntries(z)
            steps = stepFiles
            for ((e, base) in entries) {
                if (models.size + slices.size >= MAX_ZIP_PARTS) error("$zipName has over $MAX_ZIP_PARTS models. Unzip it first.")
                val id = UUID.randomUUID().toString().take(8)
                val target = File(File(modelsDir, id).apply { mkdirs() }, safeName(base))
                try {
                    z.getInputStream(e).use { input ->
                        target.outputStream().use { out ->
                            total = copyCapped(input, out, total, MAX_ZIP_BYTES) {
                                "$zipName unpacks to over ${MAX_ZIP_BYTES shr 20} MB. Unzip it first."
                            }
                        }
                    }
                    noteMakerWorld(target.path, note)
                    take(id, base, target, open = false)
                } catch (x: Exception) {
                    target.parentFile?.deleteRecursively()
                    throw x
                }
                _state.value.slices.firstOrNull { it.id == id }?.let { slices += it } ?: _state.value.recent.firstOrNull { it.id == id }?.let { models += it }
            }
        } } catch (e: Exception) {
            OrcaLog.w(TAG, "unpacking $zipName failed: ${OrcaLog.describe(e)}")
            restore()
            throw e
        }
        val parts = models.size + slices.size
        OrcaLog.i(TAG, "zip $zipName (${LogWords.size(zip.length())}): $parts model(s) kept, $steps STEP file(s) skipped, ${LogWords.size(total)} unpacked")
        if (!(open && parts == 1)) restore()
        if (parts == 0) error(if (steps > 0) "$zipName only has STEP files. Not supported yet." else "$zipName has no STL, OBJ or 3MF file in it.")
        val leftOut = if (steps > 0) "$steps STEP ${if (steps == 1) "file" else "files"} skipped: not supported yet." else null
        when {
            !open -> _notes.tryEmit("$parts ${if (parts == 1) "model" else "models"} from $zipName ${if (parts == 1) "is" else "are"} in Files." + (leftOut?.let { " $it" } ?: ""))
            parts == 1 -> {
                slices.firstOrNull()?.let(::openSlice) ?: select(models.first())
                leftOut?.let { _notes.tryEmit(it) }
            }
            else -> _state.update { it.copy(zipChoice = ZipChoice(zipName, models, slices, steps)) }
        }
    }

    /** The part of a zip that goes on the plate (a sliced one opens in the layer view); none: they only stay in Files. */
    fun pickFromZip(model: SlicerModel?, slice: SliceRecord? = null) {
        _state.update { it.copy(zipChoice = null) }
        slice?.let(::openSlice) ?: model?.let(::select)
    }

    /** A model file read from somewhere else (a printer) becomes one of the phone's models, and goes on the plate. */
    fun openModel(name: String, from: String, write: (File) -> Unit) {
        // Taken out of the same file before: that one again, not another copy.
        val id = "of" + MessageDigest.getInstance("SHA-1").digest(from.toByteArray()).joinToString("") { "%02x".format(it) }.take(12)
        _state.value.recent.firstOrNull { it.id == id && File(it.path).isFile }?.let { return select(it) }
        val target = File(File(modelsDir, id).apply { mkdirs() }, safeName(name))
        try {
            // Whole or not there: one cut off halfway would be taken for the model the next time.
            val part = File(target.path + ".part")
            write(part)
            if (!part.renameTo(target)) error("The file couldn't be kept")
        } catch (e: Exception) {
            OrcaLog.failed(TAG, "taking $name from $from", e)
            target.parentFile?.deleteRecursively()
            throw e
        }
        addModel(id, name, target)
    }

    /**
     * A file taken from a model site (MakerWorld), [from] saying where from (the same [from] is the
     * same file: taken again, the one already here). It's moved in, not copied. A sliced one goes to the slices, anything else
     * to the models; [open] puts it on the plate or in the layer view at once, else it only waits in Files. [print]: printed
     * as published (§5.3), [printAsPublished].
     */
    fun takeFile(file: File, name: String, from: String, open: Boolean, print: Boolean = false, note: MakerWorldNote? = null) {
        if (isZip(name)) {
            // Unpacked off the main thread: a zip of parts can be big. Printing one asks which part first, like opening it.
            scope.launch {
                runCatching { openZip(file, name, open || print, note) }
                    .onFailure { e -> Log.w(TAG, "zip", e); _notes.tryEmit((e as? IllegalStateException)?.message ?: "$name couldn't be unpacked.") }
                file.delete()
            }
            return
        }
        val id = "of" + MessageDigest.getInstance("SHA-1").digest(from.toByteArray()).joinToString("") { "%02x".format(it) }.take(12)
        _state.value.slices.firstOrNull { it.id == id && File(it.file3mf).isFile }?.let {
            noteMakerWorld(it.file3mf, note)
            if (print) printSliced(it) else if (open) openSlice(it)
            file.delete()
            return
        }
        _state.value.recent.firstOrNull { it.id == id && File(it.path).isFile }?.let {
            noteMakerWorld(it.path, note)
            // Taken before this build knew the designer's settings: they're worked out now, as it's from MakerWorld.
            if (ModelParts.is3mf(it.path) && !File(File(it.path).parentFile, DESIGNER).isFile) keepDesigner(File(it.path), taken = true)
            if (print) printAsPublished(it) else if (open) select(it)
            file.delete()
            return
        }
        val target = File(File(modelsDir, id).apply { mkdirs() }, safeName(name))
        try {
            if (!file.renameTo(target)) { file.copyTo(target, overwrite = true); file.delete() }
            // From MakerWorld: its designer's settings go with it, worked out here once (§5.2).
            if (ModelParts.is3mf(name)) keepDesigner(target, taken = true)
            noteMakerWorld(target.path, note)
            take(id, name, target, open && !print)
        } catch (e: Exception) {
            OrcaLog.failed(TAG, "taking $name", e, OrcaLog.Level.ERROR)
            target.parentFile?.deleteRecursively()
            throw e
        }
        OrcaLog.i(TAG, "took $name (${LogWords.size(target.length())}) from a model site; open $open, print $print")
        if (print) _state.value.slices.firstOrNull { it.id == id }?.let(::printSliced) ?: _state.value.recent.firstOrNull { it.id == id }?.let(::printAsPublished)
    }

    /**
     * Print as published: [model] on plates of its own with its designer's settings, sliced; then
     * [SlicerState.toPrint] has its plates' slices, for the print setup there is. Whatever else is on the plates stays.
     */
    fun printAsPublished(model: SlicerModel) {
        closeOpened()
        if (isSlicing) {
            _notes.tryEmit("Another slice is running. ${model.name} is in Files.")
            return
        }
        fun sliceIt(indices: List<Int>) {
            Log.i(TAG, "print as published: plate(s) ${indices.map { it + 1 }}")
            // The plate being printed is the one on screen, with its slice.
            plates.showPlate(indices.first())
            designerOf(model)?.let(::useDesigner)
            slicePlates(indices, print = true)
        }
        val project = plates.state.value.project
        // Already on plates of its own (opened or printed before): those, as they are, not another copy.
        val own = project.plates.indices.filter { i -> project.plates[i].objects.let { o -> o.isNotEmpty() && o.all { it.source.substringBefore('#') == model.id } } }
        if (own.isNotEmpty()) return sliceIt(own)
        val had = project.plates.flatMap { it.objects }.map { it.id }.toSet()
        addToPlate(model, AddMode.NEW_PLATE, designer = false) { added ->
            if (!added) return@addToPlate
            // The settings are the whole project's: what else is on the plates now has the designer's too.
            if (had.isNotEmpty()) _notes.tryEmit("On its own plate, with the designer's settings.")
            val now = plates.state.value.project
            sliceIt(now.plates.indices.filter { i -> now.plates[i].objects.any { it.id !in had } })
        }
    }

    /** A profile that came sliced already goes straight to its print setup (§5.3). */
    private fun printSliced(record: SliceRecord) = _state.update { it.copy(toPrint = listOf(record)) }

    /** The print setup for [SlicerState.toPrint] was opened (or couldn't be). */
    fun printShown() = _state.update { it.copy(toPrint = null) }

    /** The one model everything on the plates comes from; null when there are several, or nothing. */
    private fun soleModel(): String? =
        plates.state.value.project.plates.flatMap { it.objects }.map { it.source.substringBefore('#') }.distinct().singleOrNull()

    /**
     * [model]'s designer's settings (§5.2): a 3MF taken from MakerWorld, or one that names MakerWorld's design however it came.
     * Worked out once and kept beside it, with the presets' mark (new bundled presets work it out again); null for anything else.
     */
    private fun designerOf(model: SlicerModel): DesignerPlan? {
        if (!ModelParts.is3mf(model.path)) return null
        val file = File(model.path)
        val kept = runCatching { JSONObject(File(file.parentFile, DESIGNER).readText()) }.getOrNull()
        if (kept != null && kept.optString("presets") == presetsMark) {
            if (kept.optBoolean("none")) return null
            val changes = kept.optJSONObject("overrides") ?: JSONObject()
            return DesignerPlan(kept.optString("process"), changes.keys().asSequence().associateWith(changes::getString), samePrinter = kept.optBoolean("same", true))
        }
        return keepDesigner(file, taken = kept?.optBoolean("taken") == true)
    }

    /** Works out [file]'s designer's settings and keeps them beside it; [taken]: it came from MakerWorld through the app. */
    private fun keepDesigner(file: File, taken: Boolean): DesignerPlan? {
        val machine = _state.value.machine ?: return null
        val (head, settings) = runCatching {
            java.util.zip.ZipFile(file).use { zip ->
                // The model's metadata is at its top; the mesh after it can be hundreds of megabytes.
                val head = zip.getEntry(MAIN_MODEL)?.let { e -> zip.getInputStream(e).use { String(readAtMost(it, 64 * 1024)) } }
                val settings = zip.getEntry(PROJECT_SETTINGS)?.takeIf { it.size in 0..4_000_000L }?.let { e -> zip.getInputStream(e).use { String(it.readBytes()) } }
                head to settings
            }
        }.logFailure(TAG, "reading ${file.name}'s settings").getOrNull() ?: (null to null)
        val fromMakerWorld = taken || MakerWorldFile.read(head, null, null).fromMakerWorld
        val plan = settings?.takeIf { fromMakerWorld }?.let(ProjectSettings::read)?.let { project ->
            DesignerSettings.plan(project, machine) { p -> runCatching { DesignerSettings.presetValues(File(profilesDir, p.file).readText()) }.logFailure(TAG, "reading the preset ${p.file}").getOrDefault(emptyMap()) }
        }
        val json = JSONObject().put("presets", presetsMark).put("taken", taken)
        if (plan == null) json.put("none", true)
        else json.put("process", plan.process).put("overrides", JSONObject(plan.overrides as Map<*, *>)).put("same", plan.samePrinter)
        runCatching { File(file.parentFile, DESIGNER).writeText(json.toString()) }.onFailure { Log.w(TAG, "keeping the designer's settings", it) }
        plan?.let { p ->
            OrcaLog.i(TAG, "the designer's settings: ${p.process}, ${p.overrides.size} changed" +
                (if (p.overrides.isEmpty()) "" else " (" + p.overrides.entries.joinToString(", ") { (k, v) -> "$k=${v.take(40)}" } + ")") +
                if (p.leftOut.isEmpty()) "" else "; left out: " + p.leftOut.entries.joinToString { (k, why) -> "$k ($why)" })
        }
        return plan
    }

    /**
     * [model] beside other things on the plates: the designer's settings on its new objects, as Orca's object settings
     * where they aren't the project's; an object's own settings from the file stay on top. Those only a whole plate can
     * have stay the project's, and are said.
     */
    private fun designerOnObjects(model: SlicerModel, plan: DesignerPlan, had: Set<Long>) {
        val s = _state.value
        val machine = s.machine ?: return
        val theirPreset = machine.process(plan.process)?.let { p ->
            runCatching { DesignerSettings.presetValues(File(profilesDir, p.file).readText()) }.logFailure(TAG, "reading the preset ${p.file}").getOrNull()
        }.orEmpty()
        val on = DesignerSettings.onObjects(plan, theirPreset, s.processName, s.overrides, s::value)
        val objects = plates.state.value.project.plates.flatMap { it.objects }.filter { it.id !in had && it.source.substringBefore('#') == model.id }.map { it.id }.toSet()
        if (on.settings.isNotEmpty() && objects.isNotEmpty()) plates.edit { p ->
            p.plates.flatMap { it.objects }.filter { it.id in objects }.fold(p) { acc, o -> acc.withObject(o.copy(overrides = on.settings + o.overrides)) }
        }
        OrcaLog.i(TAG, "the designer's settings on ${model.name}'s ${objects.size} object(s): " +
            on.settings.entries.joinToString(", ") { (k, v) -> "$k=${v.take(40)}" }.ifEmpty { "none differ from the project's" } +
            if (on.plateOnly.isEmpty()) "" else "; the plate's own, kept: " + on.plateOnly.joinToString(", "))
        val plateOnly = on.plateOnly.map { it.replace('_', ' ') }
        when {
            plateOnly.isNotEmpty() -> _notes.tryEmit("Designer's settings on ${model.name}, except " +
                (if (plateOnly.size <= 2) plateOnly.joinToString(" and ") else "${plateOnly[0]} and ${plateOnly.size - 1} more") + " (whole plate).")
            on.settings.isNotEmpty() -> _notes.tryEmit("Designer's settings on ${model.name}.")
        }
    }

    /** The designer's settings over their preset: the Slicer's changes become exactly theirs (§5.2 step 2). */
    private fun useDesigner(plan: DesignerPlan) {
        // The preset first: it drops a layer height of the changes' own, which the designer's may have.
        if (plan.process != _state.value.processName) setProcess(plan.process)
        _state.update { it.copy(overrides = plan.overrides, designer = plan.overrides, job = it.settled, results = emptyMap(), previews = emptyMap()) }
        restoreFromCache()
    }

    /** [file], in a folder of its own named [id]: a sliced one moves to the slices, anything else is a model. */
    private fun take(id: String, name: String, file: File, open: Boolean = true) {
        val sliced = kindOf(name) == Kind.GCODE || ModelParts.is3mf(name) && ModelParts.slicedPlates(file).isNotEmpty()
        if (!sliced) return addModel(id, name, file, open)
        val dir = File(slicesDir, id)
        slicesDir.mkdirs()
        if (!file.parentFile!!.renameTo(dir)) error("The file couldn't be kept")
        val record = importedSlice(id, name, File(dir, file.name))
        val slices = listOf(record) + _state.value.slices
        writeSlices(slices)
        _state.update { it.copy(slices = slices) }
        if (open) openSlice(record)
    }

    private fun addModel(id: String, name: String, file: File, open: Boolean = true) {
        val model = SlicerModel(id, name.substringBeforeLast('.'), file.absolutePath, file.length(), System.currentTimeMillis())
        remember(model)
        if (open) select(model)
    }

    /** What a file sliced elsewhere says about itself (Metadata/slice_info.config). */
    private fun importedSlice(id: String, name: String, file: File): SliceRecord {
        val plate = runCatching {
            java.util.zip.ZipFile(file).use { zip ->
                zip.getEntry(PrintFileDetails.SLICE_INFO)?.let { e -> zip.getInputStream(e).use { it.readBytes() } }
            }?.let { PrintFileDetails.parse(it, null) }?.plates?.firstOrNull()
        }.logFailure(TAG, "reading ${name.take(60)}'s slice info").getOrNull()
        return SliceRecord(
            id = id, modelName = name.replace(Regex("(\\.gcode)?(\\.3mf)?$", RegexOption.IGNORE_CASE), ""), file3mf = file.absolutePath, gcode = "",
            printSeconds = plate?.predictionSeconds ?: 0, weightGrams = plate?.weightGrams ?: 0.0, filamentMm = 0.0, layers = 0,
            process = "", filament = plate?.filaments.orEmpty().map { it.type }.distinct().joinToString(", "),
            filamentColour = plate?.filaments?.firstOrNull()?.color, bedType = "", createdAt = System.currentTimeMillis(),
            plate = (plate?.index ?: 1) - 1,
        )
    }

    // --- Files that are already sliced --------------------------------------------------------

    /** Shows a slice of the phone's in the layer view. */
    fun openSlice(record: SliceRecord) = openSliced(
        OpenedSlice(
            key = "slice:${record.id}", name = record.modelName, printSeconds = record.printSeconds.takeIf { it > 0 },
            grams = record.weightGrams.takeIf { it > 0 }, filament = record.filament.takeIf { it.isNotEmpty() },
        ),
    ) {
        val file = File(record.file3mf)
        it.copy(
            preview = SliceFiles.preview(record), design = ModelParts.design(file),
            edit = if (SlicedPlate.of(record)?.let(::isHere) == true) EditFrom.PLATE else if (ModelParts.hasModel(file)) EditFrom.MODEL else EditFrom.LAYERS,
        )
    }

    private fun isHere(kept: SlicedPlate) = kept.plate.objects.isNotEmpty() && kept.plate.objects.all { o -> pathOf(o.source)?.let { File(it).isFile } == true }

    /** Shows [slice] at once, then as [read] fills it in (its moves, and what else the file says). */
    fun openSliced(slice: OpenedSlice, read: suspend (OpenedSlice) -> OpenedSlice) {
        _state.update { it.copy(opened = slice) }
        openJob?.cancel()
        openJob = scope.launch {
            val done = try {
                read(slice)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.w(TAG, "opening a sliced file: ${e.javaClass.simpleName}")
                slice.copy(problem = SliceFiles.reason(e))
            }
            // Closed, or another one opened meanwhile: this one is dropped.
            _state.update { if (it.opened?.key == slice.key) it.copy(opened = done) else it }
        }
    }

    private var openJob: kotlinx.coroutines.Job? = null

    fun closeOpened() {
        openJob?.cancel()
        _state.update { it.copy(opened = null) }
    }

    /**
     * What [record] was sliced from goes on the plate, to slice it again: the plate it was sliced from when its models
     * are still here, with its spools and, on an empty project, its settings; else the model in its file, or one made
     * from its layers (ModelParts). [note] gets what the owner should know about it.
     */
    fun editModelOf(record: SliceRecord, note: (String) -> Unit) {
        whileEditing {
            SlicedPlate.of(record)?.takeIf(::isHere)?.let { kept ->
                val alone = plates.state.value.project.plates.all { it.objects.isEmpty() }
                val (plate, missing) = withSpools(kept)
                closeOpened()
                if (plates.open(plate)) {
                    // The settings are the whole project's: other plates' are left as they are.
                    if (alone) useSettings(kept)
                    val sliced = SlicerProfiles.shortName(kept.process)
                    when {
                        missing.isNotEmpty() -> note("It was sliced with ${missing.distinct().joinToString(" and ")} in a colour the AMS doesn't hold now.")
                        !alone && kept.process != _state.value.processName -> note("On a plate of its own. Your settings stay as they are; it was sliced with $sliced.")
                    }
                    return@whileEditing
                }
            }
            runCatching { openModel(record.modelName + ".3mf", from = "slice:${record.id}") { SliceFiles.as3mf(File(record.file3mf), it) } }.onFailure {
                Log.w(TAG, "model of a slice", it)
                note("${record.modelName} couldn't be read.")
            }
        }
    }

    private val editing = java.util.concurrent.atomic.AtomicBoolean()

    /** Getting a sliced file's model to the plate takes a moment: once at a time, and the button says so. */
    fun whileEditing(work: suspend () -> Unit) {
        if (!editing.compareAndSet(false, true)) return
        _state.update { it.copy(opened = it.opened?.copy(working = true)) }
        scope.launch {
            try {
                work()
            } finally {
                editing.set(false)
                _state.update { it.copy(opened = it.opened?.copy(working = false)) }
            }
        }
    }

    /** [kept]'s plate on the spools there are now, the same ones where they're found, and the names of those that aren't. */
    private fun withSpools(kept: SlicedPlate): Pair<Plate, List<String>> {
        val missing = ArrayList<String>()
        val numbers = HashMap<Int, Int>()
        synchronized(spoolLock) {
            // The surest first, and never two of its spools on one: a plate in two colours stays in two.
            for (same in listOf<(FilamentChoice, FilamentChoice) -> Boolean>(
                { now, was -> now == was }, { now, was -> now.preset == was.preset && now.colour == was.colour },
            )) for ((n, was) in kept.spools) {
                if (n in numbers) continue
                _state.value.filaments.withIndex().firstOrNull { (i, now) -> i + 1 !in numbers.values && same(now, was) }?.let { numbers[n] = it.index + 1 }
            }
            for ((n, was) in kept.spools) {
                if (n in numbers) continue
                missing += SlicerProfiles.shortName(was.preset)
                _state.update { it.copy(filaments = it.filaments + was.copy(slot = null)) }
                numbers[n] = _state.value.filaments.size
            }
        }
        return kept.plate.copy(objects = kept.plate.objects.map { o -> o.copy(extruder = numbers[o.extruder] ?: o.extruder) }) to missing
    }

    /** The settings a slice was made with. */
    private fun useSettings(kept: SlicedPlate) {
        if (kept.process != _state.value.processName) setProcess(kept.process)
        prefs.edit().putString(KEY_BED, kept.bedType).apply()
        _state.update { it.copy(bedType = kept.bedType, overrides = kept.overrides, designer = kept.designer, job = it.settled, results = emptyMap(), previews = emptyMap()) }
        restoreFromCache()
    }

    /** Adds [model] to Files > Models. They stay until deleted there. */
    private fun remember(model: SlicerModel) {
        val all = listOf(model) + _state.value.recent.filterNot { it.id == model.id }
        writeModels(all)
        prefs.edit().putString(KEY_MODEL, model.id).apply()
        _state.update { it.copy(model = model, recent = all) }
    }

    /** Puts a model on the plate: straight away on an empty plate, else the screen asks where, each time. */
    fun select(model: SlicerModel) {
        closeOpened()
        if (plates.state.value.plate.objects.isEmpty()) addToPlate(model, AddMode.THIS_PLATE)
        else _state.update { it.copy(pendingModels = it.pendingModels + model) }
    }

    /** Where the waiting ones go, all with the one answer: the first as asked, the others to it. */
    fun addPending(mode: AddMode) {
        val all = _state.value.pendingModels
        dismissPending()
        fun next(i: Int) {
            if (i < all.size) addToPlate(all[i], if (i == 0) mode else AddMode.THIS_PLATE) { next(i + 1) }
        }
        next(0)
    }

    /** [designer]: a MakerWorld model brings its designer's settings when it's all there is on the plates. [onDone]: it's there. */
    private fun addToPlate(model: SlicerModel, mode: AddMode, designer: Boolean = true, onDone: (Boolean) -> Unit = {}) {
        _state.update { it.copy(model = model) }
        val had = plates.state.value.project.plates.flatMap { it.objects }.map { it.id }.toSet()
        plates.add(model, mode, _state.value.defaultExtruder, bedShape(), ::spoolFor, clearTower = { plate -> towerPlan(plate)?.clear }) { why ->
            // Nothing could be made of a sliced file: no dead model stays in Files.
            if (why != null && model.id.startsWith("of")) forgetModel(model)
            if (why == null && designer) designerOf(model)?.let { plan ->
                // The settings are the whole project's: they become the designer's when this model is all there is, as a
                // project opens in Bambu Studio; beside other things, its own objects get the designer's.
                if (soleModel() == model.id) useDesigner(plan)
                else designerOnObjects(model, plan, had)
            }
            // Never imported without asking for the colours the printer hasn't got loaded.
            if (why == null) {
                val missing = _state.value.filaments.withIndex().filter { (_, f) -> f.missing }.map { it.index + 1 }.toSet()
                if (plates.spoolsInUse().any { it in missing }) _state.update { it.copy(askColours = true) }
            }
            onDone(why == null)
        }
    }

    /** A simple body on the plate, beside what's there. It's no file of the owner's: Files doesn't show it. */
    fun addShape(shape: Shape) {
        closeOpened()
        scope.launch {
            val id = SHAPE + shape.name.lowercase()
            val file = File(File(modelsDir, id).apply { mkdirs() }, "${shape.label}.stl")
            if (!file.isFile) file.writeBytes(StlWriter.write(shape.mesh()))
            val model = SlicerModel(id, shape.label, file.path, file.length(), System.currentTimeMillis())
            remember(model)
            plates.add(model, AddMode.THIS_PLATE, _state.value.defaultExtruder, bedShape())
        }
    }

    /** The plate's objects [ids] as one object, kept as a model of its own. */
    fun join(ids: Set<Long>) {
        if (!joining.compareAndSet(false, true)) return
        scope.launch {
            var made: SlicerModel? = null
            try {
                val done = plates.join(ids, isShape = { it.source.startsWith(SHAPE) }) { name, mesh ->
                    val id = UUID.randomUUID().toString().take(8)
                    val file = File(File(modelsDir, id).apply { mkdirs() }, safeName("$name.stl"))
                    file.writeBytes(StlWriter.write(mesh))
                    // Told from the file it came from in Files; on the plate it keeps its name.
                    made = SlicerModel(id, name.removeSuffix(JOINED) + JOINED, file.path, file.length(), System.currentTimeMillis()).also(::remember)
                    id
                }
                // The plate had changed meanwhile: nothing was joined, and no model of it stays in Files.
                if (!done) made?.let { forgetModel(it) }
            } finally {
                joining.set(false)
            }
        }
    }

    private val joining = java.util.concurrent.atomic.AtomicBoolean()

    fun dismissPending() = _state.update { it.copy(pendingModels = emptyList()) }

    /** Clears the current plate (the old "close model"). */
    fun closeModel() {
        plates.edit { p -> p.withPlate(p.current, p.currentPlate().copy(objects = emptyList())) }
        prefs.edit().remove(KEY_MODEL).apply()
        _state.update { it.copy(model = null, job = it.settled) }
    }

    private fun displayName(uri: Uri): String? =
        runCatching {
            app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.logFailure(TAG, "reading a file's name").getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/')

    private fun readModels(): List<SlicerModel> = runCatching {
        val array = JSONArray(File(root, "models.json").readText())
        (0 until array.length()).map { i ->
            val o = array.getJSONObject(i)
            SlicerModel(o.getString("id"), o.getString("name"), o.getString("path"), o.optLong("size"), o.optLong("opened"))
        }.filter { File(it.path).isFile }
    }.logFailure(TAG, "reading the model list").getOrDefault(emptyList())

    private fun writeModels(models: List<SlicerModel>) {
        root.mkdirs()
        val array = JSONArray()
        models.forEach { m ->
            array.put(JSONObject().put("id", m.id).put("name", m.name).put("path", m.path).put("size", m.sizeBytes).put("opened", m.openedAt))
        }
        File(root, "models.json").writeText(array.toString())
    }

    // --- Settings ---------------------------------------------------------------------------

    fun setProcess(name: String) {
        val machine = _state.value.machine ?: return
        val process = machine.process(name) ?: return
        prefs.edit().putString(KEY_PROCESS, name).apply()
        // A new quality preset brings its own layer height; the other changes stay.
        _state.update { it.copy(processName = name, defaults = readDefaults(process.file), overrides = it.overrides - "layer_height", job = it.settled, results = emptyMap(), previews = emptyMap()) }
        restoreFromCache()
    }

    fun setFilament(choice: FilamentChoice, byHand: Boolean = true) {
        _state.update { s ->
            val filaments = if (s.filaments.any { it.preset == choice.preset && it.slot == choice.slot }) s.filaments else s.filaments + choice
            s.copy(filament = choice, filaments = filaments, filamentPicked = s.filamentPicked || byHand, job = s.settled, results = emptyMap(), previews = emptyMap())
        }
        restoreFromCache()
        // Picked by hand, the plate's filament is what its models print in: they move to that spool, so the 3D view
        // shows its colour at once and the slice uses it.
        // Before, each model kept spool 1, so the pick only changed a fallback nobody saw.
        if (byHand) {
            val spool = _state.value.filaments.indexOfFirst { it.preset == choice.preset && it.slot == choice.slot } + 1
            val objects = plates.state.value.plate.objects
            if (spool > 0 && objects.any { it.extruder != spool }) {
                plates.edit { p -> p.currentPlate().objects.fold(p) { acc, o -> acc.withObject(o.copy(extruder = spool)) } }
            }
        }
    }

    /**
     * The AMS's spools become the plate's filaments (Orca numbers them 1..n like its AMS slots), and the
     * loaded one (or the first) the default, unless one was picked by hand.
     */
    fun useAmsDefault(choices: List<AmsChoice>) {
        if (choices.isNotEmpty()) {
            val list = choices.map { FilamentChoice(it.preset, it.colour, it.slot) }
            val picked = _state.value.filament
            val withPicked = if (picked != null && _state.value.filamentPicked && list.none { it.preset == picked.preset && it.slot == picked.slot }) list + picked else list
            synchronized(spoolLock) { if (withPicked != _state.value.filaments) changeSpools(withPicked) }
        }
        if (_state.value.filamentPicked) return
        val choice = choices.firstOrNull { it.loaded } ?: choices.firstOrNull() ?: return
        if (_state.value.filament?.slot == choice.slot && _state.value.filament?.preset == choice.preset) return
        setFilament(FilamentChoice(choice.preset, choice.colour, choice.slot), byHand = false)
    }

    private val spoolLock = Any()

    /**
     * The spools are [now]. A spool's number is its place in the list, so one put in or taken out moves the others':
     * everything stays on its own, and one that's gone but still used is kept behind the others.
     */
    private fun changeSpools(now: List<FilamentChoice>, before: List<FilamentChoice> = _state.value.filaments) {
        val used = plates.spoolsInUse()
        val gone = ArrayList<FilamentChoice>()
        val numbers = HashMap<Int, Int>()
        before.forEachIndexed { i, was ->
            if (i + 1 !in used) return@forEachIndexed
            val at = now.indexOfFirst { if (was.slot != null) it.slot == was.slot else it == was }
            numbers[i + 1] = if (at >= 0) at + 1 else {
                val kept = was.copy(slot = null, missing = true)
                if (kept !in gone) gone += kept
                now.size + gone.indexOf(kept) + 1
            }
        }
        _state.update { it.copy(filaments = now + gone) }
        if (numbers.any { (from, to) -> from != to }) plates.renumber(numbers)
        plates.spoolsChanged()
    }

    /**
     * The spool a file's own filament prints on: the loaded one most like it, else an entry of its own in the file's colour
     * and material, marked missing. Before, a colour nothing matched went to the first spool: a file's whites and greys
     * showed, and would have printed, black.
     */
    private fun spoolFor(wish: FilamentWish): Int? {
        spoolLike(wish)?.let { return it }
        val machine = _state.value.machine ?: return null
        val preset = (wish.preset?.let { machine.filament(it) } ?: machine.filamentFor("", wish.type))?.name ?: return null
        val colour = wish.colour.takeIf { it.startsWith("#") }
        synchronized(spoolLock) {
            val s = _state.value
            val at = s.filaments.indexOfFirst { it.missing && it.preset == preset && it.colour.equals(colour, ignoreCase = true) }
            if (at >= 0) return at + 1
            _state.update { it.copy(filaments = it.filaments + FilamentChoice(preset, colour, null, missing = true)) }
            return _state.value.filaments.size
        }
    }

    fun coloursAsked() = _state.update { it.copy(askColours = false) }

    /** What prints in the spool numbered [from] (its objects on every plate) prints in the spool numbered [to]: one undo step. */
    fun printColourWith(from: Int, to: Int) {
        if (from == to) return
        plates.edit { p ->
            p.copy(plates = p.plates.map { plate -> plate.copy(objects = plate.objects.map { o -> if (o.extruder == from) o.copy(extruder = to) else o }) })
        }
    }

    /** The spool most like what a file asks for: the same material, and a colour that's nearly it. */
    private fun spoolLike(wish: FilamentWish): Int? {
        val s = _state.value
        fun rgb(text: String?) = text?.removePrefix("#")?.take(6)?.toIntOrNull(16)?.let { intArrayOf(it shr 16, it shr 8 and 0xFF, it and 0xFF) }
        val want = rgb(wish.colour) ?: return null
        return s.filaments.withIndex()
            .filter { (_, f) -> s.machine?.filament(f.preset)?.type.equals(wish.type, ignoreCase = true) }
            .mapNotNull { (i, f) -> rgb(f.colour)?.let { has -> i + 1 to (0..2).sumOf { k -> (has[k] - want[k]) * (has[k] - want[k]) } } }
            .minByOrNull { it.second }?.takeIf { it.second < 70 * 70 }?.first
    }

    /** One of Orca's object settings for one object; the plate's own value clears it. */
    fun setObjectSetting(id: Long, key: String, value: String) {
        val plateValue = _state.value.value(key)
        plates.edit { p ->
            val o = p.plates.flatMap { it.objects }.firstOrNull { it.id == id } ?: return@edit p
            p.withObject(o.copy(overrides = if (value == plateValue) o.overrides - key else o.overrides + (key to value)))
        }
    }

    /** An object's spool (1-based extruder). */
    fun setExtruder(objectIds: Set<Long>, extruder: Int) {
        plates.edit { p ->
            p.currentPlate().objects.filter { it.id in objectIds }.fold(p) { acc, o -> acc.withObject(o.copy(extruder = extruder)) }
        }
    }

    fun setFlushing(volumes: List<Float>?, multiplier: Float) {
        _state.update { it.copy(flushVolumes = volumes, flushMultiplier = multiplier, results = emptyMap(), previews = emptyMap()) }
        restoreFromCache()
    }

    /** Orca's automatic flushing volumes for the plate's spools, for its table. */
    fun autoFlushing(): Array<FloatArray> =
        FlushVolumes.auto(_state.value.filaments.map { it.colour ?: "#FFFFFF" }, 1f) // the engine applies the multiplier

    fun setBedType(bed: String) {
        prefs.edit().putString(KEY_BED, bed).apply()
        _state.update { it.copy(bedType = bed, job = it.settled, results = emptyMap(), previews = emptyMap()) }
        restoreFromCache()
    }

    /** Sets one of OrcaSlicer's settings; the preset's own value clears the change. */
    fun set(key: String, value: String) {
        _state.update {
            val overrides = if (it.defaults[key] == value) it.overrides - key else it.overrides + (key to value)
            it.copy(overrides = overrides, job = it.settled, results = emptyMap(), previews = emptyMap())
        }
        restoreFromCache()
    }

    fun resetSettings() {
        _state.update { it.copy(overrides = emptyMap(), job = it.settled, results = emptyMap(), previews = emptyMap()) }
        restoreFromCache()
    }

    /** One setting back to its preset's value (the orange undo arrow beside a changed setting, as in Orca). */
    fun resetSetting(key: String) {
        if (key !in _state.value.overrides) return
        _state.update { it.copy(overrides = it.overrides - key, job = it.settled, results = emptyMap(), previews = emptyMap()) }
        restoreFromCache()
    }

    // --- Slicing ----------------------------------------------------------------------------

    val isSlicing: Boolean get() = _state.value.job is SliceJob.Running

    /** Slices the plate on screen (Orca's "Slice plate"). */
    fun slice() = slicePlates(listOf(plates.state.value.project.current))

    /** Every plate with objects, one after another (Orca's "Slice all"). */
    fun sliceAll() {
        val project = plates.state.value.project
        slicePlates(project.plates.indices.filter { project.plates[it].objects.isNotEmpty() })
    }

    /** [print]: for the print setup once they're all sliced ([SlicerState.toPrint]). */
    private fun slicePlates(indices: List<Int>, print: Boolean = false) {
        val s = _state.value
        val machine = s.machine ?: return
        if (s.job is SliceJob.Running || indices.isEmpty()) return
        // Sliced before exactly like this: the same slice, at once.
        if (indices.size == 1) cached(machine, indices[0])?.let { (record, preview, seconds) ->
            OrcaLog.i(TAG, "slice: plate ${indices[0] + 1} sliced before with the same settings, shown again")
            show(indices[0], record, preview)
            _state.update { it.copy(job = SliceJob.Done(record, seconds), toPrint = if (print) listOf(record) else it.toPrint) }
            if (print) Log.i(TAG, "to the print setup: plate ${indices[0] + 1}, sliced before")
            return
        }
        val started = System.currentTimeMillis()
        OrcaLog.i(TAG, "slice asked: plate(s) ${indices.map { it + 1 }}, print setup $print")
        stopAsked = false
        _state.update { it.copy(job = SliceJob.Running(0, "Starting", started, indices[0], 1, indices.size)) }
        workDir.deleteRecursively()
        SliceService.start(app)
        scope.launch {
            var last: SliceJob = SliceJob.Idle
            val sliced = ArrayList<SliceRecord>()
            for ((n, plate) in indices.withIndex()) {
                // Stopped between two plates: the next isn't begun.
                if (stopAsked) break
                last = sliceLeavingOut(machine, plate, n + 1, indices.size, started)
                val done = last as? SliceJob.Done ?: break
                sliced += done.record
            }
            val all = sliced.size == indices.size
            val stopped = stopAsked && !all
            if (stopped) OrcaLog.i(TAG, "slice stopped: ${sliced.size} of ${indices.size} plate(s) were done, after ${(System.currentTimeMillis() - started) / 1000} s")
            (last as? SliceJob.Failed)?.let { OrcaLog.e(TAG, "slice failed (${it.stage}): ${it.error.take(300)}") }
            if (all) OrcaLog.i(TAG, "slice finished: ${sliced.size} plate(s) in ${(System.currentTimeMillis() - started) / 1000} s")
            if (print) Log.i(TAG, if (all) "to the print setup: ${sliced.size} plate(s)" else "not to the print setup: ${if (stopped) "stopped" else last.javaClass.simpleName}")
            val bar = barAfter(last, sliced.size, indices.size, stopped)
            _state.update { it.copy(job = bar, toPrint = if (print && all) sliced.toList() else it.toPrint) }
            // Sliced or stopped, the bar is the plate on screen's: Slice all ends on its last plate, maybe not this one.
            if (bar !is SliceJob.Failed) showPlateSlice()
            SliceService.finished(app, if (stopped) SliceJob.Idle else last)
        }
    }

    /**
     * One plate. A designer's setting the engine won't take (Bambu Studio has values OrcaSlicer doesn't) is left out, said,
     * and the plate sliced again without it: a slice without it is better than none.
     */
    private fun sliceLeavingOut(machine: SlicerMachine, plate: Int, number: Int, count: Int, started: Long): SliceJob {
        while (true) {
            val job = runCatching { slicePlate(machine, plate, number, count, started) }.logFailure(TAG, "slicing plate ${plate + 1}", OrcaLog.Level.ERROR).getOrElse { SliceJob.Failed("slice", it.message ?: it.toString()) }
            val failed = job as? SliceJob.Failed ?: return job
            val key = failed.takeIf { it.stage == "config" }?.let { DesignerSettings.refused(it.error) } ?: return job
            val s = _state.value
            if (key !in s.designer || key !in s.overrides) return job
            Log.w(TAG, "the engine refused the designer's $key: ${failed.error}")
            _state.update { it.copy(overrides = it.overrides - key, designer = it.designer - key) }
            _notes.tryEmit("Skipped a designer setting OrcaSlicer lacks: ${key.replace('_', ' ')}.")
        }
    }

    /** One plate, as a version 2 request: its objects where they sit, each on its spool. */
    private fun slicePlate(machine: SlicerMachine, plateIndex: Int, number: Int, count: Int, started: Long): SliceJob {
        cached(machine, plateIndex)?.let { (record, preview, seconds) ->
            OrcaLog.i(TAG, "slice: plate ${plateIndex + 1} sliced before with the same settings, shown again")
            show(plateIndex, record, preview)
            return SliceJob.Done(record, seconds)
        }
        val key = fingerprint(machine, plateIndex)
        val s = _state.value
        val editor = plates.state.value
        val plate = editor.project.plates.getOrNull(plateIndex) ?: return SliceJob.Failed("plate", "That plate is gone")
        val printable = plate.objects.filter { it.printable }
        if (printable.isEmpty()) return SliceJob.Failed("plate", "Plate ${plateIndex + 1} has nothing to print")
        // A purge tower on a part isn't sliced (Orca only warns); the head would run into the part.
        towerPlan(plate)?.takeIf { it.overlapping.isNotEmpty() }?.also { t ->
            // For checking against the designer's layout.
            runCatching {
                val o = _state.value.overrides
                Log.i(TAG, "tower refused: at ${t.position}, ${t.footprint.width} x ${t.footprint.depth} mm, brim ${t.footprint.brim}; " +
                    "settings width ${o["prime_tower_width"]} angle ${o["wipe_tower_rotation_angle"]} volume ${o["prime_volume"]}; on ${t.overlapping}")
                val editor = plates.state.value
                plate.objects.filter { it.name in t.overlapping }.forEach { ob ->
                    editor.meshOf(ob)?.let { m -> ob.footprint(m) }?.let { f ->
                        Log.i(TAG, "  ${ob.name}: x ${f.minOf { it.x }}..${f.maxOf { it.x }}, y ${f.minOf { it.y }}..${f.maxOf { it.y }}")
                    }
                }
            }.logFailure(TAG, "logging the purge tower's overlap")
        }?.overlapping?.let { under ->
            val names = when (under.size) {
                1 -> under[0]
                2 -> "${under[0]} and ${under[1]}"
                else -> "${under[0]}, ${under[1]} and ${under.size - 2} more"
            }
            return SliceJob.Failed("plate", "Purge tower overlaps $names. Move it.")
        }
        // The engine wants each thing on the plate (its check_on_plate): said here in words.
        printable.firstOrNull { it.raised > 0.05f }?.let { o ->
            return SliceJob.Failed("plate", "${o.name} floats ${"%.1f".format(o.raised)} mm up. Join it (⋮, Join) or drop it (Move, Z 0).")
        }
        val process = machine.process(s.processName) ?: machine.defaultProcess
        // The spools this plate uses, numbered 1..n for the engine.
        val used = printable.map { it.extruder }.distinct().sorted()
        val choices = used.map { e -> s.filaments.getOrNull(e - 1) ?: s.filament }
        val presets = choices.map { c -> c?.preset?.let { machine.filament(it) } ?: machine.defaultFilament }
        val filaments = presets.mapIndexed { i, f -> SliceFilament(File(profilesDir, f.file).absolutePath, choices[i]?.colour, f.bambuId) }
        val objects = printable.map { o ->
            val mesh = editor.meshOf(o) ?: return SliceJob.Failed("model", "${o.name} isn't loaded")
            val path = pathOf(o.source) ?: return SliceJob.Failed("model", "${o.name}'s file is gone")
            SliceObject(path, o.name, o.transform(mesh).m.copyOf(), used.indexOf(o.extruder) + 1, withoutManualSupports(o.overrides))
        }
        val flush = s.flushVolumes?.takeIf { used.size > 1 }?.let { all ->
            val n = s.filaments.size
            if (all.size != n * n) null else used.flatMap { from -> used.map { to -> all[(from - 1) * n + (to - 1)] } }
        }
        val id = UUID.randomUUID().toString().take(8)
        val out = File(slicesDir, id).apply { mkdirs() }
        val work = File(workDir, id)
        // Several things out of one file go by the file's name, not by the first one's.
        val from = printable.map { it.source.substringBefore('#') }.distinct().singleOrNull()?.takeIf { printable.size > 1 }
        val name = (_state.value.recent.firstOrNull { it.id == from }?.name ?: printable.first().name) + if (count > 1 || editor.project.plates.size > 1) " (plate ${plateIndex + 1})" else ""
        val base = safeName(name)
        val request = SliceRequest(
            resourcesDir = resourcesDir.absolutePath,
            workDir = work.absolutePath,
            machine = File(profilesDir, machine.file).absolutePath,
            process = File(profilesDir, process.file).absolutePath,
            filament = filaments.first().preset,
            modelName = name,
            bedType = s.bedType,
            outputGcode = File(out, "plate_1.gcode").absolutePath,
            output3mf = File(out, "$base.gcode.3mf").absolutePath,
            overrides = withoutManualSupports(s.overrides),
            objects = objects,
            filaments = filaments,
            // Where the plate shows the purge tower (Orca's own place for it until it's dragged), so it prints there.
            wipeTower = (towerPlan(plate)?.position ?: plate.wipeTower)?.let { it.x to it.y },
            flushVolumes = flush,
            flushMultiplier = s.flushMultiplier.takeIf { filaments.size > 1 },
            outputPreview = File(out, "preview.bin").absolutePath,
        )
        val event = runCatching {
            // Stop tapped while all this was made ready: the engine isn't started at all.
            if (stopAsked) SliceEvent.Failed("engine", "Stopped.")
            else engine.run(request, stopped = { stopAsked }) { p ->
                if (!stopAsked) _state.update { it.copy(job = SliceJob.Running(p.percent, p.text, started, plateIndex, number, count)) }
            }
        }.logFailure(TAG, "running the slicing engine", OrcaLog.Level.ERROR).getOrElse { SliceEvent.Failed("engine", it.message ?: it.toString()) }
        // Stopped: no failure, and nothing of it is kept. A slice that finished as Stop was tapped is kept.
        if (stopAsked && event !is SliceEvent.Done) {
            out.deleteRecursively()
            return SliceJob.Idle
        }
        val seconds = (System.currentTimeMillis() - started) / 1000.0
        return when (event) {
            is SliceEvent.Done -> {
                val r = event.result
                val preview = r.previewPath?.let { path ->
                    // A big one needs the room the last slices' layers take; those are on the disk as well.
                    if (File(path).length() > BIG_PREVIEW) synchronized(sliceCache) { sliceCache.clear() }
                    runCatching { SliceFiles.preview(File(path)) }.onFailure { Log.w(TAG, "preview.bin", it) }.getOrNull()
                }
                // Never just no layers without a word.
                val noLayers = if (preview == null) listOf(NO_LAYERS) else emptyList()
                val record = SliceRecord(
                    id = id, modelName = name, file3mf = r.gcode3mfPath ?: r.gcodePath, gcode = r.gcodePath,
                    printSeconds = r.printSeconds, weightGrams = r.weightGrams, filamentMm = r.filamentMm, layers = r.layers,
                    process = process.name, filament = presets.joinToString(", ") { it.name }.let { if (presets.size > 1) "${presets.size} filaments: $it" else it },
                    filamentColour = choices.firstOrNull()?.colour, bedType = r.bedType,
                    // The engine's warnings about the purge tower and paths that cross, said plainly (OrcaSlicer slices on with them).
                    createdAt = System.currentTimeMillis(), warnings = r.warnings.map { SliceProblems.warning(it) ?: it } + noLayers, plate = plateIndex, preview = r.previewPath,
                    key = key, took = seconds,
                )
                // Its lines are sorted while the rest here is done: it can be turned smoothly the moment it opens.
                preview?.let(PreviewPrep::begin)
                runCatching {
                    SlicedPlate(
                        plate, process.name, s.bedType, s.overrides,
                        used.associateWith { e -> s.filaments.getOrNull(e - 1) ?: s.filament }.mapNotNull { (e, f) -> f?.let { e to it } }.toMap(),
                        designer = s.designer.filter { (k, v) -> s.overrides[k] == v },
                    ).keep(out)
                }.onFailure { Log.w(TAG, "keeping the plate with its slice", it) }
                // The plate's picture (the Files tab): drawn here, before the slice is listed, and
                // put into the .gcode.3mf afterwards, for the printer's screen.
                val parts = printable.mapNotNull { o ->
                    val mesh = editor.meshOf(o) ?: return@mapNotNull null
                    val colour = SlicePicture.colourOf(choices.getOrNull(used.indexOf(o.extruder))?.colour) ?: FilePictures.MODEL_COLOUR
                    PicturePart(mesh, o.transform(mesh), colour)
                }
                val png = SlicePicture.draw(parts, out)
                if (png != null && record.file3mf.endsWith(".3mf")) scope.launch(Dispatchers.IO) {
                    runCatching { SlicePicture.addTo3mf(File(record.file3mf), png) }.onFailure { Log.w(TAG, "plate picture into the 3mf", it) }
                }
                // The oldest of its own slices go past [MAX_SLICES]; files brought here from elsewhere never do.
                val all = listOf(record) + _state.value.slices
                val gone = all.filter { it.process.isNotEmpty() }.drop(MAX_SLICES)
                gone.forEach { old -> File(old.file3mf).parentFile?.deleteRecursively() }
                val slices = all - gone.toSet()
                writeSlices(slices)
                // The layers' own files are large: the oldest go past [PREVIEWS_KEPT], and are read from the G-code again.
                var kept = 0L
                slices.mapNotNull { it.preview?.let(::File)?.takeIf(File::isFile) }.forEachIndexed { i, file ->
                    kept += file.length()
                    if (i > 0 && kept > PREVIEWS_KEPT) file.delete()
                }
                // Something changed while it was sliced: then it's a slice in Files, not this plate's.
                val current = key == null || fingerprint(machine, plateIndex) == key
                _state.update {
                    if (!current) it.copy(slices = slices)
                    else it.copy(
                        slices = slices,
                        results = it.results + (plateIndex to record),
                        previews = if (preview != null) it.previews + (plateIndex to preview) else it.previews - plateIndex,
                    )
                }
                if (key != null) keep(key, CachedSlice(record, preview, seconds))
                // A failed slice keeps its work folder (request, engine.log, stderr.log) until the next slice.
                work.deleteRecursively()
                SliceJob.Done(record, seconds, current)
            }
            is SliceEvent.Failed -> {
                out.deleteRecursively()
                // Objects too close or too tall for printing one at a time (and the like): said plainly.
                val plain = if (event.stage != "validate") null else
                    SliceProblems.plain(event.error, rules.byObject(s), runCatching { rules.clearance(s, machine) }.logFailure(TAG, "working out the clearance").getOrNull())
                SliceJob.Failed(event.stage, plain ?: event.error)
            }
            is SliceEvent.Progress -> SliceJob.Failed("slice", "The slicer stopped early")
        }
    }

    /** A finished slice and what it took, kept for [sliceCache]. */
    private data class CachedSlice(val record: SliceRecord, val preview: Preview?, val seconds: Double)

    /**
     * The last few slices with their layers, by [SliceKey]: move a model, undo, and the slice that already ran is used
     * again. Older ones, and those from before the app was closed, are found by the key in [SliceRecord].
     */
    private val sliceCache = object : LinkedHashMap<String, CachedSlice>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedSlice>) = size > SLICE_CACHE
    }

    /** The oldest go when their layers are too much to hold: a million moves are 33 MB, and they're on the disk as well. */
    private fun keep(key: String, slice: CachedSlice) = synchronized(sliceCache) {
        sliceCache[key] = slice
        while (sliceCache.size > 1 && sliceCache.values.sumOf { it.preview?.moveCount ?: 0 } > CACHED_MOVES) sliceCache.remove(sliceCache.keys.first())
    }

    /** The engine by its size and its first bytes, which have its build's own number; the presets by their list. */
    private val engineMark: String by lazy { engine.mark() }
    private val presetsMark: String by lazy { runCatching { File(profilesDir, ".version").readText() }.logFailure(TAG, "reading the presets' version").getOrDefault("") }

    /** The [SliceKey] of a plate as it is now; null when it has nothing to print. */
    private fun fingerprint(machine: SlicerMachine, plateIndex: Int): String? {
        val s = _state.value
        val editor = plates.state.value
        val plate = editor.project.plates.getOrNull(plateIndex) ?: return null
        val printable = plate.objects.filter { it.printable }
        if (printable.isEmpty()) return null
        val process = machine.process(s.processName) ?: machine.defaultProcess
        val used = printable.map { it.extruder }.distinct().sorted()
        return SliceKey.of(
            engineMark, presetsMark, machine.file, process.file, s.bedType,
            used.map { e -> (s.filaments.getOrNull(e - 1) ?: s.filament).let { it?.preset to it?.colour } },
            s.overrides,
            printable.map { o ->
                val mesh = editor.meshOf(o) ?: return null
                SliceKey.Thing(mesh, o.transform(mesh), used.indexOf(o.extruder), o.overrides)
            },
            plate.wipeTower, s.flushVolumes, s.flushMultiplier,
        )
    }

    /** The slice there already is of a plate as it is now. Without its layers when those are still on the disk: [show] gets them. */
    private fun cached(machine: SlicerMachine, plateIndex: Int): CachedSlice? {
        val key = fingerprint(machine, plateIndex) ?: return null
        // Its files must still be there (the oldest slices are deleted), and still in the Files list.
        val record = _state.value.slices.firstOrNull { it.key == key && File(it.file3mf).isFile }
        val hit = synchronized(sliceCache) { if (record == null) { sliceCache.remove(key); null } else sliceCache[key] }
        return hit?.copy(record = record!!) ?: record?.let { CachedSlice(it, null, it.took) }
    }

    private fun show(plateIndex: Int, record: SliceRecord, preview: Preview?) {
        _state.update {
            it.copy(
                results = it.results + (plateIndex to record),
                previews = if (preview != null) it.previews + (plateIndex to preview) else it.previews - plateIndex,
            )
        }
        if (preview == null) scope.launch {
            val read = runCatching { SliceFiles.preview(record) }.onFailure { Log.w(TAG, "a kept slice's layers", it) }.getOrNull()
            if (read == null) {
                _state.update { if (it.results[plateIndex]?.id != record.id) it else it.copy(results = it.results + (plateIndex to record.copy(warnings = record.warnings + NO_LAYERS))) }
                return@launch
            }
            record.key?.let { key -> keep(key, CachedSlice(record, read, record.took)) }
            // Only if that slice is still what's shown there.
            if (_state.value.results[plateIndex]?.id != record.id) return@launch
            PreviewPrep.begin(read)
            _state.update { if (it.results[plateIndex]?.id == record.id) it.copy(previews = it.previews + (plateIndex to read)) else it }
        }
    }

    /**
     * The bar for the plate on screen, while nothing is being sliced: its slice when it has one that's still of what's on
     * it, else Slice with its plate menu, so another plate can still be sliced after one plate's slice.
     */
    private fun showPlateSlice() {
        val plate = plates.state.value.project.current
        val key = _state.value.machine?.let { fingerprint(it, plate) }
        _state.update { s ->
            val record = s.results[plate]
            when (val bar = plateBar(s.job, record, key)) {
                null -> s
                is SliceJob.Done -> s.copy(job = bar)
                // One kept under this plate's number but not of what's on it now (a plate before it deleted, say) goes.
                else -> if (record == null) s.copy(job = bar) else s.copy(job = bar, results = s.results - plate, previews = s.previews - plate)
            }
        }
        restoreFromCache()
    }

    /** The plate on screen is exactly as it was sliced before: that slice comes back, shown as done. */
    private fun restoreFromCache() {
        val s = _state.value
        val machine = s.machine ?: return
        if (s.job is SliceJob.Running) return
        val plate = plates.state.value.project.current
        if (plate in s.results) return
        val (record, preview, seconds) = cached(machine, plate) ?: return
        show(plate, record, preview)
        _state.update { it.copy(job = SliceJob.Done(record, seconds)) }
    }

    /**
     * Stop was tapped for the slicing under way: what's left of it is dropped, and the bar goes back to Slice. Set before
     * the engine is told, and read by it once it has started, so a Stop never falls between the two.
     */
    @Volatile
    private var stopAsked = false

    /** Stop (the bar's, or the notification's): the plate being sliced is ended, and no other of a Slice all begins. */
    fun cancel() {
        stopAsked = true
        _state.update { s -> (s.job as? SliceJob.Running)?.let { s.copy(job = it.copy(text = "Stopping…")) } ?: s }
        engine.cancel()
    }

    /** Why the last model couldn't be opened was shown. */
    fun problemShown() = plates.problemShown()

    fun dismissResult() = _state.update { it.copy(job = it.settled) }

    /**
     * Deletes a model from the phone (the Files tab). One still on a plate is kept (false): its
     * file is what the plate's object is read from.
     */
    fun forgetModel(model: SlicerModel): Boolean {
        val onPlates = plates.state.value.project.plates.flatMap { p -> p.objects.map { it.source.substringBefore('#') } }.toSet()
        if (model.id in onPlates) return false
        plates.forget(model.id)
        File(model.path).parentFile?.deleteRecursively()
        val keep = _state.value.recent.filterNot { it.id == model.id }
        writeModels(keep)
        _state.update { it.copy(recent = keep, model = it.model?.takeUnless { m -> m.id == model.id }) }
        return true
    }

    fun forget(record: SliceRecord) {
        File(record.file3mf).parentFile?.deleteRecursively()
        val slices = _state.value.slices.filterNot { it.id == record.id }
        writeSlices(slices)
        // Nor is it offered any more where it was sliced.
        _state.update { s ->
            val plates = s.results.filterValues { it.id == record.id }.keys
            s.copy(
                slices = slices, results = s.results - plates, previews = s.previews - plates,
                job = if ((s.job as? SliceJob.Done)?.record?.id == record.id) SliceJob.Idle else s.job,
            )
        }
    }

    private fun readSlices(): List<SliceRecord> = runCatching {
        val array = JSONArray(File(root, "slices.json").readText())
        (0 until array.length()).map { i ->
            val o = array.getJSONObject(i)
            SliceRecord(
                id = o.getString("id"), modelName = o.getString("model"), file3mf = o.getString("file"), gcode = o.optString("gcode"),
                printSeconds = o.optLong("seconds"), weightGrams = o.optDouble("grams"), filamentMm = o.optDouble("mm"),
                layers = o.optInt("layers"), process = o.optString("process"), filament = o.optString("filament"),
                filamentColour = o.optString("colour").takeIf { it.isNotEmpty() }, bedType = o.optString("bed"),
                createdAt = o.optLong("created"), savedAs = o.optString("saved").takeIf { it.isNotEmpty() },
                plate = o.optInt("plate"), preview = o.optString("preview").takeIf { it.isNotEmpty() },
                warnings = o.optJSONArray("warnings")?.let { w -> (0 until w.length()).map(w::getString) }.orEmpty(),
                key = o.optString("key").takeIf { it.isNotEmpty() }, took = o.optDouble("took", 0.0),
            )
        }.filter { File(it.file3mf).isFile }
    }.logFailure(TAG, "reading the slice list").getOrDefault(emptyList())

    private fun writeSlices(slices: List<SliceRecord>) {
        root.mkdirs()
        val array = JSONArray()
        slices.forEach { r ->
            array.put(
                JSONObject().put("id", r.id).put("model", r.modelName).put("file", r.file3mf).put("gcode", r.gcode)
                    .put("seconds", r.printSeconds).put("grams", r.weightGrams).put("mm", r.filamentMm).put("layers", r.layers)
                    .put("process", r.process).put("filament", r.filament).put("colour", r.filamentColour.orEmpty())
                    .put("bed", r.bedType).put("created", r.createdAt).put("saved", r.savedAs.orEmpty())
                    .put("plate", r.plate).put("preview", r.preview.orEmpty())
                    .put("warnings", JSONArray(r.warnings)).put("key", r.key.orEmpty()).put("took", r.took),
            )
        }
        File(root, "slices.json").writeText(array.toString())
    }

    // --- Saving -----------------------------------------------------------------------------

    /** The folder picked the first time: a visible folder, set by the user. */
    val folder: Uri? get() = prefs.getString(KEY_FOLDER, null)?.let(Uri::parse)

    fun setFolder(tree: Uri, name: String) {
        prefs.edit().putString(KEY_FOLDER, tree.toString()).putString(KEY_FOLDER_NAME, name).apply()
        _state.update { it.copy(folderName = name) }
    }

    /** Copies a slice into <folder>/Slices. Returns the saved name, or throws with a reason. */
    fun save(record: SliceRecord): String {
        val tree = folder ?: error("No folder picked yet")
        if (!File(record.file3mf).isFile) error("The slice isn't on this phone any more")
        val resolver = app.contentResolver
        val rootDoc = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val slicesDoc = findChild(tree, rootDoc, "Slices")
            ?: DocumentsContract.createDocument(resolver, rootDoc, DocumentsContract.Document.MIME_TYPE_DIR, "Slices")
            ?: error("The Slices folder couldn't be made")
        val doc = DocumentsContract.createDocument(resolver, slicesDoc, "application/octet-stream", record.fileName)
            ?: error("The file couldn't be made")
        resolver.openOutputStream(doc)?.use { out -> File(record.file3mf).inputStream().use { it.copyTo(out) } }
            ?: error("The file couldn't be written")
        val name = DocumentsContract.getDocumentId(doc).substringAfterLast('/')
        val saved = record.copy(savedAs = "Slices/$name")
        val slices = _state.value.slices.map { if (it.id == record.id) saved else it }
        writeSlices(slices)
        _state.update { s ->
            s.copy(slices = slices, job = (s.job as? SliceJob.Done)?.takeIf { it.record.id == record.id }?.copy(record = saved) ?: s.job)
        }
        return saved.savedAs!!
    }

    private fun findChild(tree: Uri, parent: Uri, name: String): Uri? {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getDocumentId(parent))
        app.contentResolver.query(
            children,
            arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE),
            null, null, null,
        )?.use { c ->
            while (c.moveToNext()) {
                if (c.getString(1) == name && c.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR) {
                    return DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0))
                }
            }
        }
        return null
    }

    companion object {
        /** How a shape's model is told from a file's. */
        const val SHAPE = "shape-"
        private const val JOINED = ", joined"
        private const val TAG = "OrcaSlicer"
        /** A purge tower that took this long to work out is written in the log (the main thread waits for it). */
        private const val SLOW_TOWER_MS = 30L
        private const val KEY_PROCESS = "process"
        private const val KEY_MODEL = "model"
        private const val KEY_BED = "bed"
        private const val KEY_FOLDER = "folder"
        private const val KEY_FOLDER_NAME = "folder_name"
        /** Beside a model taken from MakerWorld: the model's number there, for Files' way back to its page. */
        private const val MAKERWORLD_NOTE = "makerworld.txt"

        /** Where a file taken from MakerWorld came from: the model's number there, its designer and its licence. */
        data class MakerWorldNote(val id: Long?, val designer: String?, val licence: String?) {
            /** Files' line about it: "From MakerWorld · by Maker 05 · BY-NC-SA". */
            val line: String get() = listOfNotNull("From MakerWorld", designer?.let { "by $it" }, licence).joinToString(" · ")
        }

        private val mwNotes = java.util.concurrent.ConcurrentHashMap<String, java.util.Optional<MakerWorldNote>>()

        /** What a kept model or slice ([path], its file) says about MakerWorld; null when it wasn't taken from there. */
        fun makerWorldOf(path: String): MakerWorldNote? = mwNotes.getOrPut(path) {
            java.util.Optional.ofNullable(runCatching {
                File(File(path).parentFile, MAKERWORLD_NOTE).takeIf { it.isFile }?.readLines()?.let { l ->
                    MakerWorldNote(l.getOrNull(0)?.trim()?.toLongOrNull(), l.getOrNull(1)?.trim()?.ifEmpty { null }, l.getOrNull(2)?.trim()?.ifEmpty { null })
                }
            }.logFailure(TAG, "reading a model's MakerWorld note").getOrNull())
        }.orElse(null)

        fun makerWorldIdOf(path: String): Long? = makerWorldOf(path)?.id

        private fun noteMakerWorld(path: String, note: MakerWorldNote?) {
            if (note == null || note.id == null && note.designer == null) return
            runCatching {
                File(File(path).parentFile, MAKERWORLD_NOTE).writeText(listOf(note.id?.toString().orEmpty(), note.designer.orEmpty(), note.licence.orEmpty()).joinToString("\n"))
            }.logFailure(TAG, "keeping a model's MakerWorld note")
            mwNotes.clear()
        }

        /** Beside a model: its designer's settings, worked out once ([designerOf]). */
        private const val DESIGNER = "designer.json"
        private const val MAIN_MODEL = "3D/3dmodel.model"
        private const val PROJECT_SETTINGS = "Metadata/project_settings.config"
        private const val MAX_SLICES = 30
        /** Slices kept for undo (each holds its preview's moves in memory). */
        private const val SLICE_CACHE = 4
        const val NO_LAYERS = "Too big to preview here. Still fine to print."
        private const val CACHED_MOVES = 800_000
        /** A preview.bin of 800,000 moves. */
        private const val BIG_PREVIEW = 26_000_000L
        private const val PREVIEWS_KEPT = 600_000_000L

        enum class Kind { MODEL, GCODE }

        /** A zip of models: opened by unpacking ([openZip]), not a kind of its own. */
        fun isZip(name: String): Boolean = name.endsWith(".zip", ignoreCase = true)

        /**
         * A zip's models in order, each with the bare file name it's kept under (never a folder, so nothing lands outside
         * the app's own: "../x.stl" is "x.stl"), and how many STEP files it holds. Folders, dot files and macOS's
         * `__MACOSX` copies are skipped, as is anything that isn't an STL, OBJ or 3MF.
         */
        internal fun zipModelEntries(z: java.util.zip.ZipFile): Pair<List<Pair<java.util.zip.ZipEntry, String>>, Int> {
            var steps = 0
            val out = ArrayList<Pair<java.util.zip.ZipEntry, String>>()
            for (e in z.entries().asSequence()) {
                if (e.isDirectory) continue
                val path = e.name.replace('\\', '/')
                val base = path.substringAfterLast('/')
                if (base.isEmpty() || base.startsWith(".") || path.startsWith("__MACOSX/") || "/__MACOSX/" in path) continue
                val ext = base.substringAfterLast('.', "").lowercase()
                if (ext == "step" || ext == "stp") { steps++; continue }
                if (kindOf(base) == null) continue
                out += e to base
            }
            return out to steps
        }

        /** Copies [input] to [out] with [already] bytes counted so far; past [cap] it stops with [tooBig]'s words. */
        internal fun copyCapped(input: java.io.InputStream, out: java.io.OutputStream, already: Long, cap: Long, tooBig: () -> String): Long {
            var total = already
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                total += n
                if (total > cap) throw IllegalStateException(tooBig())
                out.write(buffer, 0, n)
            }
            return total
        }
        private const val MAX_ZIP_PARTS = 60
        private const val MAX_ZIP_BYTES = 1500L shl 20

        /** What a file called [name] is to the Slicer; null when it's nothing it can open. */
        fun kindOf(name: String): Kind? = when (name.substringAfterLast('.', "").lowercase()) {
            "stl", "obj", "3mf" -> Kind.MODEL
            "gcode" -> Kind.GCODE
            else -> null
        }

        /** The Simple view: quality, infill, supports and brim, walls and shells. */
        val SIMPLE_KEYS = listOf(
            "layer_height", "sparse_infill_density", "sparse_infill_pattern", "enable_support", "support_type",
            "support_on_build_plate_only", "brim_type", "wall_loops", "top_shell_layers", "bottom_shell_layers",
            // One object at a time or all together: a plate setting, with Arrange's spacing following it.
            "print_sequence",
        )

        /** A file name any phone takes, at most 80 long; a long one loses its middle, never its ending. */
        fun safeName(name: String): String {
            val safe = name.map { if (it.isLetterOrDigit() || it in " ._-()") it else '_' }.joinToString("").trim().ifEmpty { "model" }
            if (safe.length <= 80) return safe
            val ending = Regex("(\\.gcode)?\\.[A-Za-z0-9]{1,6}$").find(safe)?.value.orEmpty()
            return safe.dropLast(ending.length).take(80 - ending.length).trimEnd() + ending
        }
    }
}

/**
 * The phone has no way to paint supports, and a manual support type supports only painted spots, so it
 * would print none: the choice is gone from the app, and one already set
 * (an object from before, a saved project) slices as its automatic twin.
 */
internal fun withoutManualSupports(settings: Map<String, String>): Map<String, String> {
    val type = settings["support_type"] ?: return settings
    return if (type.endsWith("(manual)")) settings + ("support_type" to autoSupportType(type)) else settings
}

/** "tree(manual)" to "tree(auto)"; anything else as it is. */
internal fun autoSupportType(type: String): String = type.replace("(manual)", "(auto)")

/** At most the first [max] bytes of [input] (InputStream.readNBytes is Android 13 and later). */
internal fun readAtMost(input: java.io.InputStream, max: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buf = ByteArray(16 * 1024)
    while (out.size() < max) {
        val n = input.read(buf, 0, minOf(buf.size, max - out.size()))
        if (n < 0) break
        out.write(buf, 0, n)
    }
    return out.toByteArray()
}

/** The same name and the same contents. */
internal fun sameFile(a: File, b: File): Boolean {
    if (a.name != b.name || !a.isFile || a.length() != b.length()) return false
    a.inputStream().buffered().use { x ->
        b.inputStream().buffered().use { y ->
            while (true) {
                val byte = x.read()
                if (byte != y.read()) return false
                if (byte < 0) return true
            }
        }
    }
}
