package dev.skye.orcahandy.core.sources.makerworld

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A model's description drawn as the site shows it. */
class MwRichTest {
    private fun answer(name: String) = assertNotNull(javaClass.getResource("/makerworld/$name")).readText()

    @Test
    fun theF14sDescriptionKeepsItsPicturesBoxesListsAndLinks() {
        // Maker 01's F-14 Tomcat (3557161), as MakerWorld sends it.
        val blocks = MwRich.parse(answer("summary-f14.html"))
        val boxes = blocks.filterIsInstance<MwBlock.Box>()
        assertEquals(listOf("boost", "commercial"), boxes.map { it.kind })
        assertEquals("Membership", boxes[1].title)
        assertEquals("Visit this page for commercial licence.", boxes[1].text)
        // Bold inside a paragraph.
        val first = blocks.filterIsInstance<MwBlock.Text>().first()
        assertEquals("Legendary Grumman F-14 Tomcat", MwRich.plain(first.spans))
        assertTrue(first.spans.any { it.bold && it.text == "Grumman F-14 Tomcat" })
        // The two lists, the second of six features.
        val lists = blocks.filterIsInstance<MwBlock.Bullets>()
        assertEquals(2, lists.size)
        assertEquals(6, lists[1].items.size)
        assertEquals("1:100 scale.", MwRich.plain(lists[1].items.last()))
        // Headings.
        assertTrue(blocks.any { it is MwBlock.Text && it.heading == 4 && MwRich.plain(it.spans) == "Master Collection:" })
        // The "Master Collection" grid: two rows of four pictures, each linking to its model.
        val table = blocks.filterIsInstance<MwBlock.Table>().single()
        assertEquals(listOf(4, 4), table.rows.map { it.size })
        val a10 = table.rows[0][0].pictures.single()
        assertTrue(a10.url.endsWith("f03314fc-dc9d-4e2c-8b36-cded4a8053df.jpeg"))
        assertEquals(1784801L, MwRich.modelId(a10.link!!))
        // The website link at the end, clickable.
        val website = blocks.filterIsInstance<MwBlock.Text>().last()
        assertEquals("https://maker01.example/", website.spans.single().link)
        assertEquals("www.maker01.example", website.spans.single().text)
        // The designer's blank lines are gaps, never two in a row nor at the end.
        assertTrue(blocks.zipWithNext().none { (a, b) -> a == MwBlock.Gap && b == MwBlock.Gap })
        assertTrue(blocks.last() != MwBlock.Gap)
        // Nothing run together as in the plain text ("MembershipVisit").
        assertTrue(blocks.filterIsInstance<MwBlock.Text>().none { "MembershipVisit" in MwRich.plain(it.spans) })
    }

    @Test
    fun smallCases() {
        assertEquals(listOf(MwBlock.Text(listOf(MwSpan("a b")))), MwRich.parse("<p>a\n   b</p>"))
        // A line break stays a line break; entities are read.
        assertEquals("one\ntwo & three", MwRich.plain((MwRich.parse("<p>one<br>two &amp; three</p>").single() as MwBlock.Text).spans))
        // A lone picture, linked.
        assertEquals(
            listOf(MwBlock.Picture("https://x/y.jpg", "https://makerworld.com/en/models/12")),
            MwRich.parse("""<p><a href="https://makerworld.com/en/models/12"><img src="https://x/y.jpg"></a></p>"""),
        )
        // Numbered lists, italics.
        val ol = MwRich.parse("<ol><li><em>first</em></li><li>second</li></ol>").single() as MwBlock.Bullets
        assertTrue(ol.numbered)
        assertTrue(ol.items[0].single().italic)
        // A one-column table is just its contents.
        assertEquals(listOf(MwBlock.Text(listOf(MwSpan("solo")))), MwRich.parse("<table><tr><td>solo</td></tr></table>"))
        // Plain text without tags, and broken HTML, never throw.
        assertEquals(listOf(MwBlock.Text(listOf(MwSpan("just text")))), MwRich.parse("just text"))
        MwRich.parse("<p><strong>never closed <a href=\"https://x\">link")
    }

    @Test
    fun modelLinks() {
        assertEquals(1784801L, MwRich.modelId("https://makerworld.com/en/models/1784801-a-10-thunderbolt-ii-display-model"))
        assertEquals(12L, MwRich.modelId("https://makerworld.com/models/12#profileId-3"))
        assertNull(MwRich.modelId("https://www.printables.com/model/992742-f-117-display-model"))
        assertNull(MwRich.modelId("https://maker01.example/"))
    }
}
