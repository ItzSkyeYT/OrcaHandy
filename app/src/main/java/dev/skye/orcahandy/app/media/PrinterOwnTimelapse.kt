package dev.skye.orcahandy.app.media

import android.content.Context
import dev.skye.orcahandy.core.lan.PrinterFile
import dev.skye.orcahandy.core.log.OrcaLog
import dev.skye.orcahandy.core.log.logFailure
import java.io.File
import java.io.OutputStream

/**
 * The printer's own timelapse of a print (the print's "Timelapse" on): Bambu's video, its head parked at each layer, put
 * beside OrcaHandy's own on the pick page (smoother than ours). Fetched from
 * the printer's storage, which only the home network reaches: a print that ended while the phone was out is noted and
 * fetched the next time the app opens at home.
 */
internal object PrinterOwnTimelapse {
    private const val TAG = "OrcaTimelapse"
    const val LABEL = "Printer camera, Bambu's"
    private const val PREFS = "printer_own_timelapses"
    private const val KEEP_MS = 3 * 24 * 60 * 60 * 1000L

    /** The printer's video begins at the first layer, as our first picture: how far before and after it its start may be. */
    private const val BEFORE_FIRST_PICTURE_MS = 5 * 60_000L
    private const val AFTER_FIRST_PICTURE_MS = 45 * 60_000L

    /** How far before the start in Bambu's history a video may seem to begin (the cloud's clock and the printer's). */
    private const val START_SLACK_MS = 60_000L

    /** A history entry started longer before our first picture isn't taken as this print's (one whose end never came). */
    private const val LONGEST_LATE_JOIN_MS = 12 * 60 * 60_000L

    /**
     * Which of [dated] (a video and when its name says it began) is the print's: the earliest from 5 minutes before our
     * first picture to 45 minutes after it, and not after the print's end. A print the app joined late (Android closed it;
     * the background check comes every 10 minutes) has its first picture long after the first layer: with its start from
     * Bambu's history ([startedAtMs]), the window reaches back to that start. No earlier print's video can begin after it.
     */
    internal fun <T> match(dated: List<Pair<T, Long>>, sinceMs: Long, endMs: Long, startedAtMs: Long?, notBefore: Long? = null): T? {
        var from = sinceMs - BEFORE_FIRST_PICTURE_MS
        if (startedAtMs != null && startedAtMs <= sinceMs) from = minOf(from, startedAtMs - START_SLACK_MS)
        // Never before the print before this one ended: its video (a print cancelled after its first layer) isn't this one's.
        if (notBefore != null) from = maxOf(from, notBefore + 1)
        val to = minOf(sinceMs + AFTER_FIRST_PICTURE_MS, endMs)
        return dated.filter { (_, began) -> began in from..to }.minByOrNull { it.second }?.first
    }

    /**
     * When the print running on [printerId] at [atMs] (our first picture) started, by Bambu's history [records]: the latest
     * entry started by then, unless it had ended before (this print isn't in the history yet) or started over 12 hours
     * before (an entry whose end never came). Null: no start known, our first picture alone decides.
     */
    internal fun startFromHistory(records: List<dev.skye.orcahandy.core.stats.PrintRecord>, printerId: String, atMs: Long): Long? {
        val latest = records.filter { it.printerId == printerId && it.startedAtEpochMs <= atMs + START_SLACK_MS }
            .maxByOrNull { it.startedAtEpochMs } ?: return null
        val ended = latest.endedAtEpochMs
        if (ended != null && ended < atMs - START_SLACK_MS) return null
        if (atMs - latest.startedAtEpochMs > LONGEST_LATE_JOIN_MS) return null
        return latest.startedAtEpochMs
    }

    data class Print(
        val printerId: String, val printerName: String, val printKey: String, val sinceMs: Long, val notedAt: Long,
        /** When the printer's print before this one ended, if seen ([match]'s notBefore). */
        val previousEndMs: Long? = null,
    ) {
        fun encode(): String = listOf(printerId, printerName, printKey, sinceMs.toString(), notedAt.toString(), previousEndMs?.toString().orEmpty())
            .joinToString("\u0001")

        companion object {
            /** Five fields from older versions, six now. */
            fun decode(text: String): Print? = text.split('\u0001').takeIf { it.size == 5 || it.size == 6 }?.let {
                Print(it[0], it[1], it[2], it[3].toLongOrNull() ?: return null, it[4].toLongOrNull() ?: return null, it.getOrNull(5)?.toLongOrNull())
            }
        }
    }

    /** The print ended while the printer was out of reach: its video is fetched at home. */
    fun remember(context: Context, print: Print) {
        prefs(context).edit().putString(print.printerId + "|" + print.printKey, print.encode()).apply()
        OrcaLog.i(TAG, "timelapse (printer's own): the printer made one; fetched when the phone is home")
    }

