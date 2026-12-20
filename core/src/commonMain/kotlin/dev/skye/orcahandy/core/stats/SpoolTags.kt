package dev.skye.orcahandy.core.stats

import dev.skye.orcahandy.core.log.logFailure
import dev.skye.orcahandy.core.ByteSink
import dev.skye.orcahandy.core.JsonValue
import dev.skye.orcahandy.core.StrictJsonParser
import dev.skye.orcahandy.core.decodeAscii
import dev.skye.orcahandy.core.hex
import dev.skye.orcahandy.core.render
import kotlin.math.pow

/**
 * A spool's own NFC tag, read with the phone to add the spool to the app (#12). Two open formats:
 * - OpenPrintTag (github.com/prusa3d/OpenPrintTag, MIT, Prusa Research): an NDEF record of type
 *   `application/vnd.openprinttag` holding CBOR maps (a meta section, the main section with the material, and an
 *   auxiliary section with what was used); on every new Prusament spool.
 * - OpenSpool (github.com/RobThree/OpenSpool): an NDEF record of type `application/json` with
 *   `"protocol": "openspool"`, the type, colour, brand and temperatures.
 * Pure: the app hands over the NDEF records Android read.
 */
object SpoolTags {
    data class TagSpool(
        val format: String,
        val brand: String?,
        /** "PLA", "PETG"... */
        val type: String?,
        val name: String?,
        /** RRGGBBAA. */
        val color: String?,
        val netGrams: Int?,
        val emptySpoolGrams: Int?,
        /** What's left by the tag (OpenPrintTag's full weight less what printers wrote as used), or null. */
        val gramsLeft: Int?,
        val minNozzle: Int?,
        val maxNozzle: Int?,
        /** The roll's own id as a printer reports it ([FilamentSlot.spoolId][dev.skye.orcahandy.core.FilamentSlot.spoolId]); Bambu's tags only. */
        val spoolId: String? = null,
    )

    const val OPENPRINTTAG_MIME = "application/vnd.openprinttag"

    /** The first spool found among a tag's NDEF records (MIME type and payload), or null. */
    fun read(records: List<Pair<String, ByteArray>>): TagSpool? = records.firstNotNullOfOrNull { (mime, payload) ->
        when (mime.lowercase()) {
            OPENPRINTTAG_MIME -> runCatching { openPrintTag(payload) }.logFailure("OrcaSpoolTag", "reading an OpenPrintTag tag").getOrNull()
            "application/json" -> runCatching { openSpool(payload.decodeToString()) }.logFailure("OrcaSpoolTag", "reading an OpenSpool tag").getOrNull()
            else -> null
        }
    }

    private fun openPrintTag(payload: ByteArray): TagSpool? {
        val (meta, metaEnd) = Cbor.decode(payload, 0)
        val metaMap = meta as? Map<*, *> ?: return null
        val mainAt = (metaMap[0L] as? Long)?.toInt() ?: metaEnd
        val main = Cbor.decode(payload, mainAt).first as? Map<*, *> ?: return null
        val aux = (metaMap[2L] as? Long)?.toInt()?.let { at -> runCatching { Cbor.decode(payload, at).first as? Map<*, *> }.getOrNull() }
        fun number(map: Map<*, *>?, key: Long): Double? = when (val v = map?.get(key)) {
            is Long -> v.toDouble()
            is Double -> v
            else -> null
        }
        val full = number(main, 17) ?: number(main, 16)
        val used = number(aux, 0)
        val color = (main[19L] as? ByteArray)?.takeIf { it.size in 3..4 }?.let { bytes ->
            bytes.joinToString("") { (it.toInt() and 0xFF).hex(2, upper = true) } + if (bytes.size == 3) "FF" else ""
        }
        return TagSpool(
            format = "OpenPrintTag",
            brand = main[11L] as? String,
            type = (main[52L] as? String) ?: (main[9L] as? Long)?.let { MATERIAL_TYPES[it.toInt()] },
            name = main[10L] as? String,
            color = color,
            netGrams = (number(main, 16) ?: full)?.toInt(),
            emptySpoolGrams = number(main, 18)?.toInt(),
            gramsLeft = full?.let { (it - (used ?: 0.0)).toInt().coerceAtLeast(0) },
            minNozzle = number(main, 34)?.toInt(),
            maxNozzle = number(main, 35)?.toInt(),
        )
    }

