package dev.skye.orcahandy.core.log

import dev.skye.orcahandy.core.FilamentIds
import dev.skye.orcahandy.core.FilamentSlot
import dev.skye.orcahandy.core.FilamentStatus
import dev.skye.orcahandy.core.NeededFilament
import dev.skye.orcahandy.core.PrintMapping
import dev.skye.orcahandy.core.PrintRequest
import dev.skye.orcahandy.core.PrinterAlert
import dev.skye.orcahandy.core.PrinterStatus
import dev.skye.orcahandy.core.SlotRef

/**
 * The same things written the same way in every log line and in a report: a print request with the AMS mapping
 * exactly as it is sent, a spool, the AMS, the filaments a plate needs and the spools picked for them. One shape
 * everywhere, so a print start reads alike whichever way it went (home network, Bambu Cloud, a file on the phone).
 */
object LogWords {
    /** The tag of every line about a print start, whatever path it takes: `adb logcat -s OrcaPrint`. */
    const val PRINT = "OrcaPrint"

    /** The tag of the printers' own news: states, errors, connections. */
    const val PRINTER = "OrcaPrinter"

    /** Studio's two mapping arrays as they go out, and the project's filament count; or that none was sent. */
    fun mapping(mapping: PrintMapping?): String =
        if (mapping == null) "no ams_mapping (the printer picks)"
        else "ams_mapping=${mapping.amsMapping()} ams_mapping2=${mapping.amsMapping2()} (${mapping.projectFilaments} project filaments)"

    /** Everything a print request carries, in one line. */
    fun request(request: PrintRequest): String = buildString {
        val file = request.file
        append("file \"").append(file.name).append("\" (").append(file.source.name)
        append(", id ").append(file.id)
        file.sizeBytes?.let { append(", ").append(size(it)) }
        append("), plate ").append(request.plate)
        append(", use_ams=").append(request.useAms)
        append(", bed_leveling=").append(request.bedLeveling)
        append(", flow_cali=").append(request.flowCalibration)
        append(", timelapse=").append(request.timelapse)
        append(", cloud mode ").append(request.cloudMode.name)
        append(", upload consent ").append(request.confirmUploadToCloud)
        append(", ").append(mapping(request.mapping))
    }

    /** "A2 PLA Basic PLA GFA00 #FFFFFFFF 80% tag", or "A2 empty". */
    fun slot(slot: FilamentSlot?, ref: SlotRef? = slot?.slot): String {
        val name = ref?.let { FilamentIds.slotName(it) } ?: "?"
        if (slot == null) return "$name unknown"
        if (!slot.isSet) return if (slot.present == true) "$name unset spool" else "$name empty"
        return buildString {
            append(name).append(' ')
            slot.name?.takeIf { it.isNotBlank() && it != slot.type }?.let { append(it).append(' ') }
            append(slot.type)
            slot.filamentId?.takeIf { it.isNotBlank() }?.let { append(' ').append(it) }
            slot.color?.takeIf { it.isNotBlank() }?.let { append(" #").append(it) }
            if (slot.colors.size > 1) append(" (").append(slot.colors.size).append(" colours)")
            slot.remainPercent?.takeIf { it >= 0 }?.let { append(' ').append(it).append('%') }
            if (slot.rfid) append(" tag")
            if (slot.present == false) append(" (not felt)")
        }
    }

    /** Every unit and spool, what is loaded, what is under way: "A (AMS_2_PRO, 31%): A1 …, A2 …; Ext …; loaded A2". */
    fun filament(status: FilamentStatus?): String {
        if (status == null) return "AMS not reported"
        val parts = mutableListOf<String>()
        for (unit in status.units) {
            val head = buildString {
                append(unitName(unit.id)).append(" (").append(unit.kind.name)
                unit.humidityPercent?.let { append(", ").append(it).append("% humidity") }
                    ?: unit.humidityLevel?.let { append(", humidity ").append(it).append("/5") }
                if (unit.isDrying) append(", drying ").append(unit.dryingMinutesLeft).append(" min")
                append(")")
            }
            parts += head + ": " + unit.slots.joinToString(", ") { slot(it) }
        }
        status.external.forEach { parts += slot(it) }
        status.loaded?.let { parts += "loaded " + FilamentIds.slotName(it) }
        status.change?.let { parts += (if (it.loading) "loading " else "unloading ") + (it.target?.let(FilamentIds::slotName) ?: "") + " " + it.step.name }
        if (parts.isEmpty()) return "no AMS, no external spool reported"
        return parts.joinToString("; ")
    }

    /**
     * What a plate needs and what prints each: "1 PLA #FFFFFF GFA00 12.3 g -> A2 PLA GFA00 #FFFFFFFF; 2 PETG #000000 ->
     * nothing picked". A pick of another material than needed is marked "(other material)".
     */
    fun needs(needed: List<NeededFilament>, picks: Map<Int, SlotRef>, spool: (SlotRef) -> FilamentSlot?): String =
        if (needed.isEmpty()) "the plate's filaments are not known"
        else needed.joinToString("; ") { f ->
            val want = buildString {
                append(f.id).append(' ').append(f.type)
                f.color?.takeIf { it.isNotBlank() }?.let { append(" #").append(it) }
                f.filamentId?.takeIf { it.isNotBlank() }?.let { append(' ').append(it) }
                f.grams?.let { append(' ').append(oneDecimal(it)).append(" g") }
            }
            val ref = picks[f.id]
            val got = when {
                ref == null -> "nothing picked"
                else -> {
                    val s = spool(ref)
                    slot(s, ref) + if (PrintMapping.mismatched(f, s)) " (other material)" else ""
                }
            }
            "$want -> $got"
        }

    /** A printer's status in one line, for state changes: state, job, progress, connection, message. */
    fun status(status: PrinterStatus): String = buildString {
        append(status.state.name)
        append(", ").append(status.connection.name)
        if (status.viaCloud) append(" via Bambu Cloud")
        status.jobName?.let { append(", job \"").append(it).append('"') }
        status.progressPercent?.let { append(", ").append(it).append('%') }
        if (status.layer != null && status.totalLayers != null) append(", layer ").append(status.layer).append('/').append(status.totalLayers)
        status.message?.let { append(", \"").append(it).append('"') }
        status.controlsAvailable?.let { if (!it) append(", controls refused") }
    }

    /** An alert with its level and, when known, Bambu's words. */
    fun alert(alert: PrinterAlert, words: String?): String =
        "HMS ${alert.code} (${alert.level.name}${alert.part?.let { ", $it" } ?: ""})" + (words?.let { ": $it" } ?: "")

    /** "A" to "D", "HT-A"…, the external holders. */
    fun unitName(id: Int): String = when (id) {
        in FilamentIds.AMS_UNITS -> "${'A' + id}"
        in FilamentIds.AMS_HT_UNITS -> "HT-${'A' + (id - FilamentIds.AMS_HT_UNITS.first)}"
        else -> "unit $id"
    }

    /** Bytes as people read them: "812 B", "4.2 KB", "1.6 MB". */
    fun size(bytes: Long): String = when {
        bytes < 1024 -> "$bytes B"
        bytes < 1024L * 1024 -> "${oneDecimal(bytes / 1024.0)} KB"
        else -> "${oneDecimal(bytes / (1024.0 * 1024))} MB"
    }

    private fun oneDecimal(value: Double): String {
        val tenths = kotlin.math.round(value * 10).toLong()
        return "${tenths / 10}.${kotlin.math.abs(tenths % 10)}"
    }
}
