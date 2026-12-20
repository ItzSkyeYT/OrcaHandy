package dev.skye.orcahandy.app.media

import dev.skye.orcahandy.core.log.OrcaLog
import dev.skye.orcahandy.core.log.logFailure
import android.content.Context
import android.util.Log
import dev.skye.orcahandy.camcore.CamPairing
import dev.skye.orcahandy.camcore.remote.NostrSignal
import dev.skye.orcahandy.camcore.remote.RemoteRoom
import dev.skye.orcahandy.camcore.remote.SignalMessage
import dev.skye.orcahandy.core.camera.CustomCamera
import java.io.Closeable
import java.io.File
import java.util.UUID

/**
 * The Cam side of OrcaHandy's timelapses (#45): which print each Cam is taking pictures for, the ones
 * whose video still waits on a Cam, and fetching those videos. Used by [TimelapseRecorder] during a
 * print, and by the app when it opens at home ([CamTimelapses.fetchWhenHome]), so a print that ended
 * while the phone was away has its video as soon as the phone is home.
 */
internal class CamTimelapseJobs(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("cam_timelapses", Context.MODE_PRIVATE)

    /** One print's timelapse on a Cam, kept until its video is saved here. */
    data class Job(
        val key: String,
        val printerId: String,
        val camId: String,
        val printerName: String,
        val jobName: String?,
        val over: Boolean,
        /** When the printer says the print started, when it says. */
        val startedAt: Long? = null,
    ) {
        fun encode(): String =
            listOf(key, printerId, camId, printerName, jobName.orEmpty(), if (over) "1" else "0", startedAt?.toString().orEmpty()).joinToString("\u0001")

        companion object {
            fun decode(text: String): Job? = text.split('\u0001').takeIf { it.size == 6 || it.size == 7 }?.let {
                Job(it[0], it[1], it[2], it[3], it[4].ifEmpty { null }, it[5] == "1", it.getOrNull(6)?.toLongOrNull())
            }
        }
    }

    /** The job under way for [printerId] on Cam [camId] (each Cam of a printer has its own). */
    fun running(printerId: String, camId: String): Job? =
        prefs.getString(RUNNING + printerId + "/" + camId, null)?.let(Job::decode)
            // Kept by older versions: one per printer.
            ?: prefs.getString(RUNNING + printerId, null)?.let(Job::decode)?.takeIf { it.camId == camId }

    fun setRunning(job: Job) = prefs.edit().putString(RUNNING + job.printerId + "/" + job.camId, job.encode()).also { forgetOldKey(it, job) }.apply()

    /**
     * The print is over (or its end was missed): its video waits to be fetched. Kept by Cam and id: a Cam watching the
     * printer itself names every print alike ("-0"), and two Cams on one printer would otherwise take each other's place.
     */
    fun markOver(job: Job) = synchronized(LOCK) {
        prefs.edit().putString(overKey(job), job.copy(over = true).encode()).remove(RUNNING + job.printerId + "/" + job.camId)
            .also { forgetOldKey(it, job) }.commit()
    }

    private fun overKey(job: Job) = OVER + job.camId + "/" + job.key

    /**
     * Videos found on a Cam that watches the printer itself, of prints never seen here (OrcaHandy closed the whole time):
     * kept like a print that's over, without touching the one under way.
     */
    fun noteFound(job: Job): Boolean = synchronized(LOCK) {
        // A print that just ended here may have written its own record under the same id meanwhile: that one stays.
        if (prefs.contains(overKey(job))) return false
        prefs.edit().putString(overKey(job), job.copy(over = true, jobName = null, startedAt = null).encode()).commit()
    }

    private fun forgetOldKey(edit: android.content.SharedPreferences.Editor, job: Job) {
        if (prefs.getString(RUNNING + job.printerId, null)?.let(Job::decode)?.camId == job.camId) edit.remove(RUNNING + job.printerId)
    }

    fun waiting(camId: String? = null): List<Job> = prefs.all.keys.filter { it.startsWith(OVER) }
        .mapNotNull { prefs.getString(it, null)?.let(Job::decode) }
        .filter { camId == null || it.camId == camId }

    fun forget(job: Job) = synchronized(LOCK) {
        val edit = prefs.edit()
        // Only the record fetched: another print's, written under the same id meanwhile, stays.
        if (prefs.getString(overKey(job), null)?.let(Job::decode)?.copy(over = true) == job.copy(over = true)) edit.remove(overKey(job))
        // Kept by id alone by older versions.
        if (prefs.getString(OVER + job.key, null)?.let(Job::decode)?.camId == job.camId) edit.remove(OVER + job.key)
        edit.apply()
    }

    /**
     * A Cam's video already saved here whose copy on the Cam is still to be deleted: a later try deletes it without
     * saving it again (else one more copy in the gallery at every try while the delete failed).
     */
    fun savedHere(camId: String, key: String, lens: String?): Boolean = prefs.contains(savedKey(camId, key, lens))

    /** Written at once: the video is in the gallery, and this must outlive the app if it stops before the delete. */
    fun markSaved(camId: String, key: String, lens: String?) {
        prefs.edit().putLong(savedKey(camId, key, lens), System.currentTimeMillis()).commit()
    }

    /** The Cam's copy is gone: its marks go too, with any older than two weeks (the Cam keeps nothing that long). */
    fun forgetSaved(camId: String, key: String) {
        val edit = prefs.edit()
        val old = System.currentTimeMillis() - 14 * 24 * 60 * 60 * 1000L
        prefs.all.forEach { (k, v) ->
            if (k.startsWith(SAVED + camId + "/" + key + "/") || (k.startsWith(SAVED) && (v as? Long ?: 0L) < old)) edit.remove(k)
        }
        edit.apply()
    }

    private fun savedKey(camId: String, key: String, lens: String?) = SAVED + camId + "/" + key + "/" + lens.orEmpty()

    /** How many printers have a Cam timelapse under way (for Diagnostics). */
    fun runningCount(): Int = prefs.all.keys.count { it.startsWith(RUNNING) }

    private companion object {
        const val RUNNING = "running:"
        const val OVER = "over:"
        const val SAVED = "saved:"

        /** Writes to the records, one at a time across every instance (the recorder and the fetch run apart). */
        val LOCK = Any()
    }
}

