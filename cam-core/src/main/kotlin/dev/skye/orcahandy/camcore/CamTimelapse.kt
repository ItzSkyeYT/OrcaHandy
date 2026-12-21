package dev.skye.orcahandy.camcore

import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Cam's own timelapse of a print (#45: with each print, pictures as OrcaHandy's setting says, the video on the main
 * phone). OrcaHandy says when to take each picture (each layer, or
 * every N seconds) and when the print is over; Cam takes them at its best quality, makes the video
 * itself, and keeps it until OrcaHandy has fetched it and asks for it to be deleted.
 *
 * Over HTTP, always with the pairing password (even when the Cam is open at home):
 *  - GET /timelapse/status: what Cam holds, as JSON
 *  - GET /timelapse/frame?job=ID: one picture for print ID; a new ID starts a new timelapse ("OK 12": it has 12 now)
 *  - GET /timelapse/finish?job=ID: the print is over, make its video
 *  - GET /timelapse/video?job=ID: the video, once made
 *  - GET /timelapse/delete?job=ID: forget it, pictures and video
 */
interface CamTimelapse {
    /** Takes one picture for [job]. False when none was taken (no picture, no room, or the job is over). Blocks a few seconds at most. */
    fun frame(job: String): Boolean

    /**
     * One picture with each of the Cam's timelapse lenses (its normal and its widest), for one video per lens
     * to choose from. With a single lens, as [frame].
     */
    fun frames(job: String): Boolean = frame(job)

    /** The finished video of [job] with [lens] (null: the main one), or null while it isn't. */
    fun video(job: String, lens: String?): File? = if (lens == null) video(job) else null

    /** The print is over: the video is made in the background. False for an unknown job. */
    fun finish(job: String): Boolean

    /**
     * A print starts under [job] (the Cam watching the printer itself). A folder left by an earlier print of the same
     * name is put aside under another name, so this print's pictures are taken: its video made or failed, or its
     * pictures [SAME_PRINT_MS] old (that print's end was missed; its video is made then). Pictures newer than that are
     * this print's own (the Cam started again mid-print) and are kept. Before 17 Dec a failed two-picture start left a
     * FAILED folder under the id of every print without a start time ("-0"), and the four-hour print after it took no
     * picture at all. [name]: the print's name, kept with its pictures and listed in the status,
     * so OrcaHandy can tell prints that share an id apart. [newPrint]: surely another print (its name changed, or its
     * layers started over), put aside whatever its pictures' age.
     */
    fun begin(job: String, name: String? = null, newPrint: Boolean = false, percent: Int? = null): Boolean = true

    /** The printer filmed [job]'s print itself (its timelapse on): its video joins the print's when they're made. */
    fun expectPrinterVideo(job: String) = Unit

    /** How far the print under [job] is ([percent]), kept with its pictures: after a restart, a print further on is the same one. */
    fun progress(job: String, percent: Int?) {}

    /** The print's name kept with [job] put right (a print's first report can carry the last print's), while it's taken. */
    fun rename(job: String, name: String?) = Unit

    fun status(): List<CamTimelapseJob>

    /** The finished video, or null while it isn't. */
    fun video(job: String): File?

    fun delete(job: String): Boolean
}

data class CamTimelapseJob(
    val id: String,
    val pictures: Int,
    val state: State,
    val videoBytes: Long = 0,
    /** Once READY: every video, one per lens when it was taken with several ([CamTimelapse.frames]), the main first. */
    val videos: List<CamTimelapseVideo> = emptyList(),
    /** The print's name, when the Cam watched the printer itself ([CamTimelapse.begin]). */
    val name: String? = null,
    /**
     * The printer's own video among [videos] ([CamTimelapseStore.PRINTER_LENS]): its file name on the printer, so OrcaHandy
     * keeps one copy whichever way it came.
     */
    val printerVideo: String? = null,
) {
    enum class State { TAKING, MAKING, READY, FAILED }
}

/** One video of a timelapse: its lens's id (null: not known), what the lens is ("wide", "normal"…), its size. */
data class CamTimelapseVideo(val lens: String?, val label: String?, val bytes: Long)

