package dev.skye.orcahandy.app.ui

import androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import dev.skye.orcahandy.app.files.FilePictures
import dev.skye.orcahandy.app.makerworld.LocalPictures
import dev.skye.orcahandy.app.makerworld.MakerWorldDesigners
import dev.skye.orcahandy.app.makerworld.DesignerTab
import dev.skye.orcahandy.app.makerworld.PictureSource
import dev.skye.orcahandy.app.ui.makerworld.DesignerActions
import dev.skye.orcahandy.app.ui.makerworld.DesignerPage
import dev.skye.orcahandy.app.ui.makerworld.FeedFooter
import dev.skye.orcahandy.core.slicer.scene.Mat4
import dev.skye.orcahandy.core.slicer.scene.MeshPicture
import dev.skye.orcahandy.core.slicer.scene.PicturePart
import dev.skye.orcahandy.core.slicer.scene.Shape
import dev.skye.orcahandy.core.sources.makerworld.MwBadge
import dev.skye.orcahandy.core.sources.makerworld.MwCard
import dev.skye.orcahandy.core.sources.makerworld.MwDesigner
import dev.skye.orcahandy.core.sources.makerworld.MwDesignerProfile
import dev.skye.orcahandy.core.sources.makerworld.MwPost
import dev.skye.orcahandy.core.sources.makerworld.MwPublicCollection
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A designer's page, laid out like Bambu Handy's: the top of it with Models, then Collections and Posts, upright and on
 * its side, and each tab scrolled with the tabs held at the top.
 * Made-up designer, models, posts and pictures.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = dev.skye.orcahandy.app.OrcaHandyApplication::class)
class DesignerLookTest {
    private val bitmaps = HashMap<String, android.graphics.Bitmap>()

    private fun model(shape: Shape, colour: Int, ground: Int, w: Int, h: Int, scale: Float = 0.8f): android.graphics.Bitmap {
        val m = FilePictures.bitmapOf(MeshPicture.render(listOf(PicturePart(shape.mesh(30f), Mat4.identity(), colour)), 256), 256)
        val out = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(out)
        c.drawColor(ground)
        val side = minOf(w, h) * scale
        c.drawBitmap(m, null, android.graphics.RectF((w - side) / 2, (h - side) / 2, (w + side) / 2, (h + side) / 2), null)
        return out
    }

