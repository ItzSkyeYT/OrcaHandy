package dev.skye.orcahandy.app.makerworld

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * The phone's side of comments you can act on: the likes kept on the phone, the pictures saved as they came (a GIF
 * stays a GIF), and the size a picture goes up at.
 */
class CommentPartsTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun likesAreKeptAcrossARestart() {
        val file = File(folder.root, "makerworld/comment-likes.txt")
        val likes = CommentLikes(file)
        likes.set("c3201170", true)
        likes.set("rr1965592", true)
        likes.set("r22818958", true)
        likes.set("rr1965592", false)
        val again = CommentLikes(file)
        assertTrue(again.isLiked("c3201170"))
        assertTrue(again.isLiked("r22818958"))
        assertFalse(again.isLiked("rr1965592"))
        assertEquals(setOf("c3201170", "r22818958"), again.all())
    }

    @Test
    fun theOldestLikesGoPastTheLimit() {
        val likes = CommentLikes(File(folder.root, "likes.txt"))
        repeat(CommentLikes.MAX + 5) { likes.set("c$it", true) }
        assertEquals(CommentLikes.MAX, likes.all().size)
        assertFalse(likes.isLiked("c0"))
        assertTrue(likes.isLiked("c${CommentLikes.MAX + 4}"))
        // Liked again: it's the newest now, and stays when the oldest go.
        likes.set("c5", true)
        repeat(3) { likes.set("n$it", true) }
        assertTrue(likes.isLiked("c5"))
    }

    @Test
    fun aSavedPictureIsWhatItsBytesSay() {
        fun bytes(vararg b: Int) = ByteArray(b.size) { b[it].toByte() }
        assertEquals("image/jpeg" to "jpg", GallerySaver.kindOf(bytes(0xFF, 0xD8, 0xFF, 0xE0, 0, 0x10)))
        assertEquals("image/png" to "png", GallerySaver.kindOf(bytes(0x89, 'P'.code, 'N'.code, 'G'.code, 0x0D, 0x0A)))
        assertEquals("image/gif" to "gif", GallerySaver.kindOf("GIF89a....".toByteArray()))
        assertEquals("image/webp" to "webp", GallerySaver.kindOf("RIFF\u0000\u0000\u0000\u0000WEBPVP8 ".toByteArray()))
        assertEquals("image/heic" to "heic", GallerySaver.kindOf("\u0000\u0000\u0000\u0018ftypheic".toByteArray()))
        assertNull(GallerySaver.kindOf("<html>nope</html>".toByteArray()))
        assertNull(GallerySaver.kindOf(ByteArray(0)))
    }

    @Test
    fun aSavedPictureKeepsItsOwnNameWithTheRightEnding() {
        val url = "https://makerworld.bblmw.com/makerworld/model/1283144/comment/2025-11-05_439bfacce416b.jpg"
        assertEquals("MakerWorld 2025-11-05_439bfacce416b.jpg", GallerySaver.nameFor(url, "jpg", 1L))
        // A GIF behind a .jpg address is saved as the GIF it is.
        assertEquals("MakerWorld 2025-11-05_439bfacce416b.gif", GallerySaver.nameFor(url, "gif", 1L))
        assertEquals("MakerWorld a_b.png", GallerySaver.nameFor("https://makerworld.bblmw.com/x/a b.png?x-oss-process=image/resize,w_400", "png", 1L))
        assertEquals("MakerWorld picture 7.jpg", GallerySaver.nameFor("https://makerworld.bblmw.com/", "jpg", 7L))
    }

    @Test
    fun aPictureGoesUpNoLongerThan2560() {
        assertEquals(2560 to 1920, CommentPictures.fit(4032, 3024))
        assertEquals(1920 to 2560, CommentPictures.fit(3024, 4032))
        assertEquals(1200 to 800, CommentPictures.fit(1200, 800), "a small one stays as it is")
        assertEquals(2560 to 1, CommentPictures.fit(10000, 2))
        // The composer's small square: the short edge to the size asked.
        assertEquals(288 to 216, CommentPictures.cover(4032, 3024, 216))
        assertEquals(100 to 80, CommentPictures.cover(100, 80, 216))
    }

    private fun assertEquals(expected: Any?, actual: Any?, message: String) = org.junit.Assert.assertEquals(message, expected, actual)
}
