package dev.skye.orcahandy.core.taste

import kotlin.math.ln
import kotlin.math.sqrt

/**
 * A sparse vector over the 2^18 hashed word slots: slots ascending and never repeated, each with
 * its value beside it. Small (a title and its tags make a few dozen slots), so cosines and sums stay cheap.
 */
class SparseVector internal constructor(val slots: IntArray, val values: FloatArray) {
    val size: Int get() = slots.size

    fun norm(): Float {
        var s = 0.0
        for (v in values) s += v.toDouble() * v
        return sqrt(s).toFloat()
    }

    /** The dot product with another sparse vector: a merge of the two sorted slot lists, nothing allocated. */
    fun dot(other: SparseVector): Float {
        val a = slots
        val b = other.slots
        var i = 0
        var j = 0
        var s = 0f
        while (i < a.size && j < b.size) {
            val x = a[i]
            val y = b[j]
            if (x == y) {
                s += values[i] * other.values[j]
                i++
                j++
            } else if (x < y) i++ else j++
        }
        return s
    }

    /** The dot product with a dense vector of [Words.SLOTS] values. */
    fun dot(dense: FloatArray): Float {
        var s = 0f
        for (k in slots.indices) s += values[k] * dense[slots[k]]
        return s
    }

    companion object {
        val EMPTY = SparseVector(IntArray(0), FloatArray(0))

        internal fun of(map: Map<Int, Float>): SparseVector {
            if (map.isEmpty()) return EMPTY
            val keys = map.keys.toIntArray()
            keys.sort()
            return SparseVector(keys, FloatArray(keys.size) { map.getValue(keys[it]) })
        }
    }
}

/**
 * Words (§6.3): lower case, accents removed, split on anything that isn't a letter or a digit, English, French and German
 * stop words and bare numbers dropped, a light stemmer (plural and verb endings only), single words and neighbouring pairs,
 * hashed into 2^18 slots.
 */
object Words {
    const val BITS = 18
    const val SLOTS = 1 shl BITS
    private const val MASK = SLOTS - 1

    /** Lower case with accents taken off ("Crème Brûlée" → "creme brulee", "Straße" → "strasse"). */
    fun fold(text: String): String {
        val out = StringBuilder(text.length)
        for (ch in text) {
            val c = ch.lowercaseChar()
            if (c.code in 0x300..0x36F) continue // combining accents of text that came decomposed
            val f = FOLD[c]
            if (f != null) out.append(f) else out.append(c)
        }
        return out.toString()
    }

    /** The words of a text, folded, without stop words or bare numbers, stemmed. */
    fun tokens(text: String): List<String> {
        val folded = fold(text)
        val out = ArrayList<String>()
        var start = -1
        for (i in 0..folded.length) {
            if (i < folded.length && folded[i].isLetterOrDigit()) {
                if (start < 0) start = i
            } else if (start >= 0) {
                val w = folded.substring(start, i)
                start = -1
                if (w.length < 2 || w.all { it.isDigit() } || w in STOP) continue
                out += stem(w)
            }
        }
        return out
    }

    /** Single words and neighbouring pairs ("cable clips" → "cabl", "clip", "cabl clip"), as terms. */
    fun terms(text: String): List<String> {
        val t = tokens(text)
        if (t.size < 2) return t
        val out = ArrayList<String>(t.size * 2 - 1)
        out.addAll(t)
        for (i in 0 until t.size - 1) out += t[i] + " " + t[i + 1]
        return out
    }

    /** A term's slot: FNV-1a over its UTF-16 units, then mixed so the low bits are as good as the high ones. */
    fun slot(term: String): Int {
        var h = 0x811C9DC5L.toInt()
        for (c in term) {
            h = (h xor (c.code and 0xff)) * 16777619
            h = (h xor (c.code ushr 8)) * 16777619
        }
        h = h xor (h ushr 16)
        h *= 0x85EBCA6BL.toInt()
        h = h xor (h ushr 13)
        h *= 0xC2B2AE35L.toInt()
        h = h xor (h ushr 16)
        return h and MASK
    }

    /** Raw term counts of some texts (a title, each tag...), each text on its own so that no pair spans two of them. */
    fun counts(texts: Iterable<String>): SparseVector {
        val m = HashMap<Int, Float>()
        for (t in texts) for (term in terms(t)) {
            val s = slot(term)
            m[s] = (m[s] ?: 0f) + 1f
        }
        return SparseVector.of(m)
    }

    /** A tag or an interest as a key: folded, anything but letters and digits made one space ("Cable-Management" → "cable management"). */
    fun key(text: String): String {
        val f = fold(text)
        val out = StringBuilder(f.length)
        var space = false
        for (c in f) {
            if (c.isLetterOrDigit()) {
                if (space && out.isNotEmpty()) out.append(' ')
                space = false
                out.append(c)
            } else space = true
        }
        return out.toString()
    }

