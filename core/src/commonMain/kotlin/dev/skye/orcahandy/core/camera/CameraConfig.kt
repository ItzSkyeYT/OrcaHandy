package dev.skye.orcahandy.core.camera

import dev.skye.orcahandy.core.GatewayProtocolException
import dev.skye.orcahandy.core.JsonValue
import dev.skye.orcahandy.core.StrictJsonParser
import dev.skye.orcahandy.core.render

/**
 * A camera the user added besides a printer's built-in one.
 *
 * The password is a secret: it lives in the encrypted store and in memory while
 * connecting, and [toString] never prints it (or the address, which can carry a
 * token). A camera belongs to a group ([groupId]) or to one printer
 * ([printerId]), never both.
 */
data class CustomCamera(
    val id: String,
    val name: String,
    val kind: CameraKind,
    val url: String,
    val username: String = "",
    val password: String = "",
    /** The user accepted this camera's own (self-signed) certificate for rtsps:// or https://. */
    val trustSelfSigned: Boolean = false,
    val groupId: String? = null,
    val printerId: String? = null,
    /**
     * An OrcaHandy Cam's whole pairing code as scanned: its other addresses, its remote room's relays
     * and its TURN relay, for watching it away from home. Empty for other cameras and older pairings.
     */
    val pairing: String = "",
    /** An OrcaHandy Cam's motion alerts on this phone (#45): off until turned on, per Cam. */
    val motionAlerts: Boolean = false,
    /** How sensitive its motion alerts are: "low", "normal" (the default) or "high". */
    val motionSensitivity: String = "normal",
    /** When they are on; null: always. */
    val motionSchedule: AlertSchedule? = null,
    /**
     * Whether its printer's timelapses also come from this camera (it faces the print bed). Null:
     * the default, on for an OrcaHandy Cam linked to a printer, off for other cameras ([usedForTimelapses]).
     */
    val useForTimelapses: Boolean? = null,
) {
    /** True when recording a clip makes sense: only H.264 streams are recorded. */
    val canRecord: Boolean get() = kind == CameraKind.RTSP

    /** Whether a timelapse can come from it at all: one printer's camera that gives pictures (not HLS). */
    val canTimelapse: Boolean get() = printerId != null && kind != CameraKind.HLS

    /** Whether its printer's timelapses come from it too; [isCam]: it is an OrcaHandy Cam. */
    fun usedForTimelapses(isCam: Boolean): Boolean = canTimelapse && (useForTimelapses ?: (isCam && printerId != null))

    override fun toString(): String = "CustomCamera(id=$id, kind=$kind, url=<redacted>, password=<redacted>)"
}

data class CameraGroup(val id: String, val name: String)

/** What one printer shows: which shared groups, and which camera opens first. */
data class PrinterCameraPrefs(
    val printerId: String,
    val groupIds: List<String> = emptyList(),
    /** [CameraConfig.BUILT_IN] or null for the printer's own camera, otherwise a custom camera's id. */
    val defaultCameraId: String? = null,
)

enum class WallLayout { CARDS, TILES }

/** How big a tile is on the wall: a third or half of a row, two thirds or a whole row, or the whole row and taller. */
enum class TileSize { SMALL, MEDIUM, LARGE }

/**
 * A named camera wall (there can be several, each arranged by hand): its own order, tile sizes and
 * hidden cameras, by [WallEntry.id]. A camera not in [order] comes after, in the default order, so a
 * new camera shows up on every wall by itself.
 */
data class CameraWall(
    val id: String,
    val name: String,
    val order: List<String> = emptyList(),
    val sizes: Map<String, TileSize> = emptyMap(),
    val hidden: Set<String> = emptySet(),
)

/** One tile of a wall: what it shows, how big, and whether it is hidden (shown only while arranging). */
data class WallTile(val entry: WallEntry, val size: TileSize, val hidden: Boolean)