internal object CamTimelapses {
    private const val TAG = "OrcaTimelapse"

    /** How long to wait for a Cam to make a video before trying again later. */
    const val MAKE_WAIT_MS = 20 * 60 * 1000L

    /** A Cam's own videos fetched at most this many at a time (earlier prints it put aside, then this one). */
    private const val MAX_OWN_VIDEOS = 6

    /** How long a print's end waits for a Cam a little behind the printer to finish its video, and how often it looks. */
    private const val OWN_WAIT_MS = 3 * 60 * 1000L
    private const val OWN_POLL_MS = 10_000L

    /** One fetch at a time in the whole app: the recorder at a print's end and the app opening must not both save a video. */
    private val fetching = Any()

    /** The app opened, or came back: fetches videos left on Cams that answer here. Not more than every [HOME_CHECK_MS]. */
    @Volatile private var lastHomeCheck = 0L
    private const val HOME_CHECK_MS = 10 * 60 * 1000L

    fun fetchWhenHome(
        context: Context, cameras: () -> List<CustomCamera>, watched: () -> List<CamTimelapseJobs.Job>, media: MediaSaver,
        onSaved: (printerId: String, uri: String) -> Unit,
    ) {
        val now = System.currentTimeMillis()
        if (now - lastHomeCheck < HOME_CHECK_MS) return
        lastHomeCheck = now
        val jobs = CamTimelapseJobs(context)
        Thread({
            // A Cam watching the printer itself films every print, also those OrcaHandy never saw (closed the whole time):
            // those have no record here, so their videos are looked for on the Cam. Before, they waited for a later print
            // seen here, or were gone when the Cam's week ran out.
            // Away from home: through the Cam's link, not more than every [AWAY_CHECK_MS] (it opens a connection).
            val awayToo = now - lastAwayCheck >= AWAY_CHECK_MS
            if (awayToo) lastAwayCheck = now
            for (own in runCatching(watched).getOrDefault(emptyList())) {
                val cam = cameras().firstOrNull { it.id == own.camId } ?: continue
                val host = dev.skye.orcahandy.app.ui.camHostHere(cam)
                if (host == null && !awayToo) continue
                val status = runCatching {
                    if (host != null) dev.skye.orcahandy.app.ui.camGet(cam, host, "/timelapse/status").use { String(it.body.readBytes(), Charsets.UTF_8) }
                    else dev.skye.orcahandy.app.ui.RemoteCams.withTimelapses(cam) { get -> get("/timelapse/status").use { String(it.body.readBytes(), Charsets.UTF_8) } }
                }.logFailure(TAG, "Cam timelapse: asking a Cam for its videos").getOrNull() ?: continue
                // Every id of this printer's prints, "-0" or a start time where the printer gives one.
                val prefix = own.key.substringBeforeLast('-') + "-"
                val done = camStatusJobs(status).filter { it.id.startsWith(prefix) && it.state in setOf("ready", "failed") }
                for (base in done.map { it.id.substringBefore('_') }.distinct()) {
                    if (jobs.waiting(own.camId).any { it.key == base }) continue
                    if (!jobs.noteFound(own.copy(key = base))) continue
                    OrcaLog.i(TAG, "Cam timelapse: ${done.count { it.id.substringBefore('_') == base }} video(s) on ${cam.name.take(24)} of prints not seen here, fetched now")
                }
            }
            if (jobs.waiting().isEmpty()) return@Thread
            for (camId in jobs.waiting().map { it.camId }.distinct()) {
                val cam = cameras().firstOrNull { it.id == camId } ?: run {
                    // The Cam was removed from OrcaHandy: its videos can't be fetched any more (it deletes them in a week).
                    jobs.waiting(camId).forEach(jobs::forget)
                    null
                } ?: continue
                val host = dev.skye.orcahandy.app.ui.camHostHere(cam)
                if (host != null) fetchAll(context, cam, host, media, onSaved) else if (awayToo) fetchAway(context, cam, media, onSaved)
            }
        }, "orca-cam-timelapse-fetch").apply { isDaemon = true }.start()
    }

