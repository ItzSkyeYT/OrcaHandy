package dev.skye.orcahandy.camcore.remote

import dev.skye.orcahandy.camcore.CamControls
import dev.skye.orcahandy.camcore.CamLens
import dev.skye.orcahandy.camcore.CamStatus
import dev.skye.orcahandy.camcore.CamTimelapse
import dev.skye.orcahandy.camcore.CamTimelapseRoutes
import java.nio.ByteBuffer

/**
 * What OrcaHandy and Cam say over the remote link's data channel, once WebRTC has connected them:
 * the same controls as Cam's HTTP API, as JSON requests with an id, each answered with that id.
 *
 *     {"id":7,"op":"zoom","value":1.5}      -> {"id":7,"ok":true}
 *     {"id":8,"op":"status"}                -> {"id":8,"ok":true,"status":{...}}
 *     {"id":9,"op":"snapshot"}              -> {"id":9,"ok":true,"parts":5}, then 5 binary parts
 *
 * The printer relay (Option 2) is handled by Cam's CamRemote itself, as it switches the
 * viewer's own video:
 *
 *     {"id":10,"op":"relay","source":"printer","host":"192.168.1.x","serial":"...","code":"...","pin":"..."}
 *                                              -> {"id":10,"ok":true} once the printer's picture flows
 *     {"id":11,"op":"relay","source":"camera"} -> {"id":11,"ok":true}, back to the Cam's own camera
 *     and, unasked, {"event":"relay_stopped","reason":"..."} when a running relay stops.
 *
 * Snapshots go as binary messages of at most [PART_BYTES] (data channels dislike big messages):
 * 4 bytes the request id, 2 the part's index, 2 the number of parts, then the JPEG's piece.
 *
 * The Cam's timelapses, away from home as at home (19 Dec): the same addresses as its HTTP API ([CamTimelapseRoutes]),
 *
 *     {"id":12,"op":"get","path":"/timelapse/status"}  -> {"id":12,"ok":true,"status":200,"body":"{\"jobs\":[...]}"}
 *     {"id":13,"op":"get","path":"/timelapse/video?job=pw1-0_a&lens=printer","offset":0,"length":1048576}
 *                                                       -> {"id":13,"ok":true,"status":200,"size":52000000,"parts":66}, then
 *                                                          66 binary parts: that piece of the video
 *
 * A video comes a piece at a time ([CHUNK_BYTES], [MAX_CHUNK_BYTES] at most), each asked for once the last is in: the
 * channel's buffer never holds more than one.
 */
object RemoteControl {
    const val PART_BYTES = 16_000

    /** A video's piece over the link: about a megabyte, 66 parts. */
    const val CHUNK_BYTES = 1_048_576
    const val MAX_CHUNK_BYTES = 4 * CHUNK_BYTES

