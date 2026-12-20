package dev.skye.orcahandy.core

/**
 * Bambu's own explanations of its printers' messages. Bambu Studio downloads them from
 * `https://e.bambulab.com/query.php?lang=en&d=<printer type>&v=<version it has>` and keeps a copy; OrcaHandy
 * does the same, monthly, kept on the phone so it works offline, and never puts Bambu's text in its repo.
 * The printer type is the serial's first three characters (as Studio sends it); nothing else goes to Bambu.
 */
class HmsCatalog(val version: Long, private val messages: Map<String, String>, private val errors: Map<String, String>) {
    /** Bambu's words for a health message ("0C00_0300_0002_0001"), or null. */
    fun explain(alert: PrinterAlert): String? = messages[alert.code.replace("_", "")]

    /** Bambu's words for a print error (the report's print_error, eight hex digits), or null. */
    fun explainError(code: Long): String? = errors[code.hex(8, upper = true)]

    val size: Int get() = messages.size + errors.size

    companion object {
        /** What Studio asks with: the serial's first three characters. */
        fun printerType(serial: String): String = serial.trim().take(3).uppercase()

        /** The list's address for [printerType], saying which [version] is already here (0: none). */
        fun url(printerType: String, version: Long): String =
            "https://e.bambulab.com/query.php?lang=en&d=${printerType.filter { it.isLetterOrDigit() }.take(3)}&v=$version"

        /** Bambu's answer: a catalog, [UP_TO_DATE] when the version asked is the latest, or null when unreadable. */
        fun parse(json: String): Parsed? {
            val root = runCatching { StrictJsonParser.parse(json, maxDepth = 8) }.getOrNull() as? JsonValue.Obj ?: return null
            val result = (root.fields["result"] as? JsonValue.Num)?.asLongOrNull() ?: return null
            if (result == 201L) return Parsed.UpToDate
            if (result != 0L) return null
            val version = when (val v = root.fields["ver"]) {
                is JsonValue.Num -> v.asLongOrNull()
                is JsonValue.Str -> v.value.toLongOrNull()
                else -> null
            } ?: return null
            val data = root.fields["data"] as? JsonValue.Obj ?: return null
            fun texts(kind: String, digits: Int): Map<String, String> =
                ((data.fields[kind] as? JsonValue.Obj)?.fields?.get("en") as? JsonValue.Arr)?.items.orEmpty().mapNotNull { item ->
                    val fields = (item as? JsonValue.Obj)?.fields ?: return@mapNotNull null
                    val code = (fields["ecode"] as? JsonValue.Str)?.value?.uppercase()?.takeIf { it.length == digits && it.all { c -> c in HEX } } ?: return@mapNotNull null
                    val text = (fields["intro"] as? JsonValue.Str)?.value?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                    code to text
                }.toMap()
            return Parsed.Catalog(HmsCatalog(version, texts("device_hms", 16), texts("device_error", 8)))
        }

        private const val HEX = "0123456789ABCDEF"
    }

    sealed interface Parsed {
        data class Catalog(val catalog: HmsCatalog) : Parsed
        data object UpToDate : Parsed
    }
}