/** Everything about extra cameras: groups, cameras, per-printer choices, and the wall's layout. */
data class CameraConfig(
    val groups: List<CameraGroup> = emptyList(),
    val cameras: List<CustomCamera> = emptyList(),
    val printers: Map<String, PrinterCameraPrefs> = emptyMap(),
    val wallLayout: WallLayout = WallLayout.CARDS,
    /** Wall sections left out, as [sectionKey] values. */
    val wallHidden: Set<String> = emptySet(),
    /** The walls; there is always at least the default one. */
    val walls: List<CameraWall> = listOf(CameraWall(DEFAULT_WALL, "All cameras")),
    val currentWall: String = DEFAULT_WALL,
    /** OrcaHandy's TURN relay for OrcaHandy Cams away from home (also handed to each Cam), or null. */
    val turnRelay: TurnRelay? = null,
) {
    fun camera(id: String): CustomCamera? = cameras.firstOrNull { it.id == id }
    fun group(id: String): CameraGroup? = groups.firstOrNull { it.id == id }
    fun camerasInGroup(groupId: String): List<CustomCamera> = cameras.filter { it.groupId == groupId }
    fun camerasOfPrinter(printerId: String): List<CustomCamera> = cameras.filter { it.printerId == printerId }
    fun prefsFor(printerId: String): PrinterCameraPrefs = printers[printerId] ?: PrinterCameraPrefs(printerId)

    // ---- changes: each returns a new config

    fun withGroup(group: CameraGroup): CameraConfig =
        if (groups.any { it.id == group.id }) copy(groups = groups.map { if (it.id == group.id) group else it }) else copy(groups = groups + group)

    /** Deleting a group deletes its cameras and takes it off every printer. */
    fun withoutGroup(id: String): CameraConfig {
        val gone = camerasInGroup(id).map { it.id }.toSet()
        return copy(
            groups = groups.filter { it.id != id },
            cameras = cameras.filter { it.groupId != id },
            printers = printers.mapValues { (_, p) -> p.copy(groupIds = p.groupIds - id, defaultCameraId = p.defaultCameraId.takeUnless { it in gone }) },
            wallHidden = wallHidden - sectionKey(group = id),
        )
    }

    /** Moves a group one place up (-1) or down (+1). */
    fun movedGroup(id: String, by: Int): CameraConfig = copy(groups = groups.movedBy({ it.id == id }, by))

    fun withCamera(camera: CustomCamera): CameraConfig {
        if (cameras.any { it.id == camera.id }) return copy(cameras = cameras.map { if (it.id == camera.id) camera else it })
        // A Cam's code scanned again (its pairing password is long and random): the camera already on the
        // phone takes the new addresses and code, and keeps its name and place, instead of a second copy.
        val same = camera.takeIf { it.pairing.isNotEmpty() && it.password.length >= 12 }?.let { new ->
            cameras.firstOrNull { it.kind == new.kind && it.username == new.username && it.password == new.password }
        }
        if (same != null) return copy(cameras = cameras.map { if (it.id == same.id) same.copy(url = camera.url, pairing = camera.pairing) else it })
        return copy(cameras = cameras + camera)
    }

    /** A printer removed from the phone takes its own cameras (and their passwords) and choices with it. */
    fun withoutPrinter(printerId: String): CameraConfig = copy(
        cameras = cameras.filter { it.printerId != printerId },
        printers = printers - printerId,
        wallHidden = wallHidden - sectionKey(printer = printerId),
    )

    /**
     * What [withoutPrinter] took out for [printerId], put back from [before] (an undo): its cameras, its
     * preferences and whether its wall section was hidden. Everything else stays as it is now.
     */
    fun withPrinterRestored(printerId: String, before: CameraConfig): CameraConfig {
        val key = sectionKey(printer = printerId)
        return copy(
            cameras = cameras + before.cameras.filter { it.printerId == printerId && cameras.none { now -> now.id == it.id } },
            printers = before.printers[printerId]?.let { printers + (printerId to it) } ?: printers,
            wallHidden = if (key in before.wallHidden) wallHidden + key else wallHidden,
        )
    }

    fun withoutCamera(id: String): CameraConfig = copy(
        cameras = cameras.filter { it.id != id },
        printers = printers.mapValues { (_, p) -> p.copy(defaultCameraId = p.defaultCameraId.takeUnless { it == id }) },
    )

    /** Moves a camera one place up (-1) or down (+1) among the cameras of its own group or printer. */
    fun movedCamera(id: String, by: Int): CameraConfig {
        val moving = camera(id) ?: return this
        val sameOwner = cameras.filter { it.groupId == moving.groupId && it.printerId == moving.printerId }
        val reordered = sameOwner.movedBy({ it.id == id }, by)
        var next = 0
        return copy(cameras = cameras.map { if (it.groupId == moving.groupId && it.printerId == moving.printerId) reordered[next++] else it })
    }

    fun withPrinterPrefs(prefs: PrinterCameraPrefs): CameraConfig = copy(printers = printers + (prefs.printerId to prefs))

    fun withWallLayout(layout: WallLayout): CameraConfig = copy(wallLayout = layout)

    fun withWallSectionShown(key: String, shown: Boolean): CameraConfig = copy(wallHidden = if (shown) wallHidden - key else wallHidden + key)

    // ---- walls

    fun wall(id: String = currentWall): CameraWall = walls.firstOrNull { it.id == id } ?: walls.first()

    fun withWall(wall: CameraWall): CameraConfig =
        if (walls.any { it.id == wall.id }) copy(walls = walls.map { if (it.id == wall.id) wall else it }) else copy(walls = walls + wall)

    /** Every wall but the default one can go; the current one then falls back to the default. */
    fun withoutWall(id: String): CameraConfig {
        if (id == DEFAULT_WALL) return this
        val rest = walls.filter { it.id != id }
        return copy(walls = rest, currentWall = if (currentWall == id) DEFAULT_WALL else currentWall)
    }

    fun withCurrentWall(id: String): CameraConfig = if (walls.any { it.id == id }) copy(currentWall = id) else this

    fun withWallOrder(wallId: String, order: List<String>): CameraConfig = withWall(wall(wallId).copy(order = order))

    fun withTileSize(wallId: String, entryId: String, size: TileSize): CameraConfig =
        wall(wallId).let { withWall(it.copy(sizes = it.sizes + (entryId to size))) }

    fun withTileHidden(wallId: String, entryId: String, hidden: Boolean): CameraConfig =
        wall(wallId).let { withWall(it.copy(hidden = if (hidden) it.hidden + entryId else it.hidden - entryId)) }

    /**
     * Every camera the wall can show, in its order: by default each printer's own camera (named
     * after the printer) and its cameras, printers first, then the groups' cameras. [printers] are
     * (id, name) pairs.
     */
    fun wallTiles(printers: List<Pair<String, String>>, wallId: String = currentWall): List<WallTile> {
        val all = ArrayList<WallEntry>()
        printers.forEach { (id, name) ->
            all += WallEntry("$id/$BUILT_IN", name, null, id)
            camerasOfPrinter(id).forEach { all += WallEntry(it.id, it.name, it, id) }
        }
        groups.forEach { group -> camerasInGroup(group.id).forEach { all += WallEntry(it.id, it.name, it, null) } }
        val wall = wall(wallId)
        val byId = all.associateBy { it.id }
        val ordered = wall.order.mapNotNull { byId[it] } + all.filter { it.id !in wall.order }
        return ordered.map { WallTile(it, wall.sizes[it.id] ?: TileSize.MEDIUM, it.id in wall.hidden) }
    }

    // ---- what to show

    /**
     * The cameras of one printer in swipe order: its built-in camera, its own
     * cameras, then the cameras of the groups it shows (in the groups' order).
     * [deck] also says which page opens first.
     */
    fun deckFor(printerId: String): Deck {
        val prefs = prefsFor(printerId)
        val entries = ArrayList<DeckEntry>()
        entries += DeckEntry(BUILT_IN, null, null)
        camerasOfPrinter(printerId).forEach { entries += DeckEntry(it.id, it, null) }
        groups.filter { it.id in prefs.groupIds }.forEach { group ->
            camerasInGroup(group.id).forEach { entries += DeckEntry(it.id, it, group.name) }
        }
        val start = entries.indexOfFirst { it.id == (prefs.defaultCameraId ?: BUILT_IN) }.coerceAtLeast(0)
        return Deck(entries, start)
    }

    /** The wall's sections, in order: groups, then printers, minus the ones the user left out. */
    fun wallSections(printers: List<Pair<String, String>>): List<WallSection> {
        val result = ArrayList<WallSection>()
        groups.forEach { group ->
            val key = sectionKey(group = group.id)
            val cams = camerasInGroup(group.id)
            if (key !in wallHidden && cams.isNotEmpty()) result += WallSection(key, group.name, cams.map { WallEntry(it.id, it.name, it, null) })
        }
        printers.forEach { (id, name) ->
            val key = sectionKey(printer = id)
            if (key in wallHidden) return@forEach
            val entries = listOf(WallEntry("$id/$BUILT_IN", "Printer camera", null, id)) +
                camerasOfPrinter(id).map { WallEntry(it.id, it.name, it, id) }
            result += WallSection(key, name, entries)
        }
        return result
    }

    companion object {
        /** The id that stands for a printer's own camera. */
        const val BUILT_IN = "builtin"

        /** The wall there always is. */
        const val DEFAULT_WALL = "all"

        fun sectionKey(group: String? = null, printer: String? = null): String = if (group != null) "group:$group" else "printer:$printer"
    }
}

