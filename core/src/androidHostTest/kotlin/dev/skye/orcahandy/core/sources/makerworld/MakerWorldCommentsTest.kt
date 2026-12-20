package dev.skye.orcahandy.core.sources.makerworld

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Comments you can act on: MakerWorld's real answers (people made up) for comments, ratings and their replies, the
 * people for an @mention and the report reasons, read as the app reads them; and the bodies sent back, checked against
 * what the site's own comment module sends.
 */
class MakerWorldCommentsTest {
    private fun answer(name: String) = assertNotNull(javaClass.getResource("/makerworld/$name")).readText()

    @Test
    fun aCommentCarriesWhatActingOnItNeeds() {
        val all = assertNotNull(MakerWorldJson.comments(answer("comments-1283144.json"))).comments
        val c = all.first { it.id == 3201170L }
        assertEquals(MwCommentKind.COMMENT, c.kind)
        assertEquals("maker04", c.handle)
        assertEquals(9000000004L, c.uid)
        assertEquals(1, c.replies)
        assertTrue(c.original.startsWith("Thank you for this model"))
        assertEquals(1, c.firstReplies.size, "the first reply comes along")
        val r = c.firstReplies.single()
        assertEquals(MwCommentKind.COMMENT_REPLY, r.kind)
        assertEquals(c.id, r.parentId)
        assertNull(r.answersId, "it answers the comment itself")
        assertTrue(all.none { it.isReply })
    }

    @Test
    fun aRatingAndItsReplies() {
        val all = assertNotNull(MakerWorldJson.comments(answer("ratings-438261.json"))).comments
        val rating = all.first { it.id == 22818958L }
        assertEquals(MwCommentKind.RATING, rating.kind)
        assertEquals(5, rating.stars)
        assertEquals("maker06", rating.handle)
        assertEquals(2, rating.replies)
        assertTrue(rating.firstReplies.isNotEmpty())
        assertTrue(rating.firstReplies.all { it.kind == MwCommentKind.RATING_REPLY && it.parentId == rating.id })
        val replies = assertNotNull(MakerWorldJson.ratingReplies(answer("rating-replies-22818958.json"), rating.id))
        assertTrue(replies.isNotEmpty())
        assertEquals("lol yep i feel you", replies.first { it.id == 1965592L }.text)
        assertTrue(replies.all { it.kind == MwCommentKind.RATING_REPLY && it.parentId == rating.id })
        assertTrue(all.filter { it.kind == MwCommentKind.COMMENT }.all { it.stars == null }, "only ratings have stars")
    }

    @Test
    fun aCommentsReplies() {
        val replies = assertNotNull(MakerWorldJson.commentReplies(answer("replies-3201170.json"), 3201170L))
        assertEquals(1, replies.size)
        assertEquals(MwCommentKind.COMMENT_REPLY, replies.single().kind)
        assertEquals(3201170L, replies.single().parentId)
        assertNull(MakerWorldJson.commentReplies(answer("rating-replies-22818958.json"), 1L), "another shape isn't taken for replies")
    }

    @Test
    fun followingIsTheSitesOwnFeed() {
        // search-service homepage/following, as the site's Following tab reads it (17 Dec): model cards under feed.hits.
        val text = """{"creatorWindow":{"hits":[{"uid":7,"name":"Someone"}]},
            "feed":{"total":150,"refreshId":"r1","hits":[
              {"id":3837931,"title":"Ring Fidget","cover":"https://makerworld.bblmw.com/a.png","likeCount":16,
               "designCreator":{"uid":9000000047,"name":"Maker 47","avatar":"https://example.invalid/avatar/47.png"}},
              {"id":12,"title":"Second","cover":"https://makerworld.bblmw.com/c.png"}]}}"""
        val page = assertNotNull(MakerWorldJson.followingPage(text))
        assertEquals(listOf(3837931L, 12L), page.cards.map { it.id })
        assertEquals(150, page.total)
        assertEquals("Ring Fidget", page.cards.first().title)
        // Not that shape (a nav list, an error): null, so the tab says it couldn't load instead of "Nothing here".
        assertEquals(null, MakerWorldJson.followingPage("""{"hits":[],"total":0}"""))
    }

    @Test
    fun peopleToMentionAndReasonsToReport() {
        val people = MakerWorldJson.users(answer("search-user-bambu.json"))
        assertTrue(people.isNotEmpty())
        assertTrue(people.all { it.uid > 0 && it.handle.isNotBlank() && it.name.isNotBlank() })
        // The search's Users tab shows followers: Bambu Lab's own account has hundreds of thousands.
        assertTrue(people.first { it.handle == "BambuLab" }.fans!! > 100_000)
        val reasons = MakerWorldJson.reportReasons(answer("report-reasons.json"))
        assertTrue(reasons.any { it.code == 68 && it.name.contains("spam", ignoreCase = true) })
        assertTrue(reasons.size in 3..20)
    }