    /** The last look for Cams' videos through their links (the phone away from home). */
    @Volatile private var lastAwayCheck = 0L
    private const val AWAY_CHECK_MS = 30 * 60 * 1000L

    /**
     * Fetches every video waiting on [cam] through its link, the phone away from home (blocking; off the main thread), so
     * videos reach OrcaHandy off the Cam's network. False: the Cam wasn't reached.
     */
    fun fetchAway(context: Context, cam: CustomCamera, media: MediaSaver, onSaved: (printerId: String, uri: String) -> Unit): Boolean {
        if (CamTimelapseJobs(context).waiting(cam.id).isEmpty()) return true
        OrcaLog.i(TAG, "Cam timelapse: fetching through ${cam.name.take(24)}'s link (away from home)")
        return dev.skye.orcahandy.app.ui.RemoteCams.withTimelapses(cam) { get -> fetchAll(context, cam, get, media, onSaved) } != null
    }

    /** Fetches every video waiting on [cam] (blocking; off the main thread). */
    fun fetchAll(context: Context, cam: CustomCamera, host: String, media: MediaSaver, onSaved: (printerId: String, uri: String) -> Unit) =
        fetchAll(context, cam, { path -> dev.skye.orcahandy.app.ui.camGet(cam, host, path) }, media, onSaved)

    /** The same, each of the Cam's answers by [get]: at home over HTTP, away over its link. */
    fun fetchAll(
        context: Context, cam: CustomCamera, get: (String) -> dev.skye.orcahandy.core.camera.HttpCameraClient.Response, media: MediaSaver,
        onSaved: (printerId: String, uri: String) -> Unit,
    ) {
        synchronized(fetching) {
            val jobs = CamTimelapseJobs(context)
            for (job in jobs.waiting(cam.id)) {
                runCatching { fetch(context, jobs, cam, get, job, media, onSaved) }
                    .onFailure { Log.i(TAG, "Cam timelapse: not fetched yet (${it.message})"); OrcaLog.w(TAG, "Cam timelapse: not fetched yet (${it.javaClass.simpleName})") }
            }
        }
    }

