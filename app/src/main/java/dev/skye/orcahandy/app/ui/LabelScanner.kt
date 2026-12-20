package dev.skye.orcahandy.app.ui

import dev.skye.orcahandy.core.log.logFailure
import android.Manifest
import android.content.pm.PackageManager
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import dev.skye.orcahandy.core.stats.SpoolLabel
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Point the camera at a spool's label (#12: text recognition): the brand, material and net weight
 * it finds ([SpoolLabel]) build up over a few seconds, and "Use these" fills in the new spool. On the phone
 * only (ML Kit's bundled model); no picture is kept.
 */
@Composable
internal fun LabelScanner(onUse: (SpoolLabel.Guess) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var allowed by remember { mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
    var refused by remember { mutableStateOf(false) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        allowed = granted
        refused = !granted
    }
    LaunchedEffect(Unit) { if (!allowed) ask.launch(Manifest.permission.CAMERA) }
    var found by remember { mutableStateOf(SpoolLabel.Guess(null, null, null)) }
    PageDialog(onDismiss, dark = true) {
        Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
            if (allowed) {
                LabelCameraView { guess ->
                    // Each picture adds what it read; what was found stays (the first reading of each wins).
                    found = SpoolLabel.Guess(found.brand ?: guess.brand, found.material ?: guess.material, found.netGrams ?: guess.netGrams)
                }
            } else {
                Text(
                    if (refused) "Needs the camera to read the label. No picture is kept." else "Asking for the camera…",
                    color = Color.White,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(32.dp),
                )
            }
            Column(
                Modifier.align(Alignment.BottomCenter).padding(24.dp).fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.6f), MaterialTheme.shapes.large).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    if (found.empty) "Point the camera at the spool's label…"
                    else listOfNotNull(found.brand, found.material, found.netGrams?.let { if (it % 1000 == 0) "${it / 1000} kg" else "$it g" }).joinToString(" · "),
                    color = Color.White,
                    style = MaterialTheme.typography.titleMedium,
                )
                Button(onClick = { onUse(found) }, enabled = !found.empty, modifier = Modifier.fillMaxWidth()) { Text("Use these") }
                TextButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) { Text("Cancel", color = Color.White) }
            }
        }
    }
}

@Composable
private fun LabelCameraView(onGuess: (SpoolLabel.Guess) -> Unit) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current
    val analyzer = remember { Executors.newSingleThreadExecutor() }
    val recognizer = remember { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }
    val busy = remember { AtomicBoolean(false) }
    val stopped = remember { AtomicBoolean(false) }
    val lastTry = remember { longArrayOf(0L) }
    val main = remember { ContextCompat.getMainExecutor(context) }
    var provider by remember { mutableStateOf<ProcessCameraProvider?>(null) }
    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { viewContext ->
            val view = PreviewView(viewContext).apply { scaleType = PreviewView.ScaleType.FILL_CENTER }
            val future = ProcessCameraProvider.getInstance(viewContext)
            future.addListener({
                val cameras = runCatching { future.get() }.logFailure("OrcaScan", "opening the camera for a spool label").getOrNull() ?: return@addListener
                provider = cameras
                val preview = Preview.Builder().build().also { it.surfaceProvider = view.surfaceProvider }
                val analysis = ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
                analysis.setAnalyzer(analyzer) { image ->
                    val now = System.currentTimeMillis()
                    val media = image.image
                    // About two readings a second, one at a time.
                    if (stopped.get() || media == null || now - lastTry[0] < 500 || !busy.compareAndSet(false, true)) {
                        image.close()
                        return@setAnalyzer
                    }
                    lastTry[0] = now
                    recognizer.process(InputImage.fromMediaImage(media, image.imageInfo.rotationDegrees))
                        .addOnSuccessListener { text ->
                            val guess = SpoolLabel.read(text.text)
                            if (!guess.empty) main.execute { if (!stopped.get()) onGuess(guess) }
                        }
                        .addOnFailureListener { Log.w("LabelScanner", "label not read: ${it.javaClass.simpleName}") }
                        .addOnCompleteListener {
                            image.close()
                            busy.set(false)
                        }
                }
                runCatching {
                    cameras.unbindAll()
                    cameras.bindToLifecycle(lifecycle, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
                }.onFailure { Log.w("LabelScanner", "camera not bound", it) }
            }, main)
            view
        },
    )
    DisposableEffect(Unit) {
        onDispose {
            stopped.set(true)
            runCatching { provider?.unbindAll() }
            runCatching { recognizer.close() }
            analyzer.shutdown()
        }
    }
}