    private fun openSpool(json: String): TagSpool? {
        val f = (StrictJsonParser.parse(json, 4) as? JsonValue.Obj)?.fields ?: return null
        fun str(name: String) = when (val v = f[name]) {
            is JsonValue.Str -> v.value.trim().ifEmpty { null }
            is JsonValue.Num -> v.literal
            else -> null
        }
        if (str("protocol")?.lowercase() != "openspool") return null
        return TagSpool(
            format = "OpenSpool",
            brand = str("brand"),
            type = str("type"),
            name = null,
            color = str("color_hex")?.uppercase()?.filter { it in "0123456789ABCDEF" }?.takeIf { it.length == 6 }?.plus("FF"),
            netGrams = null,
            emptySpoolGrams = null,
            gramsLeft = null,
            minNozzle = str("min_temp")?.toIntOrNull(),
            maxNozzle = str("max_temp")?.toIntOrNull(),
        )
    }

    /**
     * What to write on a sticker for a spool without a tag (the user picks the format, OpenPrintTag
     * recommended). OpenPrintTag: the meta, main and a 32-byte auxiliary section (so printers can note what they
     * used), with a fresh [instanceUuid] as the spec asks for a tag that may be reused.
     */
    fun encodeOpenPrintTag(
        brand: String?,
        type: String,
        name: String?,
        colorRgba: String?,
        netGrams: Int,
        emptySpoolGrams: Int?,
        gramsLeft: Int,
        instanceUuid: ByteArray,
    ): ByteArray {
        require(instanceUuid.size == 16)
        val main = LinkedHashMap<Long, Any>()
        main[0L] = instanceUuid
        main[8L] = 0L // FFF
        MATERIAL_TYPES.entries.firstOrNull { it.value.equals(type, ignoreCase = true) }?.let { main[9L] = it.key.toLong() }
            ?: run { main[52L] = type.take(7) }
        name?.takeIf { it.isNotBlank() }?.let { main[10L] = it.take(31) }
        brand?.takeIf { it.isNotBlank() }?.let { main[11L] = it.take(31) }
        main[16L] = netGrams.toLong()
        emptySpoolGrams?.let { main[18L] = it.toLong() }
        colorRgba?.let { hex -> hexBytes(hex)?.let { main[19L] = it } }
        val mainBytes = Cbor.encode(main)
        val aux = Cbor.encodeIndefiniteMap(mapOf(0L to (netGrams - gramsLeft).coerceAtLeast(0).toLong()))
        // The meta section says where the auxiliary region starts: right after the main section.
        var auxAt = 4 + mainBytes.size
        if (auxAt >= 256) auxAt = 5 + mainBytes.size
        val meta = Cbor.encode(mapOf(2L to auxAt.toLong()))
        val out = ByteSink()
        out.write(meta)
        out.write(mainBytes)
        check(out.size() == auxAt)
        out.write(aux)
        repeat(AUX_REGION - aux.size) { out.write(0) }
        return out.toByteArray()
    }

    /** OpenSpool's JSON (the type, colour, brand and nozzle temperatures). */
    fun encodeOpenSpool(brand: String?, type: String, colorRgba: String?, minNozzle: Int?, maxNozzle: Int?): String =
        JsonValue.Obj(
            buildMap {
                put("protocol", JsonValue.Str("openspool"))
                put("version", JsonValue.Str("1.0"))
                put("type", JsonValue.Str(type))
                colorRgba?.take(6)?.let { put("color_hex", JsonValue.Str(it)) }
                put("brand", JsonValue.Str(brand?.takeIf { it.isNotBlank() } ?: "Generic"))
                minNozzle?.let { put("min_temp", JsonValue.Str(it.toString())) }
                maxNozzle?.let { put("max_temp", JsonValue.Str(it.toString())) }
            },
        ).render()

    private const val AUX_REGION = 32

    private fun hexBytes(rgba: String): ByteArray? {
        val hex = rgba.uppercase().filter { it in "0123456789ABCDEF" }.takeIf { it.length == 6 || it.length == 8 } ?: return null
        return ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    }

    /** OpenPrintTag's material_type codes (data/material_type_enum.yaml, 11 Dec 2026). */
    private val MATERIAL_TYPES = mapOf(
        0 to "PLA", 1 to "PETG", 2 to "TPU", 3 to "ABS", 4 to "ASA", 5 to "PC", 6 to "PCTG", 7 to "PP", 8 to "PA6", 9 to "PA11",
        10 to "PA12", 42 to "PA612", 11 to "PA66", 12 to "CPE", 13 to "TPE", 14 to "HIPS", 15 to "PHA", 16 to "PET", 17 to "PEI",
        18 to "PBT", 19 to "PVB", 20 to "PVA", 21 to "PEKK", 22 to "PEEK", 23 to "BVOH", 24 to "TPC", 25 to "PPS", 26 to "PPSU",
        27 to "PVC", 28 to "PEBA", 29 to "PVDF", 30 to "PPA", 31 to "PCL", 32 to "PES", 33 to "PMMA", 34 to "POM", 35 to "PPE",
        36 to "PS", 37 to "PSU", 38 to "TPI", 39 to "SBS", 40 to "OBC", 41 to "EVA",
    )