    fun pending(context: Context): List<Print> {
        val now = System.currentTimeMillis()
        val edit = prefs(context).edit()
        val all = prefs(context).all.mapNotNull { (key, value) ->
            (value as? String)?.let(Print::decode).also { if (it == null || now - it.notedAt > KEEP_MS) edit.remove(key) }
                ?.takeIf { now - it.notedAt <= KEEP_MS }
        }
        edit.apply()
        return all
    }

    fun forget(context: Context, print: Print) = forget(context, print.printerId, print.printKey)

    /** The print's timelapse was chosen on the pick page: its printer's video isn't wanted any more. */
    fun forget(context: Context, printerId: String, printKey: String) {
        prefs(context).edit().remove("$printerId|$printKey").apply()
    }

    /**
     * The same by the print's name, for a group made at [aroundMs]: a Cam's video can start a group under another key. Only
     * the latest such print noted before the group (with an hour's slack), so a reprint's noted fetch stays.
     */
    fun forgetByName(context: Context, printerId: String, jobName: String?, aroundMs: Long) {
        if (jobName == null) return
        val latest = prefs(context).all.mapNotNull { (key, value) -> (value as? String)?.let(Print::decode)?.let { key to it } }
            .filter { (_, p) -> p.printerId == printerId && TimelapseFolderRule.jobNameOf(p.printKey) == jobName && p.notedAt <= aroundMs + 60 * 60_000L && aroundMs - p.notedAt <= 24 * 60 * 60_000L }
            .maxByOrNull { (_, p) -> p.notedAt } ?: return
        prefs(context).edit().remove(latest.first).apply()
    }

    /**
     * One copy of a print's video at a time, from either path (the printer at home, or a Cam that copied it): the second
     * finds the first saved ([TimelapseChoices.has]) and isn't fetched.
     */
    val saving = Any()

    /**
     * The print's group holds the printer's own video already: only for a Cam's copy that came without its name on the
     * printer (an older Cam); otherwise [savedAlready].
     */
    fun broughtAlready(context: Context, printerId: String, printKey: String): Boolean =
        TimelapseChoices.has(context, printerId, printKey, TimelapseFolderRule.jobNameOf(printKey), LABEL)

    /**
     * The printer's video called [name] on printer [printerId] was saved here already, from either path (straight from
     * the printer, or a Cam's copy): each is kept once (by the print's group, the second of two prints
     * of one file lost its video).
     */
    fun savedAlready(context: Context, printerId: String, name: String): Boolean = savedPrintKey(context, printerId, name) != null

    /**
     * The print ([TimelapseFolderRule.key]) the printer's video [name] was saved with: a Cam's other videos of that print
     * join the same group, whatever the Cam knew of the print's start (two prints of one file before the
     * app opened swapped their groups). Null: not saved here.
     */
    fun savedPrintKey(context: Context, printerId: String, name: String): String? =
        (prefs(context, SAVED_NAMES).all["$printerId|$name"] as? String)?.substringAfter('\u0001', "")

    /** [name] on printer [printerId] was saved here for the print [printKey]: not again. Kept 30 days. */
    fun noteSaved(context: Context, printerId: String, name: String, printKey: String) {
        val prefs = prefs(context, SAVED_NAMES)
        val now = System.currentTimeMillis()
        val edit = prefs.edit().putString("$printerId|$name", "$now\u0001$printKey")
        prefs.all.forEach { (key, value) ->
            val at = (value as? String)?.substringBefore('\u0001')?.toLongOrNull() ?: 0L
            if (now - at > SAVED_NAMES_KEEP_MS) edit.remove(key)
        }
        edit.apply()
    }

    private fun prefs(context: Context, name: String) = context.applicationContext.getSharedPreferences(name, Context.MODE_PRIVATE)

    private const val SAVED_NAMES = "printer_videos_saved"
    private const val SAVED_NAMES_KEEP_MS = 30L * 24 * 60 * 60 * 1000

    @Volatile private var lastHomeTry = 0L

