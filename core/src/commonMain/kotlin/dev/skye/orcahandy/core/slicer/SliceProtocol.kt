package dev.skye.orcahandy.core.slicer

import dev.skye.orcahandy.core.JsonValue
import dev.skye.orcahandy.core.exactPlain
import dev.skye.orcahandy.core.hex
import dev.skye.orcahandy.core.log.logFailure
import dev.skye.orcahandy.core.StrictJsonParser

/** One object of a version 2 request: its file, its place on the plate (column-major 4x4), its spool and settings. */
data class SliceObject(
    val model: String,
    val name: String,
    val transform: FloatArray,
    /** 1-based, into [SliceRequest.filaments]. */
    val extruder: Int = 1,
    val overrides: Map<String, String> = emptyMap(),
) {
    override fun equals(other: Any?): Boolean = other is SliceObject && model == other.model && name == other.name &&
        transform.contentEquals(other.transform) && extruder == other.extruder && overrides == other.overrides
    override fun hashCode(): Int = (model.hashCode() * 31 + name.hashCode()) * 31 + transform.contentHashCode()
}

/** One filament of a version 2 request. */
data class SliceFilament(val preset: String, val colour: String?, val bambuId: String?)

/**
 * What the phone asks the slicing engine (native/slicer/orcahandy_slicer.cpp) to do, with flattened
 * presets (tools/slicer/flatten_profiles.py). Version 1: one [model], centred, one [filament].
 * Version 2: [objects] placed by the phone, each on one of [filaments].
 * [overrides] are OrcaSlicer setting keys with OrcaSlicer's own text values ("15%", "1").
 */
data class SliceRequest(
    val resourcesDir: String,
    val workDir: String,
    val machine: String,
    val process: String,
    val filament: String,
    val model: String = "",
    val outputGcode: String,
    val modelName: String? = null,
    val bedType: String? = null,
    val filamentColour: String? = null,
    /** Bambu's id for the filament ("GFA00"), written into the print file for the AMS mapping. */
    val filamentBambuId: String? = null,
    val output3mf: String? = null,
    val overrides: Map<String, String> = emptyMap(),
    val objects: List<SliceObject> = emptyList(),
    val filaments: List<SliceFilament> = emptyList(),
    /** The prime tower's corner on the plate, mm. */
    val wipeTower: Pair<Float, Float>? = null,
    /** n × n, row = from, column = to, mm³. */
    val flushVolumes: List<Float>? = null,
    val flushMultiplier: Float? = null,
    val outputPreview: String? = null,
) {
    fun toJson(): String = buildString {
        append('{')
        field("resources_dir", resourcesDir)
        field("work_dir", workDir)
        field("machine", machine)
        field("process", process)
        field("filament", filament)
        field("model", model)
        field("output_gcode", outputGcode)
        modelName?.let { field("model_name", it) }
        bedType?.let { field("bed_type", it) }
        filamentColour?.let { field("filament_colour", it) }
        filamentBambuId?.takeIf { it.isNotEmpty() }?.let { field("filament_bambu_id", it) }
        output3mf?.let { field("output_3mf", it) }
        if (overrides.isNotEmpty()) {
            append(quote("overrides")).append(':').append(map(overrides)).append(',')
        }
        if (objects.isNotEmpty()) {
            append(quote("objects")).append(":[")
            append(
                objects.joinToString(",") { o ->
                    "{" + quote("model") + ":" + quote(o.model) + "," + quote("name") + ":" + quote(o.name) + "," +
                        quote("transform") + ":[" + o.transform.joinToString(",") { number(it) } + "]," +
                        quote("extruder") + ":" + o.extruder + "," + quote("overrides") + ":" + map(o.overrides) + "}"
                },
            )
            append("],")
        }
        if (filaments.isNotEmpty()) {
            append(quote("filaments")).append(":[")
            append(
                filaments.joinToString(",") { f ->
                    buildString {
                        append('{').append(quote("preset")).append(':').append(quote(f.preset))
                        f.colour?.let { append(',').append(quote("colour")).append(':').append(quote(it)) }
                        f.bambuId?.takeIf { it.isNotEmpty() }?.let { append(',').append(quote("bambu_id")).append(':').append(quote(it)) }
                        append('}')
                    }
                },
            )
            append("],")
        }
        wipeTower?.let { (x, y) -> append(quote("wipe_tower")).append(":{\"x\":").append(number(x)).append(",\"y\":").append(number(y)).append("},") }
        flushVolumes?.let { v -> append(quote("flush_volumes")).append(":[").append(v.joinToString(",") { number(it) }).append("],") }
        flushMultiplier?.let { append(quote("flush_multiplier")).append(':').append(number(it)).append(',') }
        outputPreview?.let { field("output_preview", it) }
        if (endsWith(',')) setLength(length - 1)
        append('}')
    }

    private fun StringBuilder.field(key: String, value: String) {
        append(quote(key)).append(':').append(quote(value)).append(',')
    }

    private fun map(m: Map<String, String>): String = m.entries.joinToString(",", "{", "}") { (k, v) -> quote(k) + ":" + quote(v) }

    /** A JSON number: never NaN or "1.0E-5". */
    private fun number(f: Float): String = if (f.isFinite()) f.toDouble().exactPlain(6) else "0"
}

