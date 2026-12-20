package dev.skye.orcahandy.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import dev.skye.orcahandy.app.files.FilePictures
import dev.skye.orcahandy.app.makerworld.LocalPictures
import dev.skye.orcahandy.app.makerworld.MakerWorldBrowser
import dev.skye.orcahandy.app.makerworld.MakerWorldComments
import dev.skye.orcahandy.app.makerworld.PictureSource
import dev.skye.orcahandy.app.ui.makerworld.CommentActions
import dev.skye.orcahandy.app.ui.makerworld.ComposerContent
import dev.skye.orcahandy.app.ui.makerworld.deleteText
import dev.skye.orcahandy.app.ui.makerworld.deleteTitle
import dev.skye.orcahandy.app.ui.makerworld.MakerWorldModelPage
import dev.skye.orcahandy.app.ui.makerworld.PictureViewerContent
import dev.skye.orcahandy.app.ui.makerworld.RateContent
import dev.skye.orcahandy.app.ui.makerworld.ReportContent
import dev.skye.orcahandy.app.ui.makerworld.SavePicture
import dev.skye.orcahandy.core.slicer.scene.Mat4
import dev.skye.orcahandy.core.slicer.scene.MeshPicture
import dev.skye.orcahandy.core.slicer.scene.PicturePart
import dev.skye.orcahandy.core.slicer.scene.Shape
import dev.skye.orcahandy.core.sources.makerworld.MwCard
import dev.skye.orcahandy.core.sources.makerworld.MwComment
import dev.skye.orcahandy.core.sources.makerworld.MwCommentKind
import dev.skye.orcahandy.core.sources.makerworld.MwDesigner
import dev.skye.orcahandy.core.sources.makerworld.MwModel
import dev.skye.orcahandy.core.sources.makerworld.MwMyRating
import dev.skye.orcahandy.core.sources.makerworld.MwProfile
import dev.skye.orcahandy.core.sources.makerworld.MwReason
import dev.skye.orcahandy.core.sources.makerworld.MwUser
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Comments you can act on: a thread with its buttons and replies, the composer (two pictures, the @ list up), the
 * report sheet, a print's stars, the viewer with Save, the delete question. Made-up people, words and pictures.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = dev.skye.orcahandy.app.OrcaHandyApplication::class)
class MakerWorldCommentsLookTest {
    private val me = 777L
    private val day = 24 * 3600 * 1000L
    private fun ago(ms: Long) = java.time.Instant.ofEpochMilli(Look.NOW - ms).toString()

    private val bitmaps: Map<String, android.graphics.Bitmap> by lazy {
        fun picture(shape: Shape, colour: Int, ground: Int, w: Int, h: Int): android.graphics.Bitmap {
            val model = FilePictures.bitmapOf(MeshPicture.render(listOf(PicturePart(shape.mesh(30f), Mat4.identity(), colour)), 256), 256)
            val out = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
            val c = android.graphics.Canvas(out)
            c.drawColor(ground)
            val side = minOf(w, h) * 0.8f
            c.drawBitmap(model, null, android.graphics.RectF((w - side) / 2, (h - side) / 2, (w + side) / 2, (h + side) / 2), null)
            return out
        }
        mapOf(
            "look://0" to picture(Shape.BALL, 0xFFD63B3B.toInt(), 0xFF3A3F44.toInt(), 400, 300),
            "look://1" to picture(Shape.CYLINDER, 0xFF00AE42.toInt(), 0xFFE8E2D8.toInt(), 300, 300),
            "look://2" to picture(Shape.BLOCK, 0xFF8E9AA6.toInt(), 0xFF2B3A4A.toInt(), 400, 300),
            "look://3" to picture(Shape.CONE, 0xFFF2B33D.toInt(), 0xFFD9E4EC.toInt(), 300, 300),
            "look://4" to picture(Shape.CYLINDER, 0xFFB98CE0.toInt(), 0xFF443A33.toInt(), 300, 300),
            "look://5" to picture(Shape.BLOCK, 0xFF3D7DD6.toInt(), 0xFFECECEC.toInt(), 300, 400),
        )
    }

    private fun source() = object : PictureSource {
        override fun cached(url: String, width: Int) = bitmaps[url]
        override suspend fun load(url: String, width: Int) = bitmaps[url]
    }

