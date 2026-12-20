package dev.skye.orcahandy.app.report

import android.app.ActivityManager
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.PowerManager
import androidx.core.app.NotificationManagerCompat
import dev.skye.orcahandy.app.AppContainer
import dev.skye.orcahandy.app.AppearanceSettings
import dev.skye.orcahandy.app.CameraSettings
import dev.skye.orcahandy.app.CrashKeeper
import dev.skye.orcahandy.app.Diagnostics
import dev.skye.orcahandy.app.HmsTexts
import dev.skye.orcahandy.app.SettingsStore
import dev.skye.orcahandy.app.ui.isOrcaHandyCam
import dev.skye.orcahandy.core.PrintHeadsUp
import dev.skye.orcahandy.core.PrinterAlertMode
import dev.skye.orcahandy.core.log.CodeWords
import dev.skye.orcahandy.core.log.LogWords
import dev.skye.orcahandy.core.log.Redact
import dev.skye.orcahandy.core.stats.LowSpoolWatch
import dev.skye.orcahandy.app.report.ProblemReport.Section
import dev.skye.orcahandy.app.report.ProblemReport.Setting
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * What a report says about the app and the phone, read as it is made: the settings (those not at their default
 * marked), each printer (model, firmware, how it is reached, its state, AMS and spools, its alerts with Bambu's words),
 * the Bambu account, the slicer's printer, process and filaments, MakerWorld's switches, the notifications, the
 * cameras and Cams, and the last crash. Never a secret: no access code, token, password, cookie, account name or
 * email, camera address or pairing code; serials by their last four characters ([Redact.serial]).
 */
object ReportFacts {
    /** The build, the phone, now. */
    fun head(context: Context, nowMs: Long = System.currentTimeMillis()): ProblemReport.Head {
        val (name, code) = runCatching {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            (info.versionName ?: "?") to (if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else @Suppress("DEPRECATION") info.versionCode.toLong())
        }.getOrDefault("?" to 0L)
        val type = if (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) "debug" else "release"
        val id = context.packageName.takeIf { it != "dev.skye.orcahandy" }?.let { ", $it" }.orEmpty()
        return ProblemReport.Head(
            build = "$name ($code, $type$id)",
            phone = "${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
            madeAt = SimpleDateFormat("yyyy-MM-dd HH:mm Z", Locale.ROOT).format(Date(nowMs)),
            phoneNow = runCatching { phoneNow(context) }.getOrNull(),
        )
    }

    /** Every section, in the report's order. Reads the app's state; some of it (MakerWorld) waits on storage. */
    suspend fun sections(context: Context, container: AppContainer): List<Section> = listOfNotNull(
        section("Settings") { settings(container.settings) },
        section("Printers") { printers(container) },
        section("Bambu account") { account(container) },
        section("Slicer") { slicer(container) },
        sectionSuspend("MakerWorld") { makerWorld(container) },
        section("Notifications") { notifications(context, container) },
        section("Cameras") { cameras(container) },
        // Help and about's Diagnostics (issue #29): the emulator bundle, the plugin, what each printer reports.
        section("Diagnostics") {
            Diagnostics.ofApp(context, "", container.cloud.account.value.phase.name.lowercase().replace('_', ' '), container).lines().drop(1)
        },
        section("Last crash") { crash(context) },
    )

    /** The lines written to the log as the app starts: the settings, the notifications and the cameras. */
    fun settingsLines(context: Context, container: AppContainer): List<String> =
        listOf("settings" to settings(container.settings), "notifications" to notifications(context, container), "cameras" to cameras(container))
            .flatMap { (title, lines) -> lines.map { "$title: $it" } }

    private inline fun section(title: String, lines: () -> List<String>): Section? =
        runCatching { lines() }.fold({ if (it.isEmpty()) null else Section(title, it) }, { Section(title, listOf("couldn't be read: ${it.javaClass.simpleName}")) })

    private suspend fun sectionSuspend(title: String, lines: suspend () -> List<String>): Section? = try {
        lines().takeIf { it.isNotEmpty() }?.let { Section(title, it) }
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        Section(title, listOf("couldn't be read: ${e.javaClass.simpleName}"))
    }

    // ---------------------------------------------------------------- the phone

    /** "Wi-Fi, not metered; battery saver off; battery optimisation off for OrcaHandy; notifications allowed". */
    fun phoneNow(context: Context): String {
        val parts = mutableListOf<String>()
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        val caps = connectivity?.activeNetwork?.let { connectivity.getNetworkCapabilities(it) }
        parts += when {
            caps == null -> "no network"
            else -> buildString {
                append(
                    when {
                        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
                        caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "mobile data"
                        caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
                        else -> "a network"
                    },
                )
                append(if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)) ", not metered" else ", metered")
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) append(", VPN")
                if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) append(", no internet seen")
            }
        }
        val power = context.getSystemService(PowerManager::class.java)
        if (power != null) {
            parts += "battery saver " + (if (power.isPowerSaveMode) "on" else "off")
            parts += "battery optimisation " + (if (power.isIgnoringBatteryOptimizations(context.packageName)) "off" else "on") + " for OrcaHandy"
        }
        context.getSystemService(ActivityManager::class.java)?.let { if (it.isBackgroundRestricted) parts += "restricted in the background" }
        parts += "notifications " + (if (NotificationManagerCompat.from(context).areNotificationsEnabled()) "allowed" else "off")
        parts += "${context.filesDir.usableSpace / (1024 * 1024 * 1024)} GB free"
        return parts.joinToString("; ")
    }

    // ---------------------------------------------------------------- settings

    fun settings(store: SettingsStore): List<String> =
        ProblemReport.settings(settingItems(store.appearanceSettings.value, store.cameraSettings.value, store.experimentalPrintStart.value))

    /** Every setting of the app's own pages, with its default ([AppearanceSettings] and [CameraSettings] hold them). */
    fun settingItems(appearance: AppearanceSettings, camera: CameraSettings, printStart: Boolean): List<Setting> {
        val a = AppearanceSettings()
        val c = CameraSettings()
        fun word(value: Any?) = value.toString().lowercase().replace('_', ' ')
        fun onOff(on: Boolean) = if (on) "on" else "off"
        return listOf(
            Setting("start prints from this phone", onOff(printStart), printStart),
            Setting("theme", word(appearance.theme), appearance.theme != a.theme),
            Setting("Material You", onOff(appearance.materialYou), appearance.materialYou != a.materialYou),
            Setting("pure black", onOff(appearance.pureBlack), appearance.pureBlack != a.pureBlack),
            Setting("open on", word(appearance.startScreen), appearance.startScreen != a.startScreen),
            Setting("status bar chip", word(appearance.chipText), appearance.chipText != a.chipText),
            Setting("AMS like the printer's screen", onOff(appearance.amsLikeScreen), appearance.amsLikeScreen != a.amsLikeScreen),
            Setting("camera starts", word(camera.autoStart), camera.autoStart != c.autoStart),
            Setting("timelapse", word(camera.timelapse), camera.timelapse != c.timelapse),
            Setting("timelapse every", "${camera.timelapseIntervalSeconds} s", camera.timelapseIntervalSeconds != c.timelapseIntervalSeconds),
            // Where pictures go: the gallery or a folder, never the folder's address.
            Setting("media to", if (camera.mediaFolder == null) "gallery" else "a folder", camera.mediaFolder != null),
            Setting("cloud camera as Bambu Studio", onOff(camera.cloudCameraAsBambuStudio), camera.cloudCameraAsBambuStudio != c.cloudCameraAsBambuStudio),
        )
    }

    // ---------------------------------------------------------------- printers

    private fun printers(container: AppContainer): List<String> {
        val state = container.repository.snapshot()
        if (state.printers.isEmpty()) return listOf("none")
        val modes = container.settings.headsUps.value.perPrinter
        return state.printers.values.sortedBy { it.name }.flatMap { printer ->
            val id = printer.id.value
            val serial = container.serialOf(id)
            val status = state.statuses[printer.id]
            val lan = container.lanPrinter(id)
            buildList {
                add("${printer.name.trim()} ${Redact.serial(serial)}: ${printer.model ?: "model ?"}, firmware ${printer.firmware ?: "?"}, ${printer.connection.name}")
                val ways = buildList {
                    if (lan != null) add("added on this network (${lan.host}, access code ${Redact.presence(lan.accessCode)}, certificate pin ${Redact.presence(lan.certificateSha256)})")
                    if (container.isCloudPrinter(id)) add("on the Bambu account")
                    if (status?.viaCloud == true) add("through Bambu Cloud now")
                }
                add("  reached: " + ways.ifEmpty { listOf("?") }.joinToString("; "))
                if (serial != null) {
                    val cert = container.cloud.deviceCertConfirmed(serial)
                    if (cert != null) add("  signed commands: certificate " + if (cert) "confirmed" else "not confirmed yet")
                }
                status?.let { s ->
                    add("  now: ${LogWords.status(s)}")
                    if (s.controlsAvailable == false) add("  controls refused: ${s.controlsNote ?: "no reason given"}")
                    s.nozzleCelsius?.let { add("  nozzle ${it.toInt()}/${s.nozzleTargetCelsius ?: 0} °C, bed ${s.bedCelsius?.toInt() ?: "?"}/${s.bedTargetCelsius ?: 0} °C") }
                    add("  AMS: ${LogWords.filament(s.filament)}")
                    s.alerts.forEach { alert -> add("  alert: ${LogWords.alert(alert, HmsTexts.explain(serial, alert))}") }
                    printErrorOf(s.message)?.let { code -> add("  ${CodeWords.describePrintError(serial, code)}") }
                    if (s.firmwareUpdate) add("  firmware update waiting: ${s.firmwareNewVersion ?: "?"}")
                }
                modes[id]?.takeIf { it != PrinterAlertMode.ALL }?.let { add("  alerts: ${it.title}") }
                state.fileProblems[printer.id]?.let { add("  files: $it") }
            }
        } + listOfNotNull(state.lastError?.let { "problem shown: ${it.code}: ${it.message}" })
    }

    /** The print error a FAILED status names ("Error 0700-8011"), as its number. */
    fun printErrorOf(message: String?): Long? =
        message?.let { Regex("""^Error ([0-9A-F]{4})-([0-9A-F]{4})$""").find(it.trim()) }?.let { (it.groupValues[1] + it.groupValues[2]).toLong(16) }

    // ---------------------------------------------------------------- the account

    private fun account(container: AppContainer): List<String> {
        val account = container.cloud.account.value
        return buildList {
            add("phase ${account.phase.name}" + (account.step?.let { ", step \"$it\"" } ?: "") + (account.problem?.let { ", problem \"$it\"" } ?: ""))
            add("plugin ${account.pluginVersion ?: if (container.cloud.pluginDownloaded()) "downloaded" else "not downloaded"}, ${account.printerCount} printer(s) on the account, ${container.cloud.hiddenSerials().size} hidden here")
        }
    }

    // ---------------------------------------------------------------- the slicer

    private fun slicer(container: AppContainer): List<String> {
        val s = container.slicer.state.value
        return buildList {
            add("engine ${s.engine?.label ?: "none in this build"}")
            s.machine?.let { add("printer \"${it.name}\", nozzle ${it.nozzleDiameter} mm") }
            add("process \"${s.processName.ifEmpty { "?" }}\", bed ${s.bedType}")
            val filaments = s.filaments.ifEmpty { listOfNotNull(s.filament) }
            if (filaments.isEmpty()) add("filaments: none chosen")
            filaments.forEachIndexed { i, f ->
                add("filament ${i + 1}: \"${f.preset}\"" + (f.colour?.let { " $it" } ?: "") + (f.slot?.let { ", slot $it" } ?: "") + if (f.missing) " (not in the printer)" else "")
            }
            if (s.overrides.isEmpty()) add("settings: as the process preset")
            else addAll(ProblemReport.wrapped("changed: ", s.overrides.toSortedMap().map { (k, v) -> "$k=$v" + (s.defaults[k]?.let { d -> " (preset $d)" } ?: "") }))
            s.model?.let { add("model \"${it.name}\" (${LogWords.size(it.sizeBytes)})") }
            add("${s.slices.size} slice(s) kept" + (s.problem?.let { ", problem \"$it\"" } ?: ""))
        }
    }

    // ---------------------------------------------------------------- MakerWorld

    private suspend fun makerWorld(container: AppContainer): List<String> {
        val taste = container.tasteKeeper.settings()
        val pause = container.pauseSwitches.now.value
        fun on(b: Boolean) = if (b) "on" else "off"
        return listOf(
            "recommendations ${taste.mode.wire}, ask for things like mine ${on(taste.askForThingsLikeMine)}, mature models ${if (taste.showMature) "shown" else "hidden"}",
            "learn from: " + taste.learnFrom.joinToString(", ") { it.wire }.ifEmpty { "nothing" },
            "my things: " + taste.myThings.joinToString(", ") { it.wire }.ifEmpty { "nothing" },
            "pause switches: own screens ${on(pause.native)}, signed in ${on(pause.signedIn)}, downloads ${on(pause.downloads)}, " +
                "recommendations ${on(pause.recommendations)}, page tweaks ${on(pause.pageTweaks)}" + (pause.note.takeIf { it.isNotBlank() }?.let { ", note \"$it\"" } ?: ""),
        )
    }

    // ---------------------------------------------------------------- notifications

    private fun notifications(context: Context, container: AppContainer): List<String> {
        val h = container.settings.headsUps.value
        val off = PrintHeadsUp.entries.filter { it !in h.on }
        val manager = context.getSystemService(NotificationManager::class.java)
        return buildList {
            add(
                "allowed " + (if (NotificationManagerCompat.from(context).areNotificationsEnabled()) "yes" else "no") +
                    (if (Build.VERSION.SDK_INT >= 36 && manager != null) ", Live Updates " + (if (runCatching { manager.canPostPromotedNotifications() }.getOrDefault(false)) "yes" else "no") else ""),
            )
            add(if (off.isEmpty()) "heads-ups: all on" else "* heads-ups off: " + off.joinToString(", ") { it.title })
            val minutes = "almost done ${h.almostDoneMinutes} min before"
            add(if (h.almostDoneMinutes != PrintHeadsUp.ALMOST_DONE_DEFAULT_MINUTES) "* $minutes" else minutes)
            add(h.quiet?.let { "* quiet hours ${it.words}" } ?: "quiet hours none")
            val low = "spool low under ${h.lowSpoolGrams} g"
            add(if (h.lowSpoolGrams != LowSpoolWatch.DEFAULT_GRAMS) "* $low" else low)
            h.perPrinter.forEach { (id, mode) ->
                val name = container.repository.snapshot().printers.values.firstOrNull { it.id.value == id }?.name?.trim() ?: Redact.serial(container.serialOf(id))
                add("* $name: ${mode.title}")
            }
        }
    }

    // ---------------------------------------------------------------- cameras

    private fun cameras(container: AppContainer): List<String> {
        val config = container.cameraStore.config.value
        val printers = container.repository.snapshot().printers.values
        fun printerName(id: String?) = id?.let { p -> printers.firstOrNull { it.id.value == p }?.name?.trim() ?: Redact.serial(container.serialOf(p)) }
        return buildList {
            val cams = config.cameras.filter { it.isOrcaHandyCam }
            val others = config.cameras.filterNot { it.isOrcaHandyCam }
            add("${cams.size} OrcaHandy Cam(s), ${others.size} other camera(s), TURN relay ${if (config.turnRelay != null) "set" else "none"}")
            cams.forEach { cam ->
                add(
                    "Cam \"${cam.name}\"" + (printerName(cam.printerId)?.let { " for $it" } ?: "") +
                        ": motion alerts ${if (cam.motionAlerts) "on (${cam.motionSensitivity}${if (cam.motionSchedule != null) ", scheduled" else ""})" else "off"}" +
                        ", timelapses ${if (cam.usedForTimelapses(true)) "yes" else "no"}" +
                        ", away pairing ${if (cam.pairing.isNotEmpty()) "yes" else "no"}",
                )
            }
            others.forEach { cam ->
                add("camera \"${cam.name}\" ${cam.kind.name}" + (printerName(cam.printerId)?.let { " for $it" } ?: "") + (if (cam.username.isNotEmpty() || cam.password.isNotEmpty()) ", with a login" else ""))
            }
        }
    }

    // ---------------------------------------------------------------- the last crash

    private fun crash(context: Context): List<String> {
        val crash = CrashKeeper.read(context) ?: return emptyList()
        return crash.text.lines().filter { it.isNotBlank() }.take(80)
    }
}
