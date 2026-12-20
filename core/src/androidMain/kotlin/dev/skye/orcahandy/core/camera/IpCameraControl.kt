package dev.skye.orcahandy.core.camera

import dev.skye.orcahandy.core.log.OrcaLog
import dev.skye.orcahandy.core.lan.camera.CameraException
import java.util.Locale

/**
 * Controls for the "Android IP Camera" app on a spare phone (the printer camera): lens, zoom,
 * tap to focus and exposure. A stopgap until OrcaHandy has its own camera app.
 *
 * The app takes its settings as GET parameters on its root address, for example
 * `http://192.0.2.10:4444/?camera=0&ts=1700000000000`, and answers `control/status` with a small
 * JSON object (`streaming`, `viewers`, `frame_age_ms`). The status does not say which lens,
 * zoom or exposure is set, so the caller keeps what it last sent.
 *
 * Every function here blocks on the network: call them off the main thread.
 */
class IpCameraControl private constructor(
    private val camera: CustomCamera,
    private val base: String,
    private val timeoutMs: Int,
) {
    /** The two back lenses the camera app offers. [id] is the value of `camera=`. */
    enum class Lens(val id: String, val label: String) {
        ULTRAWIDE("2", "0.5x"),
        MAIN("0", "1x"),
        ;

        /** Only the main lens focuses; the ultrawide's focus is fixed. */
        val canFocus: Boolean get() = this == MAIN
    }

    data class Status(
        val streaming: Boolean,
        val viewers: Int,
        val frameAgeMs: Long,
        /** OrcaHandy Cam only: its lenses (id and how close each sees, 1 = the main lens), and the one on show. */
        val lenses: List<Pair<String, Float>> = emptyList(),
        val lens: String? = null,
        /** The same lenses with their names ("0.5x", "1x", "3x") and whether each can focus: one button each. */
        val lensList: List<LensInfo> = emptyList(),
        /** OrcaHandy Cam only: the spare phone's battery, heat and picture quality. */
        val health: CamHealth? = null,
        /** OrcaHandy Cam only: its camera is closed while nobody needs it, and opens for the next viewer. */
        val sleeping: Boolean = false,
    )

    /**
     * An OrcaHandy Cam's own state, as its status says it: battery (and whether charging), Android's thermal
     * status (0 to 6), and the picture's quality as a percentage of its full bitrate (lower when hot, on a low
     * battery, on mobile data or with many viewers, [qualityReason] saying which).
     */
    data class CamHealth(
        val battery: Int?,
        val charging: Boolean?,
        val thermal: Int?,
        val quality: Int?,
        val qualityReason: String?,
        /** Plugged in, but the battery goes down all the same (the charger can't keep up). */
        val falling: Boolean? = null,
        /** Its torch, on or off, as the Cam says it (17 Dec: the button only knew what it last sent). */
        val torch: Boolean? = null,
        /** The lens it streams from, by its id: the Cam can change it itself (the torch's lens, 17 Dec). */
        val lens: String? = null,
        /** OrcaHandy Cam: degrees clockwise to turn its picture upright, from how it sits in its mount (18 Dec). */
        val rotation: Int = 0,
    ) {
        /** One short line for the camera's controls: "Battery 85 %, charging", "Battery 18 % · softer picture". */
        fun words(): String? = listOfNotNull(
            battery?.let {
                "Battery $it %" + when {
                    falling == true -> ", plugged in but falling"
                    charging == true -> ", charging"
                    else -> ""
                }
            },
            when {
                (thermal ?: 0) >= 3 -> "hot"
                thermal == 2 -> "warm"
                else -> null
            },
            quality?.takeIf { it < 100 }?.let { "softer picture" },
        ).joinToString(" · ").replaceFirstChar { it.uppercase() }.ifEmpty { null }
    }

    /** One of OrcaHandy Cam's lenses, as its status lists it. */
    data class LensInfo(val id: String, val label: String, val relativeZoom: Float, val canFocus: Boolean)

    /** Shows the lens with [id] from the status's list (OrcaHandy Cam; any id it listed, the telephoto too). */
    fun setLensId(id: String) = send("camera", id)

    /** Cam's own ids for the two lenses, once its status listed them; the Android IP Camera ids otherwise. */
    @Volatile private var lensIds: Map<Lens, String> = emptyMap()

    /** The control address, without credentials, for logs. */
    override fun toString(): String = "IpCameraControl($base)"

    /** Asks the camera how it is doing, or null when it does not answer like the app. */
    fun status(): Status? = try {
        parseStatus(read("$base/control/status"))?.also { status ->
            if (status.lenses.isNotEmpty()) lensIds = lensIdsOf(status.lenses)
        }
    } catch (error: CameraException) {
        OrcaLog.failed("OrcaCamera", "asking the camera how it is ($base)", error)
        null
    }

    /** Switches lens. The camera restarts, so the picture pauses for about a second. */
    fun setLens(lens: Lens) = send("camera", lensIds[lens] ?: lens.id)

    /** Exposure compensation, the camera app's scale (-10 to 10), applied live. */
    fun setExposure(ev: Int) = send("exposure", ev.coerceIn(MIN_EV, MAX_EV).toString())

    /** The lens's zoom ratio (1.0 is no zoom). The camera app keeps one value per lens, and keeps it after we leave. */
    fun setZoom(ratio: Float) = send("zoom", formatZoom(ratio))

    /** Tap to focus, as fractions of the streamed picture (0,0 is the top left). Main lens only. */
    fun focusAt(x: Float, y: Float) = send("focus_point", formatFocusPoint(x, y))

    /** Focuses again at the point held last, for when the bed has moved. */
    fun refocus() = send("focus_refocus", "1")

    /** The phone's torch, on or off (Cam, and Android IP Camera's own parameter). */
    fun setTorch(on: Boolean) = send("torch", if (on) "on" else "off")

    /** White balance: "auto", "daylight", "cloudy", "incandescent" or "fluorescent". */
    fun setWhiteBalance(mode: String) = send("white_balance", mode)

    /**
     * The lens the camera streams now, from the first frame of its MJPEG stream: the patched app
     * leaves 2 x (camera number % 4) rows off the bottom of every frame, so 1076 rows is the
     * ultrawide (camera 2) and 1080 the main lens (camera 0). Only the frame's header is read.
     * Null when the answer is no JPEG or another size. The RTSP stream carries no such tag (both
     * lenses send 1440x1080 there, measured 7 Dec), which is why this asks the MJPEG stream.
     */
    fun lensOnShow(): Lens? {
        // OrcaHandy Cam says it; its frames carry no lens tag.
        status()?.takeIf { it.lenses.isNotEmpty() }?.let { status -> return lensIds.entries.firstOrNull { it.value == status.lens }?.key }
        val target = camera.copy(kind = CameraKind.MJPEG, url = "$base/video/mjpeg")
        val rows = HttpCameraClient(target, timeoutMs).use { client ->
            client.get().use { response -> firstFrameRows(response.body) }
        } ?: return null
        return lensOfRows(rows)
    }

    /** OrcaHandy Cam only: hands it the TURN relay for its link away from home (an empty [url]: none). Blocks. */
    fun setTurnRelay(url: String, user: String, password: String) {
        fun encode(value: String) = java.net.URLEncoder.encode(value, "UTF-8").replace("+", "%20")
        read("$base/?turn=${encode(url)}&turn_user=${encode(user)}&turn_password=${encode(password)}&ts=${System.currentTimeMillis()}")
    }

    private fun send(key: String, value: String) {
        // Same shape as the camera's own web page: ?key=value&ts=now, the value percent-encoded.
        val encoded = java.net.URLEncoder.encode(value, "UTF-8").replace("+", "%20")
        read("$base/?$key=$encoded&ts=${System.currentTimeMillis()}")
    }

    private fun read(address: String): String {
        val target = camera.copy(kind = CameraKind.MJPEG, url = address)
        HttpCameraClient(target, timeoutMs).use { client ->
            client.get().use { response ->
                val out = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(1024)
                while (out.size() < MAX_BODY) {
                    val n = try {
                        response.body.read(buffer)
                    } catch (ignored: java.io.IOException) {
                        -1
                    }
                    if (n < 0) break
                    out.write(buffer, 0, n)
                }
                return out.toString(Charsets.UTF_8.name())
            }
        }
    }

    companion object {
        /** The camera app's own HTTP port. */
        const val CONTROL_PORT = 4444
        const val MIN_EV = -10
        const val MAX_EV = 10
        const val MIN_ZOOM = 1.0f
        const val MAX_ZOOM = 4.0f

        /** One zoom button press multiplies or divides the ratio by this (the camera page uses the same). */
        const val ZOOM_STEP = 1.4f
        private const val MAX_BODY = 4096

        /** How far into the MJPEG stream to look for the first frame's header (it is near the start). */
        private const val MAX_HEADER_SCAN = 256 * 1024

        /** Control addresses to try: the app's port on the camera's host, then the address's own port. */
        internal fun candidates(address: CameraUrl, controlPort: Int = CONTROL_PORT): List<String> {
            val list = ArrayList<String>()
            list += "http://${address.hostForUrl}:$controlPort"
            if ((address.scheme == "http" || address.scheme == "https") && address.effectivePort != controlPort) {
                list += "${address.scheme}://${address.hostForUrl}:${address.effectivePort}"
            }
            return list
        }

        /**
         * Finds the control of [camera], or null when no candidate address answers `control/status`
         * like the camera app. Blocks: call it off the main thread.
         */
        fun detect(camera: CustomCamera, timeoutMs: Int = 3_000, controlPort: Int = CONTROL_PORT): IpCameraControl? {
            val parsed = (CameraUrl.parse(camera.url, camera.kind) as? CameraUrl.Result.Ok)?.url ?: return null
            // Same rule as HttpCameraClient: typed credentials win over the ones in the address.
            val user = camera.username.ifEmpty { parsed.username.orEmpty() }
            val password = if (camera.username.isNotEmpty()) camera.password else parsed.password ?: camera.password
            val signed = camera.copy(username = user, password = password)
            for (base in candidates(parsed, controlPort)) {
                val control = try {
                    IpCameraControl(signed, base, timeoutMs)
                } catch (ignored: IllegalArgumentException) {
                    continue
                }
                if (control.status() != null) return control
            }
            return null
        }

        /** The camera app's status, or null for anything else (a web page, another JSON). */
        internal fun parseStatus(body: String): Status? {
            val text = body.trim()
            if (!text.startsWith("{") || !text.endsWith("}")) return null
            val streaming = Regex("\"streaming\"\\s*:\\s*(true|false)").find(text)?.groupValues?.get(1) ?: return null
            val age = Regex("\"frame_age_ms\"\\s*:\\s*(-?\\d+)").find(text)?.groupValues?.get(1)?.toLongOrNull() ?: return null
            val viewers = Regex("\"viewers\"\\s*:\\s*(\\d+)").find(text)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            val list = Regex("\"lenses\"\\s*:\\s*\\[(.*?)\\]").find(text)?.groupValues?.get(1).orEmpty()
            val lenses = Regex("\\{[^\\{\\}]*?\"id\"\\s*:\\s*\"([^\"]*)\"[^\\{\\}]*?\"relative_zoom\"\\s*:\\s*([0-9.]+)[^\\{\\}]*\\}").findAll(list)
                .mapNotNull { match -> match.groupValues[2].toFloatOrNull()?.let { match.groupValues[1] to it } }
                .toList()
            val lens = Regex("\"lens\"\\s*:\\s*\"([^\"]*)\"").find(text)?.groupValues?.get(1)
            val lensList = Regex("\\{[^\\{\\}]*\\}").findAll(list).mapNotNull { match ->
                val obj = match.value
                fun field(name: String) = Regex("\"$name\"\\s*:\\s*(\"([^\"]*)\"|[0-9.]+|true|false)").find(obj)?.groupValues
                val id = field("id")?.get(2)?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                val zoom = field("relative_zoom")?.get(1)?.toFloatOrNull() ?: return@mapNotNull null
                LensInfo(id, field("label")?.get(2)?.takeIf { it.isNotEmpty() } ?: "${zoom}x", zoom, field("can_focus")?.get(1) == "true")
            }.toList()
            fun int(name: String) = Regex("\"$name\"\\s*:\\s*(-?\\d+)").find(text)?.groupValues?.get(1)?.toIntOrNull()
            val charging = Regex("\"charging\"\\s*:\\s*(true|false)").find(text)?.groupValues?.get(1)?.let { it == "true" }
            val reason = Regex("\"quality_reason\"\\s*:\\s*\"([^\"]*)\"").find(text)?.groupValues?.get(1)
            val falling = Regex("\"falling\"\\s*:\\s*(true|false)").find(text)?.groupValues?.get(1)?.let { it == "true" }
            val torch = Regex("\"torch\"\\s*:\\s*(true|false)").find(text)?.groupValues?.get(1)?.let { it == "true" }
            val rotation = int("rotation")?.takeIf { it == 90 || it == 180 || it == 270 } ?: 0
            val health = CamHealth(int("battery"), charging, int("thermal"), int("quality"), reason, falling, torch, lens, rotation = rotation)
                .takeIf { it.battery != null || it.thermal != null || it.quality != null }
            val sleeping = Regex("\"sleeping\"\\s*:\\s*true").containsMatchIn(text)
            return Status(streaming == "true", viewers, age, lenses, lens, lensList, health, sleeping)
        }

        /** Cam's lenses as the two buttons: the widest below 1x for 0.5x, the one nearest 1x for 1x. */
        fun lensIdsOf(lenses: List<Pair<String, Float>>): Map<Lens, String> {
            val map = HashMap<Lens, String>()
            lenses.filter { it.second < 1f }.minByOrNull { it.second }?.let { map[Lens.ULTRAWIDE] = it.first }
            lenses.minByOrNull { kotlin.math.abs(it.second - 1f) }?.let { map[Lens.MAIN] = it.first }
            return map
        }

        /** The lens a tagged frame of [rows] rows came from (the page's lensOfRows), or null. */
        fun lensOfRows(rows: Int): Lens? {
            if (rows <= 0) return null
            val full = (rows + 7) / 8 * 8
            val camera = (full - rows) / 2
            return Lens.entries.firstOrNull { it.id == camera.toString() }
        }

        /**
         * The height of the first JPEG in [input] (an MJPEG stream), from its frame header, or null
         * if none comes within [limit] bytes. Reads no further than that header.
         */
        internal fun firstFrameRows(input: java.io.InputStream, limit: Int = MAX_HEADER_SCAN): Int? {
            var read = 0
            fun next(): Int {
                if (read >= limit) return -1
                val b = input.read()
                if (b >= 0) read++
                return b
            }
            // Find the start of a JPEG (FF D8).
            var previous = -1
            while (true) {
                val b = next()
                if (b < 0) return null
                if (previous == 0xFF && b == 0xD8) break
                previous = b
            }
            // Walk its segments to the frame header.
            while (true) {
                var b = next()
                if (b < 0) return null
                if (b != 0xFF) return null
                while (b == 0xFF) b = next() // fill bytes
                if (b < 0) return null
                val marker = b
                if (marker == 0xD9 || marker == 0xDA) return null // end of image, or the scan, before any frame header
                if (marker in 0xD0..0xD7 || marker == 0x01) continue // markers without a length
                val hi = next()
                val lo = next()
                if (hi < 0 || lo < 0) return null
                val length = (hi shl 8) or lo
                if (length < 2) return null
                val isFrameHeader = marker in 0xC0..0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC
                if (isFrameHeader) {
                    if (next() < 0) return null // sample precision
                    val h1 = next()
                    val h2 = next()
                    if (h1 < 0 || h2 < 0) return null
                    return (h1 shl 8) or h2
                }
                repeat(length - 2) { if (next() < 0) return null }
            }
        }

        internal fun formatFocusPoint(x: Float, y: Float): String =
            String.format(Locale.US, "%.4f,%.4f", x.coerceIn(0f, 1f), y.coerceIn(0f, 1f))

        /** The camera app keeps one decimal, so send (and remember) exactly that. */
        fun roundZoom(ratio: Float): Float = Math.round(ratio.coerceIn(MIN_ZOOM, MAX_ZOOM) * 10f) / 10f

        internal fun formatZoom(ratio: Float): String = String.format(Locale.US, "%.1f", roundZoom(ratio))
    }
}
