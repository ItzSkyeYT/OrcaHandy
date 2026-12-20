package dev.skye.orcahandy.app

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Process
import android.os.SystemClock
import android.util.Log
import dev.skye.orcahandy.core.log.OrcaLog
import dev.skye.orcahandy.core.log.Redact
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * OrcaHandy's own log, kept on the phone in files: everything the app does. Android's log on a phone can reach back
 * only about 8 minutes, so by the time a failed print was looked at, what the app had sent was gone. Every line any
 * of the app's processes writes to Android's log is copied here as it comes, from the moment the app starts
 * (Application.onCreate), redacted ([Redact]) on the way.
 *
 * Files: `Android/data/dev.skye.orcahandy/files/logs/` (app-specific external storage, no permission needed, read with
 * `adb shell 'cat /sdcard/Android/data/dev.skye.orcahandy/files/logs/orcahandy*.log'`, oldest first): `orcahandy.log` is the one
 * being written; at [PART_BYTES] it becomes `orcahandy-<when it began>.log` and a new one starts. The oldest parts go
 * once all of them pass [KEEP_BYTES], or when older than [KEEP_DAYS] days. Report a problem reads them all.
 *
 * Logcat's own `-f` writes in blocks and loses the last one when the process dies, so lines
 * are read here and written one by one; a crash's trace is written straight from the crash handler ([crashed]); and at
 * a start, the lines the last run wrote after its file stopped (a process killed mid-line, the runtime's own crash
 * lines) are fetched from Android's log while it still has them.
 */
object LogKeeper {
    private const val TAG = "OrcaLogKeeper"
    const val FOLDER = "logs"
    const val CURRENT = "orcahandy.log"

    /** A file's size before the next one starts. */
    const val PART_BYTES = 1L * 1024 * 1024

    /** All files together, at most: about a few days of a phone in use. */
    const val KEEP_BYTES = 10L * 1024 * 1024

    const val KEEP_DAYS = 5

    /** A tag writing more than this in a minute is left out until the minute ends (a runaway loop can't empty the log). */
    const val TAG_LINES_PER_MINUTE = 1500

    @Volatile private var started = false
    @Volatile private var writer: Writer? = null

    /** The app's folder of logs; null when the phone's storage isn't there (it then falls back to internal storage). */
    fun folder(context: Context): File =
        (context.getExternalFilesDir(FOLDER) ?: File(context.filesDir, FOLDER)).apply { mkdirs() }

    /** Every kept file, oldest first, the one being written last. */
    fun files(context: Context): List<File> = LogFiles.ordered(folder(context).listFiles()?.toList().orEmpty())