/** How much of one filament a slice uses. */
data class FilamentUse(val index: Int, val weightGrams: Double, val lengthMm: Double)

/** A finished slice, as the engine reports it. */
data class SliceResult(
    val gcodePath: String,
    val gcode3mfPath: String?,
    val printSeconds: Long,
    val weightGrams: Double,
    val filamentMm: Double,
    val layers: Int,
    val supportUsed: Boolean,
    val bedType: String,
    val warnings: List<String>,
    val previewPath: String? = null,
    val filamentsUsed: List<FilamentUse> = emptyList(),
)

sealed interface SliceEvent {
    data class Progress(val percent: Int, val text: String) : SliceEvent
    data class Done(val result: SliceResult) : SliceEvent
    data class Failed(val stage: String, val error: String) : SliceEvent
}

object SliceProtocol {
    /** One line of the engine's output, or null for anything that isn't one of its events. */
    fun parseLine(line: String): SliceEvent? {
        val trimmed = line.trim()
        if (!trimmed.startsWith("{")) return null
        val fields = runCatching { (StrictJsonParser.parse(trimmed, MAX_DEPTH) as? JsonValue.Obj)?.fields }.logFailure("OrcaSlicer", "reading a line from the engine").getOrNull() ?: return null
        return when (fields.str("event")) {
            "progress" -> {
                val percent = fields.num("percent")?.toInt() ?: return null
                SliceEvent.Progress(percent.coerceIn(0, 100), fields.str("text").orEmpty())
            }
            "done" -> if ((fields["ok"] as? JsonValue.Bool)?.value == true) {
                SliceEvent.Done(
                    SliceResult(
                        gcodePath = fields.str("gcode") ?: return null,
                        gcode3mfPath = fields.str("gcode_3mf")?.takeIf { it.isNotEmpty() },
                        printSeconds = fields.num("print_seconds")?.toLong() ?: 0L,
                        weightGrams = fields.num("weight_g") ?: 0.0,
                        filamentMm = fields.num("filament_mm") ?: 0.0,
                        layers = fields.num("layers")?.toInt() ?: 0,
                        supportUsed = (fields["support_used"] as? JsonValue.Bool)?.value ?: false,
                        bedType = fields.str("bed_type").orEmpty(),
                        warnings = (fields["warnings"] as? JsonValue.Arr)?.items?.mapNotNull { (it as? JsonValue.Str)?.value }.orEmpty(),
                        previewPath = fields.str("preview")?.takeIf { it.isNotEmpty() },
                        filamentsUsed = (fields["filaments_used"] as? JsonValue.Arr)?.items?.mapNotNull { item ->
                            val f = (item as? JsonValue.Obj)?.fields ?: return@mapNotNull null
                            FilamentUse(f.num("index")?.toInt() ?: return@mapNotNull null, f.num("weight_g") ?: 0.0, f.num("length_mm") ?: 0.0)
                        }.orEmpty(),
                    ),
                )
            } else {
                SliceEvent.Failed(fields.str("stage") ?: "slice", fields.str("error") ?: "The slicer stopped without saying why")
            }
            else -> null
        }
    }

    /** A flat JSON object's string values (for checks and simple files). */
    fun parseObject(text: String): Map<String, String> {
        val obj = StrictJsonParser.parse(text, MAX_DEPTH) as? JsonValue.Obj ?: return emptyMap()
        return obj.fields.mapNotNull { (k, v) -> (v as? JsonValue.Str)?.let { k to it.value } }.toMap()
    }

    private const val MAX_DEPTH = 8
}

internal fun quote(value: String): String = buildString {
    append('"')
    value.forEach { c ->
        when {
            c == '"' -> append("\\\"")
            c == '\\' -> append("\\\\")
            c == '\n' -> append("\\n")
            c == '\r' -> append("\\r")
            c == '\t' -> append("\\t")
            c < ' ' -> append("\\u" + c.code.hex(4))
            else -> append(c)
        }
    }
    append('"')
}

internal fun Map<String, JsonValue>.str(key: String): String? = (this[key] as? JsonValue.Str)?.value

internal fun Map<String, JsonValue>.num(key: String): Double? = when (val v = this[key]) {
    is JsonValue.Num -> v.literal.toDoubleOrNull()
    is JsonValue.Str -> v.value.toDoubleOrNull()
    else -> null
}
