package dev.skye.orcahandy.core.stats

/**
 * What an empty spool weighs, by brand, for weighing a spool on a kitchen scale (#12): the most common
 * empty-spool weight of each brand's 1 kg spools in SpoolmanDB (github.com/Donkie/SpoolmanDB, MIT licence,
 * Copyright (c) 2024 Donkie), read on 11 Dec 2026. A brand not here, or a spool that isn't 1 kg, asks for the
 * empty weight.
 */
object SpoolBrands {
    val EMPTY_SPOOL_GRAMS: Map<String, Int> = linkedMapOf(
        "3D Printing Canada" to 149,
        "3D-Fuel" to 225,
        "3DHoJor" to 169,
        "3DJAKE" to 240,
        "3DO" to 220,
        "3DXTECH" to 340,
        "Abaflex" to 100,
        "add:north" to 238,
        "AmazonBasics" to 232,
        "Ambrosia" to 130,
        "AmeLeis" to 250,
        "ANYCUBIC" to 127,
        "Artillery" to 155,
        "AURAPOL" to 250,
        "AzureFilm" to 164,
        "Bambu Lab" to 250,
        "BIQU" to 250,
        "CC3D" to 180,
        "CHCKX" to 145,
        "Closin" to 146,
        "CR3D" to 231,
        "Creality" to 120,
        "Das Filament" to 214,
        "Deeplee" to 140,
        "Devil Design" to 260,
        "ELEGOO" to 154,
        "Eryone" to 187,
        "eSun" to 170,
        "Extrudr" to 260,
        "FlashForge" to 120,
        "Formfutura" to 210,
        "Fusion" to 150,
        "GEEETECH" to 180,
        "gembird" to 200,
        "GST3D" to 200,
        "Hatchbox" to 251,
        "Inland" to 150,
        "Inslogic" to 232,
        "kexcelled" to 250,
        "Kingroon" to 142,
        "L3D" to 210,
        "Landu" to 189,
        "LOVOON" to 200,
        "MarsWork" to 250,
        "Nobufil" to 234,
        "NOVTAU" to 145,
        "Numakers" to 200,
        "Overture" to 155,
        "Patron EG" to 250,
        "Polar Filament" to 190,
        "Polymaker" to 140,
        "Printed Solid" to 297,
        "Printy Please" to 190,
        "Professional LAB" to 180,
        "Protopasta" to 75,
        "Prusament" to 278,
        "QIDI Tech" to 245,
        "R3D" to 127,
        "RatRig" to 219,
        "REDLINE FILAMENT" to 155,
        "Renkforce" to 126,
        "Rosa3D" to 250,
        "Siddament" to 400,
        "SMARTFIL" to 130,
        "Snapmaker" to 154,
        "Soleyin" to 290,
        "Spectrum" to 206,
        "Sunlu" to 189,
        "TECBEARS" to 157,
        "Tinmorry" to 160,
        "UniTak3D" to 217,
        "Voolt3D" to 187,
        "VOXELPLA" to 217,
        "ZIRO 3D" to 250,
    )

    /** The brands, A to Z, for a picker. */
    val names: List<String> get() = EMPTY_SPOOL_GRAMS.keys.toList()

    /** The empty spool's weight for [brand] (case and spaces ignored), or null. */
    fun emptySpoolGrams(brand: String?): Int? {
        val wanted = brand?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
        return EMPTY_SPOOL_GRAMS.entries.firstOrNull { it.key.lowercase() == wanted }?.value
    }

    /** Filament left on a weighed spool: the scale's reading less the empty spool, never below 0. */
    fun gramsLeft(weighedGrams: Int, emptySpoolGrams: Int): Int = (weighedGrams - emptySpoolGrams).coerceAtLeast(0)
}
