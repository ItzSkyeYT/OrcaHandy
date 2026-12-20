// iOS versions of small Android-only UI files: the IP camera's lens controls (IpCameraControls.kt), the progress
// card for sharing (ProgressShare.kt), the NFC spool tags (SpoolTagReader.kt) and turning to full screen (CameraTurn.kt). Same names and signatures; on iOS
// they do less, as each note says. (OrcaHandy on iOS.)
package dev.skye.orcahandy.app.ui

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import dev.skye.orcahandy.core.stats.SpoolTags
import java.io.File

/** The OrcaHandy Cam's lens, zoom and focus (Android: IpCameraControls.kt). Not on iOS until its camera is. */
class IpCameraController internal constructor() {
    var available by mutableStateOf(false)
    val maxScale: Float? get() = null

    enum class Focus { SENT, FIXED_FOCUS, NOT_NOW }

    fun attach(@Suppress("UNUSED_PARAMETER") zoom: CameraZoom, @Suppress("UNUSED_PARAMETER") handle: CameraHandle) = Unit
    fun focusAt(@Suppress("UNUSED_PARAMETER") fx: Float, @Suppress("UNUSED_PARAMETER") fy: Float): Focus = Focus.NOT_NOW
    fun refocus(): Offset? = null
    fun zoomIn() = Unit
    fun zoomOut() = Unit
    fun zoomLabel(): String = "1x"

    companion object {
        const val PREFS_NAME = "ip_camera"
    }
}

@Composable
fun rememberIpCameraController(source: CameraSource): IpCameraController = remember(source) { IpCameraController() }

@Composable
fun IpCameraControls(
    source: CameraSource,
    modifier: Modifier = Modifier,
    controller: IpCameraController = rememberIpCameraController(source),
    onRefocus: (Offset) -> Unit = {},
) {
    // Nothing to show: controller.available stays false on iOS.
}

/** Issue #28's progress card (Android: ProgressShare.kt). The words are the same; the picture and share sheet come later. */
internal object ProgressShare {
    fun text(printerName: String, job: JobUi): String {
        val details = listOfNotNull(
            listOfNotNull(job.percentText, job.remainingText).joinToString(", ").ifEmpty { null },
            job.etaText?.let { "($it)" },
        ).joinToString(" ")
        return listOfNotNull(printerName.takeIf { it.isNotBlank() }, job.name.takeIf { it.isNotBlank() })
            .joinToString(" · ")
            .let { if (details.isEmpty()) it else "$it: $details" }
    }

    fun render(
        @Suppress("UNUSED_PARAMETER") printerName: String,
        @Suppress("UNUSED_PARAMETER") statusLabel: String,
        @Suppress("UNUSED_PARAMETER") job: JobUi,
        picture: Bitmap?,
        @Suppress("UNUSED_PARAMETER") accent: Int,
    ): Bitmap? = picture

    fun save(@Suppress("UNUSED_PARAMETER") context: Context, @Suppress("UNUSED_PARAMETER") card: Bitmap?): File? = File("share")

    fun open(@Suppress("UNUSED_PARAMETER") context: Context, @Suppress("UNUSED_PARAMETER") file: File, words: String) {
        android.content.ClipboardManager.setPrimaryClip(android.content.ClipData.newPlainText("OrcaHandy", words))
        dev.skye.orcahandy.ios.UiMessages.post("Copied: $words")
    }
}

/** NFC spool tags (Android: SpoolTagReader.kt). The simulator has no NFC, so the Spools screen hides its tag buttons. */
@Composable
fun nfcReady(): Boolean = false

@Composable
fun SpoolTagReader(@Suppress("UNUSED_PARAMETER") listening: Boolean, @Suppress("UNUSED_PARAMETER") onRead: (spool: SpoolTags.TagSpool?, stickerId: String?, problem: String?) -> Unit) = Unit

@Composable
fun SpoolTagWriter(@Suppress("UNUSED_PARAMETER") message: android.nfc.NdefMessage?, @Suppress("UNUSED_PARAMETER") onDone: (result: String, writtenStickerId: String?) -> Unit) = Unit

internal fun stickerIdOf(id: ByteArray?): String? = id?.joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }

/** Turning the phone sideways puts a camera on the whole screen (Android: CameraTurn.kt). Not on iOS yet. */
internal class SidewaysOpener

@Composable
internal fun rememberSidewaysOpener(@Suppress("UNUSED_PARAMETER") enabled: Boolean, @Suppress("UNUSED_PARAMETER") onTurned: () -> Unit): SidewaysOpener =
    remember { SidewaysOpener() }

@Composable
internal fun SidewaysCard(@Suppress("UNUSED_PARAMETER") opener: SidewaysOpener, @Suppress("UNUSED_PARAMETER") modifier: Modifier) = Unit

/** The full-screen camera turns with the phone, rotation lock or not (Android: CameraTurn.kt). iOS turns by itself. */
@Composable
internal fun FollowThePhone() = Unit
