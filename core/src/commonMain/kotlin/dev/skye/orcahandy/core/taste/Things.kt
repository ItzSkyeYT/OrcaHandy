package dev.skye.orcahandy.core.taste

/** Which of your things a [Product] came from. */
enum class ThingKind(val switch: ThingSwitch) {
    PRINTER(ThingSwitch.PRINTERS), AMS(ThingSwitch.AMS), CAM(ThingSwitch.CAMS), PHONE(ThingSwitch.PHONE), GEAR(ThingSwitch.GEAR),
    BLUETOOTH(ThingSwitch.BLUETOOTH),
}

/**
 * Something you have, as words to look for in a model's title and tags (§6.6): the [exact] word sequences name this very
 * product, the [family] ones its family ("Galaxy S24 Ultra" exact, "Galaxy S24" family).
 */
class Product internal constructor(
    val name: String,
    val kind: ThingKind,
    internal val exact: List<Array<String>>,
    internal val family: List<Array<String>>,
) {
    override fun toString(): String = "Product($name, $kind)"
}

/**
 * The small table of Bambu printers and accessories (§6.6), and how a name you type, this phone's model or a paired
 * Bluetooth device becomes a [Product]; then matching against a model's words: +1 exact, +0.4 family.
 */
object Products {
    /** A Bambu printer: its code, name, other names, family, and build-size class ("same build size", §6.6). */
    class Printer(val code: String, val name: String, val aliases: List<String>, val family: List<String>, val size: String?)

    val PRINTERS: List<Printer> = listOf(
        Printer("BL-P001", "X1 Carbon", listOf("X1 Carbon", "X1C"), listOf("X1", "X1E", "X1C"), "256"),
        Printer("BL-P002", "X1", listOf("X1"), listOf("X1C", "X1E", "X1 Carbon"), "256"),
        Printer("C13", "X1E", listOf("X1E"), listOf("X1", "X1C", "X1 Carbon"), "256"),
        Printer("C11", "P1P", listOf("P1P"), listOf("P1", "P1S"), "256"),
        Printer("C12", "P1S", listOf("P1S"), listOf("P1", "P1P"), "256"),
        Printer("N7", "P2S", listOf("P2S"), listOf("P2"), "256"),
        Printer("N2S", "A1", listOf("A1"), listOf("A1 mini"), "256"),
        Printer("N1", "A1 mini", listOf("A1 mini", "A1mini"), listOf("A1"), "180"),
        Printer("N9", "A2L", listOf("A2L"), listOf("A2"), null),
        Printer("O1D", "H2D", listOf("H2D"), listOf("H2", "H2S", "H2C", "H2D Pro"), "h2"),
        Printer("O1E", "H2D Pro", listOf("H2D Pro"), listOf("H2", "H2D", "H2S", "H2C"), "h2"),
        Printer("O1S", "H2S", listOf("H2S"), listOf("H2", "H2D", "H2C"), "h2"),
        Printer("O1C2", "H2C", listOf("H2C"), listOf("H2", "H2D", "H2S"), "h2"),
        Printer("N6", "X2D", listOf("X2D"), listOf("X2"), null),
        Printer("N10", "H3C", listOf("H3C"), listOf("H3"), null),
        Printer("N11", "P3C", listOf("P3C"), listOf("P3"), null),
    )

    private val BY_CODE = PRINTERS.associateBy { it.code }

    fun printer(code: String): Printer? = BY_CODE[code.trim()]

    /** A printer's name for people ("P2S"), or the code itself when the table doesn't know it. */
    fun printerName(code: String): String = printer(code)?.name ?: code

    fun sizeClass(code: String?): String? = code?.let { printer(it)?.size }

    private class Accessory(val name: String, val aliases: List<String>, val family: List<String>)

    private val AMS_UNITS = listOf(
        Accessory("AMS", listOf("AMS"), listOf("AMS")),
        Accessory("AMS lite", listOf("AMS lite"), listOf("AMS")),
        Accessory("AMS 2 Pro", listOf("AMS 2 Pro", "AMS2 Pro"), listOf("AMS")),
        Accessory("AMS HT", listOf("AMS HT"), listOf("AMS")),
    )

