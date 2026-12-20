package dev.skye.orcahandy.core.slicer.scene

import kotlin.concurrent.Volatile

/**
 * One object on a plate. Its mesh stays as read from [source]; [position] is where the centre of
 * the raw mesh's bounding box goes on the plate in X and Y, and the object rests on the bed (Orca's
 * "drop to bed") unless it's [raised]: to be joined to another at that height.
 */
data class PlateObject(
    val id: Long,
    val name: String,
    /** The model file's key, opaque here. */
    val source: String,
    val position: Vec2,
    val rotation: Quat = Quat.IDENTITY,
    val scale: Vec3 = Vec3(1f, 1f, 1f),
    /** 1-based, into the project's filaments. */
    val extruder: Int = 1,
    /** Orca's per-object settings, Orca's keys and text values. */
    val overrides: Map<String, String> = emptyMap(),
    val printable: Boolean = true,
    /** How far its lowest point is over the bed, in mm. */
    val raised: Float = 0f,
) {
    // The last transform worked out, for the same mesh (objects are immutable, so it stays right).
    @Volatile private var cached: Pair<Mesh, Mat4>? = null

    /**
     * The model's placement on the plate: T(position.x, position.y, lift) · R · S · T(−rawCenter),
     * with lift so the lowest transformed vertex is at z = [raised]. Column major, applied to the file's
     * vertices (the engine request's `transform`).
     */
    fun transform(mesh: Mesh): Mat4 {
        cached?.let { (m, t) -> if (m === mesh) return t }
        val c = mesh.bounds.center
        val local = Mat4.rotation(rotation) * Mat4.scale(scale.x, scale.y, scale.z) * Mat4.translation(-c.x, -c.y, -c.z)
        val lift = raised - mesh.lowestZ(local)
        val t = Mat4.translation(position.x, position.y, lift) * local
        cached = mesh to t
        return t
    }

    /** The object's outline on the plate (counter-clockwise). */
    fun footprint(mesh: Mesh): List<Vec2> = mesh.footprint(transform(mesh))

    /** Its box on the plate. */
    fun bounds(mesh: Mesh): Box3 = mesh.transformedBounds(transform(mesh))

    /** How high it reaches over the plate. */
    fun height(mesh: Mesh): Float = bounds(mesh).max.z

    /** Turned by [q] about the plate's axes, around its own centre. */
    fun rotatedBy(q: Quat): PlateObject = copy(rotation = (q * rotation).normalized())

    fun movedTo(p: Vec2): PlateObject = copy(position = p)
}

/** One plate: its objects and, when it uses more than one spool, the prime tower's corner. */
data class Plate(val objects: List<PlateObject> = emptyList(), val wipeTower: Vec2? = null) {
    fun objectById(id: Long): PlateObject? = objects.firstOrNull { it.id == id }

    /** The spools (1-based extruders) the printable objects use, in order. */
    fun extrudersUsed(): List<Int> = objects.filter { it.printable }.map { it.extruder }.distinct().sorted()
}

/** Every plate of the project and which one is shown. */
data class PlateProject(val plates: List<Plate> = listOf(Plate()), val current: Int = 0) {
    init {
        require(plates.isNotEmpty()) { "A project has at least one plate" }
        require(current in plates.indices) { "Plate $current doesn't exist (${plates.size} plates)" }
    }

    fun currentPlate(): Plate = plates[current]

    /** [plate] at [index]; an index one past the end adds it as a new plate. */
    fun withPlate(index: Int, plate: Plate): PlateProject = when (index) {
        in plates.indices -> copy(plates = plates.toMutableList().also { it[index] = plate })
        plates.size -> copy(plates = plates + plate)
        else -> throw IndexOutOfBoundsException("Plate $index doesn't exist (${plates.size} plates)")
    }

    /** [o] in place of the object with its id, on whichever plate holds it; a new id goes on the current plate. */
    fun withObject(o: PlateObject): PlateProject {
        val p = plateOf(o.id)
        if (p < 0) return withPlate(current, currentPlate().let { it.copy(objects = it.objects + o) })
        val plate = plates[p]
        return withPlate(p, plate.copy(objects = plate.objects.map { if (it.id == o.id) o else it }))
    }

    /** The project without the object [id] (unchanged if there is none). */
    fun withoutObject(id: Long): PlateProject {
        val p = plateOf(id)
        if (p < 0) return this
        val plate = plates[p]
        return withPlate(p, plate.copy(objects = plate.objects.filter { it.id != id }))
    }

    /** The project with plate [index] removed (the last plate stays, emptied). */
    fun withoutPlate(index: Int): PlateProject {
        if (plates.size == 1) return PlateProject(listOf(Plate()), 0)
        val rest = plates.filterIndexed { i, _ -> i != index }
        val cur = when {
            current > index -> current - 1
            current >= rest.size -> rest.size - 1
            else -> current
        }
        return PlateProject(rest, cur)
    }

    fun withCurrent(index: Int): PlateProject = copy(current = index.coerceIn(plates.indices))

    /** The plate holding object [id], or -1. */
    fun plateOf(id: Long): Int = plates.indexOfFirst { plate -> plate.objects.any { it.id == id } }

    fun objectById(id: Long): PlateObject? = plates.firstNotNullOfOrNull { it.objectById(id) }

    /** An id no object has (one more than the largest). */
    fun nextId(): Long = (plates.flatMap { it.objects }.maxOfOrNull { it.id } ?: 0L) + 1L
}

/**
 * Undo and redo over immutable states. [push] adds a step and drops anything that could be
 * redone; [replace] changes the current state without a new step (live drags: push once when the
 * drag starts, replace while it moves). At most [limit] states are kept, the oldest go first.
 * Not thread-safe: use it from one thread.
 */
class History<T>(initial: T, val limit: Int = 100) {
    init {
        require(limit >= 1) { "History needs room for at least one state" }
    }

    private val states = ArrayList<T>().apply { add(initial) }
    private var index = 0

    val current: T get() = states[index]
    val canUndo: Boolean get() = index > 0
    val canRedo: Boolean get() = index < states.size - 1

    /** How many undo steps there are. */
    val undoCount: Int get() = index

    fun push(state: T) {
        while (states.size > index + 1) states.removeAt(states.size - 1)
        states.add(state)
        index++
        while (states.size > limit) {
            states.removeAt(0)
            index--
        }
    }

    fun replace(state: T) {
        states[index] = state
    }

    /** Every state, also the ones undo and redo go to. */
    val all: List<T> get() = states

    fun changeAll(change: (T) -> T) {
        for (i in states.indices) states[i] = change(states[i])
    }

    /** Forgets the steps that are [gone]; the current state always stays. */
    fun drop(gone: (T) -> Boolean) {
        val before = states.take(index).filterNot(gone)
        val after = states.drop(index + 1).filterNot(gone)
        val now = current
        states.clear()
        states += before
        states += now
        states += after
        index = before.size
    }

    /** Steps back (if it can) and returns the state now current. */
    fun undo(): T {
        if (canUndo) index--
        return current
    }

    /** Steps forward (if it can) and returns the state now current. */
    fun redo(): T {
        if (canRedo) index++
        return current
    }
}