    private fun fetch(
        context: Context, jobs: CamTimelapseJobs, cam: CustomCamera, get: (String) -> dev.skye.orcahandy.core.camera.HttpCameraClient.Response,
        job: CamTimelapseJobs.Job, media: MediaSaver, onSaved: (String, String) -> Unit,
    ) {
        OrcaLog.i(TAG, "Cam timelapse: fetching a video from ${cam.name.take(24)}")
        if (!job.key.startsWith("pw")) {
            fetchOne(context, cam, get, job, job.key, own = false, media, onSaved)
            jobs.forget(job)
            return
        }
        // A Cam watching the printer itself ("pw" ids) ends each of its videos when the print ends and moves it off
        // the id at once: never told to finish from here. Without a start time every print has the one id
        // ("-0"), and one record per id is kept, so this collects every video the Cam has done under it: this print's
        // first (the newest under its record's name, saved with the record's name and start), then any earlier one (under
        // the name the Cam kept with it and no start, or the record's would file it with this print). The Cam a little
        // behind the printer at the end: waited for, a few minutes. A newer print still taking never holds this up.
        var ownTaken = false
        // A record of a print seen here names it, and its video may still be on its way; one found on the Cam
        // ([CamTimelapseJobs.noteFound]) names none and waits for nothing: a print filmed now is fetched with its own.
        val waitsForOwn = job.jobName != null
        val waitUntil = System.currentTimeMillis() + OWN_WAIT_MS
        // This print's own folder still taking (by the name the Cam kept): a newer print's under the same id doesn't count,
        // or the record would wait three minutes for it at every try.
        fun taking(status: String) = camStatusJobs(status).any {
            (it.id == job.key || it.id.startsWith(job.key + "_")) && it.state == "taking" && (job.jobName == null || it.name == null || it.name == job.jobName)
        }
        repeat(MAX_OWN_VIDEOS) {
            var status = get("/timelapse/status").use { String(it.body.readBytes(), Charsets.UTF_8) }
            var key = if (ownTaken) null else camOwnNamed(status, job.key, job.jobName)
            var own = key != null
            if (key == null) key = camOwnJob(status, job.key, null)
            if (key == null && !ownTaken && waitsForOwn) {
                while (taking(status) && System.currentTimeMillis() < waitUntil) {
                    Thread.sleep(OWN_POLL_MS)
                    status = get("/timelapse/status").use { String(it.body.readBytes(), Charsets.UTF_8) }
                    key = camOwnNamed(status, job.key, job.jobName)
                    if (key != null) { own = true; break }
                    key = camOwnJob(status, job.key, null)
                    if (key != null) break
                }
            }
            if (key == null) {
                if (!ownTaken && waitsForOwn && taking(status)) throw java.io.IOException("the Cam's video isn't done yet")
                OrcaLog.i(TAG, "Cam timelapse: nothing more on the Cam for this printer")
                jobs.forget(job)
                return
            }
            val kept = camStatusJobs(status).firstOrNull { it.id == key }?.name
            val labels = if (own) job.copy(jobName = kept ?: job.jobName) else job.copy(jobName = kept, startedAt = null)
            fetchOne(context, cam, get, labels, key, own = true, media, onSaved)
            if (own) ownTaken = true
        }
    }