/** One page of a printer's camera pager. A null [camera] is the printer's built-in one. */
data class DeckEntry(val id: String, val camera: CustomCamera?, val groupName: String?)

data class Deck(val entries: List<DeckEntry>, val startIndex: Int)

/** One block of the camera wall. [entries] with a null camera are a printer's built-in camera of [WallEntry.printerId]. */
data class WallSection(val key: String, val title: String, val entries: List<WallEntry>)

data class WallEntry(val id: String, val name: String, val camera: CustomCamera?, val printerId: String?)

private fun <T> List<T>.movedBy(match: (T) -> Boolean, by: Int): List<T> {
    val from = indexOfFirst(match)
    if (from < 0) return this
    val to = (from + by).coerceIn(0, size - 1)
    if (to == from) return this
    return toMutableList().apply { add(to, removeAt(from)) }
}

/** A TURN relay ("turn:host:port" or "turns:host:port") with its user and password. */
data class TurnRelay(val url: String, val user: String = "", val password: String = "") {
    override fun toString(): String = "TurnRelay(url=$url, user=$user, password=<redacted>)"
}

/** Strict JSON for the camera store. Only the encrypted store keeps these. */
object CameraConfigCodec {
    private fun turnFields(config: CameraConfig): Map<String, JsonValue> = config.turnRelay?.let { relay ->
        mapOf(
            "turn" to JsonValue.Obj(
                mapOf("url" to JsonValue.Str(relay.url), "user" to JsonValue.Str(relay.user), "password" to JsonValue.Str(relay.password)),
            ),
        )
    }.orEmpty()

