package dev.skye.orcahandy.core.sources.makerworld

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Made-up answers in MakerWorld's own shapes (as probed signed out, 15 Dec). */
class MakerWorldJsonTest {
    private val creator = """{"uid": 123, "name": "Someone", "avatar": "https://makerworld.bblmw.com/u/a.png", "fanCount": 9}"""

    @Test
    fun aSearchPage() {
        val text = """{"total": 2150, "hits": [
            {"id": 1001, "title": "Filament clip", "titleTranslated": "", "cover": "https://makerworld.bblmw.com/c.gif",
             "coverPortrait": "https://makerworld.bblmw.com/p.jpg", "likeCount": 5446, "downloadCount": 19728, "printCount": 16141,
             "collectionCount": 23961, "boostCnt": 2060, "designCreator": $creator, "nsfw": false, "is_printable": true,
             "isStaffPicked": true, "license": "BY-NC-SA", "tags": ["clip", "p2s"], "something": {"new": [1, 2]}},
            {"id": 1002, "title": "   ", "cover": "x"},
            {"title": "no id"},
            {"id": "1003", "title": "Text id, no cover", "likeCount": "12"}
        ], "suggest": [], "searchSessionId": "s"}"""
        val page = MakerWorldJson.page(text)
        assertEquals(2150, page.total)
        assertEquals(listOf(1001L, 1003L), page.cards.map { it.id })
        val c = page.cards[0]
        assertEquals("Filament clip", c.title)
        assertEquals("https://makerworld.bblmw.com/p.jpg", c.picture)
        assertEquals("Someone", c.designer?.name)
        assertEquals(5446, c.likes)
        assertEquals(2060, c.boosts)
        assertTrue(c.staffPick)
        assertFalse(c.nsfw)
        assertEquals(listOf("clip", "p2s"), c.tags)
        assertEquals(12, page.cards[1].likes)
        assertNull(page.cards[1].picture)
    }

    @Test
    fun forYouAndStaffPicksWrapTheDesign() {
        val text = """{"hits": [{"key": "k", "type": 1, "design": {"id": 7, "title": "Wrapped", "cover": "https://x/c.jpg", "isPrintable": false}}],
            "seed": 1, "surplus": 0}"""
        val c = MakerWorldJson.page(text).cards.single()
        assertEquals("Wrapped", c.title)
        assertFalse(c.printable)
    }

    @Test
    fun theCoverComesFirstOnAModelPageUnlessTheGalleryHasIt() {
        fun page(cover: String) = """{"id": 7, "title": "Silk", "designCreator": $creator, "cover": "$cover",
            "designExtension": {"design_pictures": [{"url": "https://x/a.jpg"}, {"url": "https://x/b.jpg"}]}}"""
        assertEquals(listOf("https://x/c.jpg", "https://x/a.jpg", "https://x/b.jpg"), MakerWorldJson.model(page("https://x/c.jpg"))!!.pictures)
        // The same picture asked at another size isn't shown twice.
        assertEquals(listOf("https://x/a.jpg", "https://x/b.jpg"), MakerWorldJson.model(page("https://x/a.jpg?x-oss-process=image/resize,w_400"))!!.pictures)
    }

