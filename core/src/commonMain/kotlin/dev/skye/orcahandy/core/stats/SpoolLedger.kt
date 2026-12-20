@file:OptIn(kotlin.uuid.ExperimentalUuidApi::class)

package dev.skye.orcahandy.core.stats

import dev.skye.orcahandy.core.log.OrcaLog
import dev.skye.orcahandy.core.log.logFailure
import dev.skye.orcahandy.core.fixed
import kotlin.math.roundToLong
import dev.skye.orcahandy.core.FilamentIds
import dev.skye.orcahandy.core.FilamentSlot
import dev.skye.orcahandy.core.FilamentStatus
import dev.skye.orcahandy.core.JsonValue
import dev.skye.orcahandy.core.SlotRef
import dev.skye.orcahandy.core.StrictJsonParser
import dev.skye.orcahandy.core.render
import kotlin.math.abs

/**
 * OrcaHandy's own estimate of the grams left on each spool (DECISIONS 2026-12-09, following the
 * filament tracking plan of 2026-12-06):
 *
 * - a spool starts at the AMS percentage times its net weight (its tag's, or 1000 g, or what the
 *   owner typed for a third-party spool); a new one (the AMS says 100 %, or a tagless one
 *   going in) starts at its whole net weight, and one already in use at its net weight minus the slicer's
 *   grams of its prints so far in Bambu's history ([SpoolHistory]). Those are [Spool.counted]: from then on
 *   only the slicer's figures take grams off, the AMS's coarse percentage no longer moves them;
 * - a print takes off what it uses from each slot as it goes, by layers printed (the per-slot grams
 *   of the job, from Bambu's history), and a finished print the whole figure;
 * - when the AMS percentage changes, the estimate is nudged half-way towards it, unless they
 *   already agree within the AMS's own steps; a spool that jumps up is a new spool.
 *
 * A spool is known by its RFID id; a spool without a tag by its printer, slot, type and colour.
 * Pure and single-threaded: the app's store calls it from one thread and saves [encode].
 */