    private val model = MwModel(
        card = MwCard(
            id = 1, title = "AMS riser with drawer for P2S and X1", picture = "look://2", portrait = false,
            designer = MwDesigner(1, "maker_juno", null),
            likes = 34400, downloads = 61200, prints = 40100, collections = 9000, boosts = 2060, nsfw = false, printable = true,
            staffPick = true, tags = listOf("ams", "riser"), licence = "Standard Digital File License",
        ),
        summary = "A riser that lifts the AMS so the spools feed straight in, with a drawer for nozzles and tools.",
        pictures = listOf("look://2", "look://0", "look://5"),
        profiles = listOf(
            MwProfile(
                id = 12, title = "P2S: riser and drawer, one plate each", seconds = 6 * 3600L + 600, grams = 286.0, plates = 2, needAms = false,
                colours = 1, filaments = emptyList(), printerCode = "N7", otherPrinterCodes = emptyList(), nozzle = 0.4, rating = 4.9, ratings = 12,
                downloads = 100, prints = 50, picture = "look://5", pictures = emptyList(), isDefault = false,
            ),
        ),
        categories = listOf("3D Printer"),
    )

    private fun c(
        id: Long, who: String, text: String, time: String, likes: Int, uid: Long, kind: MwCommentKind = MwCommentKind.COMMENT,
        pictures: List<String> = emptyList(), stars: Int? = null, liked: Boolean = false, replies: Int = 0,
        first: List<MwComment> = emptyList(), answers: String? = null, edited: Boolean = false,
    ) = MwComment(
        id = id, who = who, avatar = null, text = text, time = time, likes = likes, replies = replies, pictures = pictures, stars = stars,
        kind = kind, liked = liked, uid = uid, handle = who.replace(" ", ""), edited = edited, answers = answers, firstReplies = first,
    )

    private val thread by lazy {
        val rating = c(
            1, "Filamentalist", "Printed both parts on my P2S with the 0.2 mm profile. The drawer slides nicely and nothing needed supports. Thanks!",
            ago(3 * day), 42, 11, MwCommentKind.RATING, listOf("look://1", "look://4", "look://3"), 5, liked = true, replies = 7,
            first = listOf(
                c(101, "maker_juno", "Glad it worked! The drawer was the hardest part to get right.", ago(2 * day), 6, 1, MwCommentKind.RATING_REPLY),
                c(102, "BedSlinger", "@maker_juno any chance of a version for the AMS 2 Pro?", ago(1 * day), 1, 12, MwCommentKind.RATING_REPLY, answers = "maker_juno"),
            ),
        )
        val mine = c(2, "Robin", "Does the drawer fit 0.6 mm nozzles in their boxes?", ago(5 * 3600_000L), 3, me, edited = true)
        val other = c(
            3, "Oak & Nozzle", "Works well. The riser's feet want a brim in a cold room, and PETG works too with slower outer walls.",
            "2025-11-05T08:26:02Z", 12, 13, pictures = listOf("look://0"),
        )
        MakerWorldBrowser.CommentsState(comments = listOf(rating, mine, other), total = 27, loading = false, end = false)
    }

    private val pending = MwMyRating(
        id = 9, designId = 1, instanceId = 12, stars = 0, printed = true, profile = "P2S: riser and drawer, one plate each",
        words = "", pictures = emptyList(), uid = me,
    )

    /** The model page scrolled to [from] (upright: 5 is About, just above "Comments (27)"; on its side one further on). */
    @Composable
    private fun Page(actions: CommentActions?, from: Int = 5) {
        MakerWorldModelPage(
            card = model.card, model = model, loading = false, problem = null, printerCode = "N7", taking = false, trouble = null,
            onBack = {}, onWebsite = {}, onRetry = {}, onTake = {},
            liked = false, onLike = {}, onSave = {}, onShare = {}, comments = thread,
            list = rememberLazyListState(initialFirstVisibleItemIndex = from),
            commentActions = actions,
        )
    }

    /** A comment with its buttons, a rating with its replies open and more to read, your own comment, your print to rate. */
    @Test
    fun aThread() {
        Look.at("comments-thread", AppTab.MAKERWORLD) {
            CompositionLocalProvider(LocalPictures provides source()) {
                Page(CommentActions(me = me, pending = pending))
            }
        }
        // Further down: the rest of the thread to read, your own comment (edited, ⋮ has Edit and Delete), another one.
        Look.at("comments-thread-yours", AppTab.MAKERWORLD) {
            CompositionLocalProvider(LocalPictures provides source()) {
                Page(CommentActions(me = me, pending = pending), from = 9)
            }
        }
    }

