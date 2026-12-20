package dev.skye.orcahandy.app.filament

import dev.skye.orcahandy.core.log.OrcaLog
import dev.skye.orcahandy.core.log.logFailure
import android.content.Context
import android.util.Log
import dev.skye.orcahandy.app.cloud.BambuCloud
import dev.skye.orcahandy.core.FilamentSlot
import dev.skye.orcahandy.core.FilamentStatus
import dev.skye.orcahandy.core.PrinterRepository
import dev.skye.orcahandy.core.PrinterRepositoryState
import dev.skye.orcahandy.core.PrinterState
import dev.skye.orcahandy.core.PrinterStatus
import dev.skye.orcahandy.core.SlotRef
import dev.skye.orcahandy.core.stats.BambuTasks
import dev.skye.orcahandy.core.stats.LowSpoolWatch
import dev.skye.orcahandy.core.stats.SpoolHistory
import dev.skye.orcahandy.core.stats.SpoolLedger
import dev.skye.orcahandy.core.FilamentIds
import java.io.Closeable
import java.io.File
import java.util.concurrent.Executors
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** What the screens show for each spool: its estimate and net weight, by [SpoolLedger.keyOf]. */
data class SpoolAmounts(
    val grams: Map<String, Int> = emptyMap(),
    val netGrams: Map<String, Int> = emptyMap(),
    /** "Your spools" (#12): loaded, on the shelf, used up. */
    val list: List<dev.skye.orcahandy.core.stats.SpoolList.Row> = emptyList(),
) {
    fun grams(printerId: String, slot: FilamentSlot): Int? = SpoolLedger.keyOf(printerId, slot)?.let(grams::get)

    fun netGrams(printerId: String, slot: FilamentSlot): Int? = SpoolLedger.keyOf(printerId, slot)?.let(netGrams::get)

    /** What's on the roll in [slot]: our own count, else the AMS's percentage of its weight; null when nobody knows. */
    fun gramsOn(printerId: String, slot: FilamentSlot): Int? =
        grams(printerId, slot) ?: slot.remainPercent?.takeIf { it in 0..100 }?.let { it * (netGrams(printerId, slot) ?: slot.weightGrams ?: 1000) / 100 }
}

/**
 * Keeps OrcaHandy's own grams-left estimate ([SpoolLedger]) up to date and on the phone (never sent
 * anywhere). Every status feeds it the AMS percentages; while a print runs, its per-slot grams come
 * once from Bambu's print history (when signed in) and its layers printed take them off. One worker
 * thread does everything.
 */
class SpoolStore(context: Context, private val cloud: BambuCloud) : Closeable {
    private val file = File(context.filesDir, "spools.json")
    private val worker = Executors.newSingleThreadScheduledExecutor { Thread(it, "spools").apply { isDaemon = true } }
    private val flow = MutableStateFlow(SpoolAmounts())
    val amounts: StateFlow<SpoolAmounts> = flow.asStateFlow()

    private var ledger = SpoolLedger()
    private var saved = ""
    private var subscription: AutoCloseable? = null
    private var serialToId: (String) -> String? = { null }

    /**
     * The print that ended last on each printer. Without a start time from the printer, a print's key is "0|name" and
     * repeats, and the next print's first reports can still carry its name and layer: such a report is that print's
     * tail, not a new print (else it planned the ended print again and took its grams off a second time).
     */
    private val endedJob = HashMap<String, String>()

    /** When each printer's current print was first seen, and whether a fresh report (its first layers) came for it. */
    private val jobFirstSeen = HashMap<String, Pair<String, Long>>()
    /** Each printer's current print's last layer and percent, and the ended print's: its tail repeats them. */
    private val lastPlace = HashMap<String, Pair<Int?, Int?>>()
    private val endedPlace = HashMap<String, List<Pair<Int?, Int?>>>()
    private val jobFresh = HashMap<String, String>()

    /** The print each printer is on now, and the ones whose per-slot grams were already asked for. */
    private val current = HashMap<String, String>()
    private val asked = HashMap<String, String>()