/** What a job id may look like: OrcaHandy makes them from the printer and the print, Cam uses them as folder names. */
object CamTimelapseIds {
    private val ID = Regex("[A-Za-z0-9_-]{1,64}")

    fun valid(id: String?): Boolean = id != null && ID.matches(id)

    /**
     * The timelapse of one print, as both the Cam (watching the printer itself) and OrcaHandy name it: from the printer's
     * serial and when the print started, so the two always agree without asking each other.
     */
    /**
     * An id every print of a printer can have ([forPrint] with no start time: "-0"), as opposed to a print's folder put
     * aside under a name of its own (`<id>_<time>`).
     */
    fun sharedByPrints(id: String): Boolean = id.startsWith("pw") && '_' !in id

    fun forPrint(serial: String, startedAtMs: Long?): String =
        "pw" + serial.hashCode().toUInt().toString(36) + "-" + ((startedAtMs ?: 0L) / 1000L).toString(36)
}

/**
 * The timelapses on the Cam, one folder each under [root]: numbered JPEGs while the print runs, then
 * `video.mp4` and a `state` file. [takePicture] gives one JPEG at the camera's best quality (null when
 * it can't); [makeVideo] turns the pictures into the video. Old folders go by themselves: one with no
 * new picture for [STALE_MS] is made into a video (OrcaHandy missed the print's end), and anything
 * untouched for [FORGET_MS] is deleted.
 */