    fun start(context: Context) {
        if (started) return
        started = true
        val app = context.applicationContext
        installSink()
        CrashKeeper.install(app)
        val dir = folder(app)
        val head = startLine(app)
        // Through Android's log, so it lands in the file in time order, after what the last run left unwritten.
        Log.i(TAG, head)
        Thread({ keep(dir, head) }, "orca-log-keeper").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
            start()
        }
    }

    /** OrcaLog's lines go to Android's log (and so here), cut in pieces Android takes whole (about 4 KB each). */
    private fun installSink() {
        OrcaLog.sink = OrcaLog.Sink { level, tag, message ->
            val priority = when (level) {
                OrcaLog.Level.DEBUG -> Log.DEBUG
                OrcaLog.Level.INFO -> Log.INFO
                OrcaLog.Level.WARN -> Log.WARN
                OrcaLog.Level.ERROR -> Log.ERROR
            }
            for (piece in LogFiles.pieces(message, LOG_PIECE)) Log.println(priority, tag, piece)
        }
    }

    private const val LOG_PIECE = 3800

    /** The first line of every run: which build on which phone, so a file read later says what wrote it. */
    private fun startLine(context: Context): String {
        val (name, code) = versionOf(context)
        val type = if (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) "debug" else "release"
        return "---- OrcaHandy $name ($code, $type, ${context.packageName}) started, pid ${Process.myPid()}, " +
            "${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) ----"
    }

    /** A line the keeper writes itself, now, with this process's and this thread's ids. */
    private fun stampHere(level: Char, tag: String, message: String): String =
        LogFiles.stamp(System.currentTimeMillis(), Process.myPid(), level, tag, message, Process.myTid())

    private fun keep(dir: File, head: String) {
        val current = File(dir, CURRENT)
        runCatching { LogFiles.adoptOldName(dir) }
        val tail = runCatching { LogFiles.lastLines(current, DEDUP_LINES) }.getOrDefault(emptyList())
        // From the last line the previous run kept, to fetch what it didn't get to write; with no file, everything
        // Android still has of this app. Never from a time to come (a clock set back would hold every line until then).
        // Right after a crash the last kept line is less than a second old: still from there (the lines seen are skipped
        // below), else the whole buffer came again, the previous run's lines twice.
        val since = tail.lastOrNull()?.let(LogFiles::epochMsOf)?.takeIf { it <= System.currentTimeMillis() }
        val out = Writer(dir).also { writer = it }
        val args = mutableListOf("logcat", "-v", "threadtime", "-v", "year")
        if (since != null) args += listOf("-T", LogFiles.logcatTime(since))
        // A filter that changes nothing (everything is kept from V up): it marks this reader as the log keeper's.
        args += listOf("$TAG:V", "*:V")
        val process = try {
            ProcessBuilder(args).redirectErrorStream(true).start()
        } catch (failure: Exception) {
            Log.w(TAG, "log not kept: ${failure.javaClass.simpleName}")
            out.raw(stampHere('I', TAG, head))
            out.raw(stampHere('W', TAG, "log not kept: ${failure.javaClass.simpleName}"))
            return
        }
        val seen = HashSet(tail)
        var catchingUp = since != null
        val filter = LineFilter(TAG_LINES_PER_MINUTE)
        try {
            process.inputStream.bufferedReader().forEachLine { line ->
                if (catchingUp) {
                    // The lines the last run kept (redacted) come again first: skipped; the first new one ends the
                    // catching up.
                    if (Redact.text(line) in seen) return@forEachLine
                    catchingUp = false
                    seen.clear()
                }
                if (line.startsWith("--------- beginning of")) return@forEachLine
                when (val verdict = filter.check(line, SystemClock.elapsedRealtime())) {
                    LineFilter.Verdict.Keep -> out.line(Redact.text(line))
                    LineFilter.Verdict.Drop -> Unit
                    is LineFilter.Verdict.KeepAfter -> {
                        out.raw(stampHere('W', TAG, verdict.note))
                        out.line(Redact.text(line))
                    }
                }
            }
        } catch (failure: Exception) {
            Log.w(TAG, "log keeping stopped: ${failure.javaClass.simpleName}")
        } finally {
            process.destroy()
        }
    }

    /** Lines of the last run compared against when catching up. */
    private const val DEDUP_LINES = 200

    /**
     * A crash, written straight to the file as the runtime would log it: the process is going down, and the reader
     * thread may not get the runtime's own lines in time. Never throws.
     */
    fun crashed(thread: Thread, trace: String) {
        val out = writer ?: return
        runCatching {
            val now = System.currentTimeMillis()
            val pid = Process.myPid()
            out.raw(LogFiles.stamp(now, pid, 'E', "AndroidRuntime", "FATAL EXCEPTION: ${thread.name}"))
            trace.lineSequence().filter { it.isNotBlank() }.forEach { out.raw(LogFiles.stamp(now, pid, 'E', "AndroidRuntime", Redact.text(it))) }
        }
    }

    private fun versionOf(context: Context): Pair<String, Long> = runCatching {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        (info.versionName ?: "?") to (if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else @Suppress("DEPRECATION") info.versionCode.toLong())
    }.getOrDefault("?" to 0L)

    /** The file being written, a line at a time and straight to the disk, rotating and pruning as it goes. */
    private class Writer(private val dir: File) {
        private val file = File(dir, CURRENT)
        private var out = FileOutputStream(file, true)
        private var size = file.length()
        private var firstLineMs: Long = LogFiles.firstLineMs(file) ?: System.currentTimeMillis()

        init {
            runCatching { LogFiles.prune(dir, KEEP_BYTES, KEEP_DAYS, System.currentTimeMillis()) }
        }

        @Synchronized
        fun line(text: String) = raw(text)

        @Synchronized
        fun raw(text: String) {
            try {
                if (size == 0L) firstLineMs = LogFiles.epochMsOf(text) ?: System.currentTimeMillis()
                val bytes = (text + "\n").toByteArray()
                out.write(bytes)
                size += bytes.size
                if (size >= PART_BYTES) rotate()
            } catch (_: Exception) {
                // A full disk or a removed card: the app goes on without its log.
            }
        }

        private fun rotate() {
            out.close()
            // Two parts begun in the same second share a name: the second gets a number, never truncating the
            // newest log because a rename failed.
            val name = LogFiles.partName(firstLineMs)
            val moved = generateSequence(0) { it + 1 }.take(20)
                .map { n -> File(dir, if (n == 0) name else name.removeSuffix(".log") + "-$n.log") }
                .firstOrNull { target -> !target.exists() && file.renameTo(target) } != null
            if (!moved) {
                // Couldn't set it aside: keep writing to the end of it rather than lose it.
                out = FileOutputStream(file, true)
                return
            }
            out = FileOutputStream(file, false)
            size = 0
            runCatching { LogFiles.prune(dir, KEEP_BYTES, KEEP_DAYS, System.currentTimeMillis()) }
        }
    }
}

