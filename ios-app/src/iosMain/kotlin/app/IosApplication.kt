// iOS versions of OrcaHandyApplication.kt and PrinterVault.kt: the app object (a Context, which LocalContext gives
// the screens) and its container, wired like Android's but with the shared LAN transport on Apple's Network
// framework, and no Bambu account (its plugin can't run on iOS). (OrcaHandy on iOS.)
package dev.skye.orcahandy.app

import android.content.Context
import dev.skye.orcahandy.app.cloud.BambuCloud
import dev.skye.orcahandy.core.BridgePrinterGateway
import dev.skye.orcahandy.core.PrinterId
import dev.skye.orcahandy.core.PrinterRepository
import dev.skye.orcahandy.core.PrinterRepositoryState
import dev.skye.orcahandy.core.lan.LanFileChannel
import dev.skye.orcahandy.core.lan.LanPrinterConfig
import dev.skye.orcahandy.core.lan.LanPrinterConfigCodec
import dev.skye.orcahandy.core.lan.LanTransport
import dev.skye.orcahandy.core.net.AppleNetworkConnection
import dev.skye.orcahandy.core.net.PrinterTlsCheck
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking

class OrcaHandyApplication private constructor() : Context() {
    val container: AppContainer by lazy { AppContainer(this) }

    companion object {
        val instance: OrcaHandyApplication by lazy { OrcaHandyApplication() }
    }
}

/** The printers this phone connects to (as Android's PrinterVault). */
class PrinterVault(context: Context, private val sealer: KeystoreSealer = KeystoreSealer()) {
    private val prefs = context.getSharedPreferences("orca_mobile_printers", Context.MODE_PRIVATE)

    fun load(): List<LanPrinterConfig> = ids().mapNotNull { id ->
        val sealed = prefs.getString(recordKey(id), null) ?: return@mapNotNull null
        runCatching { LanPrinterConfigCodec.decode(sealer.open(sealed).decodeToString()) }.getOrNull()
    }

    fun save(config: LanPrinterConfig) {
        val sealed = sealer.seal(LanPrinterConfigCodec.encode(config).encodeToByteArray())
        val ids = ids().toMutableList().apply { if (config.id !in this) add(config.id) }
        prefs.edit().putString(recordKey(config.id), sealed).putString(KEY_IDS, ids.joinToString(",")).apply()
    }

    fun remove(id: String) {
        prefs.edit().remove(recordKey(id)).putString(KEY_IDS, ids().filter { it != id }.joinToString(",")).apply()
    }

    private fun ids(): List<String> = prefs.getString(KEY_IDS, "").orEmpty().split(",").filter { it.isNotBlank() }
    private fun recordKey(id: String) = "printer.$id"

    private companion object {
        const val KEY_IDS = "ids"
    }
}

/** Small UI preferences. Never used for credentials. */
class AppPreferences(context: Context) {
    private val prefs = context.getSharedPreferences("orca_mobile_ui", Context.MODE_PRIVATE)

    var notificationPromptDismissed: Boolean
        get() = prefs.getBoolean("notification_prompt_dismissed", false)
        set(value) = prefs.edit().putBoolean("notification_prompt_dismissed", value).apply()
}

/** Pauses asked for from this phone (as on Android, PrintNotifier.kt). */
object LocalPauses {
    private val at = HashMap<String, Long>()

    fun note(printerId: String) {
        at[printerId] = System.currentTimeMillis()
    }

    fun recent(printerId: String): Boolean = System.currentTimeMillis() - (at[printerId] ?: 0L) < 60_000L

    fun clear(printerId: String) {
        at.remove(printerId)
    }
}

/** Print starts sent and not yet seen printing (as on Android, PrintNotifier.kt). */
object PrintStarts {
    val pending = HashMap<PrinterId, Long>()
}

/** Preheats started from OrcaHandy (as on Android, PrintNotifier.kt). */
object Preheats {
    val watch = dev.skye.orcahandy.core.PreheatWatch()
}

/** A queued file's name as the printer reports the job (as on Android, PrintNotifier.kt). */
internal fun queueName(fileName: String): String = fileName.removeSuffix(".3mf").removeSuffix(".gcode")

/** The app's parts, as Android's AppContainer, for the printers added by IP address. */
class AppContainer(context: Context) {
    private val appContext = context.applicationContext
    private val vault = PrinterVault(appContext)

