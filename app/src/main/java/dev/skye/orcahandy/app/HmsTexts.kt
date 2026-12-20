package dev.skye.orcahandy.app

import android.content.Context
import android.util.Log
import dev.skye.orcahandy.core.HmsCatalog
import dev.skye.orcahandy.core.PrinterAlert
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

/**
 * Bambu's explanations of its printers' messages, one list per printer type, downloaded monthly and kept on
 * the phone so they work offline. Only the language and the printer type (the serial's first
 * three characters) go to Bambu, as Bambu Studio sends them. Lookups read memory only: the lists are read
 * from the phone, or downloaded, off the main thread by [refreshIfDue].
 */
object HmsTexts {
    private const val TAG = "OrcaHms"
    private const val MONTH_MS = 30L * 24 * 60 * 60 * 1000
    private const val MAX_BYTES = 4_000_000

    private val catalogs = ConcurrentHashMap<String, HmsCatalog>()
    private val working = ConcurrentHashMap.newKeySet<String>()

    private fun file(context: Context, type: String) = File(context.filesDir, "hms/hms_en_$type.json")

    /** Bambu's words for [alert] on the printer with [serial], or null (not known, or the list not here yet). */
    fun explain(serial: String?, alert: PrinterAlert): String? =
        serial?.let { catalogs[HmsCatalog.printerType(it)]?.explain(alert) }

    /** Bambu's words for a print error code, or null. */
    fun explainError(serial: String?, code: Long): String? =
        serial?.let { catalogs[HmsCatalog.printerType(it)]?.explainError(code) }

    /** Reads the lists kept on the phone, and downloads those missing or a month old. Returns at once. */
    fun refreshIfDue(context: Context, serials: Collection<String>) {
        val app = context.applicationContext
        for (type in serials.map(HmsCatalog::printerType).filter { it.length == 3 }.toSet()) {
            if (!working.add(type)) continue
            Thread({
                try {
                    refresh(app, type)
                } catch (error: Throwable) {
                    Log.w(TAG, "Bambu's message list for $type: ${error.javaClass.simpleName}")
                } finally {
                    working.remove(type)
                }
            }, "hms-texts").apply { isDaemon = true }.start()
        }
    }

    private fun refresh(context: Context, type: String) {
        val file = file(context, type)
        if (catalogs[type] == null && file.isFile) {
            (HmsCatalog.parse(file.readText()) as? HmsCatalog.Parsed.Catalog)?.let { catalogs[type] = it.catalog }
        }
        if (file.isFile && System.currentTimeMillis() - file.lastModified() < MONTH_MS) return
        val connection = URL(HmsCatalog.url(type, catalogs[type]?.version ?: 0)).openConnection() as HttpURLConnection
        connection.connectTimeout = 15_000
        connection.readTimeout = 30_000
        connection.setRequestProperty("User-Agent", "OrcaHandy")
        val body = try {
            if (connection.responseCode != 200) return
            // A plain capped read: InputStream.readNBytes is Android 13 and newer (minSdk is 28).
            connection.inputStream.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(16 * 1024)
                while (out.size() < MAX_BYTES) {
                    val n = input.read(buffer, 0, minOf(buffer.size, MAX_BYTES - out.size()))
                    if (n < 0) break
                    out.write(buffer, 0, n)
                }
                out.toString("UTF-8")
            }
        } finally {
            connection.disconnect()
        }
        when (val parsed = HmsCatalog.parse(body)) {
            is HmsCatalog.Parsed.Catalog -> {
                file.parentFile?.mkdirs()
                val temp = File(file.parentFile, file.name + ".new")
                temp.writeText(body)
                if (temp.renameTo(file)) catalogs[type] = parsed.catalog
                Log.i(TAG, "Bambu's message list for $type: ${parsed.catalog.size} texts, version ${parsed.catalog.version}")
            }
            HmsCatalog.Parsed.UpToDate -> {
                file.setLastModified(System.currentTimeMillis())
                Log.i(TAG, "Bambu's message list for $type: up to date")
            }
            null -> Log.w(TAG, "Bambu's message list for $type: an answer it couldn't read")
        }
    }
}
