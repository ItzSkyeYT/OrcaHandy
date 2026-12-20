package dev.skye.orcahandy.app.ui

import dev.skye.orcahandy.core.log.OrcaLog
import dev.skye.orcahandy.core.log.logFailure
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Log
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import dev.skye.orcahandy.camcore.CamPeers
import java.io.Closeable
import java.io.File
import java.net.Inet4Address
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * "Get OrcaHandy Cam": OrcaHandy carries the Cam APK and hands it to the spare phone, with
 * nothing published anywhere. A QR code points the spare phone's camera at a small download from
 * this phone, over the home Wi-Fi, while this screen is open; or Android's share sheet sends it.
 */
@Composable
fun GetCamDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    var apk by remember { mutableStateOf<File?>(null) }
    var link by remember { mutableStateOf<String?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        apk = withContext(Dispatchers.IO) { runCatching { camApk(context) }.logFailure(TAG, "preparing the Cam APK").getOrNull() }
        OrcaLog.i(TAG, "Cam hand-over: APK ${apk?.let { "ready, ${it.length()} bytes" } ?: "not in this build"}")
        if (apk == null) problem = "This build has no OrcaHandy Cam."
    }
    DisposableEffect(apk) {
        val file = apk ?: return@DisposableEffect onDispose { }
        val address = wifiAddress(context)
        var server: CamApkServer? = null
        if (address == null) {
            problem = "Needs Wi-Fi. Or share it instead."
        } else {
            server = runCatching { CamApkServer(file).also { it.start() } }.logFailure(TAG, "starting the Cam download server").getOrNull()
            server?.let { OrcaLog.i(TAG, "Cam hand-over: download offered on this Wi-Fi, port ${it.port}") }
            link = server?.let { "http://$address:${it.port}/${it.token}/OrcaHandy-Cam.apk" }
            if (link == null) problem = "Can't offer it on this network. Share it instead."
        }
        onDispose {
            if (server != null) OrcaLog.i(TAG, "Cam hand-over: download closed")
            server?.close()
        }
    }

    AppDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(OrcaIcons.Videocam, contentDescription = null) },
        title = { Text("Get OrcaHandy Cam") },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                val current = link
                if (current != null) {
                    Text(
                        "Scan this with the spare phone, then allow the install.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    val qr = remember(current) { qrBitmap(current, 640) }
                    Box(Modifier.background(Color.White).padding(10.dp)) {
                        Image(qr.asImageBitmap(), contentDescription = "Download code for OrcaHandy Cam", modifier = Modifier.size(220.dp))
                    }
                    Text(current, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
                    Text(
                        "Same Wi-Fi. Keep this open.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                } else {
                    Text(problem ?: "Getting it ready…", style = MaterialTheme.typography.bodyMedium)
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
        dismissButton = {
            apk?.let { file ->
                TextButton(onClick = { shareApk(context, file) }) { Text("Share instead") }
            }
        },
    )
}

/** The Cam APK OrcaHandy carries, copied where it can be served and shared from. */
private fun camApk(context: Context): File {
    val dir = File(context.cacheDir, "handover").apply { mkdirs() }
    val target = File(dir, "OrcaHandy-Cam.apk")
    context.assets.open("cam/orcahandy-cam.apk").use { input -> target.outputStream().use { input.copyTo(it) } }
    return target
}

private fun shareApk(context: Context, file: File) {
    runCatching {
        val uri = FileProvider.getUriForFile(context, context.packageName + ".files", file)
        val send = Intent(Intent.ACTION_SEND)
            .setType("application/vnd.android.package-archive")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(Intent.createChooser(send, "Send OrcaHandy Cam").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        OrcaLog.i(TAG, "Cam hand-over: share sheet opened")
    }.onFailure { Log.w("CamHandOver", "share failed", it) }.logFailure(TAG, "sharing the Cam APK")
}

/** This phone's address on its Wi-Fi, or null when it isn't on one. */
private fun wifiAddress(context: Context): String? {
    val connectivity = context.getSystemService(ConnectivityManager::class.java) ?: return null
    val network = connectivity.allNetworks.firstOrNull { network ->
        connectivity.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
    } ?: return null
    return connectivity.getLinkProperties(network)?.linkAddresses
        ?.map { it.address }
        ?.filterIsInstance<Inet4Address>()
        ?.firstOrNull { it.isSiteLocalAddress }
        ?.hostAddress
}

private fun qrBitmap(text: String, size: Int): Bitmap {
    val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, mapOf(EncodeHintType.MARGIN to 1))
    val pixels = IntArray(size * size) { if (matrix[it % size, it / size]) AndroidColor.BLACK else AndroidColor.WHITE }
    return Bitmap.createBitmap(pixels, size, size, Bitmap.Config.RGB_565)
}

/**
 * Serves one file, once asked by its secret path, to the home network only (Cam's own rule:
 * loopback, private and link-local addresses, Tailscale, never mobile data). Anything else is 404.
 */
internal class CamApkServer(private val file: File) : Closeable {
    val token: String = buildString { val r = SecureRandom(); repeat(16) { append("abcdefghjkmnpqrstuvwxyz23456789"[r.nextInt(31)]) } }
    private val running = AtomicBoolean(true)
    private val socket = ServerSocket(0)
    val port: Int get() = socket.localPort

    fun start() {
        Thread({
            while (running.get()) {
                val client = try {
                    socket.accept()
                } catch (closed: Exception) {
                    if (running.get()) OrcaLog.failed(TAG, "Cam hand-over: accepting a download", closed)
                    break
                }
                Thread({ serve(client) }, "cam-handover-client").apply { isDaemon = true; start() }
            }
        }, "cam-handover").apply { isDaemon = true; start() }
    }

    private fun serve(client: Socket) {
        client.use {
            if (!CamPeers.allowed(client.inetAddress, client.localAddress)) {
                OrcaLog.w(TAG, "Cam hand-over: a phone outside this network was turned away")
                return
            }
            client.soTimeout = 15_000
            val request = client.getInputStream().bufferedReader(Charsets.ISO_8859_1).readLine().orEmpty()
            val out = client.getOutputStream()
            val wanted = "GET /$token/OrcaHandy-Cam.apk "
            if (!request.startsWith(wanted)) {
                OrcaLog.w(TAG, "Cam hand-over: a request for something else, answered 404")
                out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                return
            }
            out.write(
                ("HTTP/1.1 200 OK\r\nContent-Type: application/vnd.android.package-archive\r\n" +
                    "Content-Disposition: attachment; filename=\"OrcaHandy-Cam.apk\"\r\n" +
                    "Content-Length: ${file.length()}\r\nConnection: close\r\n\r\n").toByteArray(),
            )
            file.inputStream().use { it.copyTo(out) }
            out.flush()
            OrcaLog.i(TAG, "Cam hand-over: APK sent (${file.length()} bytes)")
        }
    }

    override fun close() {
        running.set(false)
        runCatching { socket.close() }
    }
}

private const val TAG = "OrcaCam"
