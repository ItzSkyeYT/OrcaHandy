package dev.skye.orcahandy.core.sources.makerworld

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A designer's page: their profile, posts, public collections and what their page on makerworld.com says, read from
 * MakerWorld's answers of 17 Dec 2026 (public, cut down, people made up, `resources/makerworld/`), and the follow call.
 */
class MakerWorldDesignerTest {
    private fun answer(name: String) = assertNotNull(javaClass.getResource("/makerworld/$name")).readText()

    @Test
    fun aProfile() {
        val p = assertNotNull(MakerWorldJson.designerProfile(answer("designer-profile-9000000001.json")))
        assertEquals(9000000001L, p.uid)
        assertEquals("Maker 01", p.name)
        assertEquals("maker01", p.handle)
        assertEquals(14, p.level)
        assertEquals(3202, p.followers)
        assertEquals(0, p.following)
        assertEquals(15307, p.likes)
        assertEquals(28, p.models)
        assertEquals(2, p.collections)
        assertEquals("Official Maker 01 website:\nhttps://maker01.example/", p.bio)
        assertEquals(listOf("https://maker01.example/", "https://social.example/maker01/"), p.links)
        assertTrue(p.banner!!.startsWith("https://makerworld.bblmw.com/makerworld/background/9000000001/"), p.banner)
        assertEquals("https://example.invalid/avatar/01.png", p.avatar)
        assertEquals(listOf("MakerWorld Guardian", "Featured Creator", "Popular Creator"), p.badges.map { it.title })
        assertEquals("More than 1,000 followers.", p.badges[2].about)
        assertTrue(p.badges.all { it.icon?.startsWith("https://makerworld.bblmw.com/") == true })
        assertEquals(listOf(3557161L, 817692L, 684549L, 1784801L, 1536330L, 2075596L, 1842289L, 687695L), p.pinned)
        // Read signed out: never followed, whatever the truth.
        assertFalse(p.followed)
        assertFalse(p.certified)
    }

    @Test
    fun aProfileLeniently() {
        // MakerWorld's default banner is no banner; a bio only in translation; missing counts are 0; no uid, no profile.
        val p = assertNotNull(
            MakerWorldJson.designerProfile(
                """{"uid":"42","name":" ","handle":"@someone","personal":{"backgroundUrl":"https://public-cdn.bblmw.com/default/background.png",""" +
                    """"bio":"Hola","bioTranslated":"Hello","links":["https://a.example/","javascript:alert(1)","https://a.example/"],"pinnedDesigns":[5,"6",0]},""" +
                    """"badges":[{"id":1},{"title":"Featured Creator","description":"Earn this badge when…"}],"certificated":true,"isFollowed":true}""",
            ),
        )
        assertEquals(42L, p.uid)
        assertEquals("someone", p.name)
        assertEquals("someone", p.handle)
        assertNull(p.banner)
        assertNull(p.level)
        assertEquals("Hello", p.bio)
        assertEquals(listOf("https://a.example/"), p.links)
        assertEquals(listOf(5L, 6L), p.pinned)
        assertEquals(listOf("Featured Creator"), p.badges.map { it.title })
        assertEquals("Earn this badge when…", p.badges.single().about)
        assertEquals(0, p.followers)
        assertNull(p.models)
        assertTrue(p.certified)
        assertTrue(p.followed)
        assertNull(MakerWorldJson.designerProfile("""{"name":"No uid"}"""))
        assertNull(MakerWorldJson.designerProfile("<html>Just a moment...</html>"))
    }

    @Test
    fun postsSharingModels() {
        val page = assertNotNull(MakerWorldJson.posts(answer("posts-9000000001.json")))
        assertEquals(6, page.total)
        assertEquals(false, page.more)
        assertEquals(2, page.posts.size)
        val first = page.posts.first()
        assertEquals(1921028L, first.id)
        assertEquals("Check out my latest 3D model of F-14 Tomcat", first.text)
        assertEquals("Maker 01", first.name)
        assertEquals("maker01", first.handle)
        assertEquals(9000000001L, first.uid)
        assertEquals("2026-11-06T20:05:42+08:00", first.time)
        assertTrue(first.pictures.isEmpty())
        // The model it shares, as a card that opens its page.
        val m = assertNotNull(first.model)
        assertEquals(3557161L, m.id)
        assertEquals("F-14 Tomcat Display Model", m.title)
        assertNotNull(m.picture)
        assertEquals(9000000001L, m.designer?.uid)
        // The next one: its words, likes and comments.
        assertEquals("Hi there, I would like to present my latest planter for succulent plants.", page.posts[1].text)
        assertEquals(2, page.posts[1].likes)
        assertEquals(1, page.posts[1].comments)
    }