class CamTimelapseStore(
    private val root: File,
    private val takePicture: () -> ByteArray?,
    private val makeVideo: (frames: List<File>, output: File) -> Boolean,
    /** Free space where [root] is, in bytes (asked of its nearest folder that exists: a missing one says 0). */
    private val freeBytes: () -> Long = { generateSequence(root) { it.parentFile }.firstOrNull { it.exists() }?.usableSpace ?: 0L },
    private val clock: () -> Long = System::currentTimeMillis,
    private val worker: ExecutorService = Executors.newSingleThreadExecutor { Thread(it, "cam-timelapse").apply { isDaemon = true } },
    /**
     * The lens the last picture was taken with, asked right after [takePicture] (null: not known). Kept with
     * each picture, so the video uses one lens only ([CamTimelapseFrames.keep]).
     */
    private val lensOfLastPicture: () -> String? = { null },
    /** One picture with that lens (switching to it for the picture when needed). */
    private val takePictureWith: (lens: String) -> ByteArray? = { takePicture() },
    /** The lenses [frames] takes, in order (the normal one, then the widest); fewer than two: [frame] instead. */
    private val timelapseLenses: () -> List<String> = { emptyList() },
    /** What a lens is, for the video's label: "wide", "normal", "tele". */
    private val lensLabel: (String) -> String? = { null },
    /** One lens's video, knowing which ([makeVideo] by default): the Cam's own lenses are turned as it sits in its mount. */
    private val makeVideoOf: (frames: List<File>, output: File, lens: String?) -> Boolean = { frames, output, _ -> makeVideo(frames, output) },
    /**
     * The printer's own timelapse of a print ([expectPrinterVideo]): the video that began between [from] and [to] (its
     * name's time), written to [output]; its name on the printer, or null when none came. Blocking: it waits for the
     * printer to make it (19 Dec).
     */
    private val printerVideo: ((from: Long, to: Long, output: File) -> String?)? = null,
    /**
     * The lens someone is watching the live picture through right now, or null when nobody is. A picture with another
     * lens takes theirs away for about two seconds.
     */
    private val watchedLens: () -> String? = { null },
) : CamTimelapse {
    private val lock = Any()
    @Volatile private var othersTakenAt = 0L

    override fun frame(job: String): Boolean = take(job, multi = false, lens = null)

    override fun frames(job: String): Boolean {
        val lenses = timelapseLenses()
        if (lenses.size < 2) return frame(job)
        // The layers of a small print are seconds long: with a picture from each lens at every one of them, whoever was
        // watching saw the lens change all the time. While someone watches, theirs is only left now and then.
        val watched = watchedLens()
        val others = watched == null || clock() - othersTakenAt >= OTHERS_WHILE_WATCHED_MS
        val now = if (others) lenses else lenses.filter { it == watched }
        if (now.isEmpty()) return true // watched through another lens: this layer goes by
        var any = false
        for (lens in now) if (take(job, multi = true, lens = lens)) any = true
        if (others) othersTakenAt = clock()
        return any
    }

    /** One picture for [job]: with the lens in use ([lens] null), or with [lens]. */
    private fun take(job: String, multi: Boolean, lens: String?): Boolean {
        if (!CamTimelapseIds.valid(job)) return false
        tidy()
        val dir = File(root, job)
        val cap = if (multi) MAX_PICTURES * MAX_LENSES else MAX_PICTURES
        synchronized(lock) {
            if (stateOf(dir) != null) return false // made, being made or failed: the print is over
            val count = pictures(dir).size
            if (count >= cap || freeBytes() < MIN_FREE_BYTES) return false
        }
        val jpeg = (if (lens == null) takePicture() else takePictureWith(lens)) ?: return false
        val taken = clean(lens ?: lensOfLastPicture())
        synchronized(lock) {
            if (stateOf(dir) != null) return false
            dir.mkdirs()
            val count = pictures(dir).size
            if (count >= cap) return false
            val file = File(dir, "frame_%05d.jpg".format(count + 1))
            val part = File(dir, file.name + ".part")
            part.writeBytes(jpeg)
            if (!part.renameTo(file)) return false
            file.setLastModified(clock())
            if (taken != null) File(dir, LENSES).appendText("${file.name}\t$taken\n")
            if (multi && !File(dir, MULTI).exists()) File(dir, MULTI).writeText("1")
            return true
        }
    }

    /** A lens id as kept in the job's files and asked for over HTTP: Cam's ids are "0", "2" or "0@3.0". */
    private fun clean(lens: String?): String? = lens?.filter { it.isLetterOrDigit() || it in "_-.@" }?.take(32)?.ifEmpty { null }

    /** Videos that were being made when Cam last stopped are made again. Call once at start. */
    fun resumeUnfinished() {
        val unfinished = synchronized(lock) { jobs().filter { stateOf(it) == CamTimelapseJob.State.MAKING } }
        unfinished.forEach { dir -> worker.execute { make(dir) } }
    }

    override fun progress(job: String, percent: Int?) {
        if (percent == null || !CamTimelapseIds.valid(job)) return
        synchronized(lock) {
            val dir = File(root, job)
            if (!dir.isDirectory || stateOf(dir) != null) return
            val file = File(dir, PERCENT)
            if (runCatching { file.readText().trim().toInt() }.getOrNull() != percent) runCatching { file.writeText(percent.toString()) }
        }
    }

    override fun begin(job: String, name: String?, newPrint: Boolean, percent: Int?): Boolean {
        if (!CamTimelapseIds.valid(job)) return false
        val dir = File(root, job)
        val aside = synchronized(lock) {
            var moved: File? = null
            if (dir.isDirectory) {
                val state = stateOf(dir)
                val last = pictures(dir).maxOfOrNull { it.lastModified() }
                val over = when (state) {
                    // Its video is still being made: tried again at the next report (rare: a print within a minute of the
                    // last one's end).
                    CamTimelapseJob.State.MAKING -> return false
                    // Not made yet: this print's own (the Cam started again mid-print) unless it's surely another one: told
                    // so, its pictures old, or another name kept with them.
                    null -> {
                        val keptName = runCatching { File(dir, NAME).readText() }.getOrNull()
                        val keptPercent = runCatching { File(dir, PERCENT).readText().trim().toInt() }.getOrNull()
                        // Old pictures under the same name, the print further on than they were: the same print after a long
                        // pause or a Cam restart, not one whose end was missed (that one would be back near 0 %).
                        // Never on a report near the end (a new print's first report can carry the last one's 100 %), and with
                        // the follower's slack of 2.
                        val continues = name != null && keptName == name.take(200) && percent != null && keptPercent != null &&
                            percent < 99 && percent >= keptPercent - 2 && !(percent == 0 && keptPercent > 0)
                        newPrint || last == null || (clock() - last > SAME_PRINT_MS && !continues) ||
                            (name != null && keptName?.let { it != name.take(200) } == true)
                    }
                    else -> true
                }
                if (over) {
                    val to = File(root, asideName(job))
                    if (!dir.renameTo(to)) return false
                    moved = to.takeIf { state == null }
                }
            }
            // This print's folder with its name, before its first picture (without a name, it comes with that picture).
            if (name != null) {
                dir.mkdirs()
                if (!File(dir, NAME).exists()) runCatching { File(dir, NAME).writeText(name.take(200)) }
            }
            moved
        }
        // An earlier print whose end was missed: its video now, under its new name.
        aside?.let { finish(it.name) }
        return true
    }

    override fun rename(job: String, name: String?) {
        if (name == null || !CamTimelapseIds.valid(job)) return
        val dir = File(root, job)
        synchronized(lock) {
            if (!dir.isDirectory || stateOf(dir) != null) return
            runCatching { File(dir, NAME).writeText(name.take(200)) }
        }
    }

    /** A name of its own for a print's folder put aside from [job]: valid, unused, sorting by when. */
    private fun asideName(job: String): String =
        (job.take(50) + "_" + clock().toString(36)).let { if (File(root, it).exists()) it + "x" else it }

    override fun finish(job: String): Boolean {
        if (!CamTimelapseIds.valid(job)) return false
        // An id prints share: the finished print's folder goes under a name of its own before its video is made, so the
        // next print can take the id at once, and OrcaHandy never deletes by the shared id what a newer print has started
        // there (it deleted a just-begun print's folder after fetching the last one's video).
        if (CamTimelapseIds.sharedByPrints(job)) {
            // Moved aside even with a video already in it (a folder left by a version before 17 Dec), and never made into a
            // video under the shared id: the phone would delete by that id, maybe a print begun there meanwhile. A move
            // that fails is tried once more under another name, then left for the next print's begin to move.
            val moved = synchronized(lock) {
                val dir = File(root, job)
                if (!dir.isDirectory) return false
                // Its video being made right now: left where the maker writes it.
                if (stateOf(dir) == CamTimelapseJob.State.MAKING) return true
                File(root, asideName(job)).takeIf { dir.renameTo(it) } ?: File(root, asideName(job) + "r").takeIf { dir.renameTo(it) }
            } ?: return false
            return finish(moved.name)
        }
        val dir = File(root, job)
        synchronized(lock) {
            if (!dir.isDirectory) return false
            if (stateOf(dir) != null) return true // already done or under way
            if (pictures(dir).size < 2) {
                dir.deleteRecursively()
                return true
            }
            setState(dir, CamTimelapseJob.State.MAKING)
        }
        worker.execute { make(dir) }
        return true
    }

    override fun expectPrinterVideo(job: String) {
        if (!CamTimelapseIds.valid(job) || printerVideo == null) return
        synchronized(lock) {
            val dir = File(root, job).takeIf { it.isDirectory } ?: return
            val end = clock()
            // The print before this one ended then: its video (a print cancelled after its first layer) is never this one's.
            val before = runCatching { File(root, LAST_PRINT_END).readText().trim().toLong() }.getOrNull()
            File(dir, PRINTER_VIDEO).writeText(if (before != null) "$end\t$before" else end.toString())
            File(root, LAST_PRINT_END).writeText(end.toString())
        }
    }

    private fun make(dir: File) {
        val (groups, all) = synchronized(lock) {
            val pictures = pictures(dir)
            val lenses = lensesOf(dir)
            val groups = if (File(dir, MULTI).exists()) {
                CamTimelapseFrames.perLens(pictures, lenses)
            } else {
                CamTimelapseFrames.keep(pictures, lenses).let { kept -> listOf(kept.firstNotNullOfOrNull { lenses[it.name] } to kept) }
            }
            groups to pictures
        }
        // The main video is video.mp4 (what older OrcaHandy fetches); each other lens's is video-<lens>.mp4.
        val index = ArrayList<String>()
        groups.forEachIndexed { i, (lens, frames) ->
            if (frames.size < 2) return@forEachIndexed
            val name = if (index.isEmpty()) VIDEO else "video-${lens ?: i}.mp4"
            val video = File(dir, name)
            val part = File(dir, "$name.part")
            val made = runCatching { makeVideoOf(frames, part, lens) }.getOrDefault(false) && part.length() > 0 && part.renameTo(video)
            if (made) index += "${lens.orEmpty()}\t$name" else part.delete()
        }
        // The printer's own video of the print, when it filmed it: its first layer came after the Cam's first picture (the
        // print's start, warming up), up to [PRINTER_VIDEO_WARM_UP_MS] later, and before the end ([expectPrinterVideo]).
        val marker = runCatching { File(dir, PRINTER_VIDEO).readText().trim().split('\t') }.getOrNull()
        val ended = marker?.getOrNull(0)?.toLongOrNull()
        val printBefore = marker?.getOrNull(1)?.toLongOrNull()
        val began = all.minOfOrNull { it.lastModified() }
        val copyPrinters = printerVideo
        if (ended != null && began != null && copyPrinters != null) {
            val name = "video-$PRINTER_LENS.mp4"
            val part = File(dir, "$name.part")
            // From a little before the first picture, but never before the print before this one ended.
            val from = maxOf(began - PRINTER_VIDEO_SLACK_MS, (printBefore ?: Long.MIN_VALUE / 2) + 1)
            val source = runCatching { copyPrinters(from, minOf(began + PRINTER_VIDEO_WARM_UP_MS, ended), part) }.getOrNull()
            val got = source != null && part.length() > 0 && part.renameTo(File(dir, name))
            if (got) {
                index += "$PRINTER_LENS\t$name"
                runCatching { File(dir, PRINTER_VIDEO_NAME).writeText(source!!) }
            } else {
                part.delete()
            }
        }
        synchronized(lock) {
            if (!dir.isDirectory) return // deleted meanwhile
            if (index.isNotEmpty()) {
                File(dir, VIDEOS).writeText(index.joinToString("\n", postfix = "\n"))
                all.forEach { it.delete() }
                setState(dir, CamTimelapseJob.State.READY)
            } else {
                setState(dir, CamTimelapseJob.State.FAILED)
            }
        }
    }

    /** The made videos of [dir], the main first: (lens or null, file). */
    private fun madeVideos(dir: File): List<Pair<String?, File>> {
        val listed = runCatching {
            File(dir, VIDEOS).readLines().mapNotNull { line ->
                line.split('\t').takeIf { it.size == 2 }?.let { (lens, name) -> lens.ifEmpty { null } to File(dir, name) }
            }
        }.getOrDefault(emptyList()).filter { it.second.isFile }
        return listed.ifEmpty { listOfNotNull(File(dir, VIDEO).takeIf { it.isFile }?.let { null to it }) }
    }

    override fun status(): List<CamTimelapseJob> {
        tidy()
        return synchronized(lock) {
            jobs().map { dir ->
                val state = stateOf(dir) ?: CamTimelapseJob.State.TAKING
                val videos = if (state == CamTimelapseJob.State.READY) {
                    madeVideos(dir).map { (lens, file) -> CamTimelapseVideo(lens, lens?.let(lensLabel), file.length()) }
                } else {
                    emptyList()
                }
                val name = runCatching { File(dir, NAME).takeIf { it.isFile }?.readText()?.take(200) }.getOrNull()
                val printerVideo = if (state == CamTimelapseJob.State.READY) {
                    runCatching { File(dir, PRINTER_VIDEO_NAME).takeIf { it.isFile }?.readText()?.trim()?.take(200)?.ifEmpty { null } }.getOrNull()
                } else {
                    null
                }
                CamTimelapseJob(dir.name, moments(dir), state, videos.firstOrNull()?.bytes ?: 0, videos, name, printerVideo)
            }
        }
    }

    override fun video(job: String): File? = video(job, null)

    override fun video(job: String, lens: String?): File? {
        if (!CamTimelapseIds.valid(job)) return null
        val dir = File(root, job)
        return synchronized(lock) {
            if (stateOf(dir) != CamTimelapseJob.State.READY) return null
            val videos = madeVideos(dir)
            if (lens == null) videos.firstOrNull()?.second else videos.firstOrNull { it.first == lens }?.second
        }
    }

    override fun delete(job: String): Boolean {
        if (!CamTimelapseIds.valid(job)) return false
        return synchronized(lock) { File(root, job).let { !it.exists() || it.deleteRecursively() } }
    }

    /** Makes the videos of prints whose end never came, and forgets what is long untouched. */
    private fun tidy() {
        val now = clock()
        val stale = synchronized(lock) {
            jobs().filter { dir ->
                val last = (pictures(dir).maxOfOrNull { it.lastModified() } ?: dir.lastModified())
                when {
                    now - last > FORGET_MS && now - dir.lastModified() > FORGET_MS -> {
                        dir.deleteRecursively()
                        false
                    }
                    else -> stateOf(dir) == null && now - last > STALE_MS
                }
            }
        }
        stale.forEach { finish(it.name) }
    }

    /** How many times pictures were taken: with several lenses, the pictures of the lens with the most. */
    private fun moments(dir: File): Int {
        val pictures = pictures(dir)
        if (!File(dir, MULTI).exists()) return pictures.size
        val lenses = lensesOf(dir)
        return pictures.groupingBy { lenses[it.name] }.eachCount().values.maxOrNull() ?: 0
    }

    private fun jobs(): List<File> = root.listFiles()?.filter { it.isDirectory && CamTimelapseIds.valid(it.name) }?.sortedBy { it.name }.orEmpty()

    private fun pictures(dir: File): List<File> =
        dir.listFiles()?.filter { it.name.startsWith("frame_") && it.name.endsWith(".jpg") }?.sortedBy { it.name }.orEmpty()

    /** Each picture's lens, from the job's lens list (none for pictures taken before it was kept). */
    private fun lensesOf(dir: File): Map<String, String> = runCatching {
        File(dir, LENSES).readLines().mapNotNull { line -> line.split('\t').takeIf { it.size == 2 }?.let { it[0] to it[1] } }.toMap()
    }.getOrDefault(emptyMap())

    private fun stateOf(dir: File): CamTimelapseJob.State? =
        runCatching { CamTimelapseJob.State.valueOf(File(dir, STATE).readText().trim()) }.getOrNull()

    private fun setState(dir: File, state: CamTimelapseJob.State) {
        File(dir, STATE).writeText(state.name)
        dir.setLastModified(clock())
    }

    companion object {
        const val VIDEO = "video.mp4"
        private const val STATE = "state"
        private const val LENSES = "lenses"
        private const val VIDEOS = "videos"
        /** Present when the job's pictures were taken with several lenses on purpose ([frames]). */
        private const val MULTI = "multi"
        /** The print's name, when the Cam watched the printer itself. */
        private const val NAME = "name"
        private const val PERCENT = "percent"

        /** At 30 frames a second, two minutes of video: as OrcaHandy's own timelapses. */
        const val MAX_PICTURES = 3_600

        /** While someone watches the live picture, the timelapse's other lens gets a picture this often at most. */
        const val OTHERS_WHILE_WATCHED_MS = 120_000L
        /** Pictures with this many lenses at most ([frames]): the cap on pictures grows with them. */
        const val MAX_LENSES = 2

        /**
         * The printer's own timelapse as one more of the print's videos, listed under this lens: copied here at home, so
         * the main phone gets it even away.
         */
        const val PRINTER_LENS = "printer"

        /** The print's end, in a job the printer filmed too ([expectPrinterVideo]), and the print before it's. */
        private const val PRINTER_VIDEO = "printer-video"

        /** When the last print the printer filmed ended (beside the jobs): the next one's video began after it. */
        private const val LAST_PRINT_END = "last-print-end"

        /** The printer's own video's name on the printer, in a job that has it. */
        private const val PRINTER_VIDEO_NAME = "printer-video-name"

        /** The printer's video begins at the first layer: from a little before the Cam's first picture, to this long after. */
        const val PRINTER_VIDEO_SLACK_MS = 5 * 60_000L
        const val PRINTER_VIDEO_WARM_UP_MS = 45 * 60_000L

        /** Pictures stop when the phone gets this full, so the Cam never fills it. */
        const val MIN_FREE_BYTES = 1_500L * 1024 * 1024

        /** No picture for this long: the print ended without OrcaHandy saying so. */
        const val STALE_MS = 6 * 60 * 60 * 1000L

        /** Pictures this recent under a print's name are that print's own when it begins again ([begin]). */
        const val SAME_PRINT_MS = 30 * 60 * 1000L

        /** Anything untouched this long is deleted (a video nobody fetched). */
        const val FORGET_MS = 7 * 24 * 60 * 60 * 1000L

        fun statusJson(jobs: List<CamTimelapseJob>): String = jobs.joinToString(",", "{\"jobs\":[", "]}") { job ->
            val videos = job.videos.joinToString(",", "[", "]") { v ->
                "{\"lens\":${v.lens?.let { "\"$it\"" } ?: "null"},\"label\":${v.label?.let { "\"$it\"" } ?: "null"},\"bytes\":${v.bytes}}"
            }
            // The name before the videos, so an older OrcaHandy's reading (up to the first "}") is unchanged; the printer's
            // video's name too.
            val name = job.name?.let { ",\"name\":\"" + jsonText(it) + "\"" }.orEmpty()
            val printer = job.printerVideo?.let { ",\"printer_video\":\"" + jsonText(it) + "\"" }.orEmpty()
            "{\"id\":\"${job.id}\",\"pictures\":${job.pictures},\"state\":\"${job.state.name.lowercase()}\",\"bytes\":${job.videoBytes}$name$printer,\"videos\":$videos}"
        }

        /** [text] inside a JSON string: quotes and backslashes escaped, braces and control characters made spaces. */
        internal fun jsonText(text: String): String = buildString {
            for (c in text) when {
                c == '"' || c == '\\' -> append('\\').append(c)
                c < ' ' || c == '{' || c == '}' -> append(' ')
                else -> append(c)
            }
        }
    }
}