    /**
     * The NDEF records in a tag's raw memory (capability container, then TLVs), for reading a dump: the app
     * gets them from Android directly. Short and long records, MIME ones (TNF 2) only.
     */
    fun ndefRecords(memory: ByteArray): List<Pair<String, ByteArray>> = runCatching { ndefRecordsOf(memory) }.logFailure("OrcaSpoolTag", "reading a tag's records").getOrDefault(emptyList())

    private fun ndefRecordsOf(memory: ByteArray): List<Pair<String, ByteArray>> {
        var at = 4 // the capability container
        while (at < memory.size) {
            val t = memory[at].toInt() and 0xFF
            if (t == 0xFE) break
            if (t == 0x00) { at++; continue }
            var length = memory[at + 1].toInt() and 0xFF
            var start = at + 2
            if (length == 0xFF) {
                length = ((memory[at + 2].toInt() and 0xFF) shl 8) or (memory[at + 3].toInt() and 0xFF)
                start = at + 4
            }
            if (t == 0x03) return message(memory.copyOfRange(start, start + length))
            at = start + length
        }
        return emptyList()
    }

    private fun message(bytes: ByteArray): List<Pair<String, ByteArray>> {
        val records = mutableListOf<Pair<String, ByteArray>>()
        var at = 0
        while (at < bytes.size) {
            val header = bytes[at].toInt() and 0xFF
            val shortRecord = header and 0x10 != 0
            val hasId = header and 0x08 != 0
            val tnf = header and 0x07
            val typeLength = bytes[at + 1].toInt() and 0xFF
            var p = at + 2
            val payloadLength = if (shortRecord) (bytes[p].toInt() and 0xFF).also { p += 1 }
            else ((bytes[p].toInt() and 0xFF) shl 24 or ((bytes[p + 1].toInt() and 0xFF) shl 16) or ((bytes[p + 2].toInt() and 0xFF) shl 8) or (bytes[p + 3].toInt() and 0xFF)).also { p += 4 }
            val idLength = if (hasId) (bytes[p].toInt() and 0xFF).also { p += 1 } else 0
            val type = bytes.decodeAscii(p, typeLength)
            p += typeLength + idLength
            if (tnf == 2) records += type to bytes.copyOfRange(p, p + payloadLength)
            at = p + payloadLength
            if (header and 0x40 != 0) break // ME: the last record
        }
        return records
    }
}

/** Just enough CBOR (RFC 8949) for spool tags: numbers, strings, bytes, arrays, maps (also indefinite), floats. */
internal object Cbor {
    /** Unsigned and negative whole numbers, text, bytes and maps of them: what OrcaHandy writes. */
    fun encode(value: Any?): ByteArray = ByteSink().also { write(it, value) }.toByteArray()

    fun encodeIndefiniteMap(map: Map<Long, Any?>): ByteArray = ByteSink().also { out ->
        out.write(0xBF)
        map.forEach { (k, v) -> write(out, k); write(out, v) }
        out.write(0xFF)
    }.toByteArray()

    private fun head(out: ByteSink, major: Int, n: Long) {
        val m = major shl 5
        when {
            n < 24 -> out.write(m or n.toInt())
            n < 0x100 -> { out.write(m or 24); out.write(n.toInt()) }
            n < 0x10000 -> { out.write(m or 25); out.write((n shr 8).toInt() and 0xFF); out.write(n.toInt() and 0xFF) }
            n < 0x100000000L -> { out.write(m or 26); for (i in 3 downTo 0) out.write((n shr (8 * i)).toInt() and 0xFF) }
            else -> { out.write(m or 27); for (i in 7 downTo 0) out.write((n shr (8 * i)).toInt() and 0xFF) }
        }
    }