    @Test
    fun mentionsGoOutAsHandles() {
        val w = MakerWorldWrite.words(
            "Thanks @Bambu Filament and @Bambu! Great \"clip\"\nline two",
            listOf(MakerWorldWrite.Picked("Bambu", "bambu"), MakerWorldWrite.Picked("Bambu Filament", "BambuFilament")),
        )
        assertEquals("Thanks @BambuFilament and @bambu ! Great \"clip\"\nline two", w.content)
        assertEquals("Thanks @Bambu Filament and @Bambu! Great \"clip\"\nline two", w.message)
        val plain = MakerWorldWrite.words("  just words  ")
        assertEquals(plain.content, plain.message)
        assertEquals("just words", plain.content)
    }

    @Test
    fun theBodiesAreTheSitesOwn() {
        val words = MakerWorldWrite.words("Nice \"model\"\nthanks")
        val c = MakerWorldWrite.comment(1283144L, words, listOf("https://makerworld.bblmw.com/a.jpg"))
        assertEquals("POST", c.method)
        assertEquals("/api/v1/comment-service/comment", c.path)
        assertEquals(
            """{"designId":1283144,"content":"Nice \"model\"\nthanks","images":["https://makerworld.bblmw.com/a.jpg"],"message":"Nice \"model\"\nthanks"}""",
            c.body,
        )
        val all = assertNotNull(MakerWorldJson.comments(answer("comments-1283144.json"))).comments
        val top = all.first { it.id == 3201170L }
        val toTop = MakerWorldWrite.reply(top, top, words, emptyList())
        assertEquals("/api/v1/comment-service/comment/3201170/reply", toTop.path)
        assertTrue(toTop.body!!.contains("\"atCommentId\":0"))
        assertTrue(toTop.body!!.contains("\"repliedMessage\":\"Thank you for this model"))
        val toReply = MakerWorldWrite.reply(top, top.firstReplies.single(), words, emptyList())
        assertTrue(toReply.body!!.contains("\"atCommentId\":${top.firstReplies.single().id}"))
        val rating = assertNotNull(MakerWorldJson.comments(answer("ratings-438261.json"))).comments.first { it.id == 22818958L }
        val toRating = MakerWorldWrite.reply(rating, rating, words, emptyList())
        assertEquals("/api/v1/comment-service/rating/22818958/reply", toRating.path)
        assertTrue(toRating.body!!.contains("\"replyId\":0"))
        assertEquals("/api/v1/comment-service/ratingreply/1965592/like", MakerWorldWrite.like(rating.firstReplies.first { it.id == 1965592L }, true).path)
        assertEquals("DELETE", MakerWorldWrite.like(top, false).method)
        assertEquals("/api/v1/comment-service/rating/22818958", MakerWorldWrite.delete(rating).path)
        val report = MakerWorldWrite.report(top, 68, " spam ")
        assertEquals("/api/v1/report-service/my/report", report.path)
        assertEquals("""{"type":1,"subType":68,"commonId":3201170,"content":"spam","images":[]}""", report.body)
        assertTrue(MakerWorldWrite.report(rating, 68, "").body!!.startsWith("""{"type":2,"""))
        assertFalse(MakerWorldWrite.reportable(rating.firstReplies.first()))
        val rate = MakerWorldWrite.rate(22818958L, 9, words, emptyList())
        assertEquals("PUT", rate.method)
        assertTrue(rate.body!!.startsWith("""{"score":5,"""), "stars kept within 1 to 5")
    }

    @Test
    fun anAtMentionIsFoundWhereItIsTyped() {
        assertEquals(6 to "Bam", MakerWorldWrite.mentionAt("Hello @Bam", 10))
        assertEquals(0 to "b", MakerWorldWrite.mentionAt("@b", 2))
        assertEquals(4 to "3D", MakerWorldWrite.mentionAt("Hi (@3D", 7))
        assertNull(MakerWorldWrite.mentionAt("Hello @", 7), "nothing typed after the @ yet")
        assertNull(MakerWorldWrite.mentionAt("Hello @Bambu Fil", 16), "a space ends it")
        assertNull(MakerWorldWrite.mentionAt("mail you@home", 13), "inside a word it isn't a mention")
        assertNull(MakerWorldWrite.mentionAt("Hello @Bam", 0))
        assertEquals(6 to "Ba", MakerWorldWrite.mentionAt("Hello @Bam", 9), "up to the cursor only")
        val (text, cursor) = MakerWorldWrite.withMention("Thanks @bam for this", 7, 11, "Bambu Filament")
        assertEquals("Thanks @Bambu Filament for this", text)
        assertEquals(23, cursor)
        val (end, at) = MakerWorldWrite.withMention("Hi @ma", 3, 6, "maker48")
        assertEquals("Hi @maker48 ", end)
        assertEquals(end.length, at)
        // What's sent: the picked name becomes its handle.
        assertEquals("Hi @maker48", MakerWorldWrite.words(end, listOf(MakerWorldWrite.Picked("maker48", "maker48"))).content)
    }

