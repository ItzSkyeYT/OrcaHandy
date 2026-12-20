@file:OptIn(kotlin.time.ExperimentalTime::class)

package dev.skye.orcahandy.core.stats

import dev.skye.orcahandy.core.log.logFailure
import dev.skye.orcahandy.core.JsonValue
import dev.skye.orcahandy.core.StrictJsonParser

/**
 * Bambu Cloud's print history, as Bambu's network plugin returns it (`get_user_tasks`, the same
 * list Bambu Handy shows): `{"total":n,"hits":[{...}]}`, each hit with `id`, `title` or
 * `designTitle`, `cover`, `status`, `startTime`, `endTime`, `weight` (grams), `deviceId` (the
 * serial), `deviceName` and `amsDetailMapping` (`filamentType`, `sourceColor`, `weight`).
 *
 * The field names come from the public reimplementations of Bambu's cloud API, not from Bambu.
 * `status` is read as 2 finished and 3 failed, anything else unknown; a field that is missing or
 * shaped otherwise is left out rather than guessed.
 */
object BambuTasks {
    /** The prints in [json]; [printerIdOf] maps a serial to OrcaHandy's printer id, when it has one. */
    fun parse(json: String, printerIdOf: (String) -> String? = { null }): List<PrintRecord> {
        val root = runCatching { StrictJsonParser.parse(json, maxDepth = 8) }.logFailure("OrcaStats", "reading Bambu Cloud's print history").getOrNull() as? JsonValue.Obj ?: return emptyList()
        val hits = (root.fields["hits"] as? JsonValue.Arr)?.items.orEmpty()
        return hits.mapNotNull { (it as? JsonValue.Obj)?.fields?.let(::task) }.map { (record, serial) ->
            record.copy(printerId = serial?.let(printerIdOf))
        }
    }

    private fun task(f: Map<String, JsonValue>): Pair<PrintRecord, String?>? {
        fun str(key: String) = (f[key] as? JsonValue.Str)?.value?.takeIf { it.isNotBlank() }
        fun num(key: String) = (f[key] as? JsonValue.Num)?.literal?.toDoubleOrNull()
        val id = str("id") ?: (f["id"] as? JsonValue.Num)?.literal ?: return null
        val started = str("startTime")?.let(::epochMs) ?: return null
        val status = num("status")?.toInt()
        val result = when (status) {
            2 -> PrintResult.FINISHED
            3 -> PrintResult.FAILED
            else -> null
        }
        val ended = str("endTime")?.let(::epochMs)?.takeIf { it >= started }
        // The roll the AMS really used (target*), not the colour the model was designed in (source*):
        // otherwise MakerWorld designers' colours show up as rolls never owned.
        val filaments = (f["amsDetailMapping"] as? JsonValue.Arr)?.items.orEmpty().mapNotNull { item ->
            val use = (item as? JsonValue.Obj)?.fields ?: return@mapNotNull null
            fun text(key: String) = (use[key] as? JsonValue.Str)?.value?.takeIf { it.isNotBlank() }
            val type = text("targetFilamentType") ?: text("filamentType") ?: return@mapNotNull null
            val grams = (use["weight"] as? JsonValue.Num)?.literal?.toDoubleOrNull()
            if (grams != null && grams <= 0.0) return@mapNotNull null
            val tray = (use["ams"] as? JsonValue.Num)?.asLongOrNull()?.takeIf { it in 0..255 }?.toInt()
            FilamentUse(type = type, color = text("targetColor") ?: text("sourceColor"), grams = grams, tray = tray)
        }
        val record = PrintRecord(
            id = "cloud:$id",
            source = PrintSource.BAMBU_CLOUD,
            printerId = null,
            printerName = str("deviceName"),
            jobName = str("title") ?: str("designTitle") ?: "Print",
            startedAtEpochMs = started,
            // Status 1 is a print still running: no end yet. Any other has ended, at its end time if given.
            endedAtEpochMs = if (status == 1) null else (ended ?: started),
            result = if (status == 1) null else (result ?: PrintResult.UNKNOWN),
            weightGrams = num("weight"),
            filaments = filaments,
            coverUrl = str("cover")?.takeIf { it.startsWith("https://") },
            // Printed from a MakerWorld model (from Handy, Studio, or here): which one, for OrcaHandy's own For you.
            makerWorldId = ((f["designId"] as? JsonValue.Num)?.asLongOrNull() ?: str("designId")?.toLongOrNull())?.takeIf { it > 0 },
        )
        return record to str("deviceId")
    }

    private fun epochMs(text: String): Long? = runCatching { kotlin.time.Instant.parse(text).toEpochMilliseconds() }.getOrNull()
}
