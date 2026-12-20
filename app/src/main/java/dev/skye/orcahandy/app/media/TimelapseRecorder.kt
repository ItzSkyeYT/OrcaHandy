package dev.skye.orcahandy.app.media

import dev.skye.orcahandy.core.log.OrcaLog
import dev.skye.orcahandy.core.PrinterState
import dev.skye.orcahandy.core.log.logFailure
import dev.skye.orcahandy.core.log.Redact
import android.content.Context
import android.util.Log
import dev.skye.orcahandy.app.CameraSettings
import dev.skye.orcahandy.app.ui.CameraSource
import dev.skye.orcahandy.app.ui.isOrcaHandyCam
import dev.skye.orcahandy.core.PrinterRepositoryState
import dev.skye.orcahandy.core.camera.CameraKind
import dev.skye.orcahandy.core.camera.CustomCamera
import dev.skye.orcahandy.core.camera.HttpCameraClient
import dev.skye.orcahandy.core.camera.MjpegStream
import dev.skye.orcahandy.core.lan.LanPrinterConfig
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * OrcaHandy's own timelapses: while a print runs, a picture on each new layer or every few seconds
 * ([TimelapsePlanner]); when it ends, the pictures become an MP4 saved with the snapshots and clips. Runs
 * inside the print-watch service.
 *
 * The phone takes no pictures of the printer's own camera, so the watcher stays light and doesn't heat the phone
 * (decoding that camera's video at each layer was what heated it): the printer's own timelapse
 * ([PrinterOwnTimelapse], on for every print by default) is that camera's video, fetched at the print's end, or
 * brought by a Cam watching the printer, which copies it at home and hands it over even away.
 *
 * Each print gets a timelapse from every camera that faces its bed, at once:
 *  - the printer's own camera (printers added by IP address with the RTSPS camera), pictures taken here;
 *  - each OrcaHandy Cam of the printer with "Use for timelapses" on (on by default, [camerasOf]): OrcaHandy says
 *    when, the Cam takes the pictures at its best with each of its lenses (normal and wide) and makes the videos,
 *    and OrcaHandy fetches them once the print is over (a video not fetched yet comes with the next one);
 *  - each other camera of the printer with "Use for timelapses" switched on (RTSP, MJPEG or a snapshot address),
 *    pictures taken here.
 * Every video joins its print's group ([TimelapseChoices]); with two or more, the user picks the one to keep.
 */
class TimelapseRecorder(
    context: Context,
    private val settings: () -> CameraSettings,
    private val configOf: (String) -> LanPrinterConfig?,
    private val media: MediaSaver,
    /** Called (on a worker) when the last piece of work is done. */
    private val onIdle: () -> Unit,
    /** A print's first timelapse was saved: the printer's id and where it went (the print history shows it). */
    private val onSaved: (printerId: String, uri: String) -> Unit = { _, _ -> },
    /** The printer's cameras its timelapses come from too ("Use for timelapses"), Cams and others. */
    private val camerasOf: (printerId: String) -> List<CustomCamera> = { emptyList() },
    /** The printer's own timelapses on its storage (on the home network; null when it can't be reached). */
    private val printerVideos: ((printerId: String) -> List<dev.skye.orcahandy.core.lan.PrinterFile>?)? = null,
    /** One of them written to a file here (blocking; throws when it can't). */
    private val printerVideoTo: ((printerId: String, path: String, out: java.io.OutputStream) -> Long)? = null,
    /**
     * When the print running on a printer at a moment (our first picture) started, by Bambu's history: a print the app
     * joined late still gets the printer's own video (the P2S doesn't say when a print started).
     */
    private val printStartOf: ((printerId: String, atMs: Long) -> Long?)? = null,
    /** Asks Bambu Cloud for the history again (it comes in while the printer's video is waited for). */
    private val refreshPrintHistory: (() -> Unit)? = null,
    /**
     * The printer's file service through Bambu's tunnel (by serial), for its own video away from home when no Cam brings
     * it; null when it can't be opened.
     */
    private val cloudFiles: ((serial: String, block: (dev.skye.orcahandy.core.lan.TunnelFileChannel) -> Boolean) -> Boolean?)? = null,
) {
    private val camJobs = CamTimelapseJobs(context)
    private val context = context.applicationContext
    private val root = File(this.context.filesDir, "timelapse")

    /** Pictures taken here and the videos made of them, one at a time. */
    private val phoneWorker = worker("orca-timelapse")
    /** Pictures asked of Cams (a few seconds each, longer when a Cam switches lens). */
    private val camWorker = worker("orca-timelapse-cam")
    /** Cams' videos at a print's end: making one takes the Cam minutes, which must not hold up the pictures. */
    private val fetchWorker = worker("orca-timelapse-fetch")
    /** The printer's own video at a print's end: it makes it after the print, so this may wait a few minutes. */
    private val printerVideoWorker = worker("orca-timelapse-printer")

    /** Printers seen making their own timelapse of the print under way (`ipcam.timelapse`), until it's over. */
    private val printerMakesOwn = ConcurrentHashMap<String, Boolean>()

    /**
     * Printers whose print under way had cameras asked for pictures (the setting on at some point): those are finished
     * at its end whatever the setting says then (switched off mid-print, their videos would be dropped).
     */
    private val camerasUsed = ConcurrentHashMap<String, Boolean>()

    private val planners = HashMap<String, TimelapsePlanner>()
    private val pending = AtomicInteger(0)
    /** Pictures under way, by printer and camera ([sourceKey]): one at a time each. */
    private val capturing = ConcurrentHashMap.newKeySet<String>()
    /** Which print each printer's pictures belong to. */
    private val prints = TimelapsePrints(context)
    /** Which of a printer's cameras gives the picture count on its page: a Cam's when it has one. */
    private val counters = ConcurrentHashMap<String, String>()

    /** True while pictures are being taken or a video is being made. */
    val busy: Boolean get() = pending.get() > 0

    /** Call on each repository update. */
    @Synchronized
    fun onState(state: PrinterRepositoryState) {
        val current = settings()
        val now = System.currentTimeMillis()
        for (status in state.statuses.values) {
            val id = status.printerId.value
            val config = configOf(id)
            val cameras = camerasOf(id)
            val cams = cameras.filter { it.isOrcaHandyCam }
            val others = cameras.filter { !it.isOrcaHandyCam }
            // A printer added by IP address: its own timelapse is fetched at the print's end, with or without cameras.
            if (config == null && cameras.isEmpty()) continue
            if (status.printerTimelapse == true && (status.state == PrinterState.PRINTING || status.state == PrinterState.PAUSED || status.state == PrinterState.PREPARING)) {
                printerMakesOwn[id] = true
            }
            // Cams get the printer to watch themselves before any print (so the next one's start is theirs): at home,
            // at most every 10 minutes per Cam, until it's taken.
            config?.let { cfg ->
                cams.forEach { cam ->
                    val mark = cam.id + "|" + cfg.serial
                    if ((handOverTried[mark] ?: 0L) + 10 * 60_000L < now) {
                        handOverTried[mark] = now
                        submit(camWorker) { runCatching { camWatchesItself(cam, cfg) }.logFailure(TAG, "Cam: handing the printer over to watch itself") }
                    }
                }
            }
            val name = state.printers[status.printerId]?.name ?: config?.name ?: "Printer"
            val planner = planners.getOrPut(id) { TimelapsePlanner() }
            // OrcaHandy's own timelapses off (the setting's default): a print the printer films is still followed, for its
            // own video at the end (on for every print by default), but no camera is asked for anything.
            val ownOnly = current.timelapse == dev.skye.orcahandy.app.TimelapseMode.OFF
            val mode = if (ownOnly && config != null && printerMakesOwn[id] == true) dev.skye.orcahandy.app.TimelapseMode.EVERY_LAYER else current.timelapse
            when (planner.next(mode, current.timelapseIntervalSeconds, status.state, status.layer, now)) {
                TimelapsePlanner.Decision.CAPTURE -> if (ownOnly) {
                    prints.seen(id, status.jobName, status.jobStartedAtEpochMs, status.layer, status.progressPercent, now)
                } else {
                    camerasUsed[id] = true
                    val seen = prints.seen(id, status.jobName, status.jobStartedAtEpochMs, status.layer, status.progressPercent, now)
                    val print = Print(id, name, seen.jobName, seen.startedAt)
                    // No count on the printer's page without a Cam or another camera: the printer counts its own.
                    val counter = cams.firstOrNull()?.let { sourceKey(id, CAM + it.id) } ?: others.firstOrNull()?.let { sourceKey(id, OTHER + it.id) }
                    if (counter != null) counters[id] = counter else counters.remove(id)
                    others.forEach { cam ->
                        val key = sourceKey(id, OTHER + cam.id)
                        if (capturing.add(key)) submit(phoneWorker) { capture(print, key, cam.name.ifBlank { "Camera" }) { grab(cam) } }
                    }
                    cams.forEach { cam ->
                        val key = sourceKey(id, CAM + cam.id)
                        if (capturing.add(key)) submit(camWorker) { camCapture(print, key, cam, status.jobStartedAtEpochMs) }
                    }
                }
                TimelapsePlanner.Decision.FINISH -> {
                    OrcaLog.i(TAG, "timelapse: print over on ${Redact.serial(config?.serial)}, making the videos")
                    // Which print it was, read before it's forgotten: the printer's own video joins its group.
                    val seen = prints.current(id)
                    val previousEnd = prints.lastEnd(id)
                    prints.over(id, now)
                    TimelapseProgress.clear(id)
                    counters.remove(id)
                    // The printer's own timelapse (the print's "Timelapse" on): Bambu's video joins the group beside the Cams'.
                    // Its print and start: as the Cams' videos have them (the print as first seen here). A print that ran
                    // across the update still has the printer camera's pictures: their first one, as before.
                    val ownMade = printerMakesOwn.remove(id) == true
                    val ourDir = folder(sourceKey(id, PRINTER))
                    val printKey = File(ourDir, JOB_MARKER).takeIf { it.isFile }?.readText()
                        ?: seen?.let { TimelapseFolderRule.key(it.jobName, it.startedAt) }
                    val since = ourDir.listFiles()?.filter { it.name.endsWith(".jpg") }?.minOfOrNull { it.lastModified() } ?: seen?.startedAt
                    if (ownMade && config != null && printKey != null && since != null) {
                        val print = PrinterOwnTimelapse.Print(id, name, printKey, since, now, previousEnd)
                        // A Cam watching the printer itself copies it at home and brings it with its own, even away. Here
                        // it's fetched too when home (whichever comes first is kept, [PrinterOwnTimelapse.fetch]), or noted.
                        if (status.viaCloud) {
                            if (cams.any { CamPrinterHandover.handedOver(context, it, config) }) {
                                PrinterOwnTimelapse.remember(context, print)
                                OrcaLog.i(TAG, "timelapse (printer's own): the Cam brings it with its own videos, even away")
                            } else if (cloudFiles != null) {
                                // No Cam: through Bambu's tunnel, as Bambu Studio reads a printer away from home.
                                submit(printerVideoWorker) { printerOwnVideoThroughCloud(print, config.serial) }
                            } else {
                                PrinterOwnTimelapse.remember(context, print)
                            }
                        } else {
                            submit(printerVideoWorker) { printerOwnVideo(print) }
                        }
                    }
                    // An older version's pictures of the printer's camera (a print under way across the update): their video.
                    submit(phoneWorker) { finish(id, name, sourceKey(id, PRINTER), PRINTER_LABEL) }
                    // The cameras asked during this print, whatever the setting says now.
                    if (camerasUsed.remove(id) == true) {
                        others.forEach { cam -> submit(phoneWorker) { finish(id, name, sourceKey(id, OTHER + cam.id), cam.name.ifBlank { "Camera" }) } }
                        // After the Cam's last picture (same worker), so a picture still under way can't start a new job.
                        cams.forEach { cam -> submit(camWorker) { camFinish(id, cam) } }
                    }
                }
                TimelapsePlanner.Decision.WAIT -> Unit
            }
        }
    }

    fun close() {
        phoneWorker.shutdown()
        camWorker.shutdown()
        fetchWorker.shutdown()
        printerVideoWorker.shutdown()
        synchronized(remotes) {
            remotes.values.forEach { runCatching { it.close() } }
            remotes.clear()
        }
    }

    private data class Print(val printerId: String, val printerName: String, val jobName: String?, val startedAt: Long?)

    private fun worker(name: String): ExecutorService = Executors.newSingleThreadExecutor { task -> Thread(task, name).apply { isDaemon = true } }

    private fun submit(worker: ExecutorService, task: () -> Unit) {
        pending.incrementAndGet()
        try {
            worker.execute {
                try {
                    task()
                } catch (error: Exception) {
                    Log.w(TAG, "timelapse: ${error.javaClass.simpleName}")
                    OrcaLog.failed(TAG, "a timelapse task", error)
                } finally {
                    if (pending.decrementAndGet() == 0) onIdle()
                }
            }
        } catch (closed: java.util.concurrent.RejectedExecutionException) {
            pending.decrementAndGet()
        }
    }

    /** The printer's camera keeps the folder older versions used (a print under way across the update goes on). */
    private fun sourceKey(printerId: String, camera: String) = if (camera == PRINTER) printerId else "$printerId|$camera"

    private fun folder(sourceKey: String) = File(root, sourceKey.hashCode().toUInt().toString(16))

    /** Whether this camera's count is the one on the printer's page. */
    private fun counts(printerId: String, key: String) = counters[printerId] == key

    // ------------------------------------------------------------------ pictures taken here

    /** One picture from a camera the user added (other than a Cam): RTSP through the app's one connection to it. */
    private fun grab(camera: CustomCamera): ByteArray? = when (camera.kind) {
        CameraKind.RTSP -> CameraShare.grab("custom:" + camera.id) { FrameGrabber.grabShared(CameraSource.Custom(camera)) }
        CameraKind.SNAPSHOT -> HttpCameraClient(camera).use { it.snapshot() }
        CameraKind.MJPEG -> HttpCameraClient(camera).use { client ->
            client.get().use { response -> MjpegStream(response.body, boundaryHint = MjpegStream.boundaryFrom(response.header("content-type"))).nextFrame() }
        }
        CameraKind.HLS -> null
    }

    private fun capture(print: Print, key: String, label: String, take: () -> ByteArray?) {
        try {
            val jpeg = take() ?: run {
                Log.i(TAG, "timelapse ($label): no picture this time")
                return
            }
            val dir = folder(key).apply { mkdirs() }
            // Whose pictures are these? A print whose end OrcaHandy missed left its pictures here, and the next
            // print's were added on top (a timelapse then opened with an older print's pictures).
            val marker = File(dir, JOB_MARKER)
            val printKey = TimelapseFolderRule.key(print.jobName, print.startedAt)
            val old = marker.takeIf { it.isFile }?.readText()
            when (TimelapseFolderRule.onCapture(old, dir.listFiles()?.count { it.name.endsWith(".jpg") } ?: 0, printKey)) {
                TimelapseFolderRule.Action.KEEP -> Unit
                TimelapseFolderRule.Action.FINISH_OLD -> {
                    Log.i(TAG, "timelapse ($label): pictures of an earlier print made into their own video first")
                    finish(print.printerId, print.printerName, key, label, keepProgress = true)
                    dir.mkdirs()
                }
                TimelapseFolderRule.Action.CLEAR -> {
                    Log.i(TAG, "timelapse ($label): pictures of an unknown earlier print dropped")
                    dir.deleteRecursively()
                    dir.mkdirs()
                }
            }
            if (!marker.isFile || marker.readText() != printKey) marker.writeText(printKey)
            val count = dir.listFiles()?.count { it.name.endsWith(".jpg") } ?: 0
            if (count >= MAX_FRAMES) return
            File(dir, "frame_%05d.jpg".format(count + 1)).writeBytes(jpeg)
            // Not every picture: the first, then a line every 50.
            if (count == 0) OrcaLog.i(TAG, "timelapse ($label): first picture of a print, ${jpeg.size} bytes")
            else if ((count + 1) % 50 == 0) OrcaLog.i(TAG, "timelapse ($label): ${count + 1} pictures so far")
            if (counts(print.printerId, key)) TimelapseProgress.set(print.printerId, TimelapseProgress.Count(count + 1, onCam = false))
        } finally {
            capturing.remove(key)
        }
    }

    private fun finish(printerId: String, printerName: String, key: String, label: String, keepProgress: Boolean = false) {
        if (!keepProgress && counts(printerId, key)) TimelapseProgress.clear(printerId)
        val dir = folder(key)
        if (!dir.isDirectory) return
        val frames = dir.listFiles()?.filter { it.name.endsWith(".jpg") }?.sortedBy { it.name }.orEmpty()
        val printKey = File(dir, JOB_MARKER).takeIf { it.isFile }?.readText() ?: TimelapseFolderRule.key(null, null)
        try {
            if (frames.size < 2) {
                OrcaLog.i(TAG, "timelapse ($label): ${frames.size} picture(s), too few for a video")
                return
            }
            OrcaLog.i(TAG, "timelapse ($label): encoding ${frames.size} pictures")
            val encodeStarted = System.currentTimeMillis()
            val video = File(context.cacheDir, "timelapse-${System.currentTimeMillis()}.mp4")
            // Fewer frames a second for a short print, so its video lasts (CamTimelapseFrames, as the Cam does).
            if (!TimelapseEncoder.encode(frames, video, dev.skye.orcahandy.camcore.CamTimelapseFrames.frameRate(frames.size))) {
                Log.w(TAG, "timelapse ($label): encoding failed (${frames.size} pictures)")
                OrcaLog.e(TAG, "timelapse ($label): encoding failed after ${System.currentTimeMillis() - encodeStarted} ms (${frames.size} pictures)")
                return
            }
            OrcaLog.i(TAG, "timelapse ($label): encoded in ${System.currentTimeMillis() - encodeStarted} ms, ${video.length()} bytes")
            try {
                val saved = media.saveFile(media.fileName(printerName, MediaSaver.Kind.VIDEO, "timelapse $label"), MediaSaver.Kind.VIDEO, video)
                OrcaLog.i(TAG, "timelapse ($label): saved")
                TimelapseChoices.saved(context, printKey, printerId, printerName, TimelapseFolderRule.jobNameOf(printKey), saved.toString(), label, onSaved)
            } finally {
                video.delete()
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    /** The printer's own timelapse of the print just over ([PrinterOwnTimelapse]); not there yet, it's noted for later. */
    private fun printerOwnVideo(print: PrinterOwnTimelapse.Print) {
        val list = printerVideos ?: return
        val write = printerVideoTo ?: return
        // This print joins the history about now: asked again, it's there by the second try (a minute on).
        runCatching { refreshPrintHistory?.invoke() }.logFailure(TAG, "timelapse (printer's own): asking for Bambu's history")
        val startOf: (PrinterOwnTimelapse.Print) -> Long? = { p -> printStartOf?.invoke(p.printerId, p.sinceMs) }
        val done = runCatching { PrinterOwnTimelapse.fetch(context, media, onSaved, list, write, print, PRINTER_VIDEO_TRIES, PRINTER_VIDEO_WAIT_MS, startOf) }
            .logFailure(TAG, "timelapse (printer's own): fetching it at the print's end").getOrDefault(false)
        if (!done) PrinterOwnTimelapse.remember(context, print)
    }

    /**
     * The printer's own video through Bambu's tunnel, away from home with no Cam to bring it. The printer makes
     * it after the print: a minute first, then one tunnel, looked into [PRINTER_VIDEO_TRIES] times a minute apart (a
     * tunnel closed and opened again would wait out the printer's busy window each time). Not found
     * or not reached: noted, and fetched at home.
     */
    private fun printerOwnVideoThroughCloud(print: PrinterOwnTimelapse.Print, serial: String) {
        val open = cloudFiles ?: return PrinterOwnTimelapse.remember(context, print)
        runCatching { refreshPrintHistory?.invoke() }.logFailure(TAG, "timelapse (printer's own): asking for Bambu's history")
        val startOf: (PrinterOwnTimelapse.Print) -> Long? = { p -> printStartOf?.invoke(p.printerId, p.sinceMs) }
        Thread.sleep(PRINTER_VIDEO_WAIT_MS)
        val done = runCatching {
            open(serial) { channel ->
                var got = false
                for (attempt in 0 until PRINTER_VIDEO_TRIES) {
                    if (attempt > 0) Thread.sleep(PRINTER_VIDEO_WAIT_MS)
                    // The live view took the printer, or the tunnel broke: fetched at home instead.
                    if (!channel.isOpen()) break
                    got = PrinterOwnTimelapse.fetch(
                        context, media, onSaved,
                        list = { channel.listTimelapses() },
                        write = { _, path, out -> channel.download(path, { bytes -> out.write(bytes) }) },
                        print = print, tries = 1, waitMs = 0, startOf = startOf,
                    )
                    if (got) break
                }
                got
            }
        }.logFailure(TAG, "timelapse (printer's own): fetching it through Bambu Cloud").getOrNull()
        if (done == true) return
        OrcaLog.i(TAG, "timelapse (printer's own): not fetched through Bambu Cloud; fetched when the phone is home")
        PrinterOwnTimelapse.remember(context, print)
    }

    // ------------------------------------------------------------------ with an OrcaHandy Cam

    /** Cams' rooms on the relays, opened when a Cam isn't reachable at home (the phone is out). */
    private val remotes = HashMap<String, CamTimelapseRemote>()

    private fun remoteFor(cam: CustomCamera, printerId: String, key: String): CamTimelapseRemote = synchronized(remotes) {
        remotes.getOrPut(cam.id) {
            CamTimelapseRemote(cam) { job, count ->
                // Only the print under way: a count that comes late, after its end, must not come back on screen.
                if (camJobs.running(printerId, cam.id)?.key == job && counts(printerId, key)) {
                    TimelapseProgress.set(printerId, TimelapseProgress.Count(count, onCam = true))
                }
            }
        }
    }

    private val handOverTried = ConcurrentHashMap<String, Long>()

    private fun camWatchesItself(cam: CustomCamera, cfg: LanPrinterConfig): Boolean = CamPrinterHandover.watchesItself(context, cam, cfg)

    /** The job this print's pictures go to: the one under way for this printer and Cam, or a new one (a new print). */
    private fun currentCamJob(print: Print, cam: CustomCamera): CamTimelapseJobs.Job =
        when (val choice = CamJobRule.choose(camJobs.running(print.printerId, cam.id), cam.id, print.jobName, print.startedAt)) {
            is CamJobRule.Choice.Same -> choice.job.also { if (choice.changed) camJobs.setRunning(it) }
            is CamJobRule.Choice.New -> {
                // A print whose end was missed: its video is fetched with the next one.
                choice.previous?.let(camJobs::markOver)
                val key = "oh" + (print.printerId + cam.id).hashCode().toUInt().toString(36) + "-" + System.currentTimeMillis().toString(36)
                CamTimelapseJobs.Job(key, print.printerId, cam.id, print.printerName, print.jobName, over = false, startedAt = print.startedAt)
                    .also(camJobs::setRunning)
            }
        }

    private fun camCapture(print: Print, key: String, cam: CustomCamera, startedAtMs: Long?) {
        try {
            // A Cam that watches the printer itself takes its own pictures from the first layer: here only
            // the print's timelapse is noted (the same id the Cam uses), so its video is fetched when the print ends.
            val cfg = configOf(print.printerId)
            if (cfg != null && camWatchesItself(cam, cfg)) {
                val own = dev.skye.orcahandy.camcore.CamTimelapseIds.forPrint(cfg.serial, startedAtMs)
                val running = camJobs.running(print.printerId, cam.id)
                if (running?.key != own) {
                    running?.let(camJobs::markOver)
                    camJobs.setRunning(CamTimelapseJobs.Job(own, print.printerId, cam.id, print.printerName, print.jobName, over = false, startedAt = print.startedAt))
                }
                return
            }
            val job = currentCamJob(print, cam)
            val host = dev.skye.orcahandy.app.ui.camHostHere(cam)
            if (host == null) {
                // Away from home: asked through the Cam's room on the relays; the count comes back there.
                remoteFor(cam, print.printerId, key).frame(job.key)
                return
            }
            // A picture with each of the Cam's lenses: a lens switch takes it a second or two.
            val answer = dev.skye.orcahandy.app.ui.camGet(cam, host, "/timelapse/frame?job=${job.key}", timeoutMs = 30_000)
                .use { String(it.body.readBytes(), Charsets.UTF_8) }
            if (counts(print.printerId, key)) {
                val count = camPictureCount(answer) ?: ((TimelapseProgress.pictures.value[print.printerId]?.pictures ?: 0) + 1)
                TimelapseProgress.set(print.printerId, TimelapseProgress.Count(count, onCam = true))
            }
        } catch (error: Exception) {
            Log.i(TAG, "Cam timelapse: no picture this time (${error.message})")
        } finally {
            capturing.remove(key)
        }
    }

    /**
     * The print is over: the Cam makes the videos, then they are fetched (with any earlier ones left behind), on
     * their own worker: the Cam takes minutes to make them, and the next print's pictures mustn't wait.
     */
    private fun camFinish(printerId: String, cam: CustomCamera) {
        val running = camJobs.running(printerId, cam.id)
        running?.let(camJobs::markOver)
        val remote = synchronized(remotes) { remotes.remove(cam.id) }
        submit(fetchWorker) {
            val host = dev.skye.orcahandy.app.ui.camHostHere(cam)
            if (host == null) {
                // Away from home: the Cam makes the video now, and it comes through the Cam's link, off the home network
                // too; a Cam not reached: when the app next opens.
                val room = remote ?: CamTimelapseRemote(cam) { _, _ -> }
                // A Cam watching the printer itself ends its own videos: never told to, even late through the relays (a
                // newer print can have its id by then).
                running?.takeIf { !it.key.startsWith("pw") }?.let { room.finish(it.key) }
                // A moment for the finish to reach the relays before the room closes.
                Thread.sleep(3_000)
                room.close()
                if (!CamTimelapses.fetchAway(context, cam, media, onSaved)) {
                    OrcaLog.i(TAG, "Cam timelapse: the Cam isn't reached through its link; its video comes when the app next opens")
                }
            } else {
                remote?.close()
                CamTimelapses.fetchAll(context, cam, host, media, onSaved)
            }
        }
    }

    private companion object {
        /** In each camera's picture folder: the print they belong to ([TimelapseFolderRule.key]). */
        const val JOB_MARKER = "job.txt"

        const val TAG = "OrcaTimelapse"
        /** At 30 fps, about 2 minutes of video: plenty, and a cap on storage. */
        const val MAX_FRAMES = 3_600

        const val PRINTER = "printer"
        const val CAM = "cam:"
        const val OTHER = "camera:"
        const val PRINTER_LABEL = "Printer camera"


        /** How often, and how far apart, the printer's own video is looked for after a print (it makes it then). */
        private const val PRINTER_VIDEO_TRIES = 5
        private const val PRINTER_VIDEO_WAIT_MS = 60_000L
    }
}

/** A job's state and video size in a Cam's /timelapse/status answer, or null when it isn't there. */
/** The printer's own video in job [key] of a Cam's status: its file name on the printer (from a newer Cam), or null. */
internal fun camStatusPrinterVideo(json: String, key: String): String? {
    val start = json.indexOf("\"id\":\"$key\"").takeIf { it >= 0 } ?: return null
    val videos = json.indexOf("\"videos\":", start).takeIf { it >= 0 } ?: json.length
    val nextJob = json.indexOf("\"id\":", start + 1).takeIf { it >= 0 } ?: json.length
    val head = json.substring(start, minOf(videos, nextJob))
    return Regex("\"printer_video\":\"((?:[^\"\\\\]|\\\\.)*)\"").find(head)?.groupValues?.get(1)?.replace(Regex("\\\\(.)"), "$1")
}

internal fun camStatusEntry(json: String, key: String): Pair<String, Long>? {
    val start = json.indexOf("\"id\":\"$key\"").takeIf { it >= 0 } ?: return null
    val end = json.indexOf('}', start).takeIf { it > 0 } ?: return null
    val entry = json.substring(start, end)
    val state = Regex("\"state\":\"([a-z]+)\"").find(entry)?.groupValues?.get(1) ?: return null
    val bytes = Regex("\"bytes\":(\\d+)").find(entry)?.groupValues?.get(1)?.toLongOrNull() ?: 0
    return state to bytes
}

/** A job in a Cam's /timelapse/status answer: its id, state and print name (the name from a newer Cam only). */
internal data class CamStatusJob(val id: String, val state: String, val name: String?)

/** Every job in a Cam's /timelapse/status answer, in its order. */
internal fun camStatusJobs(json: String): List<CamStatusJob> {
    val marker = "{\"id\":\""
    val starts = generateSequence(json.indexOf(marker).takeIf { it >= 0 }) { from -> json.indexOf(marker, from + 1).takeIf { it >= 0 } }.toList()
    return starts.mapIndexedNotNull { i, start ->
        val segment = json.substring(start, starts.getOrNull(i + 1) ?: json.length)
        val id = segment.substring(marker.length).substringBefore('"').takeIf { it.isNotEmpty() } ?: return@mapIndexedNotNull null
        val state = Regex("\"state\":\"([a-z]+)\"").find(segment)?.groupValues?.get(1) ?: return@mapIndexedNotNull null
        val name = Regex("\"name\":\"((?:[^\"\\\\]|\\\\.)*)\"").find(segment)?.groupValues?.get(1)
            ?.replace(Regex("\\\\(.)"), "$1")
        CamStatusJob(id, state, name)
    }
}

/**
 * For a print of a Cam that watches the printer itself (an id from [dev.skye.orcahandy.camcore.CamTimelapseIds.forPrint]):
 * which of the Cam's jobs is its video. Without a start time every print has the one id ("-0"), and the Cam puts an
 * earlier print's folder aside as `<id>_<time>` when the next begins. So: the print's id and those, done or
 * being made (a job still taking is a print still running: never this one, never told to finish), the same name when
 * the Cam keeps names, the oldest first (put aside earliest, the print's id itself last). Null: none done yet.
 */
internal fun camOwnJob(json: String, base: String, name: String?): String? {
    val done = camStatusJobs(json).filter { (it.id == base || it.id.startsWith(base + "_")) && it.state in setOf("ready", "making", "failed") }
    val named = if (name != null && done.any { it.name == name }) done.filter { it.name == name } else done
    return named.minWithOrNull(camJobOrder(base))?.id
}

/**
 * The newest job of [base] done under exactly [name] (a print's own video, its record's name), or null. The newest: a
 * reprint of the same file is later, and the record is the latest print's.
 */
internal fun camOwnNamed(json: String, base: String, name: String?): String? {
    if (name == null) return null
    return camStatusJobs(json).filter { (it.id == base || it.id.startsWith(base + "_")) && it.state in setOf("ready", "making", "failed") && it.name == name }
        .maxWithOrNull(camJobOrder(base))?.id
}

/** Put aside earliest first (by the time in their name), the id itself last. */
private fun camJobOrder(base: String): Comparator<CamStatusJob> =
    compareBy({ it.id == base }, { it.id.substringAfter(base + "_", "").toLongOrNull(36) ?: Long.MAX_VALUE })

/** One of a ready job's videos in a Cam's /timelapse/status answer: its lens (for asking it), what that lens is, its size. */
internal data class CamVideo(val lens: String?, val label: String?, val bytes: Long)

/** A ready job's videos, the main first; empty from an older Cam (it has one, video.mp4). */
internal fun camStatusVideos(json: String, key: String): List<CamVideo> {
    val start = json.indexOf("\"id\":\"$key\"").takeIf { it >= 0 } ?: return emptyList()
    val list = json.indexOf("\"videos\":[", start).takeIf { it >= 0 } ?: return emptyList()
    val nextJob = json.indexOf("\"id\":", start + 1)
    if (nextJob in 0 until list) return emptyList() // that list is another job's
    val end = json.indexOf(']', list).takeIf { it > 0 } ?: return emptyList()
    val body = json.substring(list + "\"videos\":[".length, end)
    return Regex("""\{"lens":(null|"([^"]*)"),"label":(null|"([^"]*)"),"bytes":(\d+)\}""").findAll(body).map { m ->
        val (lensRaw, lens, labelRaw, label, bytes) = m.destructured
        CamVideo(lens.takeIf { lensRaw != "null" }, label.takeIf { labelRaw != "null" }, bytes.toLong())
    }.toList()
}

/**
 * Hands a Cam the printer it films, to watch it itself (`/printer/watch`, with the pairing password; the access code is
 * kept on the Cam): once at home, again whenever the printer's details change. Used by the
 * timelapse recorder and when the app opens, so the Cam watches before the next print starts.
 */
internal object CamPrinterHandover {
    private const val TAG = "OrcaTimelapse"

    /** [cam] was told to watch [cfg]'s printer itself, as far as this phone knows (no call to the Cam). */
    fun handedOver(context: Context, cam: CustomCamera, cfg: LanPrinterConfig): Boolean =
        context.applicationContext.getSharedPreferences("cam_watch", Context.MODE_PRIVATE).contains(cam.id + "|" + cfg.serial)

    fun watchesItself(context: Context, cam: CustomCamera, cfg: LanPrinterConfig): Boolean {
        val prefs = context.applicationContext.getSharedPreferences("cam_watch", Context.MODE_PRIVATE)
        val mark = cam.id + "|" + cfg.serial
        val details = (cfg.host + "|" + cfg.accessCode + "|" + cfg.certificateSha256.orEmpty()).hashCode().toString()
        if (prefs.getString(mark, null) == details) return true
        val host = dev.skye.orcahandy.app.ui.camHostHere(cam) ?: return prefs.contains(mark)
        fun q(v: String) = java.net.URLEncoder.encode(v, "UTF-8")
        val path = "/printer/watch?host=${q(cfg.host)}&serial=${q(cfg.serial)}&code=${q(cfg.accessCode)}" +
            (cfg.certificateSha256?.let { "&sha=${q(it)}" } ?: "") + "&name=${q(cfg.name.take(64))}"
        val ok = runCatching {
            dev.skye.orcahandy.app.ui.camGet(cam, host, path, timeoutMs = 10_000).use { String(it.body.readBytes(), Charsets.UTF_8) }.trim() == "OK"
        }.onFailure { OrcaLog.w(TAG, "Cam: handing the printer over failed (${it.javaClass.simpleName})") }.getOrDefault(false)
        Log.i(TAG, "Cam: the printer handed over to watch itself: $ok")
        if (ok) prefs.edit().putString(mark, details).apply()
        return ok || prefs.contains(mark)
    }
}