/**
 * The log keeper's rules that need no phone: file order and names, pruning, logcat's line shape, the line filter.
 * Kept apart so unit tests can hold them (LogFilesTest).
 */
object LogFiles {
    /** "orcahandy-20261217-141203.log": the time its first line was written, so names sort by time. */
    fun partName(firstLineMs: Long): String =
        "orcahandy-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(Date(firstLineMs)) + ".log"

    /** The kept files (any `*.log` in the folder), oldest first by when each was last written, the current one last. */
    fun ordered(files: List<File>): List<File> {
        val logs = files.filter { it.isFile && it.name.endsWith(".log") }
        val current = logs.firstOrNull { it.name == LogKeeper.CURRENT }
        return logs.filter { it !== current }.sortedWith(compareBy<File>({ it.lastModified() }, { it.name })) + listOfNotNull(current)
    }

    /**
     * Deletes the oldest parts (never the current file) until all files hold [keepBytes] at most, and every part last
     * written more than [keepDays] days before [now]. Returns what was deleted.
     */
    fun prune(dir: File, keepBytes: Long, keepDays: Int, now: Long): List<String> {
        val all = ordered(dir.listFiles()?.toList().orEmpty())
        val deleted = mutableListOf<String>()
        var total = all.sumOf { it.length() }
        for (file in all) {
            if (file.name == LogKeeper.CURRENT) continue
            val old = now - file.lastModified() > keepDays * DAY_MS
            if (total > keepBytes || old) {
                val size = file.length()
                if (file.delete()) {
                    total -= size
                    deleted += file.name
                }
            }
        }
        return deleted
    }

    /** An older log keeper kept its previous file as `orcahandy.1.log`: it becomes a part like the others. */
    fun adoptOldName(dir: File) {
        val old = File(dir, "orcahandy.1.log")
        if (old.isFile) {
            val at = firstLineMs(old) ?: old.lastModified()
            val modified = old.lastModified()
            val target = File(dir, partName(at))
            if (!target.exists() && old.renameTo(target)) target.setLastModified(modified)
        }
    }

