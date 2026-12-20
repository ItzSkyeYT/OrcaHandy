package dev.skye.orcahandy.core.lan

import dev.skye.orcahandy.core.hex
import dev.skye.orcahandy.core.AlertLevel
import dev.skye.orcahandy.core.JsonValue
import dev.skye.orcahandy.core.PrinterAlert

/**
 * The printer's health messages (`print.hms`: a list of `{attr, code}`), read as Bambu Studio reads
 * them (DeviceCore/DevHMS.cpp): `attr` holds the module, its number and the part; `code` the level
 * (high 16 bits) and the message (low 16). The long code is Studio's `%02X%02X%02X00000%1X%04X`.
 */
internal object BambuHms {
    private const val MAX_ALERTS = 32

    /** The alerts in [value]; null when the report has no `hms` list (nothing known), empty when it is clear. */
    fun read(value: JsonValue?): List<PrinterAlert>? {
        val items = (value as? JsonValue.Arr)?.items ?: return null
        return items.mapNotNull { item ->
            val fields = (item as? JsonValue.Obj)?.fields ?: return@mapNotNull null
            val attr = number(fields["attr"]) ?: return@mapNotNull null
            val code = number(fields["code"]) ?: return@mapNotNull null
            alert(attr, code)
        }.distinctBy { it.code }.take(MAX_ALERTS)
    }

    fun alert(attr: Long, code: Long): PrinterAlert {
        val module = (attr ushr 24) and 0xFF
        val number = (attr ushr 16) and 0xFF
        val part = (attr ushr 8) and 0xFF
        val levelValue = ((code ushr 16) and 0xFFFF).toInt()
        // Studio keeps levels 0 to 4 and calls anything else unknown (0).
        val level = if (levelValue in 0..4) levelValue else 0
        val message = code and 0xFFFF
        val long = module.hex(2, upper = true) + number.hex(2, upper = true) + part.hex(2, upper = true) + "00000" + level.hex(1, upper = true) + message.hex(4, upper = true)
        return PrinterAlert(long.chunked(4).joinToString("_"), LEVELS[level])
    }

    private val LEVELS = listOf(AlertLevel.UNKNOWN, AlertLevel.FATAL, AlertLevel.SERIOUS, AlertLevel.COMMON, AlertLevel.INFO)

    private fun number(value: JsonValue?): Long? = when (value) {
        is JsonValue.Num -> value.asLongOrNull() ?: value.literal.toDoubleOrNull()?.toLong()
        is JsonValue.Str -> value.value.trim().toLongOrNull()
        else -> null
    }?.takeIf { it in 0..0xFFFFFFFFL }
}