    /** Each printer's last filament report, to find the spools a print's slots hold. */
    private val latest = HashMap<String, FilamentStatus>()

    /**
     * A print started from a file on the phone: that copy, the plate, and the slot each filament prints from (Bambu's
     * flat tray numbers), for its use by layer. The printer keeps a file sent through Bambu Cloud in its internal cache,
     * which it won't let anyone download ("result 2" on every try), so its own copy is no way to it.
     */
    class LocalGcode(val file: java.io.File, val plate: Int, val flatSlots: List<Int>)

    /** Grams per spool for a print OrcaHandy just started (from its file, #13), and when: the next print there takes them. */
    private class Expected(val perSlot: Map<SlotRef, Double>, val atMs: Long, val local: LocalGcode?)

    private val expected = HashMap<String, Expected>()

    /** A loaded spool gone under the low-spool line (#16): its slot ("A2"), what it holds, and about how much is left. */
    data class LowSpool(val slotName: String, val material: String, val grams: Int)

    private var lowThreshold: () -> Int? = { null }
    private var onLow: (printerId: String, low: List<LowSpool>) -> Unit = { _, _ -> }
    private val warnPrefs = context.getSharedPreferences("spool_warnings", Context.MODE_PRIVATE)
    private val lowWatch = LowSpoolWatch(warnPrefs.getStringSet(KEY_WARNED, null).orEmpty().toMutableSet())
    private var warnedSaved: Set<String> = lowWatch.remembered

    /** Issue #16: says (on this store's thread) when loaded spools go under [threshold] grams; null is off. */
    fun watchLow(threshold: () -> Int?, onLow: (printerId: String, low: List<LowSpool>) -> Unit) = worker.execute {
        lowThreshold = threshold
        this.onLow = onLow
    }

    /**
     * OrcaHandy started a print on [printerId] and knows from its file what it takes from each spool: the next
     * print to show up there within [EXPECT_MS] uses these grams, without waiting for Bambu's history (so it
     * works signed out too).
     */
    fun expect(printerId: String, perSlot: Map<SlotRef, Double>, local: LocalGcode? = null) = worker.execute {
        // The printer may already report the print (its answer can come before the start's): a print on
        // now must be this one, since a busy printer refuses a start. Plan it at once rather than leave
        // the grams waiting for the next print.
        val job = current[printerId]
        val filament = latest[printerId]
        if (job != null && filament != null) {
            if (ledger.job(printerId)?.jobKey != job) {
                ledger.plan(printerId, job, filament, perSlot)
                Log.i(TAG, "a print started here uses ${perSlot.size} spool(s), by its file")
                save()
            }
            local?.let { readLocalGcode(printerId, job, it) }
        } else {
            expected[printerId] = Expected(perSlot, System.currentTimeMillis(), local)
        }
    }

    fun start(repository: PrinterRepository, serialToId: (String) -> String?) {
        this.serialToId = serialToId
        worker.execute {
            ledger = runCatching { if (file.exists()) SpoolLedger.decode(file.readText()) else SpoolLedger() }
                .logFailure(LOG, "reading spools.json (starting with none)", OrcaLog.Level.ERROR).getOrElse { SpoolLedger() }
            saved = ledger.encode()
            publish()
        }
        subscription = repository.observe { state -> worker.execute { onState(state) } }
    }

    /** The owner typed a third-party spool's net weight. */
    fun setNetGrams(printerId: String, slot: FilamentSlot, grams: Int) = worker.execute {
        ledger.setNetGrams(printerId, slot, grams.coerceIn(50, 10_000))
        OrcaLog.i(LOG, "spool: net weight set to ${grams.coerceIn(50, 10_000)} g (a third-party spool)")
        save()
    }

    /** #12: a spool the owner has on the shelf, added by hand; [spoolId] a Bambu roll's own, read from its tag. */
    fun addByHand(added: SpoolLedger.Added, netGrams: Int, grams: Int, stickerId: String? = null, spoolId: String? = null) = worker.execute {
        val key = ledger.addByHand(added, netGrams, grams, spoolId)
        stickerId?.let { ledger.setSticker(key, it) }
        OrcaLog.i(LOG, "spool: added by hand, net $netGrams g, $grams g left${if (stickerId != null) ", with a sticker" else ""}${if (spoolId != null) ", from a Bambu tag" else ""}")
        save()
    }

