package dev.skye.orcahandy.app.slicer

import android.content.Context
import android.util.Log
import dev.skye.orcahandy.app.guest.GuestRuntime
import dev.skye.orcahandy.core.log.LogWords
import dev.skye.orcahandy.core.log.OrcaLog
import dev.skye.orcahandy.core.log.logFailure
import dev.skye.orcahandy.core.slicer.SliceEvent
import dev.skye.orcahandy.core.slicer.SliceFilament
import dev.skye.orcahandy.core.slicer.SliceProtocol
import dev.skye.orcahandy.core.slicer.SliceRequest
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Runs OrcaSlicer's engine (native/slicer/orcahandy_slicer.cpp) as a child process.
 *
 * The engine is shipped as liborcahandy_slicer.so so Android extracts it to nativeLibraryDir, the
 * only place an app may start programs from. On arm64 phones it is the native Android build
 * (native/slicer/android) and runs as it is; an older build's x86-64 engine runs
 * under the QEMU the app carries for Bambu's plugin (GuestRuntime), a stepping stone.
 * On an x86-64 device (the test emulator) the static x86-64 engine runs as it is.
 * Which one this build has is read from the file's ELF header, not assumed from the phone.
 */
class SlicerEngine(private val context: Context) {
    private val binary = File(context.applicationInfo.nativeLibraryDir, "liborcahandy_slicer.so")
    /** TBB's memory allocator, for the arm64 engine ([memory]). */
    private val allocator = File(context.applicationInfo.nativeLibraryDir, "libengine_malloc.so")
    private val qemu = GuestRuntime(context).emulator
    private val tmp = File(context.cacheDir, "slicer-qemu-tmp")

    @Volatile
    private var running: Process? = null

    /** How this phone runs the engine, or null when this build doesn't carry it. */
    val mode: Mode? by lazy {
        when {
            !binary.isFile -> null
            isX86_64 -> Mode.NATIVE_X86_64
            elfMachine(binary) == EM_AARCH64 -> Mode.NATIVE_ARM64
            qemu.isFile -> Mode.QEMU
            else -> null
        }
    }

    enum class Mode(val label: String) {
        NATIVE_X86_64("OrcaSlicer engine, x86-64"),
        NATIVE_ARM64("OrcaSlicer engine, arm64"),
        QEMU("OrcaSlicer engine under QEMU"),
    }

    /** Which engine this is: its size and its first bytes, where the build's own number is. */
    fun mark(): String = runCatching {
        binary.inputStream().use { input ->
            val head = ByteArray(8192)
            var n = 0
            while (n < head.size) { val got = input.read(head, n, head.size - n); if (got < 0) break; n += got }
            "${binary.length()}-${head.copyOf(n).contentHashCode()}"
        }
    }.logFailure(TAG, "reading the engine's file").getOrDefault("none")

    /**
     * Slices one request; [onProgress] gets the engine's progress. Returns its last event: done or
     * failed. Blocking: call it off the main thread. [stopped] says Stop was tapped ([cancel]): the engine is ended, also
     * when that came just before it started, and the run returns failed with [STOPPED].
     */
    fun run(request: SliceRequest, stopped: () -> Boolean = { false }, onProgress: (SliceEvent.Progress) -> Unit): SliceEvent {
        val mode = mode ?: return SliceEvent.Failed("engine", "This build of OrcaHandy has no slicing engine.").also {
            OrcaLog.e(TAG, "slice refused: this build has no slicing engine (binary ${if (binary.isFile) "there" else "missing"})")
        }
        OrcaLog.i(TAG, "slice request: ${describe(request)}; engine ${mode.name}")
        if (mode == Mode.NATIVE_ARM64 && memory && allocator.isFile) {
            var began = false
            val result = attempt(mode, request, allocator, stopped) { began = true; onProgress(it) }
            if (began || stopped() || result !is SliceEvent.Failed || result.error == STOPPED) return result
            // Not one word from it: this phone won't load the allocator. The engine does without, only slower.
            Log.w(TAG, "the engine didn't start with its own allocator: ${result.error}")
            OrcaLog.w(TAG, "the engine didn't start with its own allocator: ${result.error.take(300)}")
            memory = false
        }
        return attempt(mode, request, null, stopped, onProgress)
    }

    /**
     * Whether the engine gets its memory from TBB's allocator. Android's makes its threads queue for a few locks, which was
     * a sixth of the work (on a test phone: a 200 % Benchy with supports 20.7 s, with TBB's 17.5 s; the same G-code).
     */
    @Volatile
    private var memory = true