    val settings = SettingsStore(appContext)
    val cameraStore = CameraStore(appContext)
    val printQueue = PrintQueueStore(appContext)
    val media = dev.skye.orcahandy.app.media.MediaSaver(appContext)
    val clipsDir = java.io.File(appContext.cacheDir, "clips")

    private val configs = MutableStateFlow(vault.load())

    /** Pins seen on first use, saved with the printer (the setup probe pins it before anything is saved). */
    private fun tls(config: LanPrinterConfig, port: Int) = AppleNetworkConnection.open(
        config.host,
        port,
        LanTransport.CONNECT_TIMEOUT_MS,
        PrinterTlsCheck(config.certificateSha256, config.serial),
    )

    private val lanTransport = LanTransport(
        configs.value,
        connector = LanTransport.Connector.tls(::tls),
        files = LanTransport.FileConnector { config -> tls(config, LanFileChannel.PORT) },
    )

    fun printFileInfo(printerId: String, path: String): dev.skye.orcahandy.core.lan.BambuLanTransport.FileInfo? =
        runBlocking { lanTransport.fileInfo(printerId, path) }?.let { dev.skye.orcahandy.core.lan.BambuLanTransport.FileInfo(it.details, it.pictures) }

    /**
     * A sliced file on the phone, for printing through Bambu Cloud from away: the iPhone has no Bambu plugin to print
     * that way yet, so there is nothing to show (the setup says it can't read the file).
     */
    @Suppress("UNUSED_PARAMETER")
    fun phoneFileInfo(path: String): dev.skye.orcahandy.core.lan.BambuLanTransport.FileInfo? = null

    fun elsewherePrintGrams(printerId: String): Map<dev.skye.orcahandy.core.SlotRef, Double>? = runCatching {
        fun none(why: String): Map<dev.skye.orcahandy.core.SlotRef, Double>? {
            exactGramsNote = why
            return null
        }
        runBlocking {
            val hints = lanTransport.jobFileHints(printerId) ?: return@runBlocking none("not on this network, or no print named")
            if (hints.mapping.isEmpty()) return@runBlocking none("the printer reports no filament mapping")
            val files = lanTransport.printerFiles(printerId) ?: return@runBlocking none("its files can't be listed")
            val file = dev.skye.orcahandy.core.stats.ElsewherePrint.findFile(files, hints) ?: return@runBlocking none("no file of that name among ${files.size}")
            val info = lanTransport.fileInfo(printerId, file.path, withPictures = false) ?: return@runBlocking none("the file's details can't be read")
            val plateIndex = dev.skye.orcahandy.core.stats.ElsewherePrint.plateOf(hints)
            val plate = info.details.plates.firstOrNull { it.index == plateIndex } ?: return@runBlocking none("no plate $plateIndex in it")
            dev.skye.orcahandy.core.stats.ElsewherePrint.gramsPerSlot(plate, hints.mapping).takeIf { it.isNotEmpty() }
                ?.also { exactGramsNote = "read from the print's file, ${it.size} spool(s)" }
                ?: none("nothing maps to a spool")
        }
    }.onFailure { exactGramsNote = "failed: ${it::class.simpleName}" }.getOrNull()

    /** #14 on iOS: the plate's G-code, held in memory while it is read. */
    fun printGcode(printerId: String): Pair<dev.skye.orcahandy.core.stats.GcodeUsage, List<Int>>? = runCatching {
        fun none(why: String): Pair<dev.skye.orcahandy.core.stats.GcodeUsage, List<Int>>? {
            gcodeNote = why
            return null
        }
        runBlocking {
            val hints = lanTransport.jobFileHints(printerId) ?: return@runBlocking none("not on this network, or no print named")
            if (hints.mapping.isEmpty()) return@runBlocking none("the printer reports no filament mapping")
            val files = lanTransport.printerFiles(printerId) ?: return@runBlocking none("its files can't be listed")
            val file = dev.skye.orcahandy.core.stats.ElsewherePrint.findFile(files, hints) ?: return@runBlocking none("no file of that name")
            val plate = dev.skye.orcahandy.core.stats.ElsewherePrint.plateOf(hints)
            val sink = dev.skye.orcahandy.core.ByteSink()
            val bytes = lanTransport.plateGcodeTo(printerId, file.path, plate) { sink.write(it) } ?: return@runBlocking none("the printer went away")
            if (bytes == 0L) return@runBlocking none("no G-code for plate $plate in the file")
            val usage = dev.skye.orcahandy.core.stats.GcodeUsage.read(sink.toByteArray().decodeToString().lineSequence())
            if (usage.layers == 0) return@runBlocking none("the G-code has no layers OrcaHandy knows")
            if (!usage.complete) return@runBlocking none("the G-code came cut off (${usage.layers} layers)")
            gcodeNote = "read, ${bytes / 1000} kB, ${usage.layers} layers"
            usage to hints.mapping
        }
    }.onFailure { gcodeNote = "failed: ${it::class.simpleName}" }.getOrNull()