    @Test
    fun aModelPage() {
        val text = """{"id": 1283144, "title": "A box", "summary": "<p>First <strong>line</strong>.</p><p>Second &amp; last<br>line</p><ul><li>one</li></ul>",
            "designCreator": $creator, "likeCount": 3, "categories": [{"id": 900, "name": "3D Printer"}],
            "designExtension": {"design_pictures": [{"name": "a.jpg", "url": "https://x/a.jpg"}, {"name": "b.jpg", "url": "https://x/b.jpg"}]},
            "instances": [
              {"id": 2810853, "title": "Scaled Down Version", "prediction": 7995, "weight": 33, "needAms": false, "materialColorCnt": 1,
               "instanceFilaments": [{"type": "PLA", "color": "#515151", "usedM": "10.60", "usedG": "33"}],
               "ratingScoreTotal": 10, "ratingCount": 2, "downloadCount": 799, "printCount": 33, "isDefault": true,
               "cover": "https://x/i.jpg", "pictures": [{"url": "https://x/i.jpg"}],
               "extention": {"modelInfo": {"compatibility": {"devModelName": "N7", "devProductName": "P2S", "nozzleDiameter": 0.4},
                 "otherCompatibility": [{"devModelName": "C12"}], "plates": [{"index": 1}, {"index": 2}]}}},
              {"id": 2, "title": "", "extention": {}}
            ]}"""
        val m = MakerWorldJson.model(text)!!
        assertEquals("A box", m.card.title)
        assertEquals("First line.\nSecond & last\nline\n• one", m.summary)
        assertEquals(listOf("https://x/a.jpg", "https://x/b.jpg"), m.pictures)
        assertEquals(listOf("3D Printer"), m.categories)
        val p = m.profiles[0]
        assertEquals(7995L, p.seconds)
        assertEquals(33.0, p.grams)
        assertEquals(2, p.plates)
        assertEquals("P2S", p.printer)
        assertTrue(p.madeFor("N7"))
        assertTrue(p.suits("C12"))
        assertFalse(p.suits("N1"))
        assertEquals(5.0, p.rating)
        assertEquals(listOf(MwFilament("PLA", "#515151", 33.0)), p.filaments)
        assertTrue(p.isDefault)
        assertEquals("Profile", m.profiles[1].title)
        assertNull(m.profiles[1].rating)
    }

    @Test
    fun categoriesAndNonsense() {
        val cats = MakerWorldJson.categories("""[{"id": 100, "name": "Toys", "picUrl": "https://x/t.png", "children": [{"id": 101, "name": "Puzzles"}, {"name": "no id"}]}, {"id": 200}]""")
        assertEquals(1, cats.size)
        assertEquals(listOf("Puzzles"), cats[0].children.map { it.name })
        assertEquals(emptyList(), MakerWorldJson.page("<html>Just a moment...</html>").cards)
        assertNull(MakerWorldJson.pageOrNull("<html>Just a moment...</html>"))
        assertNull(MakerWorldJson.pageOrNull("""{"code": 1, "error": "nope"}"""))
        // The end of a list: no hits, still a list.
        assertEquals(MwPage(emptyList(), 755), MakerWorldJson.pageOrNull("""{"total": 755, "hits": []}"""))
        assertNull(MakerWorldJson.model("""{"id": 1}"""))
        assertEquals(emptyList(), MakerWorldJson.categories("nope"))
        // As MakerWorld answers it: one nameless root.
        val root = MakerWorldJson.categories("""{"id": 0, "name": "", "slug": "", "children": [{"id": 100, "name": "Art"}, {"id": 400, "name": "Household"}]}""")
        assertEquals(listOf("Art", "Household"), root.map { it.name })
    }

    @Test
    fun comments() {
        val c = MakerWorldJson.comments("""{"total": 48, "commentCount": 76, "hits": [
            {"type": 1, "comment": {"id": 9, "content": "Thanks!\nGreat model", "createTime": "2025-11-05T08:26:02Z", "likeCount": 14, "replyCount": 1,
              "images": ["https://makerworld.bblmw.com/c/1.jpg"], "user": {"uid": 2, "name": "JJ", "avatar": "https://public-cdn.bblmw.com/a.jpg"}}},
            {"type": 2, "ratingItem": {"id": 10, "content": "Printed fine", "score": 5, "images": [], "user": {"name": "Ann"}}},
            {"type": 1, "comment": {"id": 11, "content": "  ", "images": []}}
        ]}""")!!
        assertEquals(76, c.total)
        assertEquals(listOf(9L, 10L), c.comments.map { it.id })
        assertEquals("Thanks!\nGreat model", c.comments[0].text)
        assertEquals(listOf("https://makerworld.bblmw.com/c/1.jpg"), c.comments[0].pictures)
        assertEquals(5, c.comments[1].stars)
        assertNull(MakerWorldJson.comments("<html>"))
    }

