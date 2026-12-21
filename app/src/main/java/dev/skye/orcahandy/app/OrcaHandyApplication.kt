package dev.skye.orcahandy.app

import dev.skye.orcahandy.app.ui.isOrcaHandyCam
import dev.skye.orcahandy.app.stats.PrintStatsStore
import android.app.Activity
import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.os.Bundle
import dev.skye.orcahandy.app.cloud.BambuCloud
import dev.skye.orcahandy.app.media.MediaSaver
import dev.skye.orcahandy.core.BridgePrinterGateway
import dev.skye.orcahandy.core.CompositePrinterGateway
import dev.skye.orcahandy.core.PrinterId
import dev.skye.orcahandy.core.PrinterRepository
import dev.skye.orcahandy.core.PrinterRepositoryState
import dev.skye.orcahandy.core.cloud.CloudPlugin
import dev.skye.orcahandy.core.cloud.CloudTransport
import dev.skye.orcahandy.core.cloud.SignedControlRouter
import dev.skye.orcahandy.core.cloud.LocalTarget
import dev.skye.orcahandy.core.lan.BambuLanTransport
import dev.skye.orcahandy.core.lan.LanPrinterConfig
import dev.skye.orcahandy.core.log.CodeWords
import dev.skye.orcahandy.core.log.LogWords
import dev.skye.orcahandy.core.log.OrcaLog
import dev.skye.orcahandy.core.log.logFailure
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class OrcaHandyApplication : Application() {
    lateinit var container: AppContainer
        private set

    private companion object {
        const val TAG = "OrcaApp"
    }

    override fun onCreate() {
        super.onCreate()
        // Which way up each OrcaHandy Cam sits, known before any status is read.
        dev.skye.orcahandy.app.ui.CamTurns.init(this)
        // OrcaHandy's own log on the phone: Android's log on a phone can reach back only ~8 minutes.
        LogKeeper.start(this)
        // The camera keep-awake once had a notification, and has none now: clear what
        // that build left behind (its notification and channel).
        runCatching {
            getSystemService(android.app.NotificationManager::class.java)?.apply {
                cancel(7302)
                deleteNotificationChannel("camera_keep")
            }
        }
        // Remote Cams (the wall's pictures away from home need it before any screen).
        dev.skye.orcahandy.app.ui.RemoteCams.appContext = this
        // Bambu's words for the printers' codes, for the lines the transports write as the codes arrive.
        CodeWords.printErrors = { serial, code -> HmsTexts.explainError(serial, code) }
        CodeWords.alerts = { serial, alert -> HmsTexts.explain(serial, alert) }
        container = AppContainer(this)
        // The settings first, as every run starts, so the log shows them before everything the app does.
        runCatching { dev.skye.orcahandy.app.report.ReportFacts.settingsLines(this, container).forEach { OrcaLog.i(TAG, it) } }
            .logFailure(TAG, "writing the settings to the log")
        // What the app makes of each printer, a line per change, whichever way it is reached.
        val printerLog = PrinterLog(container::serialOf)
        container.repository.observe(printerLog::observe)
        PrintNotifier(this, container.repository, container.printQueue) { container.settings.headsUps.value }.start()
        WeeklySummaryReceiver.schedule(this)
        // Safety net: wakes the app every few minutes to look for a print started elsewhere (only with battery optimisation off for it).
        PrintWatchProbe.schedule(this)
        // Bambu's message lists: also when the printers come (the account's load after the app opens).
        var hmsPrinters: Set<Any> = emptySet()
        container.repository.observe { state ->
            val ids: Set<Any> = state.printers.keys
            if (ids != hmsPrinters) {
                hmsPrinters = ids
                HmsTexts.refreshIfDue(this, container.ownPrinterSerials())
            }
        }
        registerActivityLifecycleCallbacks(ForegroundTracker { container.cloud.setForeground(it) })
        registerActivityLifecycleCallbacks(VisibleTracker { dev.skye.orcahandy.app.ui.CameraPool.setVisible(it) })
        // Cams' motion alerts (#45): listening starts with the app on screen, and when a Cam's switch changes.
        registerActivityLifecycleCallbacks(
            ForegroundTracker { foreground ->
                if (foreground) {
                    CamAlertService.sync(this)
                    // Timelapses waiting to be picked from, for the printers' pages.
                    Thread({ dev.skye.orcahandy.app.media.TimelapseChoices.load(this) }, "orca-timelapse-choices").apply { isDaemon = true }.start()
                    // Bambu's explanations of the printers' messages, kept on the phone, refreshed monthly.
                    HmsTexts.refreshIfDue(this, container.ownPrinterSerials())
                    // The printer's own timelapse of a print that ended while the phone was out: fetched now.
                    dev.skye.orcahandy.app.media.PrinterOwnTimelapse.fetchPendingWhenHome(
                        this, container.media, container.prints::attachTimelapse, container::printerTimelapsesNow, container::printerFileAtHomeTo,
                    ) { print -> dev.skye.orcahandy.app.media.PrinterOwnTimelapse.startFromHistory(container.prints.fromCloud.value, print.printerId, print.sinceMs) }
                    // A Cam timelapse whose print ended while the phone was out: its video comes now (#45).
                    dev.skye.orcahandy.app.media.CamTimelapses.fetchWhenHome(
                        this,
                        { container.cameraStore.config.value.cameras },
                        {
                            // Each Cam watching a printer itself, under the id its prints share (no start time: "-0").
                            container.lanPrinters().flatMap { cfg ->
                                container.cameraStore.config.value.camerasOfPrinter(cfg.id)
                                    .filter { it.isOrcaHandyCam && dev.skye.orcahandy.app.media.CamPrinterHandover.handedOver(this, it, cfg) }
                                    .map { cam ->
                                        dev.skye.orcahandy.app.media.CamTimelapseJobs.Job(
                                            dev.skye.orcahandy.camcore.CamTimelapseIds.forPrint(cfg.serial, null), cfg.id, cam.id, cfg.name, null, over = true,
                                        )
                                    }
                            }
                        },
                        container.media,
                        container.prints::attachTimelapse,
                    )
                }
            },
        )
        kotlinx.coroutines.MainScope().launch {
            container.cameraStore.config
                .map { config -> CamAlertService.watched(config.cameras).map { it.id to it.password } }
                .distinctUntilChanged()
                .drop(1)
                .collect { CamAlertService.sync(this@OrcaHandyApplication) }
        }
    }
}