    private fun pictures() {
        if (bitmaps.isNotEmpty()) return
        // The banner: a desk in two tones with a big print on it.
        val banner = android.graphics.Bitmap.createBitmap(1080, 450, android.graphics.Bitmap.Config.ARGB_8888)
        android.graphics.Canvas(banner).apply {
            val paint = android.graphics.Paint().apply {
                shader = android.graphics.LinearGradient(0f, 0f, 1080f, 450f, 0xFF6B8F71.toInt(), 0xFFE9E4D8.toInt(), android.graphics.Shader.TileMode.CLAMP)
            }
            drawRect(0f, 0f, 1080f, 450f, paint)
            drawRect(0f, 330f, 1080f, 450f, android.graphics.Paint().apply { color = 0xFFD9D2C3.toInt() })
            val print = FilePictures.bitmapOf(MeshPicture.render(listOf(PicturePart(Shape.BLOCK.mesh(30f), Mat4.identity(), 0xFF2E3136.toInt())), 256), 256)
            drawBitmap(print, null, android.graphics.RectF(560f, 40f, 940f, 420f), null)
        }
        bitmaps["look://banner"] = banner
        bitmaps["look://avatar"] = model(Shape.BLOCK, 0xFFECECEC.toInt(), 0xFF3A3F44.toInt(), 200, 200, 0.7f)
        listOf(0xFFF2B33D, 0xFF8FB8F0, 0xFFC9A3F0).forEachIndexed { i, colour ->
            val b = android.graphics.Bitmap.createBitmap(64, 64, android.graphics.Bitmap.Config.ARGB_8888)
            android.graphics.Canvas(b).apply {
                drawColor(0xFF2B2F33.toInt())
                drawCircle(32f, 32f, 24f, android.graphics.Paint().apply { color = colour.toInt(); isAntiAlias = true })
            }
            bitmaps["look://badge$i"] = b
        }
        val made = listOf(
            Triple(Shape.CONE, 0xFF8E9AA6, 0xFFEDEAE3), Triple(Shape.BLOCK, 0xFF3D7DD6, 0xFF2B3A4A), Triple(Shape.CYLINDER, 0xFFB98CE0, 0xFFE8E2D8),
            Triple(Shape.BALL, 0xFFD63B3B, 0xFF3A3F44), Triple(Shape.CYLINDER, 0xFFD9A066, 0xFFF1EFEA), Triple(Shape.CONE, 0xFF00AE42, 0xFFD9E4EC),
            Triple(Shape.BLOCK, 0xFFF2B33D, 0xFF443A33), Triple(Shape.BALL, 0xFF6FA8A0, 0xFFECECEC), Triple(Shape.CYLINDER, 0xFF5B5F66, 0xFFE3DED3),
            Triple(Shape.CONE, 0xFFE07A5F, 0xFF2F3A40),
        )
        made.forEachIndexed { i, (shape, colour, ground) ->
            bitmaps["look://m$i"] = model(shape, colour.toInt(), ground.toInt(), 300, if (i % 3 == 1) 300 else 400)
        }
        bitmaps["look://cover"] = model(Shape.BALL, 0xFF9BD27A.toInt(), 0xFFF3F0E6.toInt(), 400, 400)
        listOf(0xFFF2B33D, 0xFFB98CE0, 0xFF00AE42).forEachIndexed { i, colour ->
            bitmaps["look://p$i"] = model(Shape.CYLINDER, colour.toInt(), 0xFF3A3F44.toInt(), 400, 400)
        }
        bitmaps["look://wide"] = model(Shape.BLOCK, 0xFF3D7DD6.toInt(), 0xFFE8E2D8.toInt(), 600, 400)
    }

    private fun source() = object : PictureSource {
        override fun cached(url: String, width: Int) = bitmaps[url]
        override suspend fun load(url: String, width: Int) = bitmaps[url]
    }

    private val me = MwDesigner(77, "Bed Slinger", "look://avatar")

    private fun card(i: Int, title: String, likes: Int) = MwCard(
        id = 1000L + i, title = title, picture = "look://m$i", portrait = i % 3 != 1, designer = me,
        likes = likes, downloads = likes * 3, prints = likes * 2, collections = likes, boosts = 0, nsfw = false, printable = true,
        staffPick = false, tags = emptyList(), licence = null,
    )

    private val models = listOf(
        card(0, "F-14 Tomcat display model", 319), card(1, "Geometric desk planter", 1500), card(2, "Seigaiha flowerpot", 19),
        card(3, "Twisty fidget ball", 2100), card(4, "Tealight holder, quilted", 84), card(5, "Cable clip set", 812),
        card(6, "AMS riser with drawer", 34400), card(7, "Phone stand", 3300), card(8, "Christmas tree lamp", 461),
        card(9, "Eurofighter display model", 101),
    )

    private val profile = MwDesignerProfile(
        uid = 77, name = "Bed Slinger", handle = "BedSlinger", avatar = "look://avatar", banner = "look://banner", level = 12,
        followers = 3240, following = 18, likes = 15300, downloads = 52600, models = 28, collections = 4,
        bio = "Planes, planters and desk things. Free files most weeks.\nCommissions open.",
        links = listOf("https://bedslinger.example/", "https://www.instagram.com/bedslinger/"),
        badges = listOf(
            MwBadge(9, "MakerWorld Guardian", "look://badge0", "Active more than 20 days out of the last 30."),
            MwBadge(1, "Featured Creator", "look://badge1", "1 model is featured by MakerWorld."),
            MwBadge(3, "Popular Creator", "look://badge2", "More than 1,000 followers."),
        ),
        pinned = listOf(1000, 1003, 1006), followed = false, certified = false,
    )

