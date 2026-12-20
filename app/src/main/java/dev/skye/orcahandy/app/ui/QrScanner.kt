@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package dev.skye.orcahandy.app.ui

import dev.skye.orcahandy.core.log.OrcaLog
import dev.skye.orcahandy.core.log.logFailure
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.material3.Slider
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.Camera
import android.Manifest
import android.content.pm.PackageManager
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.NotFoundException
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.delay

/**
 * Scans OrcaHandy Cam's pairing code with this phone's camera (OrcaHandy's own scanner, and
 * the phone's camera app keeps working too). Only a Cam link is taken; anything else says so.
 */
@Composable
internal fun CamCodeScanner(onFound: (CamPrefill) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var allowed by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    var refused by remember { mutableStateOf(false) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        allowed = granted
        refused = !granted
    }
    LaunchedEffect(Unit) { if (!allowed) ask.launch(Manifest.permission.CAMERA) }
    var note by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(note) {
        if (note != null) {
            delay(2_500)
            note = null
        }
    }

    PageDialog(onDismiss, dark = true) {
        Scaffold(
            containerColor = Color.Black,
            contentWindowInsets = SafeContentInsets,
            topBar = {
                TopAppBar(
                    title = { Text("Scan the Cam's code", color = Color.White) },
                    navigationIcon = { Named("Close") { IconButton(onClick = onDismiss) { Icon(OrcaIcons.Close, contentDescription = "Close", tint = Color.White) } } },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Black),
                    windowInsets = SafeBarInsets, expandedHeight = barHeight(),
                )
            },
        ) { padding ->
            Box(Modifier.padding(padding).fillMaxSize(), contentAlignment = Alignment.Center) {
                when {
                    allowed -> {
                        QrCameraView(
                            onText = { text ->
                                val cam = camPrefill(text)
                                if (cam != null) onFound(cam) else note = "Not an OrcaHandy Cam code."
                                cam != null
                            },
                        )
                        // Where to hold the code.
                        Box(
                            Modifier
                                .size(240.dp)
                                .border(3.dp, Color.White.copy(alpha = 0.85f), MaterialTheme.shapes.extraLarge),
                        )
                        Column(
                            Modifier.align(Alignment.BottomCenter).padding(24.dp).fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(
                                note ?: "In Cam, tap Pairing code.",
                                color = Color.White,
                                textAlign = TextAlign.Center,
                                modifier = Modifier
                                    .background(Color.Black.copy(alpha = 0.55f), MaterialTheme.shapes.large)
                                    .padding(horizontal = 16.dp, vertical = 10.dp),
                            )
                        }
                    }
                    else -> Column(
                        Modifier.padding(32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        Text(
                            if (refused) "Needs the camera to scan. No picture is kept."
                            else "Asking for the camera…",
                            color = Color.White,
                            textAlign = TextAlign.Center,
                        )
                        if (refused) Button(onClick = { ask.launch(Manifest.permission.CAMERA) }) { Text("Allow the camera") }
                    }
                }
            }
        }
    }
}

/**
 * The back camera's picture, read for QR codes about five times a second. [onText] returns true to
 * stop. Zoom in on a code across the room (pinch, or the slider and its shortcuts); tap to focus.
 */