    /**
     * Cam's side: answers [request] through [sendText] (nothing for what isn't a request). A snapshot
     * is [snapshot]'s JPEG (null when there is none yet): its answer goes first, then its parts
     * through [sendPart].
     */
    fun handle(
        request: String,
        controls: CamControls,
        snapshot: () -> ByteArray?,
        sendText: (String) -> Unit,
        sendPart: (ByteArray) -> Unit,
        /** The Cam's timelapses ("get"); null: none here. */
        timelapse: CamTimelapse? = null,
    ) {
        val m = runCatching { Json.parse(request) as Map<*, *> }.getOrNull() ?: return
        val id = (m["id"] as? Number)?.toInt() ?: return
        fun reply(ok: Boolean, extra: Map<String, Any?> = emptyMap()) = Json.write(linkedMapOf<String, Any?>("id" to id, "ok" to ok) + extra)
        fun number(key: String) = (m[key] as? Number)?.toDouble()
        val answer = when (m["op"]) {
            "status" -> reply(true, mapOf("status" to statusMap(controls.status())))
            "lens" -> reply((m["lens"] as? String)?.let(controls::setLens) == true)
            "zoom" -> reply(number("value")?.toFloat()?.let(controls::setZoom) == true)
            "exposure" -> reply(number("value")?.takeIf { it == Math.floor(it) }?.toInt()?.let(controls::setExposure) == true)
            "focus" -> {
                val x = number("x")?.toFloat()
                val y = number("y")?.toFloat()
                reply(x != null && y != null && controls.focusAt(x, y))
            }
            "refocus" -> reply(controls.refocus())
            "torch" -> reply((m["on"] as? Boolean)?.let(controls::setTorch) == true)
            "wb" -> reply((m["mode"] as? String)?.let(controls::setWhiteBalance) == true)
            "snapshot" -> {
                val jpeg = snapshot()
                if (jpeg == null) {
                    reply(false, mapOf("reason" to "no picture yet"))
                } else {
                    val parts = split(id, jpeg)
                    // The answer first, so the other side knows a picture is coming, then its parts.
                    sendText(reply(true, mapOf("parts" to parts.size)))
                    parts.forEach(sendPart)
                    return
                }
            }
            "get" -> {
                val target = m["path"] as? String
                val path = target?.substringBefore('?')
                if (timelapse == null || path == null || !CamTimelapseRoutes.handles(path)) {
                    reply(false, mapOf("reason" to "not here"))
                } else {
                    val query = CamTimelapseRoutes.query(target.substringAfter('?', ""))
                    when (val routed = CamTimelapseRoutes.answer(path, query::get, timelapse)) {
                        is CamTimelapseRoutes.Answer.Text -> reply(true, mapOf("status" to routed.code, "body" to routed.words + "\n"))
                        is CamTimelapseRoutes.Answer.Json -> reply(true, mapOf("status" to 200, "body" to routed.text))
                        is CamTimelapseRoutes.Answer.Video -> {
                            val size = routed.file.length()
                            val offset = (m["offset"] as? Number)?.toLong() ?: 0L
                            val length = ((m["length"] as? Number)?.toLong() ?: CHUNK_BYTES.toLong()).coerceIn(0L, MAX_CHUNK_BYTES.toLong())
                            if (offset < 0 || offset > size) {
                                reply(false, mapOf("reason" to "past the end", "size" to size))
                            } else {
                                val piece = readPiece(routed.file, offset, minOf(length, size - offset).toInt())
                                val parts = if (piece.isEmpty()) emptyList() else split(id, piece)
                                // The answer first, so the other side knows how many parts come, then the parts.
                                sendText(reply(true, mapOf("status" to 200, "size" to size, "parts" to parts.size)))
                                parts.forEach(sendPart)
                                return
                            }
                        }
                    }
                }
            }
            else -> reply(false, mapOf("reason" to "unknown"))
        }
        sendText(answer)
    }

    private fun readPiece(file: java.io.File, offset: Long, length: Int): ByteArray {
        val piece = ByteArray(length)
        java.io.RandomAccessFile(file, "r").use { f ->
            f.seek(offset)
            var at = 0
            while (at < length) {
                val n = f.read(piece, at, length - at)
                if (n < 0) break
                at += n
            }
            return if (at == length) piece else piece.copyOf(at)
        }
    }

    /** Requests, OrcaHandy's side. */
    fun request(id: Int, op: String, vararg fields: Pair<String, Any?>): String = Json.write(linkedMapOf<String, Any?>("id" to id, "op" to op) + fields)

    fun statusMap(s: CamStatus): Map<String, Any?> = linkedMapOf(
        "streaming" to s.streaming,
        "viewers" to s.viewers,
        "frame_age_ms" to s.frameAgeMs,
        "lens" to s.lens,
        "lenses" to s.lenses.map { mapOf("id" to it.id, "label" to it.label, "relative_zoom" to it.relativeZoom, "can_focus" to it.canFocus) },
        "zoom" to s.zoom,
        "exposure" to s.exposure,
        "torch" to s.torch,
        "width" to s.width,
        "height" to s.height,
        "fps" to s.fps,
        "zoom_min" to s.zoomMin,
        "zoom_max" to s.zoomMax,
        "can_focus" to s.canFocus,
        "has_torch" to s.hasTorch,
        "battery" to s.battery,
        "charging" to s.charging,
        "falling" to s.falling,
        "thermal" to s.thermal,
        "quality" to s.quality,
        "quality_reason" to s.qualityReason,
        "sleeping" to s.sleeping,
        "rotation" to s.rotation,
    )

