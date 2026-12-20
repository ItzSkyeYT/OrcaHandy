package dev.skye.orcahandy.app

import android.content.Context
import dev.skye.orcahandy.core.log.OrcaLog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** When the live camera starts by itself on a printer's page. */
enum class CameraAutoStart {
    /** On Wi-Fi (or any unmetered network); on mobile data it waits for a tap. */
    WIFI_ONLY,
    ALWAYS,

    /** Always waits for a tap. */
    NEVER,
}

/** OrcaHandy's own timelapse (separate from the printer's), experimental. */
enum class TimelapseMode {
    OFF,

    /** One frame each time the layer number goes up. */
    EVERY_LAYER,

    /** One frame every [CameraSettings.timelapseIntervalSeconds]. */
    EVERY_INTERVAL,
}

data class CameraSettings(
    val autoStart: CameraAutoStart = CameraAutoStart.WIFI_ONLY,
    /** A folder the user picked (a document tree URI), or null for the gallery. */
    val mediaFolder: String? = null,
    /** What the picked folder is called, for Settings. */
    val mediaFolderName: String? = null,
    val timelapse: TimelapseMode = TimelapseMode.OFF,
    val timelapseIntervalSeconds: Int = 30,
    /**
     * Ask Bambu for the cloud camera under Bambu Studio's name (the camera
     * request only), because Bambu gives it to its own apps. Off by default.
     */
    val cloudCameraAsBambuStudio: Boolean = false,
) {
    companion object {
        val INTERVAL_SECONDS: IntRange = 5..600
    }
}

/** Light, dark, or whatever the phone is set to. */
enum class ThemeMode { SYSTEM, LIGHT, DARK }

/** Where the app opens: the printer when there is only one (else the list), the list, or the camera wall. */
enum class StartScreen { ONLY_PRINTER, LIST, CAMERA_WALL }

/** What the status bar chip of a running print shows (Android 16 Live Updates; issue #27). */
enum class ChipText { PERCENT, TIME_LEFT, FINISH_TIME }

data class AppearanceSettings(
    val theme: ThemeMode = ThemeMode.SYSTEM,
    /** Colours from the wallpaper (Android 12 and newer); otherwise, and when off, OrcaHandy's own blue. */
    val materialYou: Boolean = true,
    /** A true black background in the dark theme (saves power on OLED screens). */
    val pureBlack: Boolean = false,
    /** The screen the app opens on: the list by default, not straight onto the printer's page. */
    val startScreen: StartScreen = StartScreen.LIST,
    /** The running print's status bar chip (Android 16 and later). */
    val chipText: ChipText = ChipText.PERCENT,
    /**
     * The AMS drawn as the printer's own screen draws it, or as tiles, one per spool, like Bambu
     * Handy (the look before): both are kept, as a toggle.
     */
    val amsLikeScreen: Boolean = true,
)

/**
 * The app's settings, kept in SharedPreferences and offered as flows so
 * screens and the print watcher react to changes at once. Never credentials.
 */
class SettingsStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("orcahandy_settings", Context.MODE_PRIVATE)
    private val camera = MutableStateFlow(loadCamera())

    val cameraSettings: StateFlow<CameraSettings> = camera.asStateFlow()

    private val appearance = MutableStateFlow(loadAppearance())

    val appearanceSettings: StateFlow<AppearanceSettings> = appearance.asStateFlow()

    fun updateAppearance(change: (AppearanceSettings) -> AppearanceSettings) {
        appearance.update { old ->
            val next = change(old)
            logChanges(
                "theme" to (old.theme to next.theme), "Material You" to (old.materialYou to next.materialYou),
                "pure black" to (old.pureBlack to next.pureBlack), "open on" to (old.startScreen to next.startScreen),
                "status bar chip" to (old.chipText to next.chipText), "AMS like the printer's screen" to (old.amsLikeScreen to next.amsLikeScreen),
            )
            prefs.edit()
                .putString(KEY_THEME, next.theme.name)
                .putBoolean(KEY_MATERIAL_YOU, next.materialYou)
                .putBoolean(KEY_PURE_BLACK, next.pureBlack)
                .putString(KEY_START_SCREEN, next.startScreen.name)
                .putString(KEY_CHIP_TEXT, next.chipText.name)
                .putBoolean(KEY_AMS_LIKE_SCREEN, next.amsLikeScreen)
                .apply()
            next
        }
    }

    private fun loadAppearance(): AppearanceSettings {
        // Once: "Open on" was saved with every appearance change, so the old default (straight onto the
        // only printer) is in most phones' settings without anyone having picked it: once, it goes back to the list.
        if (!prefs.getBoolean(KEY_START_LIST_DEFAULT, false)) {
            val edit = prefs.edit().putBoolean(KEY_START_LIST_DEFAULT, true)
            if (prefs.getString(KEY_START_SCREEN, null) == StartScreen.ONLY_PRINTER.name) edit.putString(KEY_START_SCREEN, StartScreen.LIST.name)
            edit.apply()
        }
        return loadAppearanceNow()
    }

    private fun loadAppearanceNow() = AppearanceSettings(
        theme = enumOr(prefs.getString(KEY_THEME, null), ThemeMode.SYSTEM),
        materialYou = prefs.getBoolean(KEY_MATERIAL_YOU, true),
        pureBlack = prefs.getBoolean(KEY_PURE_BLACK, false),
        startScreen = enumOr(prefs.getString(KEY_START_SCREEN, null), StartScreen.LIST),
        chipText = enumOr(prefs.getString(KEY_CHIP_TEXT, null), ChipText.PERCENT),
        amsLikeScreen = prefs.getBoolean(KEY_AMS_LIKE_SCREEN, true),
    )

    fun updateCamera(change: (CameraSettings) -> CameraSettings) {
        camera.update { old ->
            val next = change(old).let {
                it.copy(timelapseIntervalSeconds = it.timelapseIntervalSeconds.coerceIn(CameraSettings.INTERVAL_SECONDS))
            }
            logChanges(
                "camera starts" to (old.autoStart to next.autoStart), "timelapse" to (old.timelapse to next.timelapse),
                "timelapse every (s)" to (old.timelapseIntervalSeconds to next.timelapseIntervalSeconds),
                // Where pictures go, never the folder's address.
                "media to" to ((if (old.mediaFolder == null) "gallery" else "a folder") to (if (next.mediaFolder == null) "gallery" else "a folder")),
                "cloud camera as Bambu Studio" to (old.cloudCameraAsBambuStudio to next.cloudCameraAsBambuStudio),
            )
            prefs.edit()
                .putString(KEY_AUTO_START, next.autoStart.name)
                .putString(KEY_MEDIA_FOLDER, next.mediaFolder)
                .putString(KEY_MEDIA_FOLDER_NAME, next.mediaFolderName)
                .putString(KEY_TIMELAPSE, next.timelapse.name)
                .putInt(KEY_TIMELAPSE_INTERVAL, next.timelapseIntervalSeconds)
                .putBoolean(KEY_CLOUD_CAMERA_AS_STUDIO, next.cloudCameraAsBambuStudio)
                .apply()
            next
        }
    }

    private fun loadCamera() = CameraSettings(
        autoStart = enumOr(prefs.getString(KEY_AUTO_START, null), CameraAutoStart.WIFI_ONLY),
        mediaFolder = prefs.getString(KEY_MEDIA_FOLDER, null),
        mediaFolderName = prefs.getString(KEY_MEDIA_FOLDER_NAME, null),
        timelapse = enumOr(prefs.getString(KEY_TIMELAPSE, null), TimelapseMode.OFF),
        timelapseIntervalSeconds = prefs.getInt(KEY_TIMELAPSE_INTERVAL, 30).coerceIn(CameraSettings.INTERVAL_SECONDS),
        cloudCameraAsBambuStudio = prefs.getBoolean(KEY_CLOUD_CAMERA_AS_STUDIO, false),
    )

    private val printStart = MutableStateFlow(prefs.getBoolean(KEY_PRINT_START, false))

    /** Experimental: printing a file already on the printer from this phone (off until tried on a real printer). */
    val experimentalPrintStart: StateFlow<Boolean> = printStart.asStateFlow()

    fun setExperimentalPrintStart(on: Boolean) {
        logChanges("start prints from this phone" to (printStart.value to on))
        prefs.edit().putBoolean(KEY_PRINT_START, on).apply()
        printStart.value = on
    }

    /** Issue #21: the heads-ups the user wants, and how many minutes before the end "almost done" comes. */
    data class HeadsUps(
        val on: Set<dev.skye.orcahandy.core.PrintHeadsUp> = dev.skye.orcahandy.core.PrintHeadsUp.DEFAULTS,
        val almostDoneMinutes: Int = dev.skye.orcahandy.core.PrintHeadsUp.ALMOST_DONE_DEFAULT_MINUTES,
        /** Null: no quiet hours. */
        val quiet: dev.skye.orcahandy.core.QuietHours? = null,
        /** Issue #20: printers (by id) with a choice other than everything. */
        val perPrinter: Map<String, dev.skye.orcahandy.core.PrinterAlertMode> = emptyMap(),
        /** Issue #16: the line for "Spool running low" (when that heads-up is on), in grams. */
        val lowSpoolGrams: Int = dev.skye.orcahandy.core.stats.LowSpoolWatch.DEFAULT_GRAMS,
    ) {
        fun modeFor(printerId: String): dev.skye.orcahandy.core.PrinterAlertMode =
            perPrinter[printerId] ?: dev.skye.orcahandy.core.PrinterAlertMode.ALL
    }

    private fun loadHeadsUps(): HeadsUps {
        // Stored as the ones switched off, so a heads-up added later starts on.
        val off = prefs.getString(KEY_HEADS_UPS_OFF, "").orEmpty().split(',')
            .mapNotNull { dev.skye.orcahandy.core.PrintHeadsUp.fromKey(it.trim()) }.toSet()
        val minutes = prefs.getInt(KEY_ALMOST_DONE_MINUTES, dev.skye.orcahandy.core.PrintHeadsUp.ALMOST_DONE_DEFAULT_MINUTES)
            .takeIf { it in dev.skye.orcahandy.core.PrintHeadsUp.ALMOST_DONE_CHOICES } ?: dev.skye.orcahandy.core.PrintHeadsUp.ALMOST_DONE_DEFAULT_MINUTES
        val quiet = dev.skye.orcahandy.core.QuietHours.fromKey(prefs.getString(KEY_QUIET_HOURS, null))
        val perPrinter = prefs.all.mapNotNull { (key, value) ->
            if (!key.startsWith(KEY_PRINTER_ALERTS_PREFIX) || value !is String) return@mapNotNull null
            val mode = dev.skye.orcahandy.core.PrinterAlertMode.fromKey(value)
            if (mode == dev.skye.orcahandy.core.PrinterAlertMode.ALL) null else key.removePrefix(KEY_PRINTER_ALERTS_PREFIX) to mode
        }.toMap()
        val lowSpool = prefs.getInt(KEY_LOW_SPOOL_GRAMS, dev.skye.orcahandy.core.stats.LowSpoolWatch.DEFAULT_GRAMS)
            .takeIf { it in dev.skye.orcahandy.core.stats.LowSpoolWatch.CHOICES } ?: dev.skye.orcahandy.core.stats.LowSpoolWatch.DEFAULT_GRAMS
        return HeadsUps(dev.skye.orcahandy.core.PrintHeadsUp.entries.toSet() - off, minutes, quiet, perPrinter, lowSpool)
    }

    /** Issue #16: the line for "Spool running low", in grams (one of LowSpoolWatch.CHOICES). */
    fun setLowSpoolGrams(grams: Int) {
        if (grams !in dev.skye.orcahandy.core.stats.LowSpoolWatch.CHOICES) return
        logChanges("spool low under (g)" to (headsUpsFlow.value.lowSpoolGrams to grams))
        prefs.edit().putInt(KEY_LOW_SPOOL_GRAMS, grams).apply()
        headsUpsFlow.value = headsUpsFlow.value.copy(lowSpoolGrams = grams)
    }

    /** Issue #20: one printer's alerts; ALL forgets the choice (also when the printer is removed). */
    fun setPrinterAlerts(printerId: String, mode: dev.skye.orcahandy.core.PrinterAlertMode) {
        logChanges("a printer's alerts" to (headsUpsFlow.value.modeFor(printerId) to mode))
        val key = KEY_PRINTER_ALERTS_PREFIX + printerId
        prefs.edit().apply { if (mode == dev.skye.orcahandy.core.PrinterAlertMode.ALL) remove(key) else putString(key, mode.key) }.apply()
        headsUpsFlow.value = headsUpsFlow.value.copy(
            perPrinter = if (mode == dev.skye.orcahandy.core.PrinterAlertMode.ALL) headsUpsFlow.value.perPrinter - printerId
            else headsUpsFlow.value.perPrinter + (printerId to mode),
        )
    }

    fun setQuietHours(quiet: dev.skye.orcahandy.core.QuietHours?) {
        logChanges("quiet hours" to (headsUpsFlow.value.quiet?.words to quiet?.words))
        prefs.edit().putString(KEY_QUIET_HOURS, quiet?.key ?: "").apply()
        headsUpsFlow.value = headsUpsFlow.value.copy(quiet = quiet)
    }

    private val headsUpsFlow = MutableStateFlow(loadHeadsUps())
    val headsUps: StateFlow<HeadsUps> = headsUpsFlow.asStateFlow()

    fun setHeadsUp(kind: dev.skye.orcahandy.core.PrintHeadsUp, on: Boolean) {
        logChanges("heads-up \"${kind.title}\"" to ((kind in headsUpsFlow.value.on) to on))
        val now = headsUpsFlow.value.on.let { if (on) it + kind else it - kind }
        val off = dev.skye.orcahandy.core.PrintHeadsUp.entries.filterNot { it in now }.joinToString(",") { it.key }
        prefs.edit().putString(KEY_HEADS_UPS_OFF, off).apply()
        headsUpsFlow.value = headsUpsFlow.value.copy(on = now)
    }

    fun setAlmostDoneMinutes(minutes: Int) {
        if (minutes !in dev.skye.orcahandy.core.PrintHeadsUp.ALMOST_DONE_CHOICES) return
        logChanges("almost done (min before)" to (headsUpsFlow.value.almostDoneMinutes to minutes))
        prefs.edit().putInt(KEY_ALMOST_DONE_MINUTES, minutes).apply()
        headsUpsFlow.value = headsUpsFlow.value.copy(almostDoneMinutes = minutes)
    }

    /** Every setting, for moving to a new phone (issue #30): String, Boolean and Long values. */
    fun exportValues(): Map<String, Any> = prefs.all.mapNotNull { (key, value) ->
        when (value) {
            is String -> key to value
            is Boolean -> key to value
            is Int -> key to value.toLong()
            is Long -> key to value
            else -> null
        }
    }.toMap()

    /** Takes [values] from another phone's export (only keys this app knows) and shows them at once. */
    fun importValues(values: Map<String, Any>) {
        val known = setOf(
            KEY_THEME, KEY_MATERIAL_YOU, KEY_PURE_BLACK, KEY_START_SCREEN, KEY_CHIP_TEXT, KEY_AUTO_START,
            KEY_TIMELAPSE, KEY_TIMELAPSE_INTERVAL, KEY_CLOUD_CAMERA_AS_STUDIO, KEY_HEADS_UPS_OFF, KEY_ALMOST_DONE_MINUTES, KEY_QUIET_HOURS,
            KEY_LOW_SPOOL_GRAMS,
        )
        prefs.edit().apply {
            values.filterKeys { it in known }.forEach { (key, value) ->
                when (value) {
                    is String -> putString(key, value)
                    is Boolean -> putBoolean(key, value)
                    is Long -> when (key) {
                        KEY_TIMELAPSE_INTERVAL -> putInt(key, value.toInt().coerceIn(CameraSettings.INTERVAL_SECONDS))
                        KEY_ALMOST_DONE_MINUTES -> if (value.toInt() in dev.skye.orcahandy.core.PrintHeadsUp.ALMOST_DONE_CHOICES) putInt(key, value.toInt())
                        KEY_LOW_SPOOL_GRAMS -> if (value.toInt() in dev.skye.orcahandy.core.stats.LowSpoolWatch.CHOICES) putInt(key, value.toInt())
                    }
                }
            }
        }.apply()
        camera.value = loadCamera()
        appearance.value = loadAppearance()
        headsUpsFlow.value = loadHeadsUps()
        OrcaLog.i(TAG, "settings taken from a backup: ${values.keys.count { it in known }} of ${values.size}")
    }

    /** A line for each setting that changed: "setting theme: SYSTEM -> DARK". */
    private fun logChanges(vararg changes: Pair<String, Pair<Any?, Any?>>) {
        for ((name, change) in changes) if (change.first != change.second) OrcaLog.i(TAG, "setting $name: ${change.first} -> ${change.second}")
    }

    private inline fun <reified T : Enum<T>> enumOr(name: String?, fallback: T): T =
        enumValues<T>().firstOrNull { it.name == name } ?: fallback

    private companion object {
        const val TAG = "OrcaSettings"
        const val KEY_THEME = "theme_mode"
        const val KEY_MATERIAL_YOU = "material_you"
        const val KEY_PURE_BLACK = "pure_black"
        const val KEY_AMS_LIKE_SCREEN = "ams_like_screen"
        const val KEY_START_SCREEN = "start_screen"
        private const val KEY_START_LIST_DEFAULT = "start_screen_list_default"
        const val KEY_CHIP_TEXT = "live_update_chip"
        const val KEY_PRINT_START = "experimental_print_start"
        const val KEY_HEADS_UPS_OFF = "heads_ups_off"
        const val KEY_ALMOST_DONE_MINUTES = "almost_done_minutes"
        const val KEY_QUIET_HOURS = "quiet_hours"
        const val KEY_LOW_SPOOL_GRAMS = "low_spool_grams"
        const val KEY_PRINTER_ALERTS_PREFIX = "printer_alerts_"
        const val KEY_AUTO_START = "camera_auto_start"
        const val KEY_MEDIA_FOLDER = "media_folder"
        const val KEY_MEDIA_FOLDER_NAME = "media_folder_name"
        const val KEY_TIMELAPSE = "timelapse_mode"
        const val KEY_TIMELAPSE_INTERVAL = "timelapse_interval_seconds"
        const val KEY_CLOUD_CAMERA_AS_STUDIO = "cloud_camera_as_bambu_studio"
    }
}