    /** Your printer as a product, from the table (or its code when unknown). */
    fun ofPrinter(code: String): Product {
        val p = printer(code) ?: return product(code, ThingKind.PRINTER)
        return Product(p.name, ThingKind.PRINTER, p.aliases.map(::tokens), p.family.map(::tokens))
    }

    /** An AMS unit by name: from the table when it is in it, else like any name. */
    fun ofAms(name: String): Product {
        val key = tokens(name).joinToString(" ")
        val a = AMS_UNITS.firstOrNull { u -> u.aliases.any { tokens(it).joinToString(" ") == key } }
            ?: return product(name, ThingKind.AMS)
        return Product(a.name, ThingKind.AMS, a.aliases.map(::tokens), a.family.map(::tokens))
    }

    /**
     * Any other name (your gear, this phone, a Cam, a Bluetooth device): its words as the exact match, with leading brand
     * words dropped when enough is left ("Samsung Galaxy S24 Ultra" → "galaxy s24 ultra", also "s24 ultra"); its family by
     * dropping variant words and a generation number at the end ("galaxy s24", "galaxy watch"), kept only when it is still
     * specific (two words, or a word with a digit), so "Switch 2" gets no family of "switch".
     */
    fun product(name: String, kind: ThingKind): Product {
        var t = tokens(name).toList()
        val brandless = t.dropWhile { it in BRANDS }
        if (brandless.size >= 2 || brandless.any { w -> w.any { it.isDigit() } }) t = brandless
        val exact = ArrayList<Array<String>>()
        if (t.isNotEmpty()) exact += t.toTypedArray()
        // "galaxy s24 ultra" is also written "s24 ultra": drop a series word in front of a model code.
        if (t.size >= 2 && t[0].none { it.isDigit() } && t[1].any { it.isDigit() } && t[1].any { it.isLetter() }) exact += t.drop(1).toTypedArray()
        var f = t
        while (f.isNotEmpty() && f.last() in VARIANTS) f = f.dropLast(1)
        if (f.size == t.size && f.isNotEmpty() && f.last().all { it.isDigit() }) f = f.dropLast(1)
        val family = if (f.size < t.size && f.isNotEmpty() && (f.size >= 2 || f[0].any { it.isDigit() })) listOf(f.toTypedArray()) else emptyList()
        return Product(name.trim(), kind, exact, family)
    }

    /**
     * The words of a name or a model's text for hardware matching: folded, split on anything but letters and digits, and
     * where a word of 3 or more letters meets digits ("Buds2", "Watch7", "S24Ultra"), split there too; "S24", "X1C", "P2S"
     * stay whole. No stemming, no stop words.
     */
    fun tokens(text: String): Array<String> {
        val f = Words.fold(text)
        val out = ArrayList<String>()
        var i = 0
        while (i < f.length) {
            if (!f[i].isLetterOrDigit()) {
                i++
                continue
            }
            var j = i
            while (j < f.length && f[j].isLetterOrDigit()) j++
            splitRun(f, i, j, out)
            i = j
        }
        return out.toTypedArray()
    }

    private fun splitRun(f: String, from: Int, to: Int, out: MutableList<String>) {
        // Segments of letters or digits; a cut between two when the letter side has 3 or more letters.
        var start = from
        var segStart = from
        var k = from + 1
        while (k <= to) {
            if (k == to || f[k].isDigit() != f[k - 1].isDigit()) {
                if (k < to) {
                    val leftLetters = !f[k - 1].isDigit() && k - segStart >= 3
                    var e = k
                    while (e < to && f[e].isDigit() == f[k].isDigit()) e++
                    val rightLetters = !f[k].isDigit() && e - k >= 3
                    if (leftLetters || rightLetters) {
                        out += f.substring(start, k)
                        start = k
                    }
                }
                segStart = k
            }
            k++
        }
        if (start < to) out += f.substring(start, to)
    }

    /**
     * How well [p] matches a model's words: 1 when an exact name appears and isn't followed by a variant word or a number
     * it doesn't have ("Galaxy S24" in "Galaxy S24 Ultra case" is only the family), 0.4 for the family, else 0.
     */
    fun match(p: Product, text: Array<String>): Float {
        var best = 0f
        for (seq in p.exact) {
            var i = find(seq, text, 0)
            while (i >= 0) {
                val next = i + seq.size
                if (next >= text.size || !(text[next] in VARIANTS || text[next].all { it.isDigit() })) return 1f
                best = 0.4f
                i = find(seq, text, i + 1)
            }
        }
        if (best > 0f) return best
        for (seq in p.family) if (find(seq, text, 0) >= 0) return 0.4f
        return 0f
    }

