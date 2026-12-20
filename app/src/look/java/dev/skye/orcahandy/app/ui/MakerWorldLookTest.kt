package dev.skye.orcahandy.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import dev.skye.orcahandy.app.files.FilePictures
import dev.skye.orcahandy.app.ui.makerworld.FeedCard
import dev.skye.orcahandy.app.ui.makerworld.MakerWorldFeed
import dev.skye.orcahandy.app.ui.makerworld.MakerWorldTab
import dev.skye.orcahandy.app.ui.makerworld.SiteState
import dev.skye.orcahandy.app.ui.makerworld.TakeFile
import dev.skye.orcahandy.app.ui.makerworld.TakeOffer
import dev.skye.orcahandy.app.ui.makerworld.TakeSheetContent
import dev.skye.orcahandy.core.slicer.scene.Mat4
import dev.skye.orcahandy.core.slicer.scene.MeshPicture
import dev.skye.orcahandy.core.slicer.scene.PicturePart
import dev.skye.orcahandy.core.slicer.scene.Shape
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The MakerWorld tab's two pieces: the bar over the site and the take sheet. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = dev.skye.orcahandy.app.OrcaHandyApplication::class)
class MakerWorldLookTest {
    private val page = SiteState(title = "Carabiner", loading = 0.6f, taken = 3)

    @Test
    fun theTab() {
        Look.at("mw-tab", AppTab.MAKERWORLD) { MakerWorldTab(page.copy(canForward = true), {}, {}, {}) { m -> Site(m) } }
        // The bar with another tab open: the closed ones, MakerWorld's among them, still roomy enough to tap.
        Look.at("mw-bar-printers", AppTab.PRINTERS) { Box(Modifier.fillMaxSize()) }
    }