    /** #12: [key]'s spool has the NFC sticker [stickerId] (read or just written). */
    fun setSticker(key: String, stickerId: String) = worker.execute {
        ledger.setSticker(key, stickerId)
        OrcaLog.i(LOG, "spool: an NFC sticker linked")
        save()
    }

    /** #12: the owner weighed or typed what's left on a spool. */
    fun setGramsLeft(key: String, grams: Int) = worker.execute {
        ledger.setGramsLeft(key, grams)
        OrcaLog.i(LOG, "spool: weight set, $grams g left")
        save()
    }

    /** #12: the AMS spool [intoKey] is the shelf spool [fromKey] (added by hand): one spool from now on. */
    fun merge(fromKey: String, intoKey: String) = worker.execute {
        ledger.merge(fromKey, intoKey)
        OrcaLog.i(LOG, "spool: a shelf spool merged into an AMS spool")
        save()
    }

    /** A printer removed from the phone: its print under way leaves the ledger (it never reports its end now). */
    fun forgetPrinter(printerId: String) = worker.execute {
        ledger.forgetJob(printerId)
        OrcaLog.i(LOG, "spools: a printer was removed, its print under way dropped")
        layerUse.remove(printerId)
        // Added again mid-print: its plan and G-code are asked for again, and the ledger picks the job back up.
        gcodeAsked.remove(printerId)
        gcodeTries.remove(printerId)
        asked.remove(printerId)
        save()
    }

    /** #12: the owner removed a spool from the list. */
    fun forget(key: String) = worker.execute {
        ledger.forget(key)
        OrcaLog.i(LOG, "spool: removed from the list")
        save()
    }

    private fun onState(state: PrinterRepositoryState) {
        // A printer gone from the list takes its last AMS report along: otherwise a spool it had (the same tag
        // now in another printer) could be said to be on a printer that is gone. Its
        // next report brings it back if it was only a backend's hiccup. (Its warning is taken back only when the
        // owner removes it: AppContainer.removePrinter and hideCloudPrinter.)
        latest.keys.retainAll(state.statuses.keys.mapTo(HashSet()) { it.value })
        state.statuses.values.forEach(::follow)
        saveSoon()
    }

    private var saveDue = false