    private const val VERSION = 1L

    private fun f(root: Map<String, JsonValue>, name: String): String? = (root[name] as? JsonValue.Str)?.value

    fun encode(config: CameraConfig): String = JsonValue.Obj(
        turnFields(config) + mapOf(
            "v" to JsonValue.Num(VERSION.toString()),
            "wall_layout" to JsonValue.Str(config.wallLayout.name),
            "wall_hidden" to JsonValue.Arr(config.wallHidden.sorted().map { JsonValue.Str(it) }),
            "current_wall" to JsonValue.Str(config.currentWall),
            "walls" to JsonValue.Arr(
                config.walls.map { w ->
                    JsonValue.Obj(
                        mapOf(
                            "id" to JsonValue.Str(w.id),
                            "name" to JsonValue.Str(w.name),
                            "order" to JsonValue.Arr(w.order.map { JsonValue.Str(it) }),
                            "sizes" to JsonValue.Obj(w.sizes.mapValues { JsonValue.Str(it.value.name) }),
                            "hidden" to JsonValue.Arr(w.hidden.sorted().map { JsonValue.Str(it) }),
                        ),
                    )
                },
            ),
            "groups" to JsonValue.Arr(
                config.groups.map { JsonValue.Obj(mapOf("id" to JsonValue.Str(it.id), "name" to JsonValue.Str(it.name))) },
            ),
            "cameras" to JsonValue.Arr(config.cameras.map(::camera)),
            "printers" to JsonValue.Arr(
                config.printers.values.map { p ->
                    JsonValue.Obj(
                        buildMap {
                            put("printer", JsonValue.Str(p.printerId))
                            put("groups", JsonValue.Arr(p.groupIds.map { JsonValue.Str(it) }))
                            p.defaultCameraId?.let { put("default", JsonValue.Str(it)) }
                        },
                    )
                },
            ),
        ),
    ).render()

    private fun camera(c: CustomCamera) = JsonValue.Obj(
        buildMap {
            put("id", JsonValue.Str(c.id))
            put("name", JsonValue.Str(c.name))
            put("kind", JsonValue.Str(c.kind.name))
            put("url", JsonValue.Str(c.url))
            put("user", JsonValue.Str(c.username))
            put("password", JsonValue.Str(c.password))
            put("trust", JsonValue.Bool(c.trustSelfSigned))
            c.groupId?.let { put("group", JsonValue.Str(it)) }
            c.printerId?.let { put("printer", JsonValue.Str(it)) }
            if (c.pairing.isNotEmpty()) put("pairing", JsonValue.Str(c.pairing))
            if (c.motionAlerts) put("motion_alerts", JsonValue.Bool(true))
            if (c.motionSensitivity != "normal") put("motion_sensitivity", JsonValue.Str(c.motionSensitivity))
            c.motionSchedule?.let { put("motion_schedule", JsonValue.Str(it.key)) }
            c.useForTimelapses?.let { put("timelapse", JsonValue.Bool(it)) }
        },
    )