/**
 * What makes a timelapse look steady (a video once jumped between a wide shot, three zoomed-in
 * ones and the other lens, and lasted under half a second). Shared by Cam's videos and OrcaHandy's own.
 */
object CamTimelapseFrames {
    /**
     * A video lasts about this long when there are few pictures (a short print), but never at under
     * [MIN_FRAMES_PER_SECOND]: 64 pictures played at 12 a second (stretched to 5 s) looked laggy next to Bambu's, which
     * play at 30. A short print's video still doesn't flash by in under half a second.
     */
    const val MIN_SECONDS = 3

    const val MAX_FRAMES_PER_SECOND = 30
    const val MIN_FRAMES_PER_SECOND = 15

    /**
     * The pictures taken with the lens most of them were taken with, in order: a lens switched mid-print (to
     * watch it closer) would otherwise make the video jump. Pictures with no lens recorded all stay.
     */
    fun keep(frames: List<File>, lensOf: Map<String, String>): List<File> {
        if (lensOf.isEmpty()) return frames
        val counts = frames.mapNotNull { lensOf[it.name] }.groupingBy { it }.eachCount()
        val main = counts.entries.maxWithOrNull(compareBy<Map.Entry<String, Int>> { it.value }.thenByDescending { first(frames, lensOf, it.key) })?.key
            ?: return frames
        return frames.filter { lensOf[it.name] == null || lensOf[it.name] == main }
    }

    private fun first(frames: List<File>, lensOf: Map<String, String>, lens: String): Int = frames.indexOfFirst { lensOf[it.name] == lens }

    /**
     * Pictures taken with several lenses on purpose: one group per lens, in order, the lens with the most pictures
     * first (ties: the one that came first). Pictures with no lens recorded go with the first group.
     */
    fun perLens(frames: List<File>, lensOf: Map<String, String>): List<Pair<String?, List<File>>> {
        val lenses = frames.mapNotNull { lensOf[it.name] }.distinct()
        if (lenses.isEmpty()) return listOf(null to frames)
        val ordered = lenses.sortedWith(compareByDescending<String> { lens -> frames.count { lensOf[it.name] == lens } }.thenBy { first(frames, lensOf, it) })
        return ordered.mapIndexed { i, lens -> lens to frames.filter { lensOf[it.name] == lens || (i == 0 && lensOf[it.name] == null) } }
    }

    /** Frames a second for [pictures]: 30 when there are plenty, fewer so a short print's video lasts [MIN_SECONDS]. */
    fun frameRate(pictures: Int): Int = (pictures / MIN_SECONDS).coerceIn(MIN_FRAMES_PER_SECOND, MAX_FRAMES_PER_SECOND)
}
