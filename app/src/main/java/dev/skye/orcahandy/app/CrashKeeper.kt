package dev.skye.orcahandy.app

import android.content.Context
import android.os.Build
import dev.skye.orcahandy.core.log.Redact
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The last crash, kept so the next start can offer to report it: its trace goes into the log file
 * ([LogKeeper.crashed]) and into a small file of its own, redacted. Nothing leaves the phone unless the user sends it.
 */
object CrashKeeper {
    private const val FILE = "last_crash.txt"

    /** A crash kept from an earlier run: when, on which thread, its first line, and the whole text. */
    data class Crash(val atMs: Long, val thread: String, val headline: String, val text: String)

    /** In front of the handler already there (Android's own, which ends the process), which still runs after. */
    fun install(context: Context) {
        val app = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            // Nothing here may throw: the process is already going down.
            runCatching {
                val trace = error.stackTraceToString()
                LogKeeper.crashed(thread, trace)
                file(app).writeText(Redact.text(text(System.currentTimeMillis(), thread.name, trace)))
            }
            previous?.uncaughtException(thread, error)
        }
    }

    /** The crash kept, or null. */
    fun read(context: Context): Crash? = runCatching {
        val f = file(context).takeIf { it.isFile && it.length() > 0 } ?: return null
        parse(f.readText(), f.lastModified())
    }.getOrNull()

    fun clear(context: Context) {
        runCatching { file(context).delete() }
    }

    /** The kept text's layout: "Crash 2026-12-17 14:12:03 +0100 on thread main", then the trace. */
    fun text(atMs: Long, thread: String, trace: String): String =
        "Crash ${SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.ROOT).format(Date(atMs))} on thread $thread, " +
            "${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}\n\n" + trace.trimEnd()

    fun parse(text: String, fileMs: Long): Crash {
        val first = text.lineSequence().firstOrNull().orEmpty()
        val thread = first.substringAfter(" on thread ", "").substringBefore(',').ifEmpty { "?" }
        val headline = text.substringAfter("\n\n", text).lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty()
        return Crash(fileMs, thread, headline.take(200), text)
    }

    private fun file(context: Context) = File(context.filesDir, FILE)
}