    /** A status back from [statusMap]'s JSON, or null. */
    fun statusFrom(map: Map<*, *>): CamStatus? = runCatching {
        fun n(key: String) = (map[key] as Number)
        CamStatus(
            streaming = map["streaming"] as Boolean,
            viewers = n("viewers").toInt(),
            frameAgeMs = n("frame_age_ms").toLong(),
            lens = map["lens"] as String?,
            lenses = (map["lenses"] as List<*>).map { item ->
                val l = item as Map<*, *>
                CamLens(l["id"] as String, l["label"] as String, (l["relative_zoom"] as Number).toFloat(), l["can_focus"] as Boolean)
            },
            zoom = n("zoom").toFloat(),
            exposure = n("exposure").toInt(),
            torch = map["torch"] as Boolean,
            width = n("width").toInt(),
            height = n("height").toInt(),
            fps = n("fps").toInt(),
            zoomMin = (map["zoom_min"] as Number?)?.toFloat() ?: 1f,
            zoomMax = (map["zoom_max"] as Number?)?.toFloat() ?: 1f,
            canFocus = map["can_focus"] as Boolean? ?: false,
            hasTorch = map["has_torch"] as Boolean? ?: false,
            battery = (map["battery"] as Number?)?.toInt(),
            charging = map["charging"] as Boolean?,
            falling = map["falling"] as Boolean?,
            thermal = (map["thermal"] as Number?)?.toInt(),
            quality = (map["quality"] as Number?)?.toInt(),
            qualityReason = map["quality_reason"] as String?,
            sleeping = map["sleeping"] as Boolean? ?: false,
            rotation = (map["rotation"] as Number?)?.toInt() ?: 0,
        )
    }.getOrNull()

    fun split(id: Int, jpeg: ByteArray): List<ByteArray> {
        val count = (jpeg.size + PART_BYTES - 1) / PART_BYTES
        require(count in 1..0xFFFF) { "picture too big" }
        return (0 until count).map { index ->
            val from = index * PART_BYTES
            val piece = jpeg.copyOfRange(from, minOf(jpeg.size, from + PART_BYTES))
            ByteBuffer.allocate(8 + piece.size).putInt(id).putShort(index.toShort()).putShort(count.toShort()).put(piece).array()
        }
    }

    /** Puts snapshot parts back together, OrcaHandy's side; [add] returns the whole JPEG once its last part is in. */
    class Assembler {
        private val pending = HashMap<Int, Array<ByteArray?>>()

        fun add(part: ByteArray): Pair<Int, ByteArray>? {
            if (part.size < 8) return null
            val buffer = ByteBuffer.wrap(part)
            val id = buffer.int
            val index = buffer.short.toInt() and 0xFFFF
            val count = buffer.short.toInt() and 0xFFFF
            if (count == 0 || index >= count) return null
            val slots = pending.getOrPut(id) { arrayOfNulls(count) }
            if (slots.size != count) return null
            slots[index] = part.copyOfRange(8, part.size)
            if (slots.any { it == null }) return null
            pending.remove(id)
            // Once, at the end: a video's megabyte comes in 66 parts.
            val whole = ByteArray(slots.sumOf { it!!.size })
            var at = 0
            for (piece in slots) {
                piece!!.copyInto(whole, at)
                at += piece.size
            }
            return id to whole
        }

        /** Drops anything half-received (a link that went away). */
        fun clear() = pending.clear()
    }
}
