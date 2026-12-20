package dev.skye.orcahandy.core.sources.makerworld

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * MakerWorld's own answers as they came on 16 Dec 2026 (public, signed out, people made up, `resources/makerworld/`),
 * read as the app reads them: a change in their shape shows here, not first on a phone.
 */
class MakerWorldRealAnswersTest {
    private fun answer(name: String) = assertNotNull(javaClass.getResource("/makerworld/$name")).readText()

    @Test
    fun aSearch() {
        val page = MakerWorldJson.page(answer("search-cable-clip.json"))
        assertEquals(3, page.cards.size)
        page.cards.forEach { c ->
            assertTrue(c.id > 0 && c.title.isNotBlank(), "a card with an id and a title: $c")
            assertNotNull(c.picture, "a card with a picture: ${c.title}")
            assertNotNull(c.designer, "a card with its designer: ${c.title}")
        }
    }

    @Test
    fun staffPicksWrapEachCard() {
        val page = MakerWorldJson.page(answer("staffpick.json"))
        assertEquals(2, page.cards.size)
        assertTrue(page.cards.all { it.id > 0 && it.title.isNotBlank() })
    }

    @Test
    fun aModelPageWithItsCoverFirst() {
        val m = assertNotNull(MakerWorldJson.model(answer("model-1283144.json")))
        assertEquals(1283144L, m.card.id)
        assertEquals("Bambu AMS 2 Pro CAD Model (.stp file)", m.card.title)
        // coverUrl, the whole cover (not the card's 3:4 crop), then the 3 gallery pictures.
        assertEquals(4, m.pictures.size)
        assertTrue(m.pictures.first().contains("2025-04-03_46942b6998"), m.pictures.first())
        assertEquals(1, m.profiles.size)
        assertTrue(m.profiles.first().id > 0)
    }

    @Test
    fun comments() {
        val c = assertNotNull(MakerWorldJson.comments(answer("comments-1283144.json")))
        assertEquals(3, c.comments.size)
        // commentCount (76, replies too, as MakerWorld's page says), not total (48, the items one can page through).
        assertEquals(76, c.total)
    }
}