    /** Our own feed, after Bambu Handy's Models tab. Made-up models and pictures. */
    @Test
    fun theFeed() {
        fun picture(shape: Shape, colour: Int, ground: Int, w: Int, h: Int): android.graphics.Bitmap {
            val model = FilePictures.bitmapOf(MeshPicture.render(listOf(PicturePart(shape.mesh(30f), Mat4.identity(), colour)), 256), 256)
            val out = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
            val c = android.graphics.Canvas(out)
            c.drawColor(ground)
            val side = minOf(w, h) * 0.8f
            c.drawBitmap(model, null, android.graphics.RectF((w - side) / 2, (h - side) / 2, (w + side) / 2, (h + side) / 2), null)
            return out
        }
        val made = listOf(
            Triple("Twisty fidget ball, prints in one go", Shape.BALL, 0xFFD63B3B.toInt()) to (300 to 400),
            Triple("Filament clip for 1.75 mm", Shape.CYLINDER, 0xFF00AE42.toInt()) to (300 to 300),
            Triple("AMS riser with drawer", Shape.BLOCK, 0xFF8E9AA6.toInt()) to (300 to 380),
            Triple("Cable organiser", Shape.CONE, 0xFFF2B33D.toInt()) to (300 to 240),
            Triple("Desk planter", Shape.CYLINDER, 0xFFB98CE0.toInt()) to (300 to 360),
            Triple("Adjustable phone stand", Shape.BLOCK, 0xFF3D7DD6.toInt()) to (300 to 300),
        )
        val grounds = listOf(0xFF3A3F44.toInt(), 0xFFE8E2D8.toInt(), 0xFF2B3A4A.toInt(), 0xFFD9E4EC.toInt(), 0xFF443A33.toInt(), 0xFFECECEC.toInt())
        val bitmaps = HashMap<String, android.graphics.Bitmap>()
        val cards = made.mapIndexed { i, (m, size) ->
            bitmaps["look://$i"] = picture(m.second, m.third, grounds[i], size.first, size.second)
            FeedCard(
                id = i.toLong(), title = m.first, designer = listOf("LayerLark", "Pinecone Prints", "maker_juno", "Filamentalist", "BedSlinger", "Oak & Nozzle")[i],
                avatar = null, likes = listOf(5500, 2100, 34400, 812, 12900, 3300)[i],
                picture = "look://$i", portrait = i % 2 == 0,
            )
        }
        val tabs = listOf("For you", "Trending", "New", "Staff picks")
        Look.at("mw-feed", AppTab.MAKERWORLD) {
            androidx.compose.runtime.CompositionLocalProvider(dev.skye.orcahandy.app.makerworld.LocalPictures provides source(bitmaps)) {
                // Not the spinner under the cards: an endless animation never lets the drawing settle.
                MakerWorldFeed(tabs, 0, cards, dev.skye.orcahandy.app.ui.makerworld.FeedFooter.End, unread = 0, {}, null, {}, {}, {}, {})
            }
        }
        // A model's page: its pictures, the profiles (yours first), and the button.
        val model = dev.skye.orcahandy.core.sources.makerworld.MwModel(
            card = dev.skye.orcahandy.core.sources.makerworld.MwCard(
                id = 1, title = "AMS riser with drawer for P2S and X1", picture = "look://2", portrait = false,
                designer = dev.skye.orcahandy.core.sources.makerworld.MwDesigner(1, "maker_juno", null),
                likes = 34400, downloads = 61200, prints = 40100, collections = 9000, boosts = 2060, nsfw = false, printable = true,
                staffPick = true, tags = listOf("ams", "riser"), licence = "Standard Digital File License",
            ),
            summary = "A riser that lifts the AMS so the spools feed straight in, with a drawer for nozzles and tools.\n\nPrints without supports. Use the 0.2 mm profile for the drawer.",
            pictures = listOf("look://2", "look://0", "look://5"),
            profiles = listOf(
                prof(11, "0.2mm layer, 2 walls, 15% infill", "C12", 4 * 3600L + 1200, 212.0, 3, 4.7, 31),
                prof(12, "P2S: riser and drawer, one plate each", "N7", 6 * 3600L + 600, 286.0, 2, 4.9, 12),
                prof(13, "Strong version, 4 walls", "BL-P001", 7 * 3600L, 330.0, 2, null, 0),
            ),
            categories = listOf("3D Printer"),
        )
        // What people said: made-up names, words and times (from now, so "3 days ago" reads as it will on the phone).
        fun ago(ms: Long) = java.time.Instant.ofEpochMilli(Look.NOW - ms).toString()
        val day = 24 * 3600 * 1000L
        fun comment(id: Long, who: String, text: String, time: String, likes: Int, replies: Int, pictures: List<String>, stars: Int?) =
            dev.skye.orcahandy.core.sources.makerworld.MwComment(id, who, null, text, time, likes, replies, pictures, stars)
        val comments = dev.skye.orcahandy.app.makerworld.MakerWorldBrowser.CommentsState(
            comments = listOf(
                comment(
                    1, "Filamentalist", "Printed both parts on my P2S with the 0.2 mm profile. The drawer slides nicely and nothing needed supports. Thanks!",
                    ago(3 * day), 41, 2, listOf("look://1", "look://4", "look://3"), 5,
                ),
                comment(2, "BedSlinger", "Does it fit the AMS 2 Pro, or only the first AMS?", ago(5 * 3600_000L), 3, 1, emptyList(), null),
                comment(
                    3, "Oak & Nozzle",
                    "Works well. A few notes for anyone printing it:\n\n1. The riser's feet want a brim on a cold room.\n2. The drawer " +
                        "rails are tight at 100%; I scaled the drawer to 99.5% in X and it glides.\n3. PETG works too, slower outer " +
                        "walls help.\n4. Mine holds two spare nozzles, the hex keys and a deburring tool.\n\nWould love a version with a " +
                        "second drawer for the P2S's spare build plate.",
                    "2025-11-05T08:26:02Z", 12, 0, listOf("look://0"), 4,
                ),
                comment(4, "Pinecone Prints", "Great design.", ago(10 * day), 0, 0, emptyList(), null),
            ),
            total = 27, loading = false, end = false,
        )
        Look.at("mw-model", AppTab.MAKERWORLD) {
            androidx.compose.runtime.CompositionLocalProvider(dev.skye.orcahandy.app.makerworld.LocalPictures provides source(bitmaps)) {
                dev.skye.orcahandy.app.ui.makerworld.MakerWorldModelPage(
                    card = model.card, model = model, loading = false, problem = null, printerCode = "N7", taking = false, trouble = null,
                    onBack = {}, onWebsite = {}, onRetry = {}, onTake = {},
                    liked = false, onLike = {}, onSave = {}, onShare = {}, comments = comments,
                )
            }
        }
        // Further down the same page: About and the comments under it (on its side, the details beside the pictures).
        Look.at("mw-model-comments", AppTab.MAKERWORLD) {
            androidx.compose.runtime.CompositionLocalProvider(dev.skye.orcahandy.app.makerworld.LocalPictures provides source(bitmaps)) {
                dev.skye.orcahandy.app.ui.makerworld.MakerWorldModelPage(
                    card = model.card, model = model, loading = false, problem = null, printerCode = "N7", taking = false, trouble = null,
                    onBack = {}, onWebsite = {}, onRetry = {}, onTake = {},
                    liked = false, onLike = {}, onSave = {}, onShare = {}, comments = comments,
                    list = androidx.compose.foundation.lazy.rememberLazyListState(initialFirstVisibleItemIndex = 6),
                )
            }
        }
        // As in Bambu Handy: the description as MakerWorld draws it (a designer's F-14 page, laid out the same, its
        // pictures made up here), then the tags, licence and date.
        val f14 = model.copy(
            card = model.card.copy(tags = listOf("grumman", "f14", "f-14", "fighterjet", "aircraft", "aviation", "noai")),
            summaryHtml = """<boostme><boosttitle>Boost Me</boosttitle><boostcontent>Do you like my models?</boostcontent></boostme><p>Legendary <strong>Grumman F-14 Tomcat</strong></p><p>&nbsp;</p><p>An American carrier-based fighter jet, famous for its variable-geometry wings.</p><p>&nbsp;</p><p><strong>Printing:</strong></p><ul><li>Use my profile: it has the part placement, seams, brims and walls.</li></ul><p>&nbsp;</p><p><strong>Features:</strong></p><ul><li>Folding wings.</li><li>Polygonal design.</li><li>No seams.</li><li>1:100 scale.</li></ul><p>&nbsp;</p><h4>Master Collection:</h4><figure class="table"><table><tbody><tr><td><a href="https://makerworld.com/en/models/1784801-a-10"><img src="https://look.test/0.jpg"></a></td><td><a href="https://www.printables.com/model/992742"><img src="https://look.test/1.jpg"></a></td><td><img src="https://look.test/2.jpg"></td><td><img src="https://look.test/3.jpg"></td></tr><tr><td><img src="https://look.test/4.jpg"></td><td><img src="https://look.test/5.jpg"></td><td><img src="https://look.test/0.jpg"></td><td><img src="https://look.test/1.jpg"></td></tr></tbody></table></figure><h4>Commercial Use:</h4><commercialme><commercialtitle>Membership</commercialtitle><commercialcontent>Visit this page for commercial licence.</commercialcontent></commercialme><p>&nbsp;</p><p>Visit my website for more of my projects!</p><p><a href="https://maker01.example/">maker01.example</a></p>""",
            createdAt = "2026-11-06T12:05:25Z",
        )
        val sitePictures = bitmaps + (0..5).associate { "https://look.test/$it.jpg" to bitmaps.getValue("look://$it") }
        // Unfolded, at its end: the rest of the table, MakerWorld's Membership box, the link, the tags, licence and date.
        Look.at("mw-model-about-end", AppTab.MAKERWORLD) {
            androidx.compose.runtime.CompositionLocalProvider(dev.skye.orcahandy.app.makerworld.LocalPictures provides source(sitePictures)) {
                androidx.compose.foundation.layout.Box(
                    androidx.compose.ui.Modifier.fillMaxSize().background(androidx.compose.material3.MaterialTheme.colorScheme.surface)
                        .verticalScroll(androidx.compose.foundation.rememberScrollState(initial = 1350)),
                ) {
                    dev.skye.orcahandy.app.ui.makerworld.About(
                        f14, f14.card.licence, onLink = {}, onTag = {}, onMore = {}, startOpen = true,
                    )
                }
            }
        }
        for ((name, at) in listOf("mw-model-about" to (5 to 0))) Look.at(name, AppTab.MAKERWORLD) {
            androidx.compose.runtime.CompositionLocalProvider(dev.skye.orcahandy.app.makerworld.LocalPictures provides source(sitePictures)) {
                dev.skye.orcahandy.app.ui.makerworld.MakerWorldModelPage(
                    card = f14.card, model = f14, loading = false, problem = null, printerCode = "N7", taking = false, trouble = null,
                    onBack = {}, onWebsite = {}, onRetry = {}, onTake = {},
                    liked = false, onLike = {}, onSave = {}, onShare = {}, comments = comments, onLink = {}, onTag = {},
                    list = androidx.compose.foundation.lazy.rememberLazyListState(initialFirstVisibleItemIndex = at.first, initialFirstVisibleItemScrollOffset = at.second),
                )
            }
        }
    }

