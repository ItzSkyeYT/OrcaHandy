package dev.skye.orcahandy.core.taste

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Words: folding, stop words, the light stemmer, pairs, hashing, TF-IDF. */
class WordsTest {
    @Test
    fun foldsCaseAndAccents() {
        assertEquals("creme brulee", Words.fold("Crème Brûlée"))
        assertEquals("strasse", Words.fold("Straße"))
        assertEquals("boite a cables", Words.fold("Boîte à câbles"))
        // Decomposed accents (e + combining acute) fold the same.
        assertEquals("cafe", Words.fold("Café"))
    }

    @Test
    fun splitsDropsStopWordsAndBareNumbers() {
        assertEquals(listOf("holder", "steam", "deck"), Words.tokens("A holder for the Steam-Deck, 2 pieces!").take(3))
        // English, French and German stop words, numbers alone, single letters.
        assertEquals(listOf("support", "casqu"), Words.tokens("Support pour le casque"))
        assertEquals(listOf("halterung", "kabel"), Words.tokens("Halterungen für die Kabel"))
        assertTrue(Words.tokens("x 12 45").isEmpty())
        // A word with digits stays whole.
        assertEquals(listOf("m3", "screw"), Words.tokens("M3 screws"))
    }

    @Test
    fun stemsPluralsAndVerbEndingsOnly() {
        fun same(a: String, b: String) = assertEquals(Words.stem(a), Words.stem(b), "$a ~ $b")
        same("boxes", "box")
        same("watches", "watch")
        same("cases", "case")
        same("accessories", "accessory")
        same("printed", "print")
        same("printing", "print")
        same("cutting", "cut")
        same("organisers", "organizer")
        same("organising", "organize")
        same("plates", "plate")
        same("chevaux", "cheval")
        same("boites", "boite")
        same("halterungen", "halterung")
        // Not over-eager: these keep their own stems.
        assertEquals("string", Words.stem("string"))
        assertEquals("spring", Words.stem("spring"))
        assertEquals("glass", Words.stem("glasses"))
        assertEquals("screen", Words.stem("screens"))
        assertFalse(Words.stem("printer") == Words.stem("print"))
    }

    @Test
    fun pairsDoNotSpanTexts() {
        assertEquals(listOf("cabl", "clip", "cabl clip"), Words.terms("Cable clips"))
        val c = Words.counts(listOf("cable", "clip"))
        assertEquals(2, c.size) // "cabl" and "clip", no "cabl clip": they were two tags
        val both = Words.counts(listOf("cable clip"))
        assertEquals(3, both.size)
    }

    @Test
    fun slotsAreStableAndInRange() {
        assertEquals(Words.slot("cabl clip"), Words.slot("cabl clip"))
        for (t in listOf("a", "cabl", "steam deck", "日本", "x".repeat(200))) {
            val s = Words.slot(t)
            assertTrue(s in 0 until Words.SLOTS)
        }
        // Different terms usually land apart.
        val slots = (0 until 2000).map { Words.slot("term$it") }.toSet()
        assertTrue(slots.size > 1980, "collisions: ${2000 - slots.size}")
    }

    @Test
    fun tfIdfWeighsRareWordsMore() {
        val docs = listOf("cable clip", "cable organizer", "cable tray", "dragon figure").map { Words.counts(listOf(it)) }
        val idf = Idf.of(docs)
        assertEquals(4, idf.docs)
        val cable = Words.slot("cabl")
        val dragon = Words.slot("dragon")
        assertEquals(3, idf.df(cable))
        assertEquals(1, idf.df(dragon))
        assertTrue(idf.weight(dragon) > idf.weight(cable))
        // Unit length, and a rare shared word means more than a common one.
        val v = idf.vector(Words.counts(listOf("cable dragon")))
        assertTrue(abs(v.norm() - 1f) < 1e-5f)
        val a = idf.vector(Words.counts(listOf("cable clip")))
        val b = idf.vector(Words.counts(listOf("cable tray")))
        val c = idf.vector(Words.counts(listOf("dragon clip")))
        assertTrue(a.dot(c) > a.dot(b), "clip (rare) shared beats cable (common) shared")
        // Sparse and dense dots agree.
        val dense = FloatArray(Words.SLOTS)
        for (k in b.slots.indices) dense[b.slots[k]] = b.values[k]
        assertTrue(abs(a.dot(b) - a.dot(dense)) < 1e-6f)
    }

    @Test
    fun keysForTagsAndInterests() {
        assertEquals("cable management", Words.key("  Cable-Management "))
        assertEquals("cable management", Words.key("#cable_management"))
        assertEquals("", Words.key("!!!"))
    }
}