    private fun attempt(mode: Mode, request: SliceRequest, allocator: File?, stopped: () -> Boolean, onProgress: (SliceEvent.Progress) -> Unit): SliceEvent {
        val work = File(request.workDir).apply { mkdirs() }
        val requestFile = File(work, "request.json").apply {
            runCatching { writeText(request.toJson()) }.onFailure { OrcaLog.failed(TAG, "writing the slice request", it, OrcaLog.Level.ERROR) }.getOrThrow()
        }
        tmp.mkdirs()
        val command = when (mode) {
            Mode.NATIVE_X86_64, Mode.NATIVE_ARM64 -> listOf(binary.absolutePath, requestFile.absolutePath)
            Mode.QEMU -> listOf(qemu.absolutePath, binary.absolutePath, requestFile.absolutePath)
        }
        val builder = ProcessBuilder(command)
            .directory(work)
            .redirectError(File(work, "stderr.log"))
        builder.environment().apply {
            clear()
            put("PATH", "/system/bin")
            put("TMPDIR", tmp.absolutePath)
            put("HOME", work.absolutePath)
            put("LANG", "C.UTF-8")
            // glibc registers restartable sequences at start; Android's app sandbox may refuse the call.
            put("GLIBC_TUNABLES", "glibc.pthread.rseq=0")
            allocator?.let { put("LD_PRELOAD", it.absolutePath) }
        }
        val started = System.nanoTime()
        val process = try {
            builder.start()
        } catch (e: Exception) {
            OrcaLog.failed(TAG, "starting the slicing engine (${mode.name})", e, OrcaLog.Level.ERROR)
            return SliceEvent.Failed("engine", "The slicing engine couldn't start: ${e.message}")
        }
        running = process
        // Stop tapped while it was starting: [cancel] found nothing to end then. One of the two always sees the other.
        if (stopped()) process.destroy()
        OrcaLog.i(TAG, "slice started (${mode.name}${if (allocator != null) ", own allocator" else ""})")
        var last: SliceEvent? = null
        var otherLines = 0
        try {
            last = readEngineOutput(process.inputStream, stopped, onProgress) { line ->
                Log.d(TAG, line.take(300))
                if (otherLines++ < MAX_OTHER_LINES) OrcaLog.d(TAG, "engine says: ${line.take(300)}")
            }
            // Stopped, it has had its kill already: a moment, not the half minute a finished one gets to close.
            process.waitFor(if (stopped()) 2 else 30, TimeUnit.SECONDS)
        } finally {
            running = null
            if (process.isAlive) process.destroyForcibly()
        }
        val seconds = (System.nanoTime() - started) / 1e9
        Log.i(TAG, "slice ${mode.name}: exit ${runCatching { process.exitValue() }.getOrNull()} after ${"%.1f".format(seconds)} s")
        val exit = runCatching { process.exitValue() }.getOrNull()
        val stderr = runCatching { File(work, "stderr.log").takeIf { it.isFile }?.readText()?.trim().orEmpty() }
            .logFailure(TAG, "reading the engine's error file").getOrDefault("")
        val signal = if (exit != null && exit > 128) " (signal ${exit - 128})" else ""
        when (val event = last) {
            is SliceEvent.Done -> {
                val r = event.result
                OrcaLog.i(TAG, "slice done in ${"%.1f".format(seconds)} s, exit $exit: ${r.layers} layers, print ${r.printSeconds} s, " +
                    "${"%.1f".format(r.weightGrams)} g, ${"%.0f".format(r.filamentMm)} mm filament, support ${r.supportUsed}, bed ${r.bedType}, " +
                    "gcode ${fileSize(r.gcodePath)}" + (r.gcode3mfPath?.let { ", 3mf ${fileSize(it)}" } ?: "") + (r.previewPath?.let { ", layers ${fileSize(it)}" } ?: ""))
                r.warnings.forEach { OrcaLog.w(TAG, "engine warning: ${it.take(400)}") }
            }
            is SliceEvent.Failed -> OrcaLog.e(TAG, "slice failed in stage ${event.stage} after ${"%.1f".format(seconds)} s, exit $exit$signal: ${event.error.take(500)}")
            else -> if (stopped()) OrcaLog.i(TAG, "slice stopped by the user after ${"%.1f".format(seconds)} s, exit $exit$signal")
            else OrcaLog.e(TAG, "the engine ended without a result after ${"%.1f".format(seconds)} s, exit $exit$signal")
        }
        if (stderr.isNotEmpty() && last !is SliceEvent.Done && !stopped()) OrcaLog.w(TAG, "engine's error output: ${stderr.takeLast(600)}")
        return last ?: SliceEvent.Failed(
            "engine",
            if (stopped()) STOPPED else "The slicing engine stopped (exit ${runCatching { process.exitValue() }.getOrNull()}). " +
                File(work, "stderr.log").takeIf { it.isFile }?.readText()?.takeLast(300).orEmpty(),
        )
    }

