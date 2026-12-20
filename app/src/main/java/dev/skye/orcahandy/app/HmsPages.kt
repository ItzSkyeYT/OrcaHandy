package dev.skye.orcahandy.app

import dev.skye.orcahandy.core.log.logFailure
import android.util.Log
import dev.skye.orcahandy.core.HmsWiki
import dev.skye.orcahandy.core.PrinterAlert
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

/**
 * The wiki page for a printer alert (its own page, not the wiki's home), found when "What it means" is tapped:
 *  1. the code in Bambu's list for the printer's model ([HmsWiki.listUrl]: the wiki's own HMS page uses it);
 *  2. else the wiki's search for the code ([HmsWiki.searchBody]);
 *  3. else Bambu's redirect, if it goes to a page about the code (not the wiki's home).
 * Null when all three answered and none has a page (the card then says so); the plain link when none could be
 * asked (offline). Remembered per model and code while the app runs.
 */
object HmsPages {
    private const val TAG = "HmsPages"
    private val known = ConcurrentHashMap<String, String>()
    private const val NONE = ""

    suspend fun find(alert: PrinterAlert, model: String?): String? {
        val key = "${model.orEmpty()}|${alert.code}"
        known[key]?.let { return it.ifEmpty { null } }
        return withContext(Dispatchers.IO) {
            var answered = false
            val page = HmsWiki.modelId(model)?.let { id ->
                get(HmsWiki.listUrl(id, alert))?.also { answered = true }?.let { HmsWiki.pageInList(it, alert) }
            } ?: post(HmsWiki.SEARCH_URL, HmsWiki.searchBody(alert))?.also { answered = true }?.let { HmsWiki.pageInSearch(it, alert) }
                ?: redirect(alert.helpUrl)?.also { answered = true }?.takeIf { !PrinterAlert.isHmsHome(it) }
            when {
                page != null -> page.also { known[key] = it }
                answered -> null.also { known[key] = NONE }
                else -> alert.helpUrl
            }
        }
    }

    private fun get(url: String): String? = request(url) { }

    private fun post(url: String, body: String): String? = request(url) { connection ->
        connection.requestMethod = "POST"
        connection.doOutput = true
        connection.setRequestProperty("Content-Type", "application/json")
        connection.outputStream.use { it.write(body.toByteArray()) }
    }

    /** The body of a 200 answer (at most 256 KB), or null. */
    private fun request(url: String, prepare: (HttpURLConnection) -> Unit): String? = runCatching {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 5_000
            connection.readTimeout = 6_000
            connection.setRequestProperty("User-Agent", "OrcaHandy")
            prepare(connection)
            if (connection.responseCode != 200) return@runCatching null
            connection.inputStream.use { input ->
                val bytes = input.readNBytesCompat(256 * 1024)
                bytes.decodeToString()
            }
        } finally {
            connection.disconnect()
        }
    }.onFailure { Log.i(TAG, "wiki lookup: ${it.javaClass.simpleName}") }.getOrNull()

    /** Where Bambu's redirect for the code goes, without following it. */
    private fun redirect(url: String): String? = runCatching {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 5_000
            connection.readTimeout = 6_000
            connection.setRequestProperty("User-Agent", "OrcaHandy")
            if (connection.responseCode in 300..399) connection.getHeaderField("Location") else null
        } finally {
            connection.disconnect()
        }
    }.logFailure(TAG, "asking where Bambu's page for a code is (${dev.skye.orcahandy.core.log.Redact.path(url)})").getOrNull()

    private fun java.io.InputStream.readNBytesCompat(limit: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        while (out.size() < limit) {
            val n = read(buffer, 0, minOf(buffer.size, limit - out.size()))
            if (n < 0) break
            out.write(buffer, 0, n)
        }
        return out.toByteArray()
    }
}