    /** The app opened at home: the prints noted while out get their printer's video now (at most every 10 minutes). */
    fun fetchPendingWhenHome(
        context: Context, media: MediaSaver, onSaved: (printerId: String, uri: String) -> Unit,
        list: (printerId: String) -> List<PrinterFile>?, write: (printerId: String, path: String, out: OutputStream) -> Long,
        startOf: (Print) -> Long? = { null },
    ) {
        val now = System.currentTimeMillis()
        if (now - lastHomeTry < 10 * 60_000L) return
        lastHomeTry = now
        val prints = pending(context)
        if (prints.isEmpty()) return
        Thread({
            for (print in prints) {
                // A failure here (the gallery full) must never end the app: tried again at the next home check.
                val done = runCatching { fetch(context, media, onSaved, list, write, print, tries = 1, waitMs = 0, startOf = startOf) }
                    .logFailure(TAG, "timelapse (printer's own): fetching one noted while out").getOrDefault(false)
                if (done) forget(context, print)
            }
        }, "orca-printer-timelapse").apply { isDaemon = true }.start()
    }

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /**
     * Looks for the print's video on the printer, by when its name says it began, [tries] times [waitMs] apart
     * (the printer makes it after the print), and saves it beside ours. True when it's done with this print: saved, or
     * one of the print's was kept already (or the printer can't be reached: false, tried again later).
     */
    fun fetch(
        context: Context, media: MediaSaver, onSaved: (printerId: String, uri: String) -> Unit,
        list: (printerId: String) -> List<PrinterFile>?, write: (printerId: String, path: String, out: OutputStream) -> Long,
        print: Print, tries: Int, waitMs: Long,
        /** The print's start by Bambu's history, asked at each try (the history may come in meanwhile). */
        startOf: (Print) -> Long? = { null },
    ): Boolean {
        repeat(tries) { attempt ->
            if (attempt > 0) Thread.sleep(waitMs)
            if (TimelapseChoices.keptOneOf(print.printerId, print.printKey, TimelapseFolderRule.jobNameOf(print.printKey), print.notedAt)) {
                OrcaLog.i(TAG, "timelapse (printer's own): one of this print's was kept already, this one not saved")
                return true
            }
            val files = runCatching { list(print.printerId) }.logFailure(TAG, "timelapse (printer's own): listing the printer's videos").getOrNull()
                ?: return@repeat
            // By when its name says it began (the printer's clock, China's time, read right by PrinterVideos): the printer
            // starts it at the first layer, as our first picture, or after the print's start in Bambu's history ([match]).
            // The listing's file time is unchecked: only a printer whose names can't be read falls back on it.
            val dated = files.mapNotNull { f -> dev.skye.orcahandy.app.files.PrinterVideos.beganAt(f.name)?.let { f to it } }
            val started = runCatching { startOf(print) }.logFailure(TAG, "timelapse (printer's own): the print's start in Bambu's history").getOrNull()
            val found = if (dated.isNotEmpty()) {
                match(dated, print.sinceMs, print.notedAt, started, print.previousEndMs)
            } else {
                files.filter { (it.modifiedEpochSeconds ?: 0L) * 1000 >= print.sinceMs - 60_000 }.maxByOrNull { it.modifiedEpochSeconds ?: 0L }
            }
            if (found == null) {
                OrcaLog.i(
                    TAG,
                    "timelapse (printer's own): not on the printer yet, try ${attempt + 1} of $tries (first picture ${print.sinceMs / 1000}, " +
                        "start ${started?.div(1000) ?: "not in Bambu's history"}, end ${print.notedAt / 1000}; videos began ${dated.map { it.second / 1000 }.sorted().takeLast(4)})",
                )
                return@repeat
            }
            val video = File(context.cacheDir, "printer-timelapse-${System.currentTimeMillis()}.mp4")
            // One path at a time: a Cam's copy coming meanwhile waits, then finds this one saved.
            synchronized(saving) { try {
                if (savedAlready(context, print.printerId, found.name)) {
                    OrcaLog.i(TAG, "timelapse (printer's own): this video was saved here already (a Cam brought it), not fetched again")
                    return true
                }
                val bytes = runCatching { video.outputStream().use { out -> write(print.printerId, found.path, out) } }
                    .logFailure(TAG, "timelapse (printer's own): downloading it").getOrNull() ?: return@repeat
                if (bytes <= 0L || (found.sizeBytes != null && found.sizeBytes != bytes)) {
                    OrcaLog.w(TAG, "timelapse (printer's own): came incomplete ($bytes of ${found.sizeBytes} bytes)")
                    return@repeat
                }
                if (TimelapseChoices.keptOneOf(print.printerId, print.printKey, TimelapseFolderRule.jobNameOf(print.printKey), print.notedAt)) {
                    OrcaLog.i(TAG, "timelapse (printer's own): one of this print's was kept while it came, not saved")
                    return true
                }
                val saved = media.saveFile(media.fileName(print.printerName, MediaSaver.Kind.VIDEO, "timelapse $LABEL"), MediaSaver.Kind.VIDEO, video)
                noteSaved(context, print.printerId, found.name, print.printKey)
                OrcaLog.i(TAG, "timelapse (printer's own): $bytes bytes saved beside OrcaHandy's")
                // Saved: done with it, whatever the pick page does next (a failure there must not save it again later).
                runCatching {
                    TimelapseChoices.saved(context, print.printKey, print.printerId, print.printerName, TimelapseFolderRule.jobNameOf(print.printKey), saved.toString(), LABEL, onSaved)
                }.logFailure(TAG, "timelapse (printer's own): putting it beside the others")
                return true
            } finally {
                video.delete()
            } }
        }
        OrcaLog.w(TAG, "timelapse (printer's own): not found on the printer after $tries tries")
        return false
    }
}