/** Reports whether any of the app's screens is visible (started), for the camera connections kept open. */
private class VisibleTracker(private val onChange: (Boolean) -> Unit) : Application.ActivityLifecycleCallbacks {
    private var started = 0

    override fun onActivityStarted(activity: Activity) {
        if (started++ == 0) onChange(true)
    }

    override fun onActivityStopped(activity: Activity) {
        if (--started == 0) onChange(false)
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivityResumed(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit
}

/** Reports whether any of the app's screens is in front (Android cuts background apps off the network). */
private class ForegroundTracker(private val onChange: (Boolean) -> Unit) : Application.ActivityLifecycleCallbacks {
    private var resumed = 0

    override fun onActivityResumed(activity: Activity) {
        if (resumed++ == 0) onChange(true)
    }

    override fun onActivityPaused(activity: Activity) {
        if (--resumed == 0) onChange(false)
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivityStarted(activity: Activity) = Unit
    override fun onActivityStopped(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit
}

/**
 * Process-lifetime objects, and the only place that knows which backends
 * exist. Screens only see [PrinterRepository] and the small API below.
 *
 * Two backends sit behind one [CompositePrinterGateway], each speaking
 * gateway protocol v1 through a [BridgePrinterGateway]:
 * - your printers on the local network ([BambuLanTransport]), saved encrypted
 *   in the [PrinterVault];
 * - the printers on your Bambu account ([CloudTransport] over [BambuCloud],
 *   Bambu's own plugin under the emulator), minus those already on the LAN.
 * On top, [SignedControlRouter] gives a LAN printer that refuses unsigned
 * commands (Developer Mode off) controls signed by the plugin.
 */
class AppContainer(context: Context) {
    private val appContext = context.applicationContext
    private val vault = PrinterVault(appContext)
    private val preferences = AppPreferences(appContext)

    /** The user's settings (camera, timelapse, where media goes). */
    val settings = SettingsStore(appContext)

    /** Extra cameras, groups and the camera wall's layout, encrypted (camera passwords live here). */
    val cameraStore = CameraStore(appContext)

    /** The print queue (issue #26). */
    val printQueue = PrintQueueStore(appContext)

    /** Snapshots, clips and timelapses go to the gallery or the folder picked in Settings. */
    val media = MediaSaver(appContext) { settings.cameraSettings.value.mediaFolder }

    /** Clips being recorded, before they are saved. */
    val clipsDir = java.io.File(appContext.cacheDir, "clips")

    /** The phone's slicer (the Slicer tab): OrcaSlicer's engine, the P2S presets. */
    val slicer = dev.skye.orcahandy.app.slicer.Slicer(appContext)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Files taken from MakerWorld's site into the Slicer and Files. */
    val taker by lazy {
        dev.skye.orcahandy.app.makerworld.Taker(appContext, slicer, scope).also { t ->
            // Files taken from MakerWorld, from our screens or the website: For you learns from them once they're kept.
            t.onTaken = { id, title, slicerToo -> tasteKeeper.took(id, title, slicerToo) }
        }
    }

    /** The pause switches for our own MakerWorld way, read from a gist. */
    val pauseSwitches by lazy { dev.skye.orcahandy.app.makerworld.PauseSwitchReader(appContext, scope) }
    /** Our own MakerWorld screens: lists and models signed out, and their pictures. */
    private val makerWorldClient by lazy { dev.skye.orcahandy.app.makerworld.MakerWorldClient(java.io.File(appContext.cacheDir, "makerworld")) }
    /** OrcaHandy's own For you: kept where backups never go (noBackupFilesDir), never sent. */
    val tasteKeeper by lazy { dev.skye.orcahandy.app.makerworld.TasteKeeper(java.io.File(appContext.noBackupFilesDir, "taste"), makerWorldClient, scope) }
    init {
        // A print that starts from a file taken from MakerWorld: For you learns the model was printed (the 3MF says which).
        dev.skye.orcahandy.core.PrintStarts.listener = { req ->
            dev.skye.orcahandy.app.makerworld.SentForPrint.of(req.printerId.value, req.file.id)?.let { f ->
                scope.launch {
                    val about = taker.aboutOf(f)
                    about.designModelId?.trim()?.toLongOrNull()?.let { id -> tasteKeeper.printed(id, about.title ?: f.name) }
                }
            }
        }
    }

    val makerWorldBrowser by lazy {
        dev.skye.orcahandy.app.makerworld.MakerWorldBrowser(makerWorldClient, scope).also { b ->
            b.keeper = tasteKeeper
            b.saved = dev.skye.orcahandy.app.makerworld.SavedModels(java.io.File(appContext.filesDir, "makerworld/saved.json"), scope)
            b.mine = dev.skye.orcahandy.app.makerworld.MineStore(scope).also { m ->
                // Pages of your Liked and Downloaded lists, already fetched for Mine: For you learns each model once.
                m.onMinePage = { list, cards -> tasteKeeper.mine(list, cards) }
            }
            b.history = dev.skye.orcahandy.app.makerworld.ViewHistory(java.io.File(appContext.filesDir, "makerworld/history.json"))
            b.commentLikes = commentLikes
            b.notices = dev.skye.orcahandy.app.makerworld.NoticeStore(scope).also { n ->
                n.onPrintReminders = { items -> tasteKeeper.printReminders(items); b.mine?.printReminders(items) }
            }
            scope.launch {
                val s = tasteKeeper.settings()
                b.forYouMode = s.mode; b.showMature = s.showMature
                b.printerInSearches = s.askForThingsLikeMine && s.uses(dev.skye.orcahandy.core.taste.ThingSwitch.PRINTERS)
            }
        }
    }
    val makerWorldPictures by lazy { dev.skye.orcahandy.app.makerworld.RemotePictures(java.io.File(appContext.cacheDir, "makerworld-pictures")) }
    /** The comments, ratings and replies liked from this phone (MakerWorld's reads are signed out and never say). */
    private val commentLikes by lazy { dev.skye.orcahandy.app.makerworld.CommentLikes(java.io.File(appContext.filesDir, "makerworld/comment-likes.txt")) }
    /** Liking, writing, replying, reporting and rating on MakerWorld's comments, through the signed-in page (set by the tab). */
    val makerWorldComments by lazy { dev.skye.orcahandy.app.makerworld.MakerWorldComments(appContext, makerWorldBrowser, commentLikes, scope) }
    private val configs = MutableStateFlow(vault.load())
    private val lanTransport = BambuLanTransport(configs.value)

    /** A file's plates, filaments and pictures from a printer added by IP (blocking; off the main thread). */
    fun printFileInfo(printerId: String, path: String): BambuLanTransport.FileInfo? =
        if (homeLinkDown(printerId)) null else lanTransport.fileInfo(printerId, path)

    /** The same details for a sliced file on the phone (a print through Bambu Cloud from away). Blocking. */
    fun phoneFileInfo(path: String): BambuLanTransport.FileInfo? = runCatching {
        java.util.zip.ZipFile(path).use { zip ->
            fun bytes(name: String, max: Long = 16L shl 20): ByteArray? =
                zip.getEntry(name.removePrefix("/"))?.takeIf { it.size in 0..max }?.let { e -> zip.getInputStream(e).use { it.readBytes() } }
            val sliceInfo = bytes(dev.skye.orcahandy.core.lan.PrintFileDetails.SLICE_INFO) ?: return@use null
            val details = dev.skye.orcahandy.core.lan.PrintFileDetails.parse(sliceInfo, bytes(dev.skye.orcahandy.core.lan.PrintFileDetails.PROJECT_SETTINGS))
                ?: return@use null
            val pictures = details.plates.take(16).mapNotNull { plate -> bytes(plate.thumbnailPath, 8L shl 20)?.let { plate.index to it } }.toMap()
            BambuLanTransport.FileInfo(details, pictures)
        }
    }.logFailure(dev.skye.orcahandy.core.log.LogWords.PRINT, "reading the plates of the phone's file \"${java.io.File(path).name}\"").getOrNull()

    // The Files tab's printer storage (a printer added by IP, on this network; its port 6000 file service). Each runs
    // on the IO dispatcher and gives null or false when it can't be done; why is then in [printerFileError].

    /** Deletes the file at [path] (as listed) from the printer. */
    suspend fun deletePrinterFile(printerId: String, path: String): Boolean =
        printerFileCall(false) { lanTransport.deleteFile(printerId, path) }

    /** Streams the printer's file at [path] into [out]; its size. On null, what was written is incomplete: drop it. */
    suspend fun downloadPrinterFile(printerId: String, path: String, out: java.io.OutputStream): Long? =
        printerFileCall(null) { lanTransport.downloadFile(printerId, path, out) }

    /** Puts [source] on the printer's internal storage as [name]; the path it lists under, as the printer's files give it. */
    suspend fun uploadToPrinter(printerId: String, name: String, source: java.io.File, onProgress: (Long) -> Unit = {}): String? =
        printerFileCall(null) { lanTransport.uploadFile(printerId, name, source, onProgress) }

    /** The printer's own timelapse videos, newest first. */
    suspend fun printerTimelapses(printerId: String): List<dev.skye.orcahandy.core.lan.PrinterFile>? =
        if (homeLinkDown(printerId)) null else printerFileCall(null) { lanTransport.printerTimelapses(printerId) }

    /** The same, blocking (off the main thread), for the timelapse recorder; null when the printer can't be reached. */
    fun printerTimelapsesNow(printerId: String): List<dev.skye.orcahandy.core.lan.PrinterFile>? =
        if (homeLinkDown(printerId)) null else lanTransport.printerTimelapses(printerId)

    // Pieces of a file on a printer, for its picture and for the Slicer. Blocking, and they throw when the printer
    // can't be read now, which isn't the same as a file that has no such piece (left out).
    fun printerFilePieces(printerId: String, path: String, inner: List<String>): Map<String, ByteArray> {
        if (homeLinkDown(printerId)) throw java.io.IOException(dev.skye.orcahandy.app.files.PrinterFileFetch.UNREACHABLE)
        return lanTransport.filePieces(printerId, path, inner)
    }
    fun printerGcodePiece(printerId: String, path: String, plate: Int, out: java.io.OutputStream): Long? {
        if (homeLinkDown(printerId)) throw java.io.IOException(dev.skye.orcahandy.app.files.PrinterFileFetch.UNREACHABLE)
        return lanTransport.plateGcodeTo(printerId, path, plate, out)
    }

    /**
     * Whether the printer's home-network link has already failed (away from home). The reads above go over the home
     * network only: with the link down they give up at once instead of after the 10 s connect timeout, so the
     * pictures' round and a file being opened don't wait behind them.
     */
    private fun homeLinkDown(printerId: String): Boolean = router.homeLinkDown(PrinterId(printerId))
    fun printerFileTo(printerId: String, path: String, out: java.io.OutputStream): Long = dev.skye.orcahandy.app.files.PrinterFileFetch.fetch(
        out,
        home = { sink -> lanTransport.downloadFile(printerId, path, sink) },
        // A printer reached through the account, or one added on the home network while its home link is down (away
        // from home). Never at home: a refusal there, or a model whose files can't be read there, is the answer.
        tunnelSerial = {
            dev.skye.orcahandy.core.cloud.CloudTransport.serialOf(printerId)
                ?: configs.value.firstOrNull { it.id == printerId }?.serial?.uppercase()
                    ?.takeIf { homeLinkDown(printerId) }
                    ?.takeIf { serial -> cloud.signedIn && cloud.printers().any { it.serial.equals(serial, ignoreCase = true) } }
        },
        tunnel = { serial, sink -> cloud.withPrinterFiles(serial) { channel -> channel.download(path, { bytes -> sink.write(bytes) }) } },
        homeDown = { homeLinkDown(printerId) },
        why = cloud::printerFilesWhy,
        log = { android.util.Log.i("Files", it) },
    )

    /**
     * Over the home network only, never through Bambu's tunnel: for work that already holds its own lock and opens the
     * tunnel itself when it needs to (the printer's own timelapse), so the two locks are never taken in both orders.
     */
    fun printerFileAtHomeTo(printerId: String, path: String, out: java.io.OutputStream): Long =
        lanTransport.downloadFile(printerId, path, out) ?: throw java.io.IOException(dev.skye.orcahandy.app.files.PrinterFileFetch.UNREACHABLE)

    /** The printers' files as last seen, and their copies on the phone. */
    val filesMemory = dev.skye.orcahandy.app.files.PrinterFilesMemory(java.io.File(appContext.noBackupFilesDir, "printer-files"))
    val printerFiles = dev.skye.orcahandy.app.files.PrinterFileReader(
        ::printerFilePieces, ::printerGcodePiece, ::printerFileTo, java.io.File(appContext.cacheDir, "printer-files"), filesMemory::learn,
    )

    /** A print's file, fetched once: the Files tab, the Slicer and the spools' count all read the same copy. */
    private fun copyOf(printerId: String, file: dev.skye.orcahandy.core.lan.PrinterFile): java.io.File = printerFiles.copy(
        dev.skye.orcahandy.app.files.FileItem.OnPrinter(
            printerId, "", dev.skye.orcahandy.core.JobFile(file.path, file.name, file.sizeBytes, dev.skye.orcahandy.core.JobSource.PRINTER_STORAGE),
        ),
    )

    /** Why the last printer file call above failed (user-facing), or null before any failed. */
    @Volatile var printerFileError: String? = null
        private set

    private suspend fun <T> printerFileCall(failed: T, block: () -> T): T = kotlinx.coroutines.withContext(Dispatchers.IO) {
        runCatching(block).getOrElse { error ->
            printerFileError = when (error) {
                is dev.skye.orcahandy.core.lan.FileServiceException -> error.message
                is IllegalArgumentException -> "OrcaHandy can't send that: ${error.message}."
                else -> dev.skye.orcahandy.core.lan.MqttConnection.describeIoFailure(error)
            }
            // No file names in the log: they are the owner's (the service's own messages carry none).
            android.util.Log.w("Files", "printer file call failed: ${error.javaClass.simpleName} ${printerFileError.orEmpty()}")
            failed
        }
    }

    /**
     * #13: the grams per spool of the print on now on a printer added by IP, from its own file on the printer
     * (the plate's grams per filament through the printer's mapping); null when it can't be read. Blocking.
     */
    fun elsewherePrintGrams(printerId: String): Map<dev.skye.orcahandy.core.SlotRef, Double>? = runCatching {
        // Each way out says why in OrcaHandy's log (no file names: they are the owner's).
        fun none(why: String): Map<dev.skye.orcahandy.core.SlotRef, Double>? {
            exactGramsNote = "$why (${java.time.LocalTime.now().withNano(0)})"
            android.util.Log.i("Spools", "exact grams from the print's file: $why; Bambu's history instead")
            return null
        }
        val hints = lanTransport.jobFileHints(printerId) ?: return none("not on this network, or no print named")
        if (hints.mapping.isEmpty()) return none("the printer reports no filament mapping")
        val files = lanTransport.printerFiles(printerId) ?: return none("its files can't be listed")
        val file = dev.skye.orcahandy.core.stats.ElsewherePrint.findFile(files, hints) ?: return none("no file of that name among ${files.size}")
        val plateIndex = dev.skye.orcahandy.core.stats.ElsewherePrint.plateOf(hints)
        // The whole file, read here; its details alone when the printer doesn't give it.
        val copy = runCatching { copyOf(printerId, file) }.logFailure("OrcaSpools", "fetching the print's file from the printer").getOrNull()
        val plates = copy?.let(dev.skye.orcahandy.app.files.PrintedFile::plates)?.takeIf { it.isNotEmpty() }
            ?: lanTransport.fileInfo(printerId, file.path, withPictures = false)?.details?.plates
        val plate = plates?.firstOrNull { it.index == plateIndex }
        val told = plate?.let { dev.skye.orcahandy.core.stats.ElsewherePrint.gramsPerSlot(it, hints.mapping) }.orEmpty()
        // A file without the slicer's figures: what its G-code adds up to.
        told.ifEmpty {
            copy?.let { dev.skye.orcahandy.app.files.PrintedFile.usage(it, plateIndex) }?.takeIf { it.layers > 0 && it.complete }
                ?.let { dev.skye.orcahandy.core.stats.ElsewherePrint.gramsPerSlot(it, Int.MAX_VALUE, hints.mapping) }.orEmpty()
        }.takeIf { it.isNotEmpty() }
            ?.also { exactGramsNote = "read from the print's file, ${it.size} spool(s) (${java.time.LocalTime.now().withNano(0)})" }
            ?: none("nothing maps to a spool")
    }.onFailure {
        exactGramsNote = "failed: ${it.javaClass.simpleName}"
        android.util.Log.w("Spools", "exact grams from the print's file failed: ${it.javaClass.simpleName}")
    }.getOrNull()

    /**
     * #14: the print on now on a printer added by IP, read from its plate's G-code (streamed to a cache file,
     * read, deleted): each filament's use by layer, and the printer's filament-to-slot mapping. Blocking; null
     * when it can't be had (not on this network, no mapping, no file).
     */
    fun printGcode(printerId: String): Pair<dev.skye.orcahandy.core.stats.GcodeUsage, List<Int>>? = runCatching {
        fun none(why: String): Pair<dev.skye.orcahandy.core.stats.GcodeUsage, List<Int>>? {
            gcodeNote = "$why (${java.time.LocalTime.now().withNano(0)})"
            return null
        }
        val hints = lanTransport.jobFileHints(printerId) ?: return none("not on this network, or no print named")
        if (hints.mapping.isEmpty()) return none("the printer reports no filament mapping")
        val files = lanTransport.printerFiles(printerId) ?: return none("its files can't be listed")
        val file = dev.skye.orcahandy.core.stats.ElsewherePrint.findFile(files, hints) ?: return none("no file of that name")
        val plate = dev.skye.orcahandy.core.stats.ElsewherePrint.plateOf(hints)
        // Left by older versions, which asked for the G-code alone: a P2S never gives that.
        appContext.cacheDir.listFiles { f -> f.name.startsWith("plate-gcode-") }?.forEach { it.delete() }
        val copy = copyOf(printerId, file)
        val usage = dev.skye.orcahandy.app.files.PrintedFile.usage(copy, plate) ?: return none("no G-code for plate $plate in the file")
        android.util.Log.i("Spools", "the print's G-code, from its file of ${copy.length() / 1000} kB: ${usage.layers} layers")
        if (usage.layers == 0) return none("the G-code has no layers OrcaHandy knows")
        if (!usage.complete) return none("the G-code came cut off (${usage.layers} layers)")
        gcodeNote = "read, ${usage.layers} layers (${java.time.LocalTime.now().withNano(0)})"
        usage to hints.mapping
    }.onFailure {
        gcodeNote = "failed: ${it.javaClass.simpleName}"
        android.util.Log.w("Spools", "the print's G-code not read: ${it.javaClass.simpleName}")
    }.getOrNull()

    /** For Diagnostics: how the last print's G-code went (#14), or null before any. */
    @Volatile var gcodeNote: String? = null
        private set

    /** For Diagnostics: how the last print started elsewhere got its grams per spool (#13), or null before any. */
    @Volatile var exactGramsNote: String? = null
        private set
    private val lanGateway = BridgePrinterGateway(lanTransport)

    /** The Bambu account, through Bambu's own network plugin. */
    val cloud = BambuCloud(
        appContext,
        versionName(appContext),
        // Known before the plugin first starts: it starts under the name the opt-in asks for.
        cameraAsBambuStudioAtStart = settings.cameraSettings.value.cloudCameraAsBambuStudio,
    )
    // Printers added by IP address show through the LAN backend; hidden ones not at all.
    private val cloudTransport = CloudTransport(
        cloud,
        // Printers added by IP stay in: the router keeps their account copy out of sight and
        // lets it stand in when the local network can't reach them (away from home).
        excludedSerials = { cloud.hiddenSerials() },
    )
    private val cloudGateway = BridgePrinterGateway(cloudTransport)

    /** For Diagnostics and the debug tools (#13): an account printer's report field names and print-file hints. */
    fun cloudReportHints(printerId: String) = cloudTransport.reportHints(printerId)

    /** For Diagnostics (#13): the field names of a printer added by IP's report, or null. */
    fun lanReportFields(printerId: String): Set<String>? = lanTransport.reportFields(printerId)
    private val gateway = CompositePrinterGateway(listOf(lanGateway, cloudGateway))
    private val router = SignedControlRouter(
        gateway,
        cloud,
        serialOf = { id -> configs.value.firstOrNull { it.id == id.value }?.serial?.uppercase() },
        localIdOf = { serial -> configs.value.firstOrNull { it.serial.equals(serial, ignoreCase = true) }?.let { PrinterId(it.id) } },
        // At home, signed commands go over the local network: the plugin needs the printer's address and code.
        localTargetOf = { id -> configs.value.firstOrNull { it.id == id.value }?.let { LocalTarget(it.host, it.accessCode) } },
    )

    /** Subscribe before starting, so no backend's first events are missed. */
    val repository = PrinterRepository(router)

    /** The prints for the stats: what the app saw, and Bambu Cloud's history. */
    val prints = PrintStatsStore(appContext, cloud)

    /** OrcaHandy's own estimate of the grams left on each spool. */
    val spools = dev.skye.orcahandy.app.filament.SpoolStore(appContext, cloud)

    /** Saved LAN printers. These hold access codes: only the setup screen may show one. */
    val lanPrinters: StateFlow<List<LanPrinterConfig>> = configs.asStateFlow()

    init {
        // The cloud camera opt-in (off unless the user turned it on in Settings).
        cloud.cameraAsBambuStudio = settings.cameraSettings.value.cloudCameraAsBambuStudio
        scope.launch { settings.cameraSettings.collect { cloud.cameraAsBambuStudio = it.cloudCameraAsBambuStudio } }
        lanGateway.start()
        cloudGateway.start()
        // Followed from the start, so a print is counted even when no screen is open.
        prints.start(repository) { serial ->
            configs.value.firstOrNull { it.serial.equals(serial, ignoreCase = true) }?.id ?: CloudTransport.printerId(serial)
        }
        // Prints that never went through Bambu's cloud get their grams from the files on the printer, once both are known.
        scope.launch {
            kotlinx.coroutines.flow.combine(filesMemory.facts, prints.local) { facts, local ->
                facts.size to local.count { it.weightGrams == null && it.endedAtEpochMs != null }
            }.collect {
                configs.value.forEach { printer ->
                    val used = filesMemory.known(printer.id).map { (name, f) ->
                        name to f.filaments.map { dev.skye.orcahandy.core.stats.FilamentUse(it.type, it.colour?.let { c -> "#$c" }, it.grams) }
                    }
                    if (used.isNotEmpty()) prints.learnGrams(printer.id, used)
                }
            }
        }
        // #13: a print started elsewhere takes its grams from its own file on the printer first.
        spools.printFile = ::elsewherePrintGrams
        // #14: and its G-code, for exact use by layer (failed and cancelled prints too).
        spools.printGcode = ::printGcode
        spools.readGcode = dev.skye.orcahandy.app.files.PrintedFile::usage
        spools.start(repository) { serial ->
            configs.value.firstOrNull { it.serial.equals(serial, ignoreCase = true) }?.id ?: CloudTransport.printerId(serial)
        }
        // Issue #16: a loaded spool's estimate going under the owner's line (Settings, Print alerts).
        // Only with that heads-up on (Settings, Print alerts), and not for a printer set to fewer alerts.
        spools.watchLow({
            settings.headsUps.value.takeIf { dev.skye.orcahandy.core.PrintHeadsUp.LOW_SPOOL in it.on }?.lowSpoolGrams
        }) { printerId, low ->
            val headsUps = settings.headsUps.value
            if (headsUps.modeFor(printerId) != dev.skye.orcahandy.core.PrinterAlertMode.ALL) return@watchLow
            // Account names can end in a space ("Workshop P2S "): trimmed, or the text reads "Workshop P2S :".
            val name = (repository.snapshot().printers[PrinterId(printerId)]?.name ?: lanPrinter(printerId)?.name)
                ?.trim()?.ifEmpty { null } ?: "your printer"
            val quiet = headsUps.quiet?.contains(java.time.LocalTime.now().hour) == true
            dev.skye.orcahandy.app.filament.SpoolWarnings.post(appContext, printerId, name, low, quiet)
        }
        // Signing in or out adds or removes the account's printers.
        cloud.addListener(object : CloudPlugin.Listener {
            override fun onAccountChanged() {
                scope.launch { repository.refresh() }
                // The stats' history from Bambu Cloud, fetched once the account is up (and kept for offline).
                prints.refreshCloud()
            }
        })
        // Back home (a new default network), reconnect at once instead of after the back-off.
        runCatching {
            var lastNetwork: Network? = null
            appContext.getSystemService(ConnectivityManager::class.java)?.registerDefaultNetworkCallback(
                object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        if (network != lastNetwork) {
                            lastNetwork = network
                            OrcaLog.i(LogWords.PRINTER, "the phone's default network changed: reconnecting the printers on the home network now")
                            lanTransport.refreshNow()
                        }
                    }
                },
            )
        }.logFailure(LogWords.PRINTER, "watching the phone's network")
    }

    /** Asks every connection to catch up now: pull to refresh, or the phone joined a network. */
    fun refreshConnections() {
        lanTransport.refreshNow()
        cloudTransport.refresh()
    }

    /** True for printers reached through the Bambu account rather than the local network. */
    fun isCloudPrinter(id: String): Boolean = CloudTransport.serialOf(id) != null

    /** Hides an account printer on this phone; it stays on the account. Refresh the repository afterwards. */
    fun hideCloudPrinter(id: String) {
        CloudTransport.serialOf(id)?.let { cloud.setHidden(it, hidden = true) }
        runCatching { dev.skye.orcahandy.app.filament.SpoolWarnings.cancel(appContext, id) }
        runCatching { PrintNotifier.forgetPrinter(appContext, id) }
        spools.forgetPrinter(id)
    }

    fun showCloudPrinter(serial: String) = cloud.setHidden(serial, hidden = false)

    fun renameCloudPrinter(id: String, name: String, done: (Boolean, String) -> Unit) {
        val serial = CloudTransport.serialOf(id) ?: return done(false, "That printer is not on your Bambu account.")
        cloud.renamePrinter(serial, name, done)
    }

    /** Name and serial of an account printer, to start adding it by IP address. */
    fun cloudPrinterIdentity(id: String): Pair<String, String>? {
        val serial = CloudTransport.serialOf(id) ?: return null
        val printer = cloud.printers().firstOrNull { it.serial == serial } ?: return null
        return printer.name to printer.serial
    }

    /** Your printers: the ones added by IP address and the ones on your Bambu account. */
    fun ownPrinterIds(state: PrinterRepositoryState): Set<String> =
        lanPrinterIds() + state.printers.keys.map { it.value }.filter(::isCloudPrinter)

    fun lanPrinter(id: String): LanPrinterConfig? = configs.value.firstOrNull { it.id == id }

    /** A printer's serial: added by IP, or on the account (its id carries it). */
    fun serialOf(id: String): String? = lanPrinter(id)?.serial ?: CloudTransport.serialOf(id)

    /** Every printer's serial on this phone: added by IP and on the account. */
    fun ownPrinterSerials(): List<String> =
        (lanPrinterIds() + repository.snapshot().printers.keys.map { it.value }).mapNotNull(::serialOf).distinct()

    fun lanPrinterIds(): Set<String> = configs.value.mapTo(HashSet()) { it.id }

    /** Every printer added by IP address (for moving to a new phone, issue #30). */
    fun lanPrinters(): List<LanPrinterConfig> = configs.value

    /** Saves (or updates) a printer and connects to it. Refresh the repository afterwards. */
    fun savePrinter(config: LanPrinterConfig) {
        vault.save(config)
        configs.update { list -> list.filter { it.id != config.id } + config }
        lanTransport.addPrinter(config)
        cloudTransport.refresh() // its account copy now hides behind it (SignedControlRouter)
    }

    /** Forgets a printer and disconnects it. Refresh the repository afterwards. */
    fun removePrinter(id: String) {
        printQueue.update { it.withoutPrinter(id) }
        settings.setPrinterAlerts(id, dev.skye.orcahandy.core.PrinterAlertMode.ALL)
        vault.remove(id)
        configs.update { list -> list.filter { it.id != id } }
        lanTransport.removePrinter(id)
        // Its "Spool running low" named a printer no longer on the phone.
        runCatching { dev.skye.orcahandy.app.filament.SpoolWarnings.cancel(appContext, id) }
        runCatching { PrintNotifier.forgetPrinter(appContext, id) }
        spools.forgetPrinter(id)
        cloudTransport.refresh() // and its account copy shows again, if it is on the account
    }
}

private fun versionName(context: Context): String =
    runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "0"

/** Small UI preferences. Never used for credentials. */
class AppPreferences(context: Context) {
    private val prefs = context.getSharedPreferences("orca_mobile_ui", Context.MODE_PRIVATE)

    var notificationPromptDismissed: Boolean
        get() = prefs.getBoolean(KEY_PROMPT_DISMISSED, false)
        set(value) = prefs.edit().putBoolean(KEY_PROMPT_DISMISSED, value).apply()

    private companion object {
        const val KEY_PROMPT_DISMISSED = "notification_prompt_dismissed"
    }
}