    private fun prof(id: Long, title: String, code: String, seconds: Long, grams: Double, plates: Int, rating: Double?, ratings: Int) =
        dev.skye.orcahandy.core.sources.makerworld.MwProfile(
            id = id, title = title, seconds = seconds, grams = grams, plates = plates, needAms = false, colours = 1, filaments = emptyList(),
            printerCode = code, otherPrinterCodes = emptyList(), nozzle = 0.4, rating = rating, ratings = ratings, downloads = 100, prints = 50,
            picture = "look://${id % 6}", pictures = emptyList(), isDefault = false,
        )

    private fun source(bitmaps: Map<String, android.graphics.Bitmap>) = object : dev.skye.orcahandy.app.makerworld.PictureSource {
        override fun cached(url: String, width: Int) = bitmaps[url]
        override suspend fun load(url: String, width: Int) = bitmaps[url]
    }

    @Test
    fun theTakeSheet() {
        val picture = FilePictures.bitmapOf(
            MeshPicture.render(listOf(PicturePart(Shape.CYLINDER.mesh(30f), Mat4.identity(), FilePictures.MODEL_COLOUR)), 256), 256,
        )
        val offer = TakeOffer(
            title = "Carabiner", designer = "Oak & Nozzle", licence = "CC BY-NC-SA",
            profile = "0.2mm layer, 4 walls, 40% infill", picture = picture,
            facts = listOf("Made for your P2S", "1 h 12 min", "46 g · PLA", "1 plate"), madeForYours = true,
            coming = 3_400_000L to 7_700_000L,
        )
        Look.at("mw-take-coming") { OverSite { TakeSheetContent(offer, {}, {}, {}) } }
        Look.at("mw-take-ready") { OverSite { TakeSheetContent(offer.copy(coming = null), {}, {}, {}) } }
        val zip = offer.copy(
            profile = null, picture = null, coming = null, madeForYours = false, facts = listOf("3 files", "6.3 MB"),
            files = listOf(
                TakeFile("carabiner.stl", 2_100_000, opens = true, picked = true),
                TakeFile("carabiner_long.stl", 2_200_000, opens = true, picked = false),
                TakeFile("carabiner.step", 2_000_000, opens = false, picked = false),
            ),
        )
        Look.at("mw-take-zip") { OverSite { TakeSheetContent(zip, {}, {}, {}) } }
    }