    /** The composer: a reply being written with two pictures, and the @ list up under the words. */
    @Test
    fun theComposer() {
        val people = listOf(
            MwUser(1, "maker_juno", "maker_juno", null),
            MwUser(2, "BambuLab", "Bambu Lab", null),
            MwUser(3, "BambuFilament", "Bambu Filament", null),
        )
        val text = "Printed it on my P2S too, the drawer is great. Thanks @b"
        Look.at("comments-composer") {
            CompositionLocalProvider(LocalPictures provides source()) {
                OverPage {
                    ComposerContent(
                        title = "Replying to Filamentalist", quote = thread.comments.first().text,
                        value = TextFieldValue(text, TextRange(text.length)), onValue = {},
                        pictures = listOf(MakerWorldComments.Picture(remote = "look://1"), MakerWorldComments.Picture(remote = "look://3")),
                        onAdd = {}, onRemove = {}, people = people, onPerson = {},
                        working = null, problem = null, send = "Post", onSend = {}, onCancel = {}, focus = false,
                    )
                }
            }
        }
        // Posting: the pictures going up, said in words.
        Look.at("comments-composer-posting") {
            CompositionLocalProvider(LocalPictures provides source()) {
                OverPage {
                    ComposerContent(
                        title = "New comment", quote = null,
                        value = TextFieldValue("Printed it on my P2S, the drawer is great."), onValue = {},
                        pictures = listOf(MakerWorldComments.Picture(remote = "look://1"), MakerWorldComments.Picture(remote = "look://3")),
                        onAdd = {}, onRemove = {}, people = null, onPerson = {},
                        working = "Uploading picture 2 of 2…", problem = null, send = "Post", onSend = {}, onCancel = {}, focus = false,
                    )
                }
            }
        }
    }

    @Test
    fun theReportSheet() {
        val reasons = listOf(
            MwReason(65, "Hate speech"), MwReason(66, "Promotes terrorism"), MwReason(67, "Harassment or bullying"),
            MwReason(68, "Unwanted commercial content or spam"), MwReason(69, "Pornography or sexually explicit material"), MwReason(70, "Misinformation"),
        )
        Look.at("comments-report") {
            CompositionLocalProvider(LocalPictures provides source()) {
                OverPage {
                    ReportContent(
                        thread.comments[2], reasons, failed = false, onRetry = {}, picked = 68, onPick = {},
                        words = "", onWords = {}, working = null, problem = null, onSend = {}, onCancel = {},
                    )
                }
            }
        }
    }

    @Test
    fun theRateSheet() {
        Look.at("comments-rate") {
            CompositionLocalProvider(LocalPictures provides source()) {
                OverPage {
                    RateContent(
                        title = "Rate your print", profile = pending.profile, maxStars = 5, stars = 4, onStars = {},
                        text = "Printed fine on the P2S. The drawer needed a little sanding.", onText = {},
                        pictures = listOf(MakerWorldComments.Picture(remote = "look://5")), onAdd = {}, onRemove = {},
                        working = null, problem = null, onSend = {}, onCancel = {},
                    )
                }
            }
        }
        // A print MakerWorld has as failed: 3 stars at most.
        Look.at("comments-rate-failed") {
            CompositionLocalProvider(LocalPictures provides source()) {
                OverPage {
                    RateContent(
                        title = "Rate your print", profile = pending.profile, maxStars = 3, stars = 2, onStars = {},
                        text = "", onText = {}, pictures = emptyList(), onAdd = {}, onRemove = {},
                        working = null, problem = null, onSend = {}, onCancel = {},
                    )
                }
            }
        }
    }

    @Test
    fun theViewerWithSave() {
        val save = SavePicture { _, _ -> }
        Look.at("comments-viewer") {
            CompositionLocalProvider(LocalPictures provides source()) {
                PictureViewerContent(listOf("look://1", "look://4", "look://3"), 0, null, save, {})
            }
        }
        Look.at("comments-viewer-saved") {
            CompositionLocalProvider(LocalPictures provides source()) {
                PictureViewerContent(listOf("look://1", "look://4", "look://3"), 1, null, save, {}, savedNote = "Saved to Gallery")
            }
        }
    }

    /**
     * Deleting your own: asked first. The app's pop-up grows in from the tap with an animation the PC drawing doesn't run
     * (it stays see-through), so its card is drawn here as it ends up: Material's dialog, with the question's own words.
     */
    @Test
    fun theDeleteQuestion() {
        val yours = thread.comments[1]
        Look.at("comments-delete") {
            CompositionLocalProvider(LocalPictures provides source()) {
                Box(Modifier.fillMaxSize()) {
                    Page(null)
                    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.6f)))
                    Surface(
                        shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier.align(Alignment.Center).padding(horizontal = 24.dp).widthIn(min = 280.dp, max = 400.dp),
                    ) {
                        Column(Modifier.padding(24.dp)) {
                            Text(deleteTitle(yours), style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onSurface)
                            Text(deleteText(yours), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 16.dp))
                            Row(Modifier.fillMaxWidth().padding(top = 24.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                                TextButton(onClick = {}) { Text("Cancel") }
                                TextButton(onClick = {}) { Text("Delete", color = MaterialTheme.colorScheme.error) }
                            }
                        }
                    }
                }
            }
        }
    }

    /** A sheet as it sits over the model page: the page dimmed behind, the sheet's rounded top and handle. */
    @Composable
    private fun OverPage(content: @Composable () -> Unit) {
        Box(Modifier.fillMaxSize()) {
            Page(null)
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.32f)))
            Surface(
                shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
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
}
