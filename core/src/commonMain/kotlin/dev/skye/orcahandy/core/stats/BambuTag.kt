package dev.skye.orcahandy.core.stats

import dev.skye.orcahandy.core.hex

/**
 * The tag inside a Bambu Lab roll. It isn't an NDEF tag as
 * Prusa's and the OpenSpool stickers are: a MIFARE Classic 1K, each sector locked with a key of its own made from
 * the tag's id (BambuTagKeys, Android only: an iPhone can't read MIFARE Classic). What sits where was worked out by
 * the Bambu Research Group (github.com/Bambu-Research-Group/RFID-Tag-Guide, BambuLabRfid.md). Read only.
 */
object BambuTag {
    /** The sectors with the spool's data, four blocks of 16 bytes each, the last one the sector's keys. */
    val SECTORS: IntRange = 0..4

    fun blocksOf(sector: Int): IntRange = sector * 4..sector * 4 + 2

    /** The spool in a tag's [blocks] (by number, 16 bytes each), or null when they aren't a Bambu roll's. */
    fun read(blocks: Map<Int, ByteArray>): SpoolTags.TagSpool? {
        fun block(n: Int) = blocks[n]?.takeIf { it.size == 16 }
        fun text(n: Int, from: Int = 0, until: Int = 16): String? = block(n)
            ?.copyOfRange(from, until)
            ?.takeWhile { it.toInt() != 0 }
            ?.takeIf { bytes -> bytes.all { it in 0x20..0x7E } }
            ?.joinToString("") { it.toInt().toChar().toString() }
            ?.trim()?.ifEmpty { null }
        fun number(n: Int, at: Int): Int? = block(n)?.let { (it[at].toInt() and 0xFF) or ((it[at + 1].toInt() and 0xFF) shl 8) }
        fun hex(bytes: List<Byte>) = bytes.joinToString("") { (it.toInt() and 0xFF).hex(2, upper = true) }

        val type = text(2) ?: return null
        val color = block(5)?.let { hex(it.take(4)) } ?: return null
        val grams = number(5, 4)?.takeIf { it in 50..10_000 }
        return SpoolTags.TagSpool(
            format = "Bambu Lab",
            brand = "Bambu Lab",
            type = type,
            name = text(4),
            color = color,
            netGrams = grams,
            emptySpoolGrams = null,
            // The tag doesn't say what's left: the printer works that out.
            gramsLeft = null,
            minNozzle = number(6, 10)?.takeIf { it > 0 },
            maxNozzle = number(6, 8)?.takeIf { it > 0 },
            // The roll's own id, the same on both its tags and in what the printer reports once it's in an AMS.
            spoolId = block(9)?.takeIf { id -> id.any { it.toInt() != 0 } }?.let { hex(it.toList()) },
        )
    }
}