    /** The take sheet as it sits over the tab: the site dimmed behind, the sheet's rounded top and handle. */
    @Composable
    private fun OverSite(content: @Composable () -> Unit) {
        Box(Modifier.fillMaxSize()) {
            MakerWorldTab(page.copy(loading = null), {}, {}, {}) { m -> Site(m) }
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.32f)))
            Surface(
                shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                // As wide as Material's sheet gets (640 dp): on a phone on its side it doesn't stretch across.
                modifier = Modifier.align(Alignment.BottomCenter).widthIn(max = 640.dp).fillMaxWidth(),
            ) {
                Column(Modifier.navigationBarsPadding()) {
                    Box(Modifier.fillMaxWidth().padding(vertical = 16.dp), contentAlignment = Alignment.Center) {
                        Box(Modifier.size(32.dp, 4.dp).clip(RoundedCornerShape(2.dp)).background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)))
                    }
                    content()
                }
            }
        }
    }

    /** A stand-in for the website: grey blocks where its header, filters and model cards would be. Nothing of MakerWorld's own. */
    @Composable
    private fun Site(modifier: Modifier) {
        val page = Color(0xFFF3F4F6)
        val block = Color(0xFFDADDE2)
        val ink = Color(0xFFB4B9C1)
        Column(modifier.background(page)) {
            Row(Modifier.fillMaxWidth().background(Color.White).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(28.dp).clip(RoundedCornerShape(6.dp)).background(Color(0xFF8BC7A0)))
                Spacer(Modifier.width(10.dp))
                Box(Modifier.weight(1f).height(36.dp).clip(RoundedCornerShape(18.dp)).background(Color(0xFFECEEF1)))
                Spacer(Modifier.width(10.dp))
                Box(Modifier.size(28.dp).clip(RoundedCornerShape(14.dp)).background(block))
            }
            Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                repeat(4) { Box(Modifier.width(64.dp).height(28.dp).clip(RoundedCornerShape(14.dp)).background(Color.White)) }
            }
            repeat(3) {
                Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    repeat(2) {
                        Column(Modifier.weight(1f).clip(RoundedCornerShape(10.dp)).background(Color.White)) {
                            Box(Modifier.fillMaxWidth().aspectRatio(1.25f).background(block))
                            Box(Modifier.padding(start = 8.dp, top = 8.dp).width(110.dp).height(10.dp).background(ink))
                            Box(Modifier.padding(start = 8.dp, top = 6.dp, bottom = 10.dp).width(70.dp).height(8.dp).background(block))
                        }
                    }
                }
            }
        }
    }
}
