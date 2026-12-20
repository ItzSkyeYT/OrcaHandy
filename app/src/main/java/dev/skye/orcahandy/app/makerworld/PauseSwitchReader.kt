package dev.skye.orcahandy.app.makerworld

import dev.skye.orcahandy.core.log.OrcaLog
import dev.skye.orcahandy.core.log.logFailure
import android.content.Context
import android.util.Log
import dev.skye.orcahandy.core.sources.makerworld.PauseSwitches
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.net.HttpURLConnection
import java.net.URL

/**
 * Reads the pause switches from the gist when the app starts, each time the MakerWorld tab
 * opens or the app comes back to it, and every 5 minutes while that tab is on screen; not more than once every 5 minutes; keeps the last good answer, which holds for 7 days. No cookies, the app's own
 * name, nothing sent but the request itself.
 */
class PauseSwitchReader(context: Context, private val scope: CoroutineScope) {
    private val prefs = context.getSharedPreferences("makerworld_switches", Context.MODE_PRIVATE)
    private val _now = MutableStateFlow(current())
    val now: StateFlow<PauseSwitches> = _now

    @Volatile private var lastTry = 0L

    fun refresh() {
        val t = System.currentTimeMillis()
        _now.value = current()
        if (t - lastTry < 5 * 60_000L) return
        lastTry = t
        scope.launch(Dispatchers.IO) {
            val began = System.currentTimeMillis()
            val text = runCatching { fetch() }.onFailure { Log.i(TAG, "pause switches not read: ${it.javaClass.simpleName}") }
                .logFailure(TAG, "reading the pause switches (${System.currentTimeMillis() - began} ms)").getOrNull()
            val read = text?.let(PauseSwitches::parse)
            if (text != null) OrcaLog.i(TAG, "pause switches fetched: ${text.length} bytes in ${System.currentTimeMillis() - began} ms, " + if (read != null) "read" else "not understood")
            if (read != null) prefs.edit().putString(KEY_TEXT, text).putLong(KEY_AT, System.currentTimeMillis()).apply()
            _now.value = current()
            Log.i(TAG, "pause switches: ${_now.value}")
            OrcaLog.i(TAG, "pause switches now: ${_now.value}" + if (read == null) " (kept or built-in ones)" else "")
        }
    }

    private fun current(): PauseSwitches {
        val last = prefs.getString(KEY_TEXT, null)?.let(PauseSwitches::parse)
        val at = prefs.getLong(KEY_AT, 0L).takeIf { it > 0 }
        return PauseSwitches.now(last, at, System.currentTimeMillis(), mine = MINE)
    }

    private fun fetch(): String {
        val c = (URL(GIST).openConnection() as HttpURLConnection).apply {
            connectTimeout = 5_000
            readTimeout = 5_000
            instanceFollowRedirects = false
            setRequestProperty("User-Agent", Taker.USER_AGENT)
            setRequestProperty("Cache-Control", "no-cache")
        }
        try {
            if (c.responseCode != 200) error("http ${c.responseCode}")
            val bytes = c.inputStream.use { it.readBytes().take(16 * 1024 + 1) }
            return String(bytes.toByteArray())
        } finally {
            c.disconnect()
        }
    }

    companion object {
        private const val TAG = "OrcaMakerWorld"
        private const val KEY_TEXT = "text"
        private const val KEY_AT = "at"

        /** The secret gist. */
        const val GIST = "https://gist.githubusercontent.com/ItzSkyeYT/b6b2b5926fc1a498f9b72d20d663a3f8/raw/orcahandy-switches.json"

        /** What this build and its owner allow; the gist can only take away from it. Settings' own switches come with route B. */
        private val MINE = PauseSwitches(native = true, signedIn = true, downloads = true, recommendations = true, pageTweaks = true)
    }
}