    fun decode(json: String): CameraConfig {
        val root = (StrictJsonParser.parse(json, maxDepth = 6) as? JsonValue.Obj)?.fields
            ?: throw GatewayProtocolException("camera record is not an object")
        if ((root["v"] as? JsonValue.Num)?.asLongOrNull() != VERSION) throw GatewayProtocolException("unknown camera record version")
        fun objects(name: String): List<Map<String, JsonValue>> =
            (root[name] as? JsonValue.Arr)?.items?.mapNotNull { (it as? JsonValue.Obj)?.fields }.orEmpty()
        fun Map<String, JsonValue>.string(name: String): String? = (this[name] as? JsonValue.Str)?.value
        val groups = objects("groups").mapNotNull { f -> CameraGroup(f.string("id") ?: return@mapNotNull null, f.string("name") ?: "Group") }
        val cameras = objects("cameras").mapNotNull { f ->
            val kind = CameraKind.entries.firstOrNull { it.name == f.string("kind") } ?: return@mapNotNull null
            CustomCamera(
                id = f.string("id") ?: return@mapNotNull null,
                name = f.string("name") ?: "Camera",
                kind = kind,
                url = f.string("url") ?: return@mapNotNull null,
                username = f.string("user").orEmpty(),
                password = f.string("password").orEmpty(),
                trustSelfSigned = (f["trust"] as? JsonValue.Bool)?.value ?: false,
                groupId = f.string("group"),
                printerId = f.string("printer"),
                pairing = f.string("pairing").orEmpty(),
                motionAlerts = (f["motion_alerts"] as? JsonValue.Bool)?.value ?: false,
                motionSensitivity = f.string("motion_sensitivity")?.takeIf { it in MOTION_SENSITIVITIES } ?: "normal",
                motionSchedule = AlertSchedule.fromKey(f.string("motion_schedule")),
                useForTimelapses = (f["timelapse"] as? JsonValue.Bool)?.value,
            )
        }
        val printers = objects("printers").mapNotNull { f ->
            val id = f.string("printer") ?: return@mapNotNull null
            PrinterCameraPrefs(
                printerId = id,
                groupIds = (f["groups"] as? JsonValue.Arr)?.items?.mapNotNull { (it as? JsonValue.Str)?.value }.orEmpty(),
                defaultCameraId = f.string("default"),
            )
        }.associateBy { it.printerId }
        fun strings(value: JsonValue?): List<String> = (value as? JsonValue.Arr)?.items?.mapNotNull { (it as? JsonValue.Str)?.value }.orEmpty()
        val walls = objects("walls").mapNotNull { f ->
            CameraWall(
                id = f.string("id") ?: return@mapNotNull null,
                name = f.string("name") ?: "Wall",
                order = strings(f["order"]),
                sizes = (f["sizes"] as? JsonValue.Obj)?.fields.orEmpty().mapNotNull { (key, value) ->
                    TileSize.entries.firstOrNull { it.name == (value as? JsonValue.Str)?.value }?.let { key to it }
                }.toMap(),
                hidden = strings(f["hidden"]).toSet(),
            )
        }.distinctBy { it.id }.let { list ->
            // The default wall is always there, first.
            if (list.any { it.id == CameraConfig.DEFAULT_WALL }) list.sortedBy { if (it.id == CameraConfig.DEFAULT_WALL) 0 else 1 }
            else listOf(CameraWall(CameraConfig.DEFAULT_WALL, "All cameras")) + list
        }
        return CameraConfig(
            groups = groups,
            cameras = cameras,
            printers = printers,
            walls = walls,
            currentWall = f(root, "current_wall")?.takeIf { id -> walls.any { it.id == id } } ?: CameraConfig.DEFAULT_WALL,
            wallLayout = WallLayout.entries.firstOrNull { it.name == (root["wall_layout"] as? JsonValue.Str)?.value } ?: WallLayout.CARDS,
            wallHidden = (root["wall_hidden"] as? JsonValue.Arr)?.items?.mapNotNull { (it as? JsonValue.Str)?.value }?.toSet().orEmpty(),
            turnRelay = (root["turn"] as? JsonValue.Obj)?.fields?.let { t ->
                t.string("url")?.takeIf { it.isNotEmpty() }?.let { url -> TurnRelay(url, t.string("user").orEmpty(), t.string("password").orEmpty()) }
            },
        )
    }
}

/** The motion alerts' sensitivities a Cam understands, as the phone sends them. */
val MOTION_SENSITIVITIES = listOf("low", "normal", "high")
