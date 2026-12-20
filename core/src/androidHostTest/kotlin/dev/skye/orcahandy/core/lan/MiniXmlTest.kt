package dev.skye.orcahandy.core.lan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * PrintFileDetails reads slice_info with MiniXml since 12 Dec (shared core); before, with Java's DOM. These compare
 * the two on the same bytes, whole, cut short, mutated and noisy: the plates must come out the same, or both empty.
 */
class MiniXmlTest {
    private val sample = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\r\n" +
        "<!-- Bambu Studio's slice info -->\n" +
        "<config>\n" +
        "  <header><header_item key=\"X-BBL-Client-Type\" value=\"slicer\"/><header_item key=\"X-BBL-Client-Version\" value=\"02.04.00.70\"/></header>\n" +
        "  <plate>\n" +
        "    <metadata key=\"index\" value=\"1\"/>\n" +
        "    <metadata key=\"plater_name\" value=\"Boats &amp; clips\t&#233;t&#xE9; &lt;v2&gt;\"/>\n" +
        "    <metadata key=\"prediction\" value=\"2723\"/>\n" +
        "    <metadata key='weight' value='12.34'/>\n" +
        "    <object identify_id=\"1\" name=\"3DBenchy\" skipped=\"false\"/>\n" +
        "    <filament id=\"1\" tray_info_idx=\"GFA00\" type=\"PLA\" color=\"#FF6A13\" used_m=\"3.36\" used_g=\"10.02\"/>\n" +
        "    <warning msg=\"bed_temperature_too_high_than_filament\" level=\"1\" error_code =\"1000C001\"/>\n" +
        "  </plate>\n" +
        "  <plate>\n" +
        "    <metadata key=\"index\" value=\"2\"/>\n" +
        "    <metadata key=\"plate_name\" value=\"Second &#x1F680;\"/>\n" +
        "    <![CDATA[ <ignored/> & ]]>\n" +
        "    <?bambu note?>\n" +
        "    <filament id=\"3\" type=\"PETG\" color=\"#000000FF\" used_g=\"2\"/>\n" +
        "    <filament id=\"1\" type=\"PLA\" color=\"#ffffff\" used_g=\"1\">text</filament>\n" +
        "  </plate>\n" +
        "</config>\n"

    private val bytes = sample.encodeToByteArray()

    private fun same(xml: ByteArray, what: String) {
        assertEquals(what, DomPlates.parsePlates(xml), PrintFileDetails.parsePlates(xml))
    }

    @Test
    fun theSampleReadsTheSame() {
        val plates = PrintFileDetails.parsePlates(bytes)
        assertEquals(listOf(1, 2), plates.map { it.index })
        assertEquals("Boats & clips été <v2>", plates[0].name)
        assertEquals("Second 🚀", plates[1].name)
        same(bytes, "the sample")
    }

    @Test
    fun everyTruncation() {
        for (n in 0..bytes.size) same(bytes.copyOf(n), "the first $n bytes")
    }

    @Test
    fun mutations() {
        val pieces = listOf(
            "<!-- c -->", "<!-- a -- b -->", "<!--->", "<?pi x?>", "<?xml version=\"1.0\"?>", "<?xml?>", "<![CDATA[x]]>",
            "<![CDATA[", "]]>", "&amp;", "&#65;", "&#x1F600;", "&#0;", "&#xD800;", "&bogus;", "&", "&#;", "&#x;", "<", ">",
            "\"", "'", "\r\n", "\r", "\t", "\n", " ", "<plate>", "</plate>", "<plate/>", "<metadata key=\"index\" value=\"7\"/>",
            "<filament id=\"2\" type=\"A&amp;B\" color=\"#123456\" used_g=\"3.5\"/>", " x=\"1\"", " x='2'", "x=\"3\"", "=",
            "é", "<!DOCTYPE a>", "<!ELEMENT a ANY>", "--", "/>", "</", "</config>", "<config>", "\u0001", " ",
            "<a:b c:d=\"e\"/>", "<_ok/>", "<1bad/>", "<-bad/>", "<.bad/>", " key=\"index\"", "﻿", " ",
        )
        val random = Random(20261212)
        repeat(4000) { n ->
            val text = StringBuilder(sample)
            repeat(1 + random.nextInt(3)) {
                val at = random.nextInt(text.length + 1)
                when (random.nextInt(3)) {
                    0 -> text.insert(at, pieces[random.nextInt(pieces.size)])
                    1 -> if (at < text.length) text.deleteRange(at, minOf(text.length, at + 1 + random.nextInt(6)))
                    else -> if (at < text.length) text.setCharAt(at, "<>&\"'= /!?-x1#;\n"[random.nextInt(16)])
                }
            }
            same(text.toString().encodeToByteArray(), "mutation $n: $text")
        }
    }

    @Test
    fun byteNoise() {
        val random = Random(1212)
        repeat(1500) { n ->
            val noisy = bytes.copyOf()
            repeat(1 + random.nextInt(3)) { noisy[random.nextInt(noisy.size)] = random.nextInt(256).toByte() }
            same(noisy, "noise $n: ${noisy.decodeToString()}")
        }
    }

    @Test
    fun deepNestingNeitherOverflowsNorLosesThePlate() {
        val depth = 50_000
        val xml = "<a>".repeat(depth) + "<plate><metadata key=\"index\" value=\"3\"/></plate>" + "</a>".repeat(depth)
        val plates = PrintFileDetails.parsePlates(xml.encodeToByteArray())
        assertEquals(listOf(3), plates.map { it.index })
    }

    @Test
    fun refusedLikeDomRefusedThem() {
        for (bad in listOf(
            "", "not xml", "<config>", "<config></Config>", "<a b=\"1\" b=\"2\"/>", "<a b=1/>", "<a b=\"<\"/>",
            "<!DOCTYPE x [<!ENTITY e SYSTEM \"file:///etc/passwd\">]><config/>", "<a/><b/>", "text<a/>", "<a/>text",
            " <?xml version=\"1.0\"?><a/>", "<a>&nbsp;</a>", "<a><!-- -- --></a>", "<a>]]></a>",
        )) {
            assertTrue(bad, runCatching { MiniXml.parse(bad.encodeToByteArray()) }.isFailure)
            assertTrue(bad, PrintFileDetails.parsePlates(bad.encodeToByteArray()).isEmpty())
            same(bad.encodeToByteArray(), bad)
        }
    }
}