class SpoolLedger(
    spools: Map<String, Spool> = emptyMap(),
    jobs: Map<String, Job> = emptyMap(),
    printingAt: Map<String, Long> = emptyMap(),
) {
    data class Spool(
        val key: String,
        val netGrams: Int,
        /** The estimate; null until the AMS gave a first percentage. */
        val grams: Double?,
        /** The AMS percentage the estimate last agreed with. */
        val amsPercent: Int?,
        /** The owner set [netGrams] (a third-party spool). */
        val netSetByOwner: Boolean = false,
        /** What the spool is and where it was last seen, for the spool list (#12); null before 11 Dec. */
        val seen: Seen? = null,
        /** A spool the owner added by hand (on the shelf, never seen in an AMS yet). */
        val added: Added? = null,
        /** Its NFC sticker's id (hex), once read or written: scanning it again finds this spool. */
        val stickerId: String? = null,
        /**
         * The grams come from a known start (a new spool, a weighing, or the history's slicer figures) less the
         * slicer's figures since: the AMS percentage doesn't nudge them (the slicer is more exact).
         */
        val counted: Boolean = false,
        /** Bambu's history was already looked through for this spool ([recount]): not again. */
        val walked: Boolean = false,
        /**
         * A tagged roll whose AMS figure jumped up from this one (the AMS measuring again, see [observe]): the count isn't
         * pulled up to it until the AMS comes back near this figure. Kept with the spools, an update can come in between.
         */
        val amsJumpedFrom: Int? = null,
    )

    /** A spool added by hand (#12): what the owner said it is. */
    data class Added(val brand: String?, val type: String, val name: String?, val color: String?, val atMs: Long)

    /**
     * Where a spool was last seen and what the AMS said it holds. [atMs] moves on at most every [SEEN_REFRESH_MS]
     * while nothing else changes, so the saved file isn't rewritten with every report.
     */
    data class Seen(
        val printerId: String,
        /** "A2", "Ext". */
        val slot: String,
        val type: String?,
        val name: String?,
        /** RRGGBBAA. */
        val color: String?,
        val filamentId: String?,
        val atMs: Long,
    )

    /** A print under way on one printer: what it takes from each spool, and how much was taken off so far. */
    data class Job(val printerId: String, val jobKey: String, val plannedGrams: Map<String, Double>, val takenGrams: Map<String, Double>)

    private val spools = LinkedHashMap(spools)
    private val jobs = LinkedHashMap(jobs)

    fun spools(): Map<String, Spool> = spools.toMap()

    fun job(printerId: String): Job? = jobs[printerId]

    /** The estimate for the spool in [slot] on [printerId], rounded; null when unknown. */
    fun grams(printerId: String, slot: FilamentSlot): Int? = keyOf(printerId, slot)?.let { spools[it]?.grams }?.let { it.roundToLong().toInt().coerceAtLeast(0) }

    fun netGrams(printerId: String, slot: FilamentSlot): Int? = keyOf(printerId, slot)?.let { spools[it]?.netGrams }

    /** Follows what the AMS says about every spool on [printerId]. */
    fun observe(printerId: String, filament: FilamentStatus, nowMs: Long = dev.skye.orcahandy.core.epochMillisNow(), printing: Boolean = false) {
        if (printing) printingAt[printerId] = nowMs
        // During a print and for a while after it (the AMS's figure and the print's last grams both come late), the
        // count is left alone; then the AMS's step bounds it.
        val since = printingAt[printerId]?.let { nowMs - it }
        val settle = when {
            printing || (since != null && since < AMS_CATCH_UP_MS) -> Settle.BUSY
            since != null && since < AMS_PULL_UP_MS -> Settle.SETTLING
            else -> Settle.SETTLED
        }
        phase = when {
            printing -> "while printing"
            since != null && since < 24 * 60 * 60_000L -> "${since / 60_000} min after a print"
            else -> "between prints"
        }
        (filament.units.flatMap { it.slots } + filament.external).forEach { slot ->
            observe(printerId, slot, settle)
            noteSeen(printerId, slot, filament.external.size > 1, nowMs)
        }
    }

    private fun noteSeen(printerId: String, slot: FilamentSlot, twoExternal: Boolean, nowMs: Long) {
        val key = keyOf(printerId, slot) ?: return
        val spool = spools[key] ?: return
        val seen = Seen(
            printerId,
            FilamentIds.slotName(slot.slot, twoExternal),
            slot.type?.takeIf { it.isNotBlank() },
            slot.name?.takeIf { it.isNotBlank() },
            slot.color?.takeIf { it.isNotBlank() },
            slot.filamentId?.takeIf { it.isNotBlank() },
            nowMs,
        )
        val before = spool.seen
        if (before != null && before.copy(atMs = nowMs) == seen && nowMs - before.atMs < SEEN_REFRESH_MS) return
        spools[key] = spool.copy(seen = seen)
    }

    /**
     * BUSY: printing, or under [AMS_CATCH_UP_MS] after, the count left alone; SETTLING: the AMS may still be behind, so
     * it can pull the count down but not up; SETTLED: both ways.
     */
    private enum class Settle { BUSY, SETTLING, SETTLED }

    /** Where the printer is, for the log: "while printing", "12 min after a print", "between prints". */
    private var phase = "between prints"

    /** Spools whose count is under the AMS's band but left there (logged once, not at every report). */
    private val heldUp = HashSet<String>()

    private fun label(spool: Spool): String = spool.seen?.let { "${it.slot}${it.name?.let { n -> " ($n)" } ?: ""}" } ?: "…" + spool.key.takeLast(4)

    /**
     * When each printer was last seen printing. Kept with the spools: after a restart (an update an hour after a print)
     * the AMS could otherwise pull a count up at once, the very case the hour is for.
     */
    private val printingAt = HashMap(printingAt)

    private fun observe(printerId: String, slot: FilamentSlot, settle: Settle) {
        val key = keyOf(printerId, slot) ?: return
        val percent = slot.remainPercent
        val known = spools[key]
        val net = when {
            known?.netSetByOwner == true -> known.netGrams
            else -> slot.weightGrams?.takeIf { it in 50..10_000 } ?: known?.netGrams ?: DEFAULT_NET_GRAMS
        }
        if (known == null) {
            spools[key] = when {
                // A new spool: its whole net weight, then the slicer's figures off it.
                percent != null && percent >= NEW_SPOOL_PERCENT -> Spool(key, net, net.toDouble(), percent, counted = true)
                // No tag, so no percentage: taken as new until the history says what it gave already. (A tagged
                // spool whose percentage hasn't come yet waits for it.)
                percent == null && slot.spoolId == null -> Spool(key, net, net.toDouble(), null, counted = true)
                else -> Spool(key, net, percent?.let { net * it / 100.0 }, percent)
            }
            return
        }
        if (percent == null) {
            if (net != known.netGrams) spools[key] = known.copy(netGrams = net)
            return
        }
        if (percent == known.amsPercent) {
            bound(key, known, net, percent, settle)
            return
        }
        val fromAms = net * percent / 100.0
        val grams = known.grams
        // Each tick of the AMS against the count, for learning its lag, rhythm and rounding on real prints.
        OrcaLog.i(
            LOG,
            "spool ${label(known)}: AMS ${known.amsPercent ?: "?"} → $percent % $phase (count " +
                (grams?.let { "${it.fixed(1)} g, ${(it * 100 / net).fixed(1)} %" } ?: "none") + " of $net g)",
        )
        val jumped = known.amsPercent != null && percent - known.amsPercent >= REFILL_JUMP_PERCENT
        // A tagged roll is known by its own tag, so it can't be "another spool with the same identity": a big jump up is
        // the AMS measuring again (a printer just switched on: A1 77 → 100 %, then 91, 81, 76, 72 % within 16 minutes
        // of printing; taken as a refill, the roll went to 1000 g and the print's 38 g were lost).
        val refill = jumped && !isTag(key)
        if (jumped && !refill && known.amsJumpedFrom == null) {
            OrcaLog.i(LOG, "spool ${label(known)}: the AMS jumped to $percent % on the same tagged roll: the AMS measuring again, not a refill")
        }
        if (refill) {
            // A big jump up: another spool went in with the same identity. A new one starts whole and counted.
            val whole = percent >= NEW_SPOOL_PERCENT
            spools[key] = known.copy(netGrams = net, amsPercent = percent, grams = if (whole) net.toDouble() else fromAms, counted = whole, walked = true)
            return
        }
        if (known.amsPercent == null && known.added != null && grams != null && abs(grams - fromAms) > net * AGREE_SHARE) {
            // Added on the shelf (its tag scanned), now in an AMS for the first time, and far from what the owner
            // said is on it ("full" is one tap): the AMS measures it.
            spools[key] = known.copy(netGrams = net, amsPercent = percent, grams = fromAms)
            return
        }
        // The jump held until the AMS is back where it was (72 % against 77 %, 16 minutes into a print).
        val jumpedFrom = when {
            jumped && !refill -> known.amsJumpedFrom ?: known.amsPercent
            known.amsJumpedFrom != null && percent <= known.amsJumpedFrom + JUMP_SETTLED_PERCENT -> null
            else -> known.amsJumpedFrom
        }
        if (known.amsJumpedFrom != null && jumpedFrom == null) OrcaLog.i(LOG, "spool ${label(known)}: the AMS is back near ${known.amsJumpedFrom} %, followed again")
        bound(key, known.copy(amsPercent = percent, amsJumpedFrom = jumpedFrom), net, percent, settle)
    }

    /**
     * Two measures of one roll, wrong in different ways. The AMS measures the filament that physically left the spool
     * (purges, cut ends and failed prints included) but says it in whole percents, 10 g on a 1 kg roll. OrcaHandy's
     * count is fine-grained but blind to every print it misses and to waste outside the G-code, and nearly all of its
     * errors leave it too high. So between prints the count is kept within a step and a half of the AMS's figure and
     * fills in the grams inside that step. Before, a roll counted from new never looked at the AMS again, and a missed
     * print stayed missed for good (a black PLA roll at 1000 g by the count, 86 % by the AMS).
     */
    private fun bound(key: String, known: Spool, net: Int, percent: Int, settle: Settle) {
        val fromAms = net * percent / 100.0
        val step = net * AMS_STEP_PERCENT / 100.0
        val grams = known.grams
        // A count run out (a step or less left) against a small leftover AMS figure: the AMS's last word on an emptied
        // spool, not grams on it (an emptied roll showed 5 to 15 g for good).
        val runOut = grams != null && grams <= step && fromAms <= 3 * step
        // After a jump up on a tagged roll the AMS is measuring again (see [observe]): not followed up until it's back.
        val jumpHeld = known.amsJumpedFrom != null
        val bounded = when {
            grams == null -> fromAms
            settle == Settle.BUSY -> grams
            // Down as soon as the AMS has caught up: nearly every error of the count leaves it too high.
            grams > fromAms + step -> fromAms + step
            // Up only after an hour, and never a run-out count: an AMS still behind would undo a print it hasn't
            // counted yet (a 200 g print pulled back to 885 g 20 minutes after, by the old rule).
            grams < fromAms - step && settle == Settle.SETTLED && !runOut && !jumpHeld -> fromAms - step
            else -> grams
        }
        if (grams != null && bounded != grams) {
            heldUp.remove(key)
            OrcaLog.i(LOG, "spool ${label(known)}: count ${grams.fixed(1)} → ${bounded.fixed(1)} g, within $AMS_STEP_PERCENT % of the AMS's $percent % $phase")
        } else if (grams != null && grams < fromAms - step) {
            if (settle != Settle.BUSY && heldUp.add(key)) {
                OrcaLog.i(
                    LOG,
                    "spool ${label(known)}: count ${grams.fixed(1)} g under the AMS's $percent %, left " + when {
                        runOut -> "(run out)"
                        jumpHeld -> "(the AMS jumped up on this tagged roll: followed again once back near ${known.amsJumpedFrom} %)"
                        else -> "until the AMS has had an hour"
                    },
                )
            }
        } else {
            heldUp.remove(key)
        }
        if (bounded != grams || net != known.netGrams || known.amsPercent != percent || spools[key] != known) {
            spools[key] = known.copy(netGrams = net, amsPercent = percent, grams = bounded)
        }
    }

    /**
     * Adds a spool the owner has on the shelf; returns its key. [grams] is what's left on it. With a Bambu roll's own
     * id ([spoolId], read from its tag with the phone) it is the same spool the printer reports once it's in an AMS.
     */
    fun addByHand(added: Added, netGrams: Int, grams: Int, spoolId: String? = null): String {
        val net = netGrams.coerceIn(50, 10_000)
        var key = spoolId?.let(::keyOfTag)
        if (key != null) {
            spools[key]?.let { known ->
                spools[key] = known.copy(added = known.added ?: added, grams = grams.coerceIn(0, net).toDouble(), netGrams = net, counted = true, walked = true)
                return key
            }
        }
        while (key == null || key in spools) key = "hand:" + kotlin.uuid.Uuid.random().toString().take(12)
        spools[key] = Spool(key, net, grams.coerceIn(0, net).toDouble(), null, netSetByOwner = true, added = added, counted = true, walked = true)
        return key
    }

    /** The owner weighed or typed what's left on a spool. */
    fun setGramsLeft(key: String, grams: Int) {
        val spool = spools[key] ?: return
        spools[key] = spool.copy(grams = grams.coerceIn(0, spool.netGrams).toDouble(), counted = true, walked = true)
    }

    /** Spools seen in an AMS whose history wasn't looked through yet ([recount]). */
    fun toWalk(): List<Spool> = spools.values.filter { !it.walked && it.seen != null && it.added == null }

    /**
     * What Bambu's history says [key]'s spool gave since it went in ([used], the slicer's figures): its grams become
     * its net weight less that (and less what a print under way took so far), counted from then on. A spool with an
     * AMS percentage takes it only when the two agree within [AGREE_SHARE] of its weight (else the walk crossed an
     * older spool of the same filament, or it went in part-used): it keeps the AMS's figure, but counts from it by
     * the slicer's figures from now on (as with two spools that went in part-used). True when taken.
     */
    fun recount(key: String, used: SpoolHistory.Used): Boolean {
        val spool = spools[key] ?: return false
        val counted = (spool.netGrams - used.grams - takenNow(key)).coerceIn(0.0, spool.netGrams.toDouble())
        val ams = spool.amsPercent?.let { spool.netGrams * it / 100.0 }
        val take = ams == null || abs(counted - ams) <= spool.netGrams * AGREE_SHARE
        spools[key] = if (take) {
            spool.copy(grams = counted, counted = true, walked = true)
        } else {
            spool.copy(counted = spool.grams != null, walked = true)
        }
        return take
    }

    /** What the prints under way took from [key]'s spool so far. */
    private fun takenNow(key: String): Double = jobs.values.sumOf { it.takenGrams[key] ?: 0.0 }

    /** The spool whose NFC sticker has [stickerId], or null. */
    fun keyBySticker(stickerId: String): String? = spools.values.firstOrNull { it.stickerId.equals(stickerId, ignoreCase = true) }?.key

    /** [key]'s spool now has the sticker [stickerId] (read or written): another spool that had it loses it. */
    fun setSticker(key: String, stickerId: String) {
        spools.values.filter { it.stickerId.equals(stickerId, ignoreCase = true) && it.key != key }.forEach { spools[it.key] = it.copy(stickerId = null) }
        spools[key]?.let { spools[key] = it.copy(stickerId = stickerId.uppercase()) }
    }

    /**
     * The spool in an AMS slot ([intoKey]) is the one the owner added by hand ([fromKey]): it takes that one's
     * grams, weight, what it is and its sticker, and the shelf copy goes.
     */
    fun merge(fromKey: String, intoKey: String) {
        val from = spools[fromKey] ?: return
        val into = spools[intoKey] ?: return
        if (fromKey == intoKey) return
        spools[intoKey] = into.copy(
            netGrams = from.netGrams,
            netSetByOwner = true,
            grams = from.grams ?: into.grams,
            added = from.added ?: into.added,
            stickerId = from.stickerId ?: into.stickerId,
            counted = from.counted || into.counted,
            walked = true,
        )
        spools.remove(fromKey)
    }

    /** The owner removed a spool from the list (used up and thrown away, or added by mistake). */
    fun forget(key: String) {
        spools.remove(key)
    }

    /** The owner typed a third-party spool's net weight; the estimate scales with it. */
    fun setNetGrams(printerId: String, slot: FilamentSlot, grams: Int) {
        val key = keyOf(printerId, slot) ?: return
        val known = spools[key] ?: Spool(key, grams, slot.remainPercent?.let { grams * it / 100.0 }, slot.remainPercent)
        val scaled = known.grams?.let { it * grams / known.netGrams.coerceAtLeast(1) }
        spools[key] = known.copy(netGrams = grams, grams = scaled ?: known.grams, netSetByOwner = true)
    }

    /**
     * A print on [printerId] uses [perSlot] grams from those slots (Bambu's per-slot figures for
     * the job). Starting a new job forgets an older one on that printer.
     */
    fun plan(printerId: String, jobKey: String, filament: FilamentStatus, perSlot: Map<SlotRef, Double>) {
        if (jobs[printerId]?.jobKey == jobKey) return
        // The printer was removed and added again during this same print: what it took so far stands.
        detached.remove(printerId)?.takeIf { it.jobKey == jobKey }?.let { jobs[printerId] = it; return }
        val planned = perSlot.mapNotNull { (ref, grams) ->
            val slot = filament.slot(ref) ?: return@mapNotNull null
            keyOf(printerId, slot)?.let { it to grams.coerceAtLeast(0.0) }
        }.toMap()
        jobs[printerId] = Job(printerId, jobKey, planned, emptyMap())
    }

    /** The print on [printerId] has done [fraction] (0 to 1) of its layers: take off what that used. */
    fun progress(printerId: String, jobKey: String, fraction: Double) {
        val job = jobs[printerId]?.takeIf { it.jobKey == jobKey } ?: return
        val done = fraction.coerceIn(0.0, 1.0)
        val taken = job.plannedGrams.mapValues { (key, planned) ->
            val before = job.takenGrams[key] ?: 0.0
            val now = maxOf(before, planned * done)
            spools[key]?.let { spool -> spool.grams?.let { spools[key] = spool.copy(grams = (it - (now - before)).coerceAtLeast(0.0)) } }
            now
        }
        jobs[printerId] = job.copy(takenGrams = taken)
    }

    /**
     * #14: the print on [printerId] has used exactly [usedByKey] grams from each spool so far (from its G-code, by
     * layer: [GcodeUsage]), instead of a share of its plan. Never takes back what was already taken off.
     */
    fun progressGrams(printerId: String, jobKey: String, usedByKey: Map<String, Double>) {
        val job = jobs[printerId]?.takeIf { it.jobKey == jobKey } ?: return
        val keys = job.plannedGrams.keys + usedByKey.keys
        val taken = keys.associateWith { key ->
            val before = job.takenGrams[key] ?: 0.0
            val now = maxOf(before, usedByKey[key] ?: before)
            spools[key]?.let { spool -> spool.grams?.let { spools[key] = spool.copy(grams = (it - (now - before)).coerceAtLeast(0.0)) } }
            now
        }
        jobs[printerId] = job.copy(takenGrams = taken)
    }

    /** [printerId] was removed from the phone: its print under way (if any) is forgotten, with what it took so far. */
    fun forgetJob(printerId: String) {
        jobs.remove(printerId)?.let { detached[printerId] = it }
    }

    /** Jobs of printers removed during this run, kept in memory only (not saved), in case one is added again. */
    private val detached = HashMap<String, Job>()

    /** The print ended: a finished one used all it planned; a stopped or failed one what its layers used. */
    fun finish(printerId: String, jobKey: String, finished: Boolean) {
        if (finished) progress(printerId, jobKey, 1.0)
        if (jobs[printerId]?.jobKey == jobKey) jobs.remove(printerId)
    }

    fun encode(): String = JsonValue.Obj(
        linkedMapOf(
            "version" to JsonValue.Num("1"),
            "spools" to JsonValue.Arr(
                spools.values.map { spool ->
                    JsonValue.Obj(
                        buildMap {
                            put("key", JsonValue.Str(spool.key))
                            put("net", JsonValue.Num(spool.netGrams.toString()))
                            spool.grams?.let { put("grams", JsonValue.Num(it.fixed(2))) }
                            spool.amsPercent?.let { put("percent", JsonValue.Num(it.toString())) }
                            if (spool.netSetByOwner) put("owner_net", JsonValue.Bool(true))
                            if (spool.counted) put("counted", JsonValue.Bool(true))
                            if (spool.walked) put("walked", JsonValue.Bool(true))
                            spool.amsJumpedFrom?.let { put("jumped_from", JsonValue.Num(it.toString())) }
                            spool.stickerId?.let { put("sticker", JsonValue.Str(it)) }
                            spool.added?.let { added ->
                                put(
                                    "added",
                                    JsonValue.Obj(
                                        buildMap {
                                            added.brand?.let { put("brand", JsonValue.Str(it)) }
                                            put("type", JsonValue.Str(added.type))
                                            added.name?.let { put("name", JsonValue.Str(it)) }
                                            added.color?.let { put("color", JsonValue.Str(it)) }
                                            put("at", JsonValue.Num(added.atMs.toString()))
                                        },
                                    ),
                                )
                            }
                            spool.seen?.let { seen ->
                                put(
                                    "seen",
                                    JsonValue.Obj(
                                        buildMap {
                                            put("printer", JsonValue.Str(seen.printerId))
                                            put("slot", JsonValue.Str(seen.slot))
                                            seen.type?.let { put("type", JsonValue.Str(it)) }
                                            seen.name?.let { put("name", JsonValue.Str(it)) }
                                            seen.color?.let { put("color", JsonValue.Str(it)) }
                                            seen.filamentId?.let { put("filament", JsonValue.Str(it)) }
                                            put("at", JsonValue.Num(seen.atMs.toString()))
                                        },
                                    ),
                                )
                            }
                        },
                    )
                },
            ),
            "printing_at" to JsonValue.Obj(printingAt.mapValues { (_, at) -> JsonValue.Num(at.toString()) }),
            "jobs" to JsonValue.Arr(
                jobs.values.map { job ->
                    JsonValue.Obj(
                        linkedMapOf(
                            "printer" to JsonValue.Str(job.printerId),
                            "job" to JsonValue.Str(job.jobKey),
                            "planned" to grams(job.plannedGrams),
                            "taken" to grams(job.takenGrams),
                        ),
                    )
                },
            ),
        ),
    ).render()

    private fun grams(values: Map<String, Double>) = JsonValue.Obj(
        values.mapValues { (_, grams) -> JsonValue.Num(grams.fixed(2)) },
    )

    companion object {
        /** A spool without a tag or a weight typed by its owner. */
        const val DEFAULT_NET_GRAMS = 1000

        /** How often "last seen" moves on while nothing else about the spool changes. */
        const val SEEN_REFRESH_MS = 60 * 60 * 1000L

        /** How long after a print the AMS is given to bring its percentage up to date. */
        private const val AMS_CATCH_UP_MS = 10L * 60 * 1000

        /** How long after a print before the AMS may pull a count up: one still behind would undo the print. */
        private const val AMS_PULL_UP_MS = 60L * 60 * 1000

        /** The log's tag, the app's spool store's own. */
        private const val LOG = "OrcaSpools"
        private const val AMS_STEP_PERCENT = 1.5
        private const val REFILL_JUMP_PERCENT = 20

        /**
         * After a jump up on a tagged roll, the AMS is followed again once within this of its figure before: its own jitter
         * while printing (±3 seen in one print), not more, or a roll that can't gain filament would gain some.
         */
        private const val JUMP_SETTLED_PERCENT = 3

        private fun isTag(key: String) = key.startsWith("tag:")

        /** The AMS's reading of a spool that has hardly been used: a new one (it reads 100 % until 10 g are gone). */
        const val NEW_SPOOL_PERCENT = 99

        /** How far the history's figure may be from the AMS's reading and still be taken: 15 % of the spool. */
        const val AGREE_SHARE = 0.15

        /** The spool with a Bambu roll's own id. */
        fun keyOfTag(spoolId: String): String = "tag:$spoolId"

        /** The spool in [slot], or null when nothing is set there. */
        fun keyOf(printerId: String, slot: FilamentSlot): String? = when {
            slot.spoolId != null -> keyOfTag(slot.spoolId)
            !slot.isSet -> null
            else -> "slot:$printerId|${FilamentIds.slotName(slot.slot)}|${slot.type}|${slot.color.orEmpty()}"
        }

        /** Bambu's history numbers the slot a print used unit * 4 + slot, and 254/255 for the external spool. */
        fun slotOfTray(tray: Int): SlotRef? = when (tray) {
            in 0..15 -> SlotRef(tray / 4, tray % 4)
            FilamentIds.EXTERNAL_MAIN, FilamentIds.EXTERNAL_DEPUTY -> SlotRef(tray, 0)
            else -> null
        }

        /** Reads [encode]'s text; anything unreadable starts an empty ledger. */
        fun decode(text: String): SpoolLedger {
            val root = runCatching { StrictJsonParser.parse(text, 8) }.logFailure("OrcaSpools", "reading the saved spools (starting with none)", OrcaLog.Level.ERROR).getOrNull() as? JsonValue.Obj ?: return SpoolLedger()
            fun num(value: JsonValue?) = (value as? JsonValue.Num)?.literal?.toDoubleOrNull()
            val spools = (root.fields["spools"] as? JsonValue.Arr)?.items.orEmpty().mapNotNull { item ->
                val f = (item as? JsonValue.Obj)?.fields ?: return@mapNotNull null
                val key = (f["key"] as? JsonValue.Str)?.value ?: return@mapNotNull null
                Spool(
                    key = key,
                    netGrams = num(f["net"])?.toInt() ?: DEFAULT_NET_GRAMS,
                    grams = num(f["grams"]),
                    amsPercent = num(f["percent"])?.toInt(),
                    netSetByOwner = (f["owner_net"] as? JsonValue.Bool)?.value == true,
                    counted = (f["counted"] as? JsonValue.Bool)?.value == true,
                    walked = (f["walked"] as? JsonValue.Bool)?.value == true,
                    amsJumpedFrom = num(f["jumped_from"])?.toInt(),
                    stickerId = (f["sticker"] as? JsonValue.Str)?.value,
                    seen = (f["seen"] as? JsonValue.Obj)?.fields?.let { s ->
                        fun str(name: String) = (s[name] as? JsonValue.Str)?.value
                        val printer = str("printer") ?: return@let null
                        Seen(printer, str("slot") ?: "?", str("type"), str("name"), str("color"), str("filament"), num(s["at"])?.toLong() ?: 0L)
                    },
                    added = (f["added"] as? JsonValue.Obj)?.fields?.let { a ->
                        fun str(name: String) = (a[name] as? JsonValue.Str)?.value
                        Added(str("brand"), str("type") ?: return@let null, str("name"), str("color"), num(a["at"])?.toLong() ?: 0L)
                    },
                )
            }.associateBy { it.key }
            val jobs = (root.fields["jobs"] as? JsonValue.Arr)?.items.orEmpty().mapNotNull { item ->
                val f = (item as? JsonValue.Obj)?.fields ?: return@mapNotNull null
                fun map(name: String) = (f[name] as? JsonValue.Obj)?.fields.orEmpty().mapNotNull { (k, v) -> num(v)?.let { k to it } }.toMap()
                Job(
                    printerId = (f["printer"] as? JsonValue.Str)?.value ?: return@mapNotNull null,
                    jobKey = (f["job"] as? JsonValue.Str)?.value ?: return@mapNotNull null,
                    plannedGrams = map("planned"),
                    takenGrams = map("taken"),
                )
            }.associateBy { it.printerId }
            val printingAt = (root.fields["printing_at"] as? JsonValue.Obj)?.fields.orEmpty()
                .mapNotNull { (printer, at) -> num(at)?.toLong()?.let { printer to it } }.toMap()
            return SpoolLedger(spools, jobs, printingAt)
        }
    }
}