    /**
     * Ends the engine that's running. Who asks says so first through [run]'s stopped, so that one about to start is
     * ended as well: a Stop has to stop.
     */
    fun cancel() {
        val process = running
        OrcaLog.i(TAG, "slice: stop asked" + if (process == null) " (nothing running yet)" else "")
        process?.destroy()
    }

    /** What the request asks, in one line: presets, filaments, plate, the changed settings and the object count. */
    private fun describe(request: SliceRequest): String = buildString {
        fun preset(path: String) = File(path).nameWithoutExtension
        append("printer ").append(preset(request.machine))
        append(", process ").append(preset(request.process))
        val spools = request.filaments.ifEmpty { listOf(SliceFilament(request.filament, request.filamentColour, request.filamentBambuId)) }
        append(", filaments ")
        append(spools.withIndex().joinToString("; ") { (i, f) -> "${i + 1}: ${preset(f.preset)}" + (f.colour?.let { " #$it" } ?: "") + (f.bambuId?.let { " $it" } ?: "") })
        append(", bed ").append(request.bedType ?: "default")
        append(", ").append(request.objects.size.coerceAtLeast(if (request.model.isNotEmpty()) 1 else 0)).append(" object(s)")
        request.objects.forEach { o -> if (o.overrides.isNotEmpty()) append(" [").append(o.name).append(" on ").append(o.extruder).append(": ").append(o.overrides.entries.joinToString(", ") { (k, v) -> "$k=$v" }).append(']') }
        append(", ").append(request.overrides.size).append(" changed setting(s)")
        if (request.overrides.isNotEmpty()) append(": ").append(request.overrides.entries.joinToString(", ") { (k, v) -> "$k=$v" })
        request.wipeTower?.let { append(", prime tower at ").append(it.first).append(',').append(it.second) }
        request.flushMultiplier?.let { append(", flush x").append(it) }
    }

    private fun fileSize(path: String): String = runCatching { LogWords.size(File(path).length()) }.getOrDefault("?")

    private companion object {
        const val TAG = "OrcaSlicer"
        const val MAX_OTHER_LINES = 20
        const val STOPPED = "Stopped."
        val isX86_64: Boolean = System.getProperty("os.arch").orEmpty().let { it == "x86_64" || it == "amd64" }
        const val EM_AARCH64 = 183

        /** The ELF header's e_machine (bytes 18-19, little endian), or -1 when it isn't an ELF file. */
        fun elfMachine(file: File): Int = runCatching {
            file.inputStream().use { input ->
                val head = ByteArray(20)
                if (input.read(head) < 20 || head[0] != 0x7f.toByte() || head[1] != 'E'.code.toByte()) return@use -1
                (head[18].toInt() and 0xff) or ((head[19].toInt() and 0xff) shl 8)
            }
        }.logFailure(TAG, "reading the engine's ELF header").getOrDefault(-1)
    }
}

/**
 * The engine's output to its last event: done or failed, or null when it said neither. [other] gets its other lines.
 * Stop kills the engine and Android closes its output under this read ("read interrupted by close() on another
 * thread"): with [stopped] that's the stop, not an error; without, the error goes on up.
 */
internal fun readEngineOutput(
    output: java.io.InputStream,
    stopped: () -> Boolean,
    onProgress: (SliceEvent.Progress) -> Unit,
    other: (String) -> Unit,
): SliceEvent? {
    var last: SliceEvent? = null
    try {
        output.bufferedReader().useLines { lines ->
            lines.forEach { line ->
                when (val event = SliceProtocol.parseLine(line)) {
                    is SliceEvent.Progress -> onProgress(event)
                    is SliceEvent.Done, is SliceEvent.Failed -> last = event
                    null -> if (line.isNotBlank()) other(line)
                }
            }
        }
    } catch (e: java.io.IOException) {
        if (!stopped()) throw e
    }
    return last
}