    @Test
    fun theSitesHomeTabs() {
        val navs = MakerWorldJson.navs("""{"navs": [{"name": "Following", "key": "Following", "type": 3}, {"name": "For You", "key": "Foryou"},
            {"name": "Trending", "key": "Trending"}, {"name": "\ud83c\udf84Christmas", "key": "CRT2026113001558:PLM2026113004013", "type": 2},
            {"name": "Household", "key": "category_400"}, {"name": "", "key": "x"}]}""")
        assertEquals(5, navs.size)
        assertEquals(listOf("\uD83C\uDF84Christmas"), navs.filter { it.isEvent }.map { it.name })
        assertEquals(
            "https://api.bambulab.com/v1/search-service/select/design/nav?navKey=CRT2026113001558%3APLM2026113004013&offset=0&limit=20",
            MakerWorldApi.nav(navs.first { it.isEvent }.key),
        )
    }

    @Test
    fun addresses() {
        assertEquals(
            "https://api.bambulab.com/v1/search-service/select/design2?keyword=filament%20clip%20%C3%A9&orderBy=score&designType=0&offset=20&limit=20&devModelNames=N7",
            MakerWorldApi.search("filament clip é", offset = 20, printerCode = "N7"),
        )
        assertEquals("https://api.bambulab.com/v1/search-service/select/design/nav?navKey=category_100&offset=0&limit=20", MakerWorldApi.nav("category_100"))
        assertEquals("/api/v1/design-service/instance/42/f3mf?type=download", MakerWorldApi.threeMf(42))
        assertEquals("https://api.bambulab.com/v1/design-service/published/3614949154/design?offset=20&limit=20", MakerWorldApi.designer(3614949154, 20))
        assertEquals("https://api.bambulab.com/v1/search-service/select/design2?orderBy=newUploads&designType=0&offset=0&limit=20", MakerWorldApi.newest())
        assertEquals("N7", BambuPrinterCodes.codeOf("p2s"))
    }

    @Test
    fun linksFromOtherApps() {
        // Model pages, with or without a language, a name after the id, a query and a profile.
        assertEquals(1283144L to null, MakerWorldLinks.modelOf("https://makerworld.com/en/models/1283144"))
        assertEquals(1283144L to null, MakerWorldLinks.modelOf("https://makerworld.com/models/1283144"))
        assertEquals(1283144L to 1310066L, MakerWorldLinks.modelOf("https://www.makerworld.com/de/models/1283144-laying-whippet-statue?from=search#profileId-1310066"))
        assertEquals(5L to null, MakerWorldLinks.modelOf("http://MakerWorld.com/pt-BR/models/5/"))
        assertEquals(7L to 9L, MakerWorldLinks.modelOf("  https://makerworld.com/zh/models/7#profileId-9  "))
        // Other pages of the site: no model, but still MakerWorld (they open on the website in the tab).
        for (page in listOf("https://makerworld.com/en", "https://makerworld.com/en/@someone", "https://makerworld.com/en/collections/12-models",
            "https://makerworld.com/en/models/abc", "https://makerworld.com/en/models/12abc", "https://makerworld.com/en/models/")) {
            assertNull(MakerWorldLinks.modelOf(page), page)
            assertTrue(MakerWorldLinks.isMakerWorld(page), page)
        }
        // Not MakerWorld at all.
        for (other in listOf("https://makerworld.com.evil.example/en/models/1", "https://example.com/makerworld.com/en/models/1",
            "https://makerworld.community/en/models/1", "ftp://makerworld.com/en/models/1", "makerworld.com/en/models/1", "")) {
            assertNull(MakerWorldLinks.modelOf(other), other)
            assertFalse(MakerWorldLinks.isMakerWorld(other), other)
        }
        // A link shared inside a sentence.
        assertEquals(
            "https://makerworld.com/en/models/1283144-whippet#profileId-12",
            MakerWorldLinks.find("Look at this (https://makerworld.com/en/models/1283144-whippet#profileId-12). Nice!"),
        )
        assertEquals("https://www.makerworld.com/en", MakerWorldLinks.find("Shared from MakerWorld:\nhttps://www.makerworld.com/en"))
        assertNull(MakerWorldLinks.find("see makerworld.com or https://makerworld.community/x"))
        assertNull(MakerWorldLinks.find("no link here"))
        // The site's own address for a model reads back.
        assertEquals(42L to 7L, MakerWorldLinks.modelOf(MakerWorldApi.website(42, 7)))
    }
}