    /** One job of [cam]: its video(s) downloaded, saved under [labels], the Cam's copy deleted. Throws while it isn't ready. */
    private fun fetchOne(
        context: Context, cam: CustomCamera, get: (String) -> dev.skye.orcahandy.core.camera.HttpCameraClient.Response, labels: CamTimelapseJobs.Job, key: String, own: Boolean,
        media: MediaSaver, onSaved: (String, String) -> Unit,
    ) {
        // Refused when the Cam has no such timelapse (fewer than two pictures): the status says so below.
        if (!own) runCatching { get("/timelapse/finish?job=$key").use { } }.logFailure(TAG, "Cam timelapse: asking the Cam to finish")
        // Making the video takes a while on the Cam (about a second per hundred pictures, more in 4K).
        val deadline = System.currentTimeMillis() + MAKE_WAIT_MS
        var state: String? = null
        var bytes = 0L
        var lastStatus = ""
        while (System.currentTimeMillis() < deadline) {
            val status = get("/timelapse/status").use { String(it.body.readBytes(), Charsets.UTF_8) }
            lastStatus = status
            val entry = camStatusEntry(status, key)
            state = entry?.first
            bytes = entry?.second ?: 0
            if (state != "making" && state != "taking") break
            // Still taking: the finish didn't get there (a blip on the network). Ask again; a Cam's own, never.
            if (state == "taking") {
                if (own) throw java.io.IOException("the Cam's video isn't done yet")
                runCatching { get("/timelapse/finish?job=$key").use { } }
            }
            Thread.sleep(5_000)
        }
        when (state) {
            "ready" -> Unit
            null -> {
                // The Cam has nothing for it (fewer than two pictures, or deleted): nothing to fetch.
                OrcaLog.i(TAG, "Cam timelapse: the Cam has nothing for this print, dropped")
                return
            }
            "failed" -> {
                Log.w(TAG, "Cam timelapse: the Cam could not make the video")
                OrcaLog.e(TAG, "Cam timelapse: the Cam could not make the video")
                get("/timelapse/delete?job=$key").use { }
                return
            }
            else -> throw java.io.IOException("still $state")
        }
        // One video per lens when the Cam took pictures with several; an older Cam lists none: its one video.
        val videos = camStatusVideos(lastStatus, key).ifEmpty { listOf(CamVideo(null, null, bytes)) }
        val marks = CamTimelapseJobs(context)
        // The print these videos belong to: the one the printer's own video was saved with, when it was (the Cam may not
        // know the print's start); else as the Cam's record names it.
        val printerVideoName = camStatusPrinterVideo(lastStatus, key)
        val printKey = printerVideoName?.let { PrinterOwnTimelapse.savedPrintKey(context, labels.printerId, it) }
            ?: TimelapseFolderRule.key(labels.jobName, labels.startedAt)
        // The printer's own video, copied by the Cam: not fetched when the phone got it from the printer already,
        // known by its name on the printer (an older Cam gives none: by the print's group then). One path at a
        // time ([PrinterOwnTimelapse.saving]): the other one, coming meanwhile, then finds it saved.
        fun printersSaved() = if (printerVideoName != null) PrinterOwnTimelapse.savedAlready(context, labels.printerId, printerVideoName)
        else PrinterOwnTimelapse.broughtAlready(context, labels.printerId, printKey)
        val printersHere = videos.any { it.label == PRINTER_LABEL }
        if (printersHere) synchronized(PrinterOwnTimelapse.saving) {} // waits for a fetch from the printer under way
        videos.filter { it.label == PRINTER_LABEL && printersSaved() }.forEach {
            OrcaLog.i(TAG, "Cam timelapse: the printer's own video came straight from the printer already, not fetched again")
            marks.markSaved(cam.id, key, it.lens)
        }
        // Saved here on an earlier try whose delete didn't go through: not saved again.
        val toSave = videos.filterNot { marks.savedHere(cam.id, key, it.lens) }
        if (toSave.size < videos.size) OrcaLog.i(TAG, "Cam timelapse: ${videos.size - toSave.size} of ${videos.size} video(s) saved here before, not again")
        val files = ArrayList<Pair<CamVideo, File>>()
        try {
            // All of them first: one that comes incomplete means trying again later, with none saved twice.
            for ((i, video) in toSave.withIndex()) {
                val file = File(context.cacheDir, "cam-timelapse-${System.currentTimeMillis()}-$i.mp4")
                files += video to file
                val lens = video.lens?.let { "&lens=" + java.net.URLEncoder.encode(it, "UTF-8") }.orEmpty()
                get("/timelapse/video?job=$key$lens").use { response -> file.outputStream().use { response.body.copyTo(it, 64 * 1024) } }
                OrcaLog.i(TAG, "Cam timelapse: video ${i + 1} of ${toSave.size} downloaded (${file.length()} of ${video.bytes} bytes)")
                if (file.length() != video.bytes) throw java.io.IOException("a video came incomplete (${file.length()} of ${video.bytes} bytes)")
            }
            for ((video, file) in files) {
                val label = camVideoLabel(cam.name, video.label, several = videos.size > 1)
                val save = {
                    val saved = media.saveFile(media.fileName(labels.printerName, MediaSaver.Kind.VIDEO, "timelapse " + label), MediaSaver.Kind.VIDEO, file)
                    TimelapseChoices.saved(context, printKey, labels.printerId, labels.printerName, labels.jobName, saved.toString(), label, onSaved)
                }
                if (video.label != PRINTER_LABEL) {
                    save()
                } else synchronized(PrinterOwnTimelapse.saving) {
                    // The printer's own came straight from it while this one was on its way: kept once.
                    if (printersSaved()) {
                        OrcaLog.i(TAG, "Cam timelapse: the printer's own video came straight from it meanwhile, this copy not saved")
                    } else {
                        save()
                        printerVideoName?.let { PrinterOwnTimelapse.noteSaved(context, labels.printerId, it, printKey) }
                    }
                }
                marks.markSaved(cam.id, key, video.lens)
            }
        } finally {
            files.forEach { it.second.delete() }
        }
        OrcaLog.i(TAG, "Cam timelapse: ${toSave.size} video(s) saved")
        // A Cam's own that couldn't be deleted would be picked and saved again: tried three times, then stop there.
        var deleted = false
        // Under the id prints share (only an older Cam makes a video there): read again just before, so a print
        // begun there meanwhile is never deleted with it.
        if (dev.skye.orcahandy.camcore.CamTimelapseIds.sharedByPrints(key)) {
            val now = runCatching { get("/timelapse/status").use { String(it.body.readBytes(), Charsets.UTF_8) } }.getOrNull()
            if (now == null || camStatusEntry(now, key)?.first != "ready") {
                OrcaLog.w(TAG, "Cam timelapse: the shared id no longer holds this video, nothing deleted")
                return
            }
        }
        for (attempt in 1..3) {
            deleted = runCatching { get("/timelapse/delete?job=$key").use { it.status in 200..299 } }.logFailure(TAG, "Cam timelapse: deleting the Cam's copy").getOrDefault(false)
            if (deleted || !own) break
            Thread.sleep(2_000)
        }
        if (deleted) {
            marks.forgetSaved(cam.id, key)
            OrcaLog.i(TAG, "Cam timelapse: the Cam's copy deleted")
        } else {
            OrcaLog.w(TAG, "Cam timelapse: the Cam's copy not deleted" + if (own) " (tried 3 times; the next try only deletes it)" else "")
        }
        if (own && !deleted) throw java.io.IOException("the Cam's copy wasn't deleted")
    }
}