    /** The last [count] lines of [file], read from its end. */
    fun lastLines(file: File, count: Int): List<String> {
        if (!file.isFile || file.length() == 0L) return emptyList()
        val take = minOf(file.length(), 256L * 1024)
        val bytes = ByteArray(take.toInt())
        java.io.RandomAccessFile(file, "r").use { raf ->
            raf.seek(file.length() - take)
            raf.readFully(bytes)
        }
        val lines = String(bytes, Charsets.UTF_8).split('\n').filter { it.isNotEmpty() }
        // The first piece may be the end of a line cut by the read.
        return (if (take < file.length()) lines.drop(1) else lines).takeLast(count)
    }

    /** When [file]'s first line was written, from its timestamp. */
    fun firstLineMs(file: File): Long? = runCatching {
        if (!file.isFile || file.length() == 0L) return null
        file.bufferedReader().use { reader -> generateSequence { reader.readLine() }.take(20).firstNotNullOfOrNull(::epochMsOf) }
    }.getOrNull()

    /** logcat's `-v threadtime -v year` shape: "2026-12-17 14:12:03.123  1234  1250 I Tag     : message". */
    private val SHAPE = Regex("""^(\d{4}-\d\d-\d\d \d\d:\d\d:\d\d\.\d{3})\s+(\d+)\s+(\d+)\s+([VDIWEFA])\s+(.*?)\s*: (.*)$""")

    private val TIME = Regex("""^(\d{4}-\d\d-\d\d \d\d:\d\d:\d\d\.\d{3})""")

    /**
     * The time a line was written, in ms since 1970, in the phone's time zone; null for a line of another shape. Lines
     * without a year ("12-15 16:07:28.791", an older log keeper's) get this year, or last year when that would put
     * them more than a day ahead ([nowMs]): else an upgraded phone's oldest file read as "Empty".
     */
    fun epochMsOf(line: String, nowMs: Long = System.currentTimeMillis()): Long? {
        TIME.find(line)?.groupValues?.get(1)?.let { time ->
            return runCatching { SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.ROOT).parse(time)?.time }.getOrNull()
        }
        val time = YEARLESS.find(line)?.groupValues?.get(1) ?: return null
        val year = java.util.Calendar.getInstance().apply { timeInMillis = nowMs }.get(java.util.Calendar.YEAR)
        fun at(y: Int) = runCatching { SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.ROOT).parse("$y-$time")?.time }.getOrNull()
        val thisYear = at(year) ?: return null
        return if (thisYear > nowMs + DAY_MS) at(year - 1) else thisYear
    }

    private val YEARLESS = Regex("""^(\d\d-\d\d \d\d:\d\d:\d\d\.\d{3})""")

    /** logcat's `-T` in seconds since 1970, which needs no time zone: "1734441123.456". */
    fun logcatTime(epochMs: Long): String = "${epochMs / 1000}.${(epochMs % 1000).toString().padStart(3, '0')}"

    /** A line in logcat's shape, for lines the keeper writes itself. */
    fun stamp(epochMs: Long, pid: Int, level: Char, tag: String, message: String, tid: Int = pid): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.ROOT).format(Date(epochMs)) +
            " ${pid.toString().padStart(5)} ${tid.toString().padStart(5)} $level ${tag.padEnd(8)}: $message"

    /** A line's level and tag, or null for a line of another shape (a trace's continuation keeps the last ones). */
    fun levelAndTag(line: String): Pair<Char, String>? = SHAPE.find(line)?.let { it.groupValues[4][0] to it.groupValues[5] }

    /** [text] cut at line ends into pieces of [max] characters at most (a longer line is cut where it must be). */
    fun pieces(text: String, max: Int): List<String> {
        if (text.length <= max) return listOf(text)
        val out = mutableListOf<String>()
        val piece = StringBuilder()
        for (line in text.split('\n')) {
            var rest = line
            while (rest.length > max) {
                if (piece.isNotEmpty()) { out += piece.toString(); piece.clear() }
                out += rest.take(max)
                rest = rest.drop(max)
            }
            if (piece.isNotEmpty() && piece.length + 1 + rest.length > max) { out += piece.toString(); piece.clear() }
            if (piece.isNotEmpty()) piece.append('\n')
            piece.append(rest)
        }
        if (piece.isNotEmpty()) out += piece.toString()
        return out
    }

    private const val DAY_MS = 24L * 60 * 60 * 1000
}

