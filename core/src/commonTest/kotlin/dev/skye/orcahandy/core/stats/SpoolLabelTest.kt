package dev.skye.orcahandy.core.stats

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SpoolLabelTest {
    @Test
    fun aLabelsBrandMaterialAndWeight() {
        val guess = SpoolLabel.read("Polymaker\nPolyTerra™ PLA\nCharcoal Black\n1.75 mm  ±0.03 mm\nNet Weight: 1kg")
        assertEquals("Polymaker", guess.brand)
        assertEquals("PLA", guess.material)
        assertEquals(1000, guess.netGrams)
    }

    @Test
    fun theLongerMaterialWinsAndWeightsInGrams() {
        assertEquals("PLA-CF", SpoolLabel.read("eSUN ePLA-CF? no: eSun PLA-CF Carbon Fibre 750g").material)
        assertEquals("PETG", SpoolLabel.read("SUNLU PETG 1KG").material)
        assertEquals("PLA-CF", SpoolLabel.read("eSun PLA CF 1kg").material)
        assertEquals(750, SpoolLabel.read("Prusament PETG 750 g").netGrams)
        assertEquals(500, SpoolLabel.read("0,5 kg").netGrams)
        // A diameter or a temperature is no weight.
        assertNull(SpoolLabel.read("1.75mm 200-230°C").netGrams)
    }

    @Test
    fun theNetWeightWinsOverTheSpoolsOrTheGrossWeight() {
        assertEquals(1000, SpoolLabel.read("SUNLU PLA+\nSpool weight: 145g\nNet weight: 1kg").netGrams)
        assertEquals(1000, SpoolLabel.read("Gross weight 1.25kg  N.W. 1kg").netGrams)
        assertEquals(1000, SpoolLabel.read("G.W.: 1.3 KG\nNW: 1 KG").netGrams)
        assertEquals(750, SpoolLabel.read("Empty spool 200 g  Filament 750 g").netGrams)
        assertEquals(1000, SpoolLabel.read("Weight per spool: 1kg").netGrams)
        // No word says which: the first weight, as before.
        assertEquals(1000, SpoolLabel.read("ELEGOO PLA 1kg 1.75mm").netGrams)
    }

    @Test
    fun aOneReadAsALetterIsStillOneKilo() {
        // Text recognition often reads "1KG" as "IKG" or "lkg".
        assertEquals(1000, SpoolLabel.read("SUNLU PETG IKG").netGrams)
        assertEquals(1000, SpoolLabel.read("Net weight: l kg").netGrams)
        // A word ending in I or l before "kg" stays a word.
        assertNull(SpoolLabel.read("NIL KG").netGrams)
    }

    @Test
    fun brandsAreWholeWords() {
        assertEquals("Sunlu", SpoolLabel.read("SUNLU PLA+ 1kg").brand)
        assertEquals("PLA", SpoolLabel.read("SUNLU PLA+ 1kg").material)
        assertTrue(SpoolLabel.read("nothing useful here").empty)
        // A two-word brand read without its space (or with a hyphen) is still that brand.
        assertEquals("Bambu Lab", SpoolLabel.read("BambuLab PLA Basic 1kg").brand)
        assertEquals("Bambu Lab", SpoolLabel.read("BAMBU-LAB PETG HF").brand)
    }
}