@Composable
private fun QrCameraView(onText: (String) -> Boolean) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current
    val analyzer = remember { Executors.newSingleThreadExecutor() }
    val done = remember { AtomicBoolean(false) }
    val reader = remember { QRCodeReader() }
    val hints = remember { mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE), DecodeHintType.TRY_HARDER to true) }
    val lastTry = remember { longArrayOf(0L) }
    val main = remember { ContextCompat.getMainExecutor(context) }
    var provider by remember { mutableStateOf<ProcessCameraProvider?>(null) }
    var camera by remember { mutableStateOf<Camera?>(null) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var zoomRange by remember { mutableStateOf(1f..1f) }
    var preview by remember { mutableStateOf<PreviewView?>(null) }
    fun zoomTo(ratio: Float) {
        val target = ratio.coerceIn(zoomRange.start, zoomRange.endInclusive)
        zoom = target
        camera?.cameraControl?.setZoomRatio(target)
    }

    Box(Modifier.fillMaxSize()) {
    AndroidView(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(Unit) { detectTransformGestures { _, _, change, _ -> if (change != 1f) zoomTo(zoom * change) } }
            .pointerInput(Unit) {
                detectTapGestures { at ->
                    val view = preview ?: return@detectTapGestures
                    val point = view.meteringPointFactory.createPoint(at.x, at.y)
                    camera?.cameraControl?.startFocusAndMetering(FocusMeteringAction.Builder(point).build())
                }
            },
        factory = { viewContext ->
            val view = PreviewView(viewContext).apply { scaleType = PreviewView.ScaleType.FILL_CENTER }
            preview = view
            val future = ProcessCameraProvider.getInstance(viewContext)
            future.addListener({
                val cameras = runCatching { future.get() }.logFailure("OrcaScan", "opening the camera for a QR code").getOrNull() ?: return@addListener
                provider = cameras
                val preview = Preview.Builder().build().also { it.surfaceProvider = view.surfaceProvider }
                val analysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                analysis.setAnalyzer(analyzer) { image ->
                    image.use {
                        val now = System.currentTimeMillis()
                        if (done.get() || now - lastTry[0] < 200) return@use
                        lastTry[0] = now
                        val text = decode(image, reader, hints) ?: return@use
                        main.execute { if (!done.get() && onText(text)) done.set(true) }
                    }
                }
                runCatching {
                    cameras.unbindAll()
                    val bound = cameras.bindToLifecycle(lifecycle, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
                    camera = bound
                    bound.cameraInfo.zoomState.value?.let { state -> zoomRange = state.minZoomRatio..state.maxZoomRatio.coerceAtMost(10f) }
                }.onFailure { Log.w("QrScanner", "camera not bound", it) }
            }, main)
            view
        },
    )
        if (zoomRange.endInclusive > zoomRange.start) {
            Column(
                Modifier.align(Alignment.BottomCenter).padding(start = 32.dp, end = 32.dp, bottom = 96.dp).fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                val ratios = listOf(1f, 2f, 4f).filter { it in zoomRange }
                ChoicePills(
                    ratios.map { "${it.toInt()}×" }, ratios.indexOfFirst { kotlin.math.abs(zoom - it) < 0.05f }, { zoomTo(ratios[it]) }, onPicture = true,
                )
                Slider(
                    value = zoom,
                    onValueChange = { zoomTo(it) },
                    valueRange = zoomRange,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            done.set(true)
            runCatching { provider?.unbindAll() }
            analyzer.shutdown()
        }
    }
}

private var lastDecodeFailureLog = 0L

/** The QR code's text in [image]'s brightness plane, or null. */
private fun decode(image: ImageProxy, reader: QRCodeReader, hints: Map<DecodeHintType, Any>): String? {
    val plane = image.planes.firstOrNull() ?: return null
    val buffer = plane.buffer
    val data = ByteArray(buffer.remaining()).also { buffer.get(it) }
    val width = image.width
    val height = image.height
    // The row stride may be wider than the picture: the source reads rows at that stride.
    val source = PlanarYUVLuminanceSource(data, plane.rowStride, height, 0, 0, width, height, false)
    return try {
        reader.decode(BinaryBitmap(HybridBinarizer(source)), hints).text
    } catch (none: NotFoundException) {
        null
    } catch (other: Exception) {
        val now = System.currentTimeMillis()
        // About five tries a second: one line a minute is enough.
        if (now - lastDecodeFailureLog > 60_000L) {
            lastDecodeFailureLog = now
            OrcaLog.failed("OrcaScan", "reading a QR code picture", other)
        }
        null
    } finally {
        reader.reset()
    }
}