    private fun find(seq: Array<String>, text: Array<String>, from: Int): Int {
        if (seq.isEmpty()) return -1
        var i = from
        while (i + seq.size <= text.size) {
            var k = 0
            while (k < seq.size && text[i + k] == seq[k]) k++
            if (k == seq.size) return i
            i++
        }
        return -1
    }

    /**
     * A paired Bluetooth device's name made into a product name (§6.6): bracketed parts, MAC-like addresses and serial-like
     * tails ("C3D4", "A1B2") cut off, "LE" dropped. Null when nothing like a name is left.
     * "Galaxy Watch7 (A1B2) LE" → "Galaxy Watch7"; "JBL Flip 5-C3D4" → "JBL Flip 5".
     */
    fun cleanBluetooth(raw: String): String? {
        var s = raw.replace(BRACKETS, " ").replace(MAC, " ")
        val words = s.split(SEPARATORS).filter { it.isNotEmpty() }.toMutableList()
        while (words.isNotEmpty() && words.first().lowercase() in LE) words.removeAt(0)
        while (words.isNotEmpty() && (serialLike(words.last()) || words.last().lowercase() in LE)) words.removeAt(words.size - 1)
        s = words.joinToString(" ")
        return s.takeIf { t -> t.count { it.isLetter() } >= 2 }
    }

    private fun serialLike(w: String): Boolean =
        w.length >= 4 && w.all { it in '0'..'9' || it in 'A'..'F' || it in 'a'..'f' } && w.any { it.isDigit() } && w.any { it.isLetter() } ||
            w.length >= 6 && w.all { it.isDigit() }

    // Every bracket escaped: Android's regex (ICU) refuses a bare `]` or `}` that Java's accepts.
    private val BRACKETS = Regex("""\([^)]*\)|\[[^\]]*\]|\{[^}]*\}""")
    private val MAC = Regex("""(?i)\b(?:[0-9a-f]{2}[:\-_]){2,}[0-9a-f]{2}\b""")
    private val SEPARATORS = Regex("""[\s\-_/|]+""")
    private val LE = setOf("le", "ble")

    private val BRANDS = setOf(
        "samsung", "apple", "google", "nintendo", "valve", "sony", "microsoft", "bambu", "lab", "bambulab", "garmin", "xiaomi",
        "huawei", "oneplus", "motorola", "nokia", "asus", "lenovo", "dji", "meta", "oculus", "logitech", "anker", "jbl", "bose",
    )

    private val VARIANTS = setOf(
        "ultra", "plus", "pro", "max", "mini", "lite", "fe", "edge", "oled", "slim", "classic", "se", "xl", "air", "neo", "ht",
    )
}

/** Your things as products to match, each kind only with its switch on (§6.11). */
internal fun productsOf(things: TasteThings, gear: List<String>, settings: TasteSettings): List<Product> {
    val out = ArrayList<Product>()
    if (settings.uses(ThingSwitch.PRINTERS)) things.printers.map { it.code }.distinct().forEach { out += Products.ofPrinter(it) }
    if (settings.uses(ThingSwitch.AMS)) things.ams.distinct().forEach { out += Products.ofAms(it) }
    if (settings.uses(ThingSwitch.CAMS)) things.cams.distinct().forEach { out += Products.product(it, ThingKind.CAM) }
    if (settings.uses(ThingSwitch.PHONE)) things.phone?.takeIf { it.isNotBlank() }?.let { out += Products.product(it, ThingKind.PHONE) }
    if (settings.uses(ThingSwitch.GEAR)) gear.filter { it.isNotBlank() }.distinct().forEach { out += Products.product(it, ThingKind.GEAR) }
    if (settings.uses(ThingSwitch.BLUETOOTH)) things.bluetooth.mapNotNull(Products::cleanBluetooth).distinct().forEach { out += Products.product(it, ThingKind.BLUETOOTH) }
    return out.filter { it.exact.isNotEmpty() }
}