    /**
     * A light stemmer for English, French and German: plurals ("boxes" → "box", "chevaux" → "cheval"), -ise as -ize,
     * -ing / -ed / German -en with doubled consonants undone, a final e dropped. Both sides of a comparison go through it,
     * so it only has to be consistent, not linguistically right.
     */
    fun stem(word: String): String {
        var w = word
        if (w.length <= 3 || w.any { it.isDigit() }) return w
        w = when {
            w.endsWith("ies") && w.length > 4 -> w.dropLast(3) + "y"
            w.endsWith("eaux") -> w.dropLast(1)
            w.endsWith("aux") && w.length >= 5 -> w.dropLast(3) + "al"
            w.endsWith("sses") -> w.dropLast(2)
            w.length >= 5 && (w.endsWith("ches") || w.endsWith("shes") || w.endsWith("xes") || w.endsWith("zes")) -> w.dropLast(2)
            w.endsWith("s") && !w.endsWith("ss") && !w.endsWith("us") && !w.endsWith("is") -> w.dropLast(1)
            else -> w
        }
        for ((from, to) in IZE) if (w.endsWith(from) && w.length > from.length + 2) {
            w = w.dropLast(from.length) + to
            break
        }
        w = when {
            w.endsWith("ied") && w.length >= 5 -> w.dropLast(3) + "y"
            w.endsWith("ing") && w.length >= 6 && hasVowel(w, w.length - 3) -> undouble(w.dropLast(3))
            w.endsWith("ed") && w.length >= 5 && !w.endsWith("eed") && hasVowel(w, w.length - 2) -> undouble(w.dropLast(2))
            w.endsWith("en") && w.length >= 6 && w[w.length - 3] !in VOWELS && hasVowel(w, w.length - 2) -> undouble(w.dropLast(2))
            else -> w
        }
        while (w.length >= 4 && w.endsWith('e')) w = w.dropLast(1)
        return w
    }

    private const val VOWELS = "aeiouy"

    private fun hasVowel(w: String, end: Int): Boolean {
        for (i in 0 until end) if (w[i] in VOWELS) return true
        return false
    }

    private fun undouble(w: String): String =
        if (w.length >= 3 && w[w.length - 1] == w[w.length - 2] && w[w.length - 1] in "bdgmnprt") w.dropLast(1) else w

    private val IZE = listOf("isation" to "ization", "ising" to "izing", "iser" to "izer", "ised" to "ized", "ise" to "ize")

    private val FOLD: Map<Char, String> = HashMap<Char, String>().apply {
        fun to(to: String, from: String) {
            for (c in from) put(c, to)
        }
        to("a", "àáâãäåāăąǎ")
        to("ae", "æ")
        to("c", "çćĉċč")
        to("d", "ďđð")
        to("e", "èéêëēĕėęě")
        to("g", "ĝğġģ")
        to("h", "ĥħ")
        to("i", "ìíîïĩīĭįı")
        to("j", "ĵ")
        to("k", "ķ")
        to("l", "ĺļľŀł")
        to("n", "ñńņň")
        to("o", "òóôõöøōŏő")
        to("oe", "œ")
        to("r", "ŕŗř")
        to("s", "śŝşšș")
        to("ss", "ß")
        to("t", "ţťŧț")
        to("th", "þ")
        to("u", "ùúûüũūŭůűų")
        to("w", "ŵ")
        to("y", "ýÿŷ")
        to("z", "źżž")
    }

    /** English, French and German stop words, folded (so "für" is "fur"). */
    private val STOP: Set<String> = (
        // English
        "a an the and or but nor of for to in on at by with from as is are was were be been being it its this that these those " +
            "my your our their his her you we they he she me us them not no so if then than too very can could will would shall " +
            "should may might must just all any some more most other into onto over under up down out about also only has have had " +
            "do does did done which who whom what when where why how there here each every both few such own same off per via " +
            // French
            "le la les un une des du de et ou au aux pour par avec sans sur sous dans ce cet cette ces son sa ses mon ma mes ton ta " +
            "tes leur leurs est sont etre ete qui que quoi dont ne pas plus il elle ils elles nous vous je tu se lui en ni car donc " +
            // German
            "der die das den dem des ein eine einer eines einem einen und oder aber fur mit ohne von vom zu zum zur im am an auf aus " +
            "bei ist sind war nicht ich du er sie es wir ihr als auch nur noch wie wo was bis uber unter"
        ).split(' ').filter { it.isNotEmpty() }.toHashSet()
}

/**
 * Document frequencies, learned from the pool itself (§6.3): a word in every model says little, a rare one a lot.
 * `weight = ln((1 + N) / (1 + df)) + 1`, so a word the pool has never seen weighs the most.
 */
class Idf internal constructor(private val df: Map<Int, Int>, val docs: Int) {
    fun df(slot: Int): Int = df[slot] ?: 0

    fun weight(slot: Int): Float = (ln((1.0 + docs) / (1.0 + df(slot))) + 1.0).toFloat()

    /** TF-IDF of raw counts (`(1 + ln tf) · idf`), scaled to length 1. */
    fun vector(counts: SparseVector): SparseVector {
        if (counts.size == 0) return SparseVector.EMPTY
        val v = FloatArray(counts.size)
        var s = 0.0
        for (k in v.indices) {
            val x = ((1.0 + ln(counts.values[k].toDouble())) * weight(counts.slots[k])).toFloat()
            v[k] = x
            s += x.toDouble() * x
        }
        val n = sqrt(s).toFloat()
        if (n > 0f) for (k in v.indices) v[k] /= n
        return SparseVector(counts.slots, v)
    }

    companion object {
        val NONE = Idf(emptyMap(), 0)

        /** From each document's raw counts (only which slots it has matters). */
        fun of(docs: Collection<SparseVector>): Idf {
            val df = HashMap<Int, Int>()
            for (d in docs) for (s in d.slots) df[s] = (df[s] ?: 0) + 1
            return Idf(df, docs.size)
        }
    }
}
