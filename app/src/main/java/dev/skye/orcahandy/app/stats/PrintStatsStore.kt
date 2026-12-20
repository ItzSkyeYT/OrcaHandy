package dev.skye.orcahandy.app.stats

import dev.skye.orcahandy.core.log.OrcaLog
import android.content.Context
import android.util.Log
import dev.skye.orcahandy.app.cloud.BambuCloud
import dev.skye.orcahandy.core.PrinterRepository
import dev.skye.orcahandy.core.stats.BambuTasks
import dev.skye.orcahandy.core.stats.PrintLogCodec
import dev.skye.orcahandy.core.stats.PrintRecord
import dev.skye.orcahandy.core.stats.FilamentUse
import dev.skye.orcahandy.core.stats.PrintTracker
import dev.skye.orcahandy.core.stats.withGramsFrom
import java.io.Closeable
import java.io.File
import java.util.concurrent.Executors
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The prints for the stats: what OrcaHandy saw itself (kept on the phone, never sent anywhere) and
 * Bambu Cloud's history (asked for when the stats open, kept so they show offline too). One worker
 * thread does all the reading and writing.
 */
class PrintStatsStore(context: Context, private val cloud: BambuCloud) : Closeable {
    private val dir = File(context.filesDir, "prints").apply { mkdirs() }
    private val localFile = File(dir, "this-phone.jsonl")
    private val cloudFile = File(dir, "bambu-cloud.jsonl")
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "print-stats").apply { isDaemon = true } }

    private val localFlow = MutableStateFlow<List<PrintRecord>>(emptyList())
    private val cloudFlow = MutableStateFlow<List<PrintRecord>>(emptyList())
    private val cloudState = MutableStateFlow(CloudHistory.NOT_ASKED)

    /** Prints OrcaHandy saw, newest first. */
    val local: StateFlow<List<PrintRecord>> = localFlow.asStateFlow()

    /** Bambu Cloud's history, newest first (the last one fetched). */
    val fromCloud: StateFlow<List<PrintRecord>> = cloudFlow.asStateFlow()
    val cloudHistory: StateFlow<CloudHistory> = cloudState.asStateFlow()

    enum class CloudHistory { NOT_ASKED, LOADING, LOADED, FAILED }

    private var tracker = PrintTracker()
    private var subscription: AutoCloseable? = null

    /** Starts following the printers; [serialToId] gives OrcaHandy's id for an account printer's serial. */
    fun start(repository: PrinterRepository, serialToId: (String) -> String?) {
        this.serialToId = serialToId
        worker.execute {
            localFlow.value = read(localFile).sortedByDescending { it.startedAtEpochMs }
            cloudFlow.value = read(cloudFile).sortedByDescending { it.startedAtEpochMs }
            tracker = PrintTracker(localFlow.value.filter { it.running })
        }
        subscription = repository.observe { state ->
            worker.execute {
                val changed = state.statuses.values.flatMap { status ->
                    tracker.onStatus(status, state.printers[status.printerId]?.name)
                }
                if (changed.isNotEmpty()) {
                    // Each record that starts or ends: a print's own change, not every report.
                    OrcaLog.i(LOG, "print log: ${changed.count { it.running }} started, ${changed.count { !it.running }} ended")
                    upsert(changed)
                }
            }
        }
    }

    private var serialToId: (String) -> String? = { null }

    /** Runs [task] on the store's thread, after the records are read from storage (a woken process too). */
    fun afterLoad(task: () -> Unit) = worker.execute(task)

    /** OrcaHandy saved a timelapse of [printerId]'s print: it goes with that print. */
    fun attachTimelapse(printerId: String, uri: String) = worker.execute {
        val print = localFlow.value.firstOrNull { it.printerId == printerId && it.timelapse == null } ?: return@execute
        upsert(listOf(print.copy(timelapse = uri)))
    }

    /** The print showing timelapse [old] shows [new] instead (another of its versions was kept). */
    fun replaceTimelapse(old: String, new: String) = worker.execute {
        val print = localFlow.value.firstOrNull { it.timelapse == old } ?: return@execute
        upsert(listOf(print.copy(timelapse = new)))
    }

    /** What the files on [printerId] say their prints used goes with those prints ([withGramsFrom]). */
    fun learnGrams(printerId: String, used: List<Pair<String, List<FilamentUse>>>) = worker.execute {
        val changed = localFlow.value.withGramsFrom(printerId, used)
        if (changed.isEmpty()) return@execute
        upsert(changed)
        Log.i(TAG, "${changed.size} print(s) got their grams from the printer's files")
    }

    /** Asks Bambu Cloud for the history (the last 200 prints) when signed in. */
    fun refreshCloud() {
        if (cloud.account.value.phase != BambuCloud.Phase.SIGNED_IN) return
        if (cloudState.value == CloudHistory.LOADING) return
        cloudState.value = CloudHistory.LOADING
        fetchPage(offset = 0, gathered = emptyList())
    }

    private fun fetchPage(offset: Int, gathered: List<PrintRecord>) {
        cloud.userTasks(offset, PAGE) { json ->
            worker.execute {
                if (json == null) {
                    OrcaLog.w(LOG, "Bambu Cloud history: no answer at offset $offset (${gathered.size} prints so far)")
                    cloudState.value = if (gathered.isEmpty()) CloudHistory.FAILED else CloudHistory.LOADED
                    if (gathered.isNotEmpty()) keepCloud(gathered)
                    return@execute
                }
                val page = BambuTasks.parse(json, serialToId)
                val all = gathered + page
                if (page.size == PAGE && all.size < MAX_CLOUD) {
                    fetchPage(offset + PAGE, all)
                } else {
                    keepCloud(all)
                    cloudState.value = CloudHistory.LOADED
                    Log.i(TAG, "Bambu Cloud history: ${all.size} prints, ${all.count { it.printerId != null }} matched to a printer here")
                }
            }
        }
    }

    private fun keepCloud(records: List<PrintRecord>) {
        cloudFlow.value = records.distinctBy { it.id }.sortedByDescending { it.startedAtEpochMs }
        write(cloudFile, cloudFlow.value)
    }

    private fun upsert(changed: List<PrintRecord>) {
        val byId = LinkedHashMap<String, PrintRecord>()
        localFlow.value.forEach { byId[it.id] = it }
        changed.forEach { byId[it.id] = it }
        localFlow.value = byId.values.sortedByDescending { it.startedAtEpochMs }.take(MAX_LOCAL)
        write(localFile, localFlow.value)
    }

    private fun read(file: File): List<PrintRecord> = try {
        if (file.exists()) PrintLogCodec.decode(file.readText()) else emptyList()
    } catch (error: Exception) {
        Log.w(TAG, "could not read ${file.name}", error)
        OrcaLog.failed(LOG, "reading ${file.name}", error, OrcaLog.Level.ERROR)
        emptyList()
    }

    private fun write(file: File, records: List<PrintRecord>) {
        try {
            val temp = File(file.parentFile, file.name + ".new")
            temp.writeText(records.joinToString("\n", transform = PrintLogCodec::encode) + "\n")
            if (!temp.renameTo(file)) {
                Log.w(TAG, "could not replace ${file.name}")
                OrcaLog.e(LOG, "print log: could not replace ${file.name}")
            }
        } catch (error: Exception) {
            Log.w(TAG, "could not write ${file.name}", error)
            OrcaLog.failed(LOG, "writing ${file.name}", error, OrcaLog.Level.ERROR)
        }
    }

    override fun close() {
        subscription?.close()
        worker.shutdown()
    }

    private companion object {
        const val TAG = "PrintStats"
        const val LOG = "OrcaStats"
        const val PAGE = 100
        const val MAX_CLOUD = 200
        const val MAX_LOCAL = 2_000
    }
}