/**
 * Which lines are kept. Everything of the app's own, and every warning and error, is; below warnings, the window and
 * graphics plumbing Android writes on every touch and frame (Samsung's above all) is left out, and a tag that writes
 * more than [perMinute] lines in a minute is cut for the rest of that minute, with one line saying how many went.
 */
class LineFilter(private val perMinute: Int) {
    sealed interface Verdict {
        data object Keep : Verdict
        data object Drop : Verdict
        /** Keep it, after a line of the keeper's own: [note]. */
        data class KeepAfter(val note: String) : Verdict
    }

    private var minuteStart = -1L
    private val counts = HashMap<String, Int>()
    private val cut = HashMap<String, Int>()
    private var lastTag: String? = null
    private var lastLevel = 'I'

    fun check(line: String, nowMs: Long): Verdict {
        val parsed = LogFiles.levelAndTag(line)
        // A line of another shape (a message's second line) follows the one before it.
        val level = parsed?.first ?: lastLevel
        val tag = parsed?.second ?: lastTag ?: ""
        lastLevel = level
        lastTag = tag
        if (level !in "WEFA" && CHATTER.any { tag.startsWith(it) }) return Verdict.Drop
        if (level == 'W' && HARMLESS.any { (t, words) -> tag.startsWith(t) && line.contains(words) }) return Verdict.Drop
        var note: String? = null
        if (minuteStart < 0 || nowMs - minuteStart >= 60_000) {
            if (cut.isNotEmpty()) note = "left out in the last minute: " + cut.entries.joinToString(", ") { "${it.value} lines of ${it.key}" }
            minuteStart = nowMs
            counts.clear()
            cut.clear()
        }
        val count = (counts[tag] ?: 0) + 1
        counts[tag] = count
        if (count > perMinute && level !in "EFA") {
            cut[tag] = (cut[tag] ?: 0) + 1
            return Verdict.Drop
        }
        return if (note != null) Verdict.KeepAfter(note) else Verdict.Keep
    }

    companion object {
        /** Tags (by their start) of Android's window, input and graphics plumbing, left out below warnings. */
        val CHATTER = listOf(
            "ViewRootImpl", "InsetsController", "InsetsSourceConsumer", "ImeTracker", "InputMethodManager", "IMM_LC",
            "InputTransport", "BLASTBufferQueue", "SurfaceView", "SurfaceComposerClient", "SurfaceControl", "OpenGLRenderer",
            "HWUI", "Gralloc", "AdrenoGLES", "libEGL", "DecorView", "WindowOnBackDispatcher", "ScrollerOptimizationManager",
            "NativeCustomFrequencyManager", "MSHandlerLifeCycle", "CompatChangeReporter",
            // Samsung's name for ViewRootImpl, the real name of the one above, and the video decoders' own chatter (each
            // timelapse picture and camera view: about 400 lines an hour of a print on a Samsung phone).
            "VRI[", "CompatibilityChangeReporter", "GraphicsEnvironment", "TrafficStats", "CCodec", "Codec2Client",
            "BufferPoolAccessor", "MediaCodec", "ColorUtils",
        )

        /** Warnings Android repeats for nothing wrong: (tag start, words). Each picture decoded gave three. */
        val HARMLESS = listOf(
            "ColorUtils" to "expected specified color aspects",
            "CCodec" to "This behavior is subject to change",
            "BitmapFactory" to "Null Options, creating a new one",
            "WindowOnBackDispatcher" to "OnBackInvokedCallback is not enabled",
        )
    }
}