    var gcodeNote: String? = null
        private set
    var exactGramsNote: String? = null
        private set

    private val lanGateway = BridgePrinterGateway(lanTransport)

    /** No Bambu account on iOS: its plugin only runs on Android. */
    val cloud = BambuCloud()

    fun cloudReportHints(@Suppress("UNUSED_PARAMETER") printerId: String): Pair<Set<String>, Any?>? = null

    fun lanReportFields(printerId: String): Set<String>? = runBlocking { lanTransport.reportFields(printerId) }

    val repository = PrinterRepository(lanGateway)
    val prints = dev.skye.orcahandy.app.stats.PrintStatsStore(appContext, cloud)
    val spools = dev.skye.orcahandy.app.filament.SpoolStore(appContext, cloud)
    val lanPrinters: StateFlow<List<LanPrinterConfig>> = configs.asStateFlow()

    init {
        lanGateway.start()
        prints.start(repository) { serial -> configs.value.firstOrNull { it.serial.equals(serial, ignoreCase = true) }?.id }
        spools.printFile = ::elsewherePrintGrams
        spools.printGcode = ::printGcode
        spools.start(repository) { serial -> configs.value.firstOrNull { it.serial.equals(serial, ignoreCase = true) }?.id }
        // Print finished, failed, paused and the other heads-ups (Settings, Print alerts), as Android's PrintNotifier.
        IosPrintNotifier(repository, printQueue, { settings.headsUps.value }, ::serialOf).start()
        // Bambu's words for the printers' messages, kept on the phone and refreshed monthly (as on Android).
        HmsTexts.refreshIfDue(appContext, ownPrinterSerials())
    }

    fun refreshConnections() {
        lanTransport.refreshNow()
    }

    fun isCloudPrinter(@Suppress("UNUSED_PARAMETER") id: String): Boolean = false
    fun hideCloudPrinter(@Suppress("UNUSED_PARAMETER") id: String) = Unit
    fun showCloudPrinter(@Suppress("UNUSED_PARAMETER") serial: String) = Unit
    fun renameCloudPrinter(@Suppress("UNUSED_PARAMETER") id: String, @Suppress("UNUSED_PARAMETER") name: String, done: (Boolean, String) -> Unit) =
        done(false, "That printer is not on your Bambu account.")
    fun cloudPrinterIdentity(@Suppress("UNUSED_PARAMETER") id: String): Pair<String, String>? = null
    fun ownPrinterIds(state: PrinterRepositoryState): Set<String> = lanPrinterIds() + state.printers.keys.map { it.value }.filter(::isCloudPrinter)
    fun lanPrinter(id: String): LanPrinterConfig? = configs.value.firstOrNull { it.id == id }
    fun serialOf(id: String): String? = lanPrinter(id)?.serial
    fun ownPrinterSerials(): List<String> = configs.value.map { it.serial }.distinct()
    fun lanPrinterIds(): Set<String> = configs.value.mapTo(HashSet()) { it.id }
    fun lanPrinters(): List<LanPrinterConfig> = configs.value

    fun savePrinter(config: LanPrinterConfig) {
        vault.save(config)
        configs.update { list -> list.filter { it.id != config.id } + config }
        lanTransport.addPrinter(config)
    }

    fun removePrinter(id: String) {
        printQueue.update { it.withoutPrinter(id) }
        settings.setPrinterAlerts(id, dev.skye.orcahandy.core.PrinterAlertMode.ALL)
        vault.remove(id)
        configs.update { list -> list.filter { it.id != id } }
        lanTransport.removePrinter(id)
        spools.forgetPrinter(id)
    }
}