    @Test
    fun aFailedPrintGetsThreeStarsAtMost() {
        assertEquals(3, MakerWorldWrite.maxStars(false))
        assertEquals(5, MakerWorldWrite.maxStars(true))
        assertEquals(5, MakerWorldWrite.maxStars(null))
        assertEquals("/api/v1/comment-service/rating/my?offset=0&limit=20", MakerWorldWrite.myRatings())
        val rating = assertNotNull(MakerWorldJson.comments(answer("ratings-438261.json"))).comments.first { it.id == 22818958L }
        assertEquals(true, rating.printed)
        assertNull(rating.firstReplies.first().printed, "only ratings say how the print went")
    }

    @Test
    fun yourRatingsAreReadWhateverTheirShape() {
        // As the model's list has them (a rating item's own fields), in hits: one pending (no stars yet), one done.
        val hits = """{"total":2,"hits":[
            {"id":501,"uid":77,"designId":1283144,"instanceId":9001,"score":0,"content":"","images":[],"successPrinted":false,
             "instInfo":{"id":9001,"title":"0.2mm layer, 2 walls"}},
            {"id":502,"uid":77,"designId":438261,"instanceId":343656,"score":4,"content":"Fine","images":["https://makerworld.bblmw.com/a.jpg"],"successPrinted":true}
        ]}"""
        val mine = assertNotNull(MakerWorldJson.myRatings(hits))
        assertEquals(2, mine.size)
        val pending = mine.first()
        assertTrue(pending.pending)
        assertEquals(1283144L, pending.designId)
        assertEquals(9001L, pending.instanceId)
        assertEquals(false, pending.printed)
        assertEquals("0.2mm layer, 2 walls", pending.profile)
        assertEquals(77L, pending.uid)
        assertFalse(mine[1].pending)
        assertEquals(listOf("https://makerworld.bblmw.com/a.jpg"), mine[1].pictures)
        // A bare list, wrapped items, the design given only inside designInfo, a missing score.
        val other = """[{"ratingItem":{"id":7,"designInfo":{"id":55},"instInfo":{"id":8,"titleTranslated":"Fast"}}},{"id":9}]"""
        val read = assertNotNull(MakerWorldJson.myRatings(other))
        assertEquals(1, read.size, "one without a model is left out")
        assertEquals(55L, read.single().designId)
        assertTrue(read.single().pending)
        assertEquals("Fast", read.single().profile)
        assertEquals(1, MakerWorldJson.myRatings("""{"data":{"list":[{"id":1,"designId":2,"score":5}]}}""")?.size)
        assertNull(MakerWorldJson.myRatings("""{"message":"nope"}"""))
        assertNull(MakerWorldJson.myRatings("not json"))
    }

    @Test
    fun yourUidFromAnAnswerAboutYou() {
        assertEquals(1234L, MakerWorldJson.uidOf("""{"uid":1234,"isNSFWShown":true}"""))
        assertEquals(99L, MakerWorldJson.uidOf("""{"user":{"uid":99,"name":"Someone"}}"""))
        assertEquals(42L, MakerWorldJson.uidOf("""{"data":{"uidStr":"42"}}"""))
        assertNull(MakerWorldJson.uidOf("""{"isNSFWShown":true}"""))
        assertNull(MakerWorldJson.uidOf("""{"uid":0}"""))
    }