/**
 * The Cam's room on the relays, for asking a Cam away from home to take a timelapse picture or end a print
 * (#45). One per Cam while the recorder runs; each picture's count comes back through [onCount].
 */
internal class CamTimelapseRemote(cam: CustomCamera, private val onCount: (job: String, count: Int) -> Unit) : Closeable {
    private val session = "tl-" + UUID.randomUUID().toString().take(12)
    private val signal = NostrSignal(
        RemoteRoom(cam.password),
        "viewer",
        { message -> if (message.type == "timelapse_count" && message.session == session) message.job?.let { job -> message.count?.let { onCount(job, it) } } },
        relays = (CamPairing.parse(cam.pairing)?.relays.orEmpty() + NostrSignal.DEFAULT_RELAYS).distinct(),
    ).also { it.start() }

    fun frame(job: String) = signal.send(SignalMessage("timelapse_frame", "viewer", session, System.currentTimeMillis(), job = job))

    fun finish(job: String) = signal.send(SignalMessage("timelapse_finish", "viewer", session, System.currentTimeMillis(), job = job))

    override fun close() = signal.close()
}

/**
 * A Cam's video's name on the pick page and in the gallery: "Garage Cam", or "Garage Cam, wide lens" when it made one
 * per lens. The printer's own camera, taken by the Cam at home, is "Printer camera, via Garage Cam".
 */
internal fun camVideoLabel(camName: String, lens: String?, several: Boolean): String {
    val name = camName.trim().ifEmpty { "Cam" }
    // The printer's own timelapse, copied by the Cam: named as when it comes straight from the printer.
    if (lens == PRINTER_LABEL) return PrinterOwnTimelapse.LABEL
    return if (several && lens != null) "$name, $lens lens" else name
}

/** The label a Cam gives the printer camera's video (CamService's lensLabel). */
private const val PRINTER_LABEL = "printer"