    /**
     * Printers report every second or so: saving (and publishing, and checking for low spools) after each
     * report re-encoded the whole ledger every time, about a fifth of OrcaHandy's CPU in the background
     * (simpleperf on a test phone). Reports now save at most every [SAVE_EVERY_MS]; the owner's own
     * changes still save at once.
     */
    private fun saveSoon() {
        if (saveDue) return
        saveDue = true
        worker.schedule({
            saveDue = false
            save()
        }, SAVE_EVERY_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
    }

    private fun follow(status: PrinterStatus) {
        val id = status.printerId.value
        status.filament?.let {
            latest[id] = it
            val printing = status.state == PrinterState.PREPARING || status.state == PrinterState.PRINTING || status.state == PrinterState.PAUSED
            ledger.observe(id, it, printing = printing)
            walkHistory()
        }
        val printing = status.state == PrinterState.PREPARING || status.state == PrinterState.PRINTING || status.state == PrinterState.PAUSED
        val job = status.jobName?.let { name -> "${status.jobStartedAtEpochMs ?: 0}|$name" }
        if (printing && job != null) {
            val fresh = dev.skye.orcahandy.core.stats.PrintReports.fresh(status.layer, status.progressPercent)
            // The ended print's tail: left alone. Back at its first layers, it's the same file printed again.
            val ended = endedPlace[id]
            if (dev.skye.orcahandy.core.stats.PrintReports.tailOfEnded(job, endedJob[id], status.layer, status.progressPercent, ended.orEmpty())) return
            if (job == endedJob[id]) endedJob.remove(id)
            current[id] = job
            lastPlace[id] = status.layer to status.progressPercent
            val now = System.currentTimeMillis()
            if (jobFirstSeen[id]?.first != job) jobFirstSeen[id] = job to now
            if (fresh) jobFresh[id] = job
            if (ledger.job(id)?.jobKey != job) {
                val fromFile = expected.remove(id)?.takeIf { System.currentTimeMillis() - it.atMs < EXPECT_MS }
                val filament = latest[id]
                if (fromFile != null && filament != null) {
                    ledger.plan(id, job, filament, fromFile.perSlot)
                    Log.i(TAG, "a print started here uses ${fromFile.perSlot.size} spool(s), by its file")
                    fromFile.local?.let { readLocalGcode(id, job, it) }
                } else if (asked[id] != job) {
                    planFromFile(id, job)
                }
            }
            fetchGcode(id, job)
            // Progress once a fresh report came for this print, or a minute after it was first seen (the app opened mid-
            // print): a print's first report can carry the last print's layer, which took its whole plan off at once, and
            // what's taken off is never given back. Nothing is lost by waiting: the next report takes off all that's due.
            if (!dev.skye.orcahandy.core.stats.PrintReports.progressAllowed(jobFresh[id] == job, jobFirstSeen[id]?.second ?: now, now, FRESH_WAIT_MS)) return
            val use = layerUse[id]?.takeIf { it.job == job }
            val filament = latest[id]
            val layerNow = status.layer
            if (use != null && filament != null && layerNow != null) {
                // #14: exactly what the layers so far used, by the print's own G-code (the layer printing now: half).
                if (ledger.job(id)?.jobKey != job) {
                    ledger.plan(id, job, filament, dev.skye.orcahandy.core.stats.ElsewherePrint.gramsPerSlot(use.usage, use.usage.layers, use.mapping))
                }
                val layer = layerNow
                val before = dev.skye.orcahandy.core.stats.ElsewherePrint.gramsPerSlot(use.usage, layer - 1, use.mapping)
                val after = dev.skye.orcahandy.core.stats.ElsewherePrint.gramsPerSlot(use.usage, layer, use.mapping)
                val byKey = HashMap<String, Double>()
                (before.keys + after.keys).forEach { ref ->
                    val slot = filament.slot(ref) ?: return@forEach
                    val key = SpoolLedger.keyOf(id, slot) ?: return@forEach
                    byKey[key] = (byKey[key] ?: 0.0) + ((before[ref] ?: 0.0) + (after[ref] ?: 0.0)) / 2
                }
                ledger.progressGrams(id, job, byKey)
            } else {
                val layers = status.totalLayers?.takeIf { it > 0 }
                val done = if (layers != null) (status.layer ?: 0).toDouble() / layers else (status.progressPercent ?: 0) / 100.0
                ledger.progress(id, job, done)
            }
        } else if (!printing && status.state != PrinterState.UNKNOWN) {
            // (Printing with no name: nothing to say, and not an end.)
            current.remove(id)?.let { ended ->
                ledger.finish(id, ended, finished = status.state == PrinterState.FINISHED)
                endedJob[id] = ended
                // Where it ended, by its last printing report and by this one (they differ: 90 % then 100 %).
                endedPlace[id] = listOfNotNull(lastPlace.remove(id), status.layer to status.progressPercent)
                // What was asked and read for this print goes with it: the same key may come back for another print.
                layerUse.remove(id)
                gcodeAsked.remove(id)
                gcodeTries.remove(id)
                localAsked.remove(id)
                asked.remove(id)
                jobFirstSeen.remove(id)
                jobFresh.remove(id)
            }
        }
    }

    /**
     * #13: the grams per spool of a print started elsewhere, from its own file on the printer (set by the app;
     * null where there is none). Blocking, so it runs on its own thread.
     */
    @Volatile var printFile: ((printerId: String) -> Map<SlotRef, Double>?)? = null

    /** A print file on the phone read for one plate's G-code (set by the app, which reads the file; blocking). */
    @Volatile var readGcode: ((file: java.io.File, plate: Int) -> dev.skye.orcahandy.core.stats.GcodeUsage?)? = null

    /** #14: a print's G-code, read once per print (set by the app; blocking: on its own thread). */
    @Volatile var printGcode: ((printerId: String) -> Pair<dev.skye.orcahandy.core.stats.GcodeUsage, List<Int>>?)? = null

    private class LayerUse(val job: String, val usage: dev.skye.orcahandy.core.stats.GcodeUsage, val mapping: List<Int>)

    /** Worker thread: each printer's print's use by layer, and which print the G-code was asked for. */
    private val layerUse = HashMap<String, LayerUse>()
    private val gcodeAsked = HashMap<String, String>()

    /** Worker thread: how many times each printer's print's G-code was asked for (asked again a few times). */
    private val gcodeTries = HashMap<String, Pair<String, Int>>()

    /** The prints whose use by layer was read from the phone's own copy ([LocalGcode]): once each. */
    private val localAsked = HashMap<String, String>()

    /**
     * #14 for a print started from the phone: its use by layer from the phone's own copy, in place of the printer's
     * (and of a download from it already under way, which can only fail for a file sent through the cloud).
     */
    private fun readLocalGcode(printerId: String, job: String, local: LocalGcode) {
        if (localAsked[printerId] == job) return
        localAsked[printerId] = job
        gcodeAsked[printerId] = job
        Thread({
            val usage = runCatching { readGcode?.invoke(local.file, local.plate) }
                .logFailure(LOG, "reading a print's G-code from the phone's copy").getOrNull()
            worker.execute {
                if (current[printerId] != job) return@execute
                when {
                    usage == null -> OrcaLog.w(LOG, "the phone's copy of the print has no G-code for plate ${local.plate}")
                    usage.layers == 0 || !usage.complete -> OrcaLog.w(LOG, "the phone's copy of the print: G-code cut off or without layers (${usage.layers})")
                    else -> {
                        layerUse[printerId] = LayerUse(job, usage, dev.skye.orcahandy.core.stats.ElsewherePrint.fromFlatSlots(local.flatSlots))
                        OrcaLog.i(LOG, "a print's use by layer, from the phone's own copy: ${usage.layers} layers")
                    }
                }
            }
        }, "spools-gcode").apply { isDaemon = true }.start()
    }

    private fun fetchGcode(printerId: String, job: String) {
        if (gcodeAsked[printerId] == job) return
        gcodeAsked[printerId] = job
        layerUse.remove(printerId)
        val reader = printGcode ?: return
        val tries = (gcodeTries[printerId]?.takeIf { it.first == job }?.second ?: 0) + 1
        gcodeTries[printerId] = job to tries
        Thread({
            val got = runCatching { reader(printerId) }.logFailure(LOG, "reading a print's G-code for its use by layer").getOrNull()
            worker.execute {
                if (current[printerId] != job) return@execute
                if (got == null) {
                    retryGcode(printerId, job, tries)
                    return@execute
                }
                layerUse[printerId] = LayerUse(job, got.first, got.second)
                Log.i(TAG, "a print's use by layer, from its G-code: ${got.first.layers} layers")
            }
        }, "spools-gcode").apply { isDaemon = true }.start()
    }

    /** The print's G-code couldn't be had: asked again later while the same print runs, unless the phone's copy came. */
    private fun retryGcode(printerId: String, job: String, tries: Int) {
        val wait = dev.skye.orcahandy.core.stats.PrintReports.fileRetryAfterMs(tries)
            ?: run {
                OrcaLog.i(LOG, "a print's G-code: $tries tries, none worked; its use by layer stays unknown")
                return
            }
        OrcaLog.i(LOG, "a print's G-code: try $tries failed, asked again in ${wait / 60_000} min")
        worker.schedule({
            // The next report asks again (fetchGcode), unless the print changed or its use came from the phone's copy.
            // (And only for this try: a reprint under the same key, or the printer added again, starts its own.)
            if (gcodeTries[printerId] == (job to tries) && current[printerId] == job && gcodeAsked[printerId] == job &&
                localAsked[printerId] != job && layerUse[printerId]?.job != job
            ) {
                gcodeAsked.remove(printerId)
            }
        }, wait, java.util.concurrent.TimeUnit.MILLISECONDS)
    }

    /** A print OrcaHandy didn't start: its own file first (exact, signed out too), then Bambu's history. */
    private fun planFromFile(printerId: String, job: String) {
        asked[printerId] = job
        val reader = printFile ?: return askHistory(printerId, job)
        Thread({
            val perSlot = runCatching { reader(printerId) }.logFailure(LOG, "reading a print's use from its file on the printer").getOrNull()
            worker.execute {
                if (perSlot.isNullOrEmpty()) return@execute askHistory(printerId, job)
                val filament = latest[printerId]
                if (filament == null || current[printerId] != job || ledger.job(printerId)?.jobKey == job) return@execute
                ledger.plan(printerId, job, filament, perSlot)
                Log.i(TAG, "a print started elsewhere uses ${perSlot.size} spool(s), by its file on the printer")
                save()
            }
        }, "spools-file").apply { isDaemon = true }.start()
    }

    /** When Bambu's history was last asked for the spools' walk ([walkHistory]), and whether that's under way. */
    private var walkAskedAt = 0L
    private var walking = false

    /**
     * A spool's grams from the slicer's figures, not the AMS's percentage. Spools not yet looked up
     * get their net weight less the slicer's grams of every print since they went in ([SpoolHistory]), once,
     * from Bambu's history (signed in; at most every [WALK_EVERY_MS]).
     */
    private fun walkHistory() {
        if (walking || System.currentTimeMillis() - walkAskedAt < WALK_EVERY_MS) return
        if (ledger.toWalk().isEmpty() || cloud.account.value.phase != BambuCloud.Phase.SIGNED_IN) return
        walking = true
        walkAskedAt = System.currentTimeMillis()
        cloud.userTasks(0, WALK_LOOKUP) { json ->
            worker.execute {
                walking = false
                val records = json?.let { BambuTasks.parse(it, serialToId) } ?: return@execute
                var changed = false
                for (spool in ledger.toWalk()) {
                    val seen = spool.seen ?: continue
                    val printerId = seen.printerId
                    val filament = latest[printerId] ?: continue
                    val slot = (filament.units.flatMap { it.slots } + filament.external)
                        .firstOrNull { SpoolLedger.keyOf(printerId, it) == spool.key } ?: continue
                    val used = SpoolHistory.usedSince(records, printerId, slot.slot, slot.type, slot.color, spool.netGrams)
                    val taken = ledger.recount(spool.key, used)
                    Log.i(TAG, "spool ${seen.slot}: ${used.prints} print(s), ${"%.1f".format(java.util.Locale.ROOT, used.grams)} g " +
                        "by the slicer since it went in${if (used.complete) "" else " (or more)"}; ${if (taken) "counted from there" else "the AMS disagrees, its figure stays"}")
                    changed = true
                }
                if (changed) save()
            }
        }
    }

    /** The running print's grams per slot, from Bambu's history (the same list Bambu Handy shows). */
    private fun askHistory(printerId: String, job: String) {
        asked[printerId] = job
        if (cloud.account.value.phase != BambuCloud.Phase.SIGNED_IN) return
        cloud.userTasks(0, HISTORY_LOOKUP) { json ->
            worker.execute {
                val running = json?.let { BambuTasks.parse(it, serialToId) }.orEmpty()
                    .firstOrNull { it.running && it.printerId == printerId }
                    ?: return@execute
                val perSlot = HashMap<SlotRef, Double>()
                running.filaments.forEach { use ->
                    val slot = use.tray?.let(SpoolLedger::slotOfTray) ?: return@forEach
                    val grams = use.grams ?: return@forEach
                    perSlot[slot] = (perSlot[slot] ?: 0.0) + grams
                }
                val filament = latest[printerId]
                if (perSlot.isEmpty() || filament == null || current[printerId] != job) return@execute
                ledger.plan(printerId, job, filament, perSlot)
                Log.i(TAG, "a print uses ${perSlot.size} spool(s); grams taken off as its layers go")
                save()
            }
        }
    }

    private fun save() {
        publish()
        runCatching { checkLow() }.onFailure { Log.w(TAG, "low-spool check failed", it) }.logFailure(LOG, "checking for low spools")
        val text = ledger.encode()
        if (text == saved) return
        try {
            val temp = File(file.parentFile, file.name + ".new")
            temp.writeText(text)
            if (temp.renameTo(file)) saved = text else {
                Log.w(TAG, "could not replace spools.json")
                OrcaLog.e(LOG, "spools.json not saved: could not replace the file")
            }
        } catch (error: Exception) {
            Log.w(TAG, "could not write spools.json", error)
            OrcaLog.failed(LOG, "writing spools.json", error, OrcaLog.Level.ERROR)
        }
    }

    /** The loaded spools with an estimate: which went under the line since the last look. */
    private fun checkLow() {
        val spools = ledger.spools()
        val where = HashMap<String, Pair<String, FilamentSlot>>()
        latest.forEach { (printerId, filament) ->
            (filament.units.flatMap { it.slots } + filament.external).forEach { slot ->
                SpoolLedger.keyOf(printerId, slot)?.let { where[it] = printerId to slot }
            }
        }
        val loaded = where.keys.mapNotNull { key -> spools[key]?.grams?.let { key to it } }.toMap()
        val newly = lowWatch.check(loaded, lowThreshold())
        if (lowWatch.remembered != warnedSaved) {
            warnedSaved = lowWatch.remembered
            warnPrefs.edit().putStringSet(KEY_WARNED, warnedSaved).apply()
        }
        newly.groupBy { where.getValue(it).first }.forEach { (printerId, keys) ->
            val low = keys.map { key ->
                val slot = where.getValue(key).second
                // Rounded down: a spool just under a 100 g line reads "about 99 g", never "about 100 g".
                LowSpool(FilamentIds.slotName(slot.slot), slot.name?.takeIf { it.isNotBlank() } ?: slot.type ?: "filament", loaded.getValue(key).toInt().coerceAtLeast(0))
            }
            Log.i(TAG, "spools running low on a printer: ${low.joinToString { "${it.slotName} ${it.grams} g" }}")
            OrcaLog.i(LOG, "spools low: ${low.joinToString { "${it.slotName} ${it.grams} g" }}")
            runCatching { onLow(printerId, low) }.logFailure(LOG, "telling the owner a spool is low")
        }
    }

    private fun publish() {
        val spools = ledger.spools()
        // Loaded now: every slot of every printer's last AMS report.
        val loaded = latest.flatMap { (printerId, filament) ->
            (filament.units.flatMap { it.slots } + filament.external).mapNotNull { SpoolLedger.keyOf(printerId, it) }
        }.toSet()
        flow.value = SpoolAmounts(
            grams = spools.mapNotNull { (key, spool) -> spool.grams?.let { key to Math.round(it).toInt().coerceAtLeast(0) } }.toMap(),
            netGrams = spools.mapValues { it.value.netGrams },
            list = dev.skye.orcahandy.core.stats.SpoolList.build(spools.values, loaded, System.currentTimeMillis()),
        )
    }

    override fun close() {
        subscription?.close()
        worker.shutdown()
    }

    private companion object {
        const val TAG = "Spools"
        const val LOG = "OrcaSpools"
        const val SAVE_EVERY_MS = 10_000L
        const val KEY_WARNED = "warned"

        /** The running print is among the newest few. */
        const val HISTORY_LOOKUP = 10

        /** The prints looked through for a spool's past ([walkHistory]), and how often at most. */
        const val WALK_LOOKUP = 100
        const val WALK_EVERY_MS = 10 * 60 * 1000L

        /** A print started from here shows up on the printer within this long, or the file's grams are dropped. */
        const val EXPECT_MS = 10 * 60_000L

        /** How long a print's progress waits for a fresh report when none comes (the app opened mid-print). */
        private const val FRESH_WAIT_MS = 60_000L
    }
}