    @Test
    fun threadsChangeInPlace() {
        val all = assertNotNull(MakerWorldJson.comments(answer("comments-1283144.json"))).comments
        val top = all.first { it.id == 3201170L }
        val topKey = MwThreads.key(top)
        val reply = top.firstReplies.single()
        val replyKey = MwThreads.key(reply)
        assertEquals("c3201170", topKey)
        assertEquals(replyKey, MwThreads.key(reply.copy()), "the same reply, the same key")
        val rating = assertNotNull(MakerWorldJson.comments(answer("ratings-438261.json"))).comments.first { it.id == 22818958L }
        assertEquals("r22818958", MwThreads.key(rating))
        assertEquals("rr1965592", MwThreads.key(rating.firstReplies.first { it.id == 1965592L }))
        assertTrue(MwThreads.key(top.copy(kind = MwCommentKind.RATING)) != topKey, "a rating with a comment's number is another thing")

        // A like: counted once, and taken back.
        val liked = MwThreads.liked(all, replyKey, true)
        assertEquals(reply.likes + 1, MwThreads.find(liked, replyKey)!!.likes)
        assertTrue(MwThreads.find(liked, replyKey)!!.liked)
        assertEquals(liked, MwThreads.liked(liked, replyKey, true), "liked twice is liked once")
        assertEquals(reply.likes, MwThreads.find(MwThreads.liked(liked, replyKey, false), replyKey)!!.likes)
        // Read again: what was liked here shows as liked, its count as MakerWorld gives it.
        val marked = MwThreads.withLiked(all, setOf(topKey, replyKey))
        assertTrue(MwThreads.find(marked, topKey)!!.liked)
        assertEquals(top.likes, MwThreads.find(marked, topKey)!!.likes)
        assertTrue(MwThreads.find(marked, replyKey)!!.liked)

        // A reply: at the end of its thread, counted; the rest of the thread read without doubles.
        val mine = reply.copy(id = 9_000_001, text = "Thanks!", original = "Thanks!", likes = 0)
        val replied = MwThreads.replied(all, topKey, mine)
        val thread = MwThreads.topOf(replied, MwThreads.key(mine))!!
        assertEquals(top.id, thread.id)
        assertEquals(listOf(reply.id, 9_000_001L), thread.firstReplies.map { it.id })
        assertEquals(top.replies + 1, thread.replies)
        assertEquals(9_000_001L, MwThreads.after(thread))
        assertEquals(reply.id, MwThreads.after(thread, setOf(MwThreads.key(mine))), "the rest is read after MakerWorld's last, not after yours")
        assertEquals(0, MwThreads.unshown(thread))
        // Older replies read after yours was posted: the thread stays in the order they were written.
        val older = reply.copy(id = 3_300_000)
        val more = MwThreads.moreReplies(replied, topKey, listOf(reply, older, mine, mine.copy(id = 9_000_002)))
        assertEquals(listOf(reply.id, 3_300_000L, 9_000_001L, 9_000_002L), MwThreads.find(more, topKey)!!.firstReplies.map { it.id })

        // An edit, then the reply gone (its thread counts one fewer), then the comment with its thread.
        val edited = MwThreads.changed(replied, MwThreads.key(mine)) { it.copy(text = "Thanks a lot!", edited = true) }
        assertEquals("Thanks a lot!", MwThreads.find(edited, MwThreads.key(mine))!!.text)
        val noReply = MwThreads.removed(edited, MwThreads.key(mine))
        assertNull(MwThreads.find(noReply, MwThreads.key(mine)))
        assertEquals(top.replies, MwThreads.find(noReply, topKey)!!.replies)
        val gone = MwThreads.removed(noReply, topKey)
        assertEquals(all.size - 1, gone.size)
        assertNull(MwThreads.find(gone, replyKey), "its replies went with it")

        // A new comment comes first.
        val new = top.copy(id = 5, firstReplies = emptyList(), replies = 0)
        assertEquals(5L, MwThreads.added(all, new).first().id)
        assertEquals(all.size + 1, MwThreads.added(all, new).size)
    }

    @Test
    fun picturesGoUpAndAreSeenOnThePictureHost() {
        val up = MakerWorldWrite.uploadSlots(listOf("2026-12-16_00000000000ab.jpg"))
        assertEquals("/api/v1/design-user-service/my/upload", up.path)
        assertEquals("""{"useType":"makerworld/comment","fileNames":["2026-12-16_00000000000ab.jpg"]}""", up.body)
        val (urls, prefix) = assertNotNull(MakerWorldWrite.slots("""{"urls":["https://bucket.s3.amazonaws.com/makerworld/model/1/comment/2026-12-16_x.jpg?X-Amz-Signature=abc"],"cdnPrefix":"https://makerworld.bblmw.com"}"""))
        assertEquals(1, urls.size)
        assertEquals("https://makerworld.bblmw.com/makerworld/model/1/comment/2026-12-16_x.jpg", MakerWorldWrite.pictureUrl(urls.single(), prefix))
        assertEquals("https://bucket.example/a/b.jpg", MakerWorldWrite.pictureUrl("https://bucket.example/a/b.jpg?sig=1", null))
        assertNull(MakerWorldWrite.slots("""{"urls":[],"cdnPrefix":""}"""))
        assertEquals("2026-12-16_00000000000ab.jpg", MakerWorldWrite.fileName("2026-12-16T19:30:00Z", 0xabL))
    }
}