    private fun ago(ms: Long) = java.time.Instant.ofEpochMilli(Look.NOW - ms).toString()
    private val day = 24 * 3600 * 1000L

    private val posts = listOf(
        MwPost(
            1, 77, "Bed Slinger", "BedSlinger", "look://avatar",
            "Printed the new planter in three silk PLAs. Which one should be the cover?\n#Newmodel #3Dprinting",
            listOf("look://p0", "look://p1", "look://p2"), 0, null, 41, 12, ago(3 * 3600_000L),
        ),
        MwPost(2, 77, "Bed Slinger", "BedSlinger", "look://avatar", "Check out my latest model: the F-14 Tomcat, no supports needed.", emptyList(), 0, models[0], 9, 3, ago(2 * day)),
        MwPost(3, 77, "Bed Slinger", "BedSlinger", "look://avatar", "Desk setup, all printed on the P2S.", listOf("look://wide"), 0, null, 120, 18, ago(12 * day)),
    )

    private val collections = listOf(
        MwPublicCollection(11, "Kitty Garden", 22, 22, "look://cover", listOf("look://m2", "look://m4", "look://m7"), "Small, cute cats."),
        MwPublicCollection(12, "To print", 2, 1, null, listOf("look://m5", "look://m1"), ""),
        MwPublicCollection(13, "Planes", 5, 140, null, listOf("look://m0", "look://m9", "look://m3", "look://m6"), ""),
        MwPublicCollection(14, "Desk", 7, 36, null, listOf("look://m1", "look://m6", "look://m7", "look://m8"), ""),
    )

    private fun designer(tab: DesignerTab, followed: Boolean) = MakerWorldDesigners.Designer(
        profile = profile, tab = tab, followed = followed, siteAt = 1,
        pinned = listOf(models[0], models[3], models[6]), collections = collections,
        posts = posts, postsRead = 3, postsEnd = true,
    )

    @Composable
    private fun Page(tab: DesignerTab, followed: Boolean, scrolledTo: Int = 0) {
        val states = remember { DesignerTab.entries.associateWith { LazyStaggeredGridState(initialFirstVisibleItemIndex = scrolledTo) } }
        CompositionLocalProvider(LocalPictures provides source()) {
            DesignerPage(
                name = "Bed Slinger", avatar = "look://avatar", designer = designer(tab, followed),
                // Not the spinner under the cards: an endless animation never lets the drawing settle.
                models = models, modelsFooter = FeedFooter.End,
                tabs = listOf(DesignerTab.MODELS, DesignerTab.COLLECTIONS, DesignerTab.POSTS),
                grid = { states.getValue(it) },
                actions = DesignerActions(onBack = {}, onTab = {}, onModel = {}, onCollection = {}, onFollow = {}, onShare = {}, onRefresh = {}),
            )
        }
    }

    @Test
    fun theDesignerPage() {
        pictures()
        Look.at("designer-models", AppTab.MAKERWORLD) { Page(DesignerTab.MODELS, followed = false) }
        Look.at("designer-collections", AppTab.MAKERWORLD) { Page(DesignerTab.COLLECTIONS, followed = true) }
        Look.at("designer-posts", AppTab.MAKERWORLD) { Page(DesignerTab.POSTS, followed = true) }
        // Scrolled down: the bar with the name, the tabs held under it.
        val upright = listOf(Look.Shape.PORT)
        Look.at("designer-models-scrolled", AppTab.MAKERWORLD, shapes = upright) { Page(DesignerTab.MODELS, followed = true, scrolledTo = 3) }
        Look.at("designer-collections-scrolled", AppTab.MAKERWORLD, shapes = upright) { Page(DesignerTab.COLLECTIONS, followed = true, scrolledTo = 2) }
        Look.at("designer-posts-scrolled", AppTab.MAKERWORLD, shapes = upright) { Page(DesignerTab.POSTS, followed = true, scrolledTo = 2) }
    }
}