    @Test
    fun postsWithPictures() {
        val page = assertNotNull(MakerWorldJson.posts(answer("posts-9000000002.json")))
        assertEquals(2, page.posts.size)
        assertEquals(true, page.more)
        page.posts.forEach { p ->
            assertEquals(1, p.pictures.size)
            assertTrue(p.pictures.single().startsWith("https://makerworld.bblmw.com/makerworld/post/user/"), p.pictures.single())
            assertNull(p.model)
        }
        assertEquals("Do you like my new Christmas logo?", page.posts.first().text)
    }

    @Test
    fun aPostWithTagsAndAModelItPointsTo() {
        val p = assertNotNull(MakerWorldJson.posts(answer("posts-900000003.json"))).posts.single()
        // Tags and line breaks as typed; the model from relatedDesign (designId is 0).
        assertEquals(
            "New models added, including one for the Vivint Doorbell Camera Pro (Gen 2)!\n I can add more upon request as well.\n" +
                "#MWPrintmas2026 #3Dprinting #Weekly Roundup",
            p.text,
        )
        assertEquals(3776036L, p.model?.id)
        assertEquals("Christmas Tree Cake Ring Doorbell Cover", p.model?.title)
        assertTrue(p.model?.portrait == true)
    }

    @Test
    fun postWords() {
        assertEquals("Hello @someone #P2S", MakerWorldJson.postText("""{"content":[{"type":"text","text":"Hello "},{"type":"at","id":"7","text":"@someone"},{"type":"text","text":" "},{"type":"tag","text":"#P2S"}]}"""))
        assertEquals("a\n\nb", MakerWorldJson.postText("""{"content":[{"type":"text","text":"a"},{"type":"text","text":"\n"},{"type":"text","text":"\n"},{"type":"text","text":"\n"},{"type":"text","text":"\n"},{"type":"text","text":"b"}]}"""))
        // Plain words, or something that isn't the pieces list, are taken as they are.
        assertEquals("Just words", MakerWorldJson.postText("  Just words "))
        assertEquals("{not json", MakerWorldJson.postText("{not json"))
        assertEquals("", MakerWorldJson.postText("""{"other":1}"""))
    }

    @Test
    fun postsLeniently() {
        // Nothing to show: left out. A share of another post shows that post's words. Not a list: null.
        val page = assertNotNull(
            MakerWorldJson.posts(
                """{"hits":[{"id":"1-5","post":{"post":{"id":5,"content":"","images":[],"videos":[],"fileVideos":[]}}},""" +
                    """{"id":"1-6","post":{"post":{"id":6,"content":"","refRootPost":{"post":{"content":"Theirs","images":["https://makerworld.bblmw.com/p.jpg"]}}}}},""" +
                    """{"id":"1-7","post":{"post":{"content":"Only a video","fileVideos":["https://makerworld.bblmw.com/v.mp4"]}}}]}""",
            ),
        )
        assertEquals(listOf(6L, 7L), page.posts.map { it.id })
        // The next page starts after all three MakerWorld sent, the one left out too.
        assertEquals(3, page.read)
        assertEquals("Theirs", page.posts[0].text)
        assertEquals(1, page.posts[0].pictures.size)
        assertEquals("Someone", page.posts[0].name)
        assertEquals(1, page.posts[1].videos)
        assertNull(page.total)
        assertNull(MakerWorldJson.posts("""{"total":0}"""))
    }

