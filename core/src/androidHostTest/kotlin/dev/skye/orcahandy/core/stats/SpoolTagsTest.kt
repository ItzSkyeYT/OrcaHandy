package dev.skye.orcahandy.core.stats

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SpoolTagsTest {
    @Test
    fun prusasOwnSampleTag() {
        // docs_src/sample_data/sample_tag.bin from github.com/prusa3d/OpenPrintTag (MIT, Prusa Research): a whole tag's memory.
        val memory = javaClass.getResourceAsStream("/spooltags/openprinttag-sample.bin")!!.readBytes()
        val records = SpoolTags.ndefRecords(memory)
        assertEquals(listOf(SpoolTags.OPENPRINTTAG_MIME), records.map { it.first })
        val spool = SpoolTags.read(records)!!
        assertEquals("OpenPrintTag", spool.format)
        assertEquals("Prusament", spool.brand)
        assertEquals("PLA", spool.type)
        assertEquals("PLA Galaxy Black", spool.name)
        assertEquals("3D3E3DFF", spool.color)
        assertEquals(1000, spool.netGrams)
        assertEquals(100, spool.emptySpoolGrams)
        assertEquals(1012, spool.gramsLeft)
        assertEquals(205, spool.minNozzle)
        assertEquals(220, spool.maxNozzle)
    }

    @Test
    fun anOpenSpoolTag() {
        val json = """{"protocol":"openspool","version":"1.0","type":"PETG","color_hex":"ffaabb","brand":"Generic","min_temp":"220","max_temp":"240"}"""
        val spool = SpoolTags.read(listOf("application/json" to json.toByteArray()))!!
        assertEquals("OpenSpool", spool.format)
        assertEquals("PETG", spool.type)
        assertEquals("FFAABBFF", spool.color)
        assertEquals("Generic", spool.brand)
        assertEquals(220, spool.minNozzle)
        assertNull(spool.gramsLeft)
    }

    @Test
    fun otherTagsAreNotSpools() {
        assertNull(SpoolTags.read(listOf("application/json" to """{"hello":1}""".toByteArray())))
        assertNull(SpoolTags.read(listOf("text/plain" to "hi".toByteArray())))
        assertNull(SpoolTags.read(listOf(SpoolTags.OPENPRINTTAG_MIME to byteArrayOf(0x01))))
        // A cut-off dump: no records, no exception.
        assertEquals(emptyList<Pair<String, ByteArray>>(), SpoolTags.ndefRecords(byteArrayOf(0xE1.toByte(), 0x40, 0x26, 0x01, 0x03, 0x27, 0xC2.toByte())))
    }

    @Test
    fun cborBits() {
        // A half float (transmission distance 0.2 in the sample), an indefinite map, a negative number.
        assertEquals(0.199951171875, Cbor.decode(byteArrayOf(0xF9.toByte(), 0x32, 0x66), 0).first as Double, 1e-9)
        assertEquals(mapOf(1L to 2L), Cbor.decode(byteArrayOf(0xBF.toByte(), 0x01, 0x02, 0xFF.toByte()), 0).first)
        assertEquals(-10L, Cbor.decode(byteArrayOf(0x29), 0).first)
    }

    @Test
    fun writingAnOpenPrintTagAndReadingItBack() {
        val uuid = ByteArray(16) { it.toByte() }
        val payload = SpoolTags.encodeOpenPrintTag("Polymaker", "PLA", "PolyTerra PLA", "1E90FFFF", 1000, 140, gramsLeft = 622, instanceUuid = uuid)
        val spool = SpoolTags.read(listOf(SpoolTags.OPENPRINTTAG_MIME to payload))!!
        assertEquals("Polymaker", spool.brand)
        assertEquals("PLA", spool.type)
        assertEquals("PolyTerra PLA", spool.name)
        assertEquals("1E90FFFF", spool.color)
        assertEquals(1000, spool.netGrams)
        assertEquals(140, spool.emptySpoolGrams)
        assertEquals(622, spool.gramsLeft)
        // A material OpenPrintTag has no code for goes in as its abbreviation.
        assertEquals("PLA-CF", SpoolTags.read(listOf(SpoolTags.OPENPRINTTAG_MIME to SpoolTags.encodeOpenPrintTag(null, "PLA-CF", null, null, 1000, null, 1000, uuid)))!!.type)
        // Small enough for an NTAG215 (504 bytes) with room to spare.
        assertEquals(true, payload.size < 200)
    }

    @Test
    fun writingAnOpenSpoolTagAndReadingItBack() {
        val json = SpoolTags.encodeOpenSpool("Sunlu", "PETG", "FFAABBFF", 220, 240)
        val spool = SpoolTags.read(listOf("application/json" to json.toByteArray()))!!
        assertEquals("Sunlu", spool.brand)
        assertEquals("PETG", spool.type)
        assertEquals("FFAABBFF", spool.color)
        assertEquals(240, spool.maxNozzle)
    }
}