    private fun write(out: ByteSink, value: Any?) {
        when (value) {
            is Int -> write(out, value.toLong())
            is Long -> if (value >= 0) head(out, 0, value) else head(out, 1, -1 - value)
            is String -> value.encodeToByteArray().let { head(out, 3, it.size.toLong()); out.write(it) }
            is ByteArray -> { head(out, 2, value.size.toLong()); out.write(value) }
            is Map<*, *> -> { head(out, 5, value.size.toLong()); value.forEach { (k, v) -> write(out, k); write(out, v) } }
            is List<*> -> { head(out, 4, value.size.toLong()); value.forEach { write(out, it) } }
            is Boolean -> out.write(if (value) 0xF5 else 0xF4)
            null -> out.write(0xF6)
            else -> throw IllegalArgumentException("CBOR: ${value::class.simpleName}")
        }
    }

    /** The value at [at] and where the next one starts. */
    fun decode(bytes: ByteArray, at: Int): Pair<Any?, Int> {
        val initial = bytes[at].toInt() and 0xFF
        val major = initial shr 5
        val info = initial and 0x1F
        var p = at + 1
        fun argument(): Long = when (info) {
            in 0..23 -> info.toLong()
            24 -> (bytes[p].toLong() and 0xFF).also { p += 1 }
            25 -> (((bytes[p].toLong() and 0xFF) shl 8) or (bytes[p + 1].toLong() and 0xFF)).also { p += 2 }
            26 -> (0..3).fold(0L) { acc, i -> (acc shl 8) or (bytes[p + i].toLong() and 0xFF) }.also { p += 4 }
            27 -> (0..7).fold(0L) { acc, i -> (acc shl 8) or (bytes[p + i].toLong() and 0xFF) }.also { p += 8 }
            else -> throw IllegalArgumentException("CBOR argument $info")
        }
        return when (major) {
            0 -> argument() to p
            1 -> (-1 - argument()) to p
            2, 3 -> {
                if (info == 31) {
                    val out = ByteSink()
                    while ((bytes[p].toInt() and 0xFF) != 0xFF) {
                        val (chunk, next) = decode(bytes, p)
                        out.write(if (chunk is String) chunk.encodeToByteArray() else chunk as ByteArray)
                        p = next
                    }
                    val all = out.toByteArray()
                    (if (major == 2) all else all.decodeToString()) to p + 1
                } else {
                    val n = argument().toInt()
                    val slice = bytes.copyOfRange(p, p + n)
                    (if (major == 2) slice else slice.decodeToString()) to p + n
                }
            }
            4 -> {
                val items = mutableListOf<Any?>()
                if (info == 31) {
                    while ((bytes[p].toInt() and 0xFF) != 0xFF) decode(bytes, p).let { (v, next) -> items += v; p = next }
                    items to p + 1
                } else {
                    repeat(argument().toInt()) { decode(bytes, p).let { (v, next) -> items += v; p = next } }
                    items to p
                }
            }
            5 -> {
                val map = LinkedHashMap<Any?, Any?>()
                if (info == 31) {
                    while ((bytes[p].toInt() and 0xFF) != 0xFF) {
                        val (k, afterKey) = decode(bytes, p)
                        val (v, next) = decode(bytes, afterKey)
                        map[k] = v
                        p = next
                    }
                    map to p + 1
                } else {
                    repeat(argument().toInt()) {
                        val (k, afterKey) = decode(bytes, p)
                        val (v, next) = decode(bytes, afterKey)
                        map[k] = v
                        p = next
                    }
                    map to p
                }
            }
            6 -> decode(bytes, p.also { argument() }.let { p }) // a tag: the value it wraps
            7 -> when (info) {
                20 -> false to p
                21 -> true to p
                22, 23 -> null to p
                25 -> half(((bytes[p].toInt() and 0xFF) shl 8) or (bytes[p + 1].toInt() and 0xFF)) to p + 2
                26 -> Float.fromBits((0..3).fold(0) { acc, i -> (acc shl 8) or (bytes[p + i].toInt() and 0xFF) }).toDouble() to p + 4
                27 -> Double.fromBits((0..7).fold(0L) { acc, i -> (acc shl 8) or (bytes[p + i].toLong() and 0xFF) }) to p + 8
                else -> null to p
            }
            else -> throw IllegalArgumentException("CBOR major $major")
        }
    }

    private fun half(bits: Int): Double {
        val sign = if (bits and 0x8000 != 0) -1.0 else 1.0
        val exponent = (bits shr 10) and 0x1F
        val fraction = bits and 0x3FF
        return sign * when (exponent) {
            0 -> fraction / 1024.0 * 2.0.pow(-14.0)
            31 -> if (fraction == 0) Double.POSITIVE_INFINITY else Double.NaN
            else -> (1 + fraction / 1024.0) * 2.0.pow(exponent - 15.0)
        }
    }
}