    @Test
    fun publicCollections() {
        val list = assertNotNull(MakerWorldJson.siteCollections(answer("designer-collections-maker01.json")))
        assertEquals(listOf("To print", "Kitty Garden"), list.map { it.title })
        val toPrint = list[0]
        assertEquals(24572928L, toPrint.id)
        assertEquals(2, toPrint.models)
        assertEquals(1, toPrint.likes)
        assertNull(toPrint.cover)
        assertEquals(2, toPrint.pictures.size)
        // No cover of its own: its first model's picture.
        assertEquals(toPrint.pictures.first(), toPrint.picture)
        val kitty = list[1]
        assertEquals(3, kitty.models)
        assertEquals(22, kitty.likes)
        assertTrue(kitty.cover!!.contains("/collection/"))
        assertEquals(kitty.cover, kitty.picture)
        assertEquals("A world of small, cute cats. Adorable diorama collection.", kitty.about)
        // The page's own __NEXT_DATA__ (props.pageProps) reads the same; a page without the list says nothing.
        assertEquals(2, MakerWorldJson.siteCollections("""{"props":{"pageProps":${answer("designer-collections-maker01.json").substringAfter("\"pageProps\":").dropLast(1)}}}""")?.size)
        assertNull(MakerWorldJson.siteCollections("""{"pageProps":{"__N_REDIRECT":"/en"}}"""))
        assertEquals(emptyList<MwPublicCollection>(), MakerWorldJson.siteCollections("""{"pageProps":{"favoritesList":[]}}"""))
    }

    @Test
    fun theirPageOnTheSite() {
        val s = assertNotNull(MakerWorldJson.siteProfile(answer("designer-page-maker01.json")))
        assertEquals(true, s.followed)
        assertEquals(3202, s.followers)
        assertFalse(s.self)
        assertEquals(listOf(3557161L, 817692L, 684549L), s.pinned.map { it.id })
        assertTrue(s.pinned.all { it.picture != null && it.designer?.name == "Maker 01" })
        // Signed out of the page: no follow state, the pinned models all the same.
        val out = assertNotNull(MakerWorldJson.siteProfile("""{"pageProps":{"pinnedDesigns":[]}}"""))
        assertNull(out.followed)
        assertNull(MakerWorldJson.siteProfile("""{"pageProps":{}}"""))
        assertNull(MakerWorldJson.siteProfile("not json"))
    }

    @Test
    fun pinnedFirst() {
        fun card(id: Long) = MwCard(id, "Model $id", null, false, null, 0, 0, 0, 0, 0, false, true, false, emptyList(), null)
        val all = listOf(card(1), card(2), card(3), card(4), card(5))
        // The designer's order, then the rest without them; a pinned model only the site's list has comes from it.
        val (pinned, rest) = MwPinned.split(listOf(4, 9, 2), listOf(card(9)), all)
        assertEquals(listOf(4L, 9L, 2L), pinned.map { it.id })
        assertEquals(listOf(1L, 3L, 5L), rest.map { it.id })
        // Pinned ids not read yet (no site list): only those already in the list.
        assertEquals(listOf(4L) to listOf(1L, 2L, 3L, 5L), MwPinned.split(listOf(4, 8), null, all).let { (a, b) -> a.map { it.id } to b.map { it.id } })
        // No ids: the site's own order.
        assertEquals(listOf(3L, 1L), MwPinned.split(emptyList(), listOf(card(3), card(1)), all).first.map { it.id })
        assertEquals(emptyList<MwCard>() to all, MwPinned.split(emptyList(), null, all))
    }

    @Test
    fun addresses() {
        assertEquals("https://api.bambulab.com/v1/design-user-service/user/profile/9000000001", MakerWorldApi.designerProfile(9000000001))
        assertEquals("https://api.bambulab.com/v1/community-service/user/9000000001/post?offset=20&limit=20", MakerWorldApi.designerPosts(9000000001, 20))
        assertEquals("https://api.bambulab.com/v1/design-service/favorites/10017281/designs?offset=0&limit=20", MakerWorldApi.collectionModels(10017281))
        assertEquals("/en/@maker01", MakerWorldApi.designerPage("maker01"))
        assertEquals("/en/@maker01/collections", MakerWorldApi.designerPage("@maker01", collections = true))
        assertEquals("handle=%40maker01", MakerWorldApi.designerPageQuery("maker01"))
        // A handle can't step out of its path or query.
        assertEquals("/en/@a%2F..%3Fx%3D1", MakerWorldApi.designerPage("a/..?x=1"))
    }

    @Test
    fun followAndUnfollow() {
        assertEquals(MakerWorldWrite.Call("POST", "/api/v1/design-user-service/my/follow/9000000001", "{}"), MakerWorldWrite.follow(9000000001, true))
        assertEquals(
            MakerWorldWrite.Call("DELETE", "/api/v1/design-user-service/my/follow/9000000001", """{"uid":9000000001}"""),
            MakerWorldWrite.follow(9000000001, false),
        )
    }
}
