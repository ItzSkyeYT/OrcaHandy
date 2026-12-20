package dev.skye.orcahandy.cam

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.util.Log
import dev.skye.orcahandy.core.lan.BambuDiscovery
import dev.skye.orcahandy.core.lan.LanPrinterConfig
import dev.skye.orcahandy.core.lan.camera.AccessUnit
import dev.skye.orcahandy.core.lan.camera.CameraException
import dev.skye.orcahandy.core.lan.camera.CameraListener
import dev.skye.orcahandy.core.lan.camera.RtspCameraClient
import dev.skye.orcahandy.core.lan.camera.VideoFormat
import java.io.Closeable
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.webrtc.CapturerObserver
import org.webrtc.EglBase

/**
 * The printer a viewer asked the Cam to relay, as the viewer's phone sent it for this viewing only
 * (the access code is never stored on the Cam's phone). [toString] leaves the code out.
 */
internal data class RelayTarget(
    val host: String,
    val serial: String,
    val accessCode: String,
    val certificateSha256: String?,
) {
    override fun toString(): String = "RelayTarget(printer …${serial.takeLast(4)})"
}

/**
 * Option 2: the printer's own camera, read here at home with OrcaHandy's printer
 * camera client (user bblp, the access code, TLS checked against the printer's serial and pinned
 * certificate, as OrcaHandy does at home), decoded by [CamRelay] into the Cam's printer track, which
 * its internet link sends to the viewer instead of the Cam's own camera.
 *
 * The printer is looked for at the address the viewer sent; when that doesn't answer, by its serial
 * in its own announcement on this network. Needs Android 9 ([available]).
 * [onFirstPicture] and [onStopped] come from its own threads; after [onStopped] it is finished.
 */
internal class CamPrinterRelay(
    private val context: Context,
    private val egl: EglBase.Context,
    private val observer: CapturerObserver,
    val target: RelayTarget,
    private val onFirstPicture: () -> Unit,
    private val onStopped: (reason: String) -> Unit,
) : Closeable {
    private val thread = Executors.newSingleThreadScheduledExecutor { Thread(it, "cam-printer-relay").apply { isDaemon = true } }
    @Volatile private var closed = false
    @Volatile private var client: RtspCameraClient? = null
    @Volatile private var decoder: CamRelay? = null
    @Volatile private var started = false
    private val stoppedOnce = java.util.concurrent.atomic.AtomicBoolean(false)

    fun start() {
        thread.execute { run() }
        // A camera that never sends a picture is no relay: say so rather than leave the viewer waiting.
        thread.schedule({ if (!started) stop("The printer's camera didn't send a picture") }, FIRST_PICTURE_WITHIN_S, TimeUnit.SECONDS)
    }

    private fun run() {
        if (closed) return
        if (!available) return stop("Android too old to relay the printer's camera")
        val host = findPrinter() ?: return stop("The printer isn't answering on the Cam's network")
        if (closed) return
        Log.i(TAG, "relaying printer …${target.serial.takeLast(4)} from $host")
        val config = LanPrinterConfig(
            id = "relay",
            name = "Printer",
            host = host,
            serial = target.serial,
            accessCode = target.accessCode,
            certificateSha256 = target.certificateSha256,
        )
        val listener = object : CameraListener {
            override fun onFormat(format: VideoFormat) {
                if (closed) return
                decoder?.close()
                val made = runCatching {
                    CamRelay(egl, observer, format) {
                        if (!started) {
                            started = true
                            Log.i(TAG, "relay: first picture (${format.width}x${format.height})")
                            runCatching(onFirstPicture)
                        }
                    }
                }.onFailure { Log.w(TAG, "relay decoder not made: ${it.javaClass.simpleName}") }.getOrNull()
                decoder = made
                // Closed meanwhile (the last viewer left): shutDown may have missed this one.
                if (closed) {
                    runCatching { made?.close() }
                    decoder = null
                }
            }

            override fun onAccessUnit(unit: AccessUnit) {
                decoder?.feed(unit)
            }

            override fun onError(error: CameraException) {
                stop(error.message ?: "The printer's camera stopped")
            }
        }
        val started = RtspCameraClient.forPrinter(config, listener)
        client = started
        // close() can run between the check above and here (the last viewer left while the printer was being
        // found): then shutDown saw no client, so this one is closed here rather than left streaming.
        if (closed) {
            runCatching { started.close() }
            client = null
            return
        }
        started.start()
        if (closed) runCatching { started.close() }
    }

    /** The printer's address: the one sent, if its camera port answers; otherwise its own announcement. */
    private fun findPrinter(): String? {
        if (answers(target.host)) return target.host
        Log.i(TAG, "relay: printer not at its saved address; listening for its announcement")
        val wifi = context.applicationContext.getSystemService(WifiManager::class.java)
        val lock = wifi?.createMulticastLock("orcahandy-cam-relay")?.apply {
            setReferenceCounted(false)
            runCatching { acquire() }
        }
        val found = AtomicReference<String?>(null)
        val done = CountDownLatch(1)
        val listening = runCatching {
            BambuDiscovery.listen { printer ->
                if (printer.serial == target.serial) {
                    found.compareAndSet(null, printer.host)
                    done.countDown()
                }
            }
        }.getOrNull()
        try {
            done.await(DISCOVERY_WAIT_S, TimeUnit.SECONDS)
        } finally {
            runCatching { listening?.close() }
            runCatching { lock?.release() }
        }
        return found.get()?.takeIf { answers(it) }
    }

    private fun answers(host: String): Boolean = runCatching {
        Socket().use { it.connect(InetSocketAddress(host, RtspCameraClient.PORT), PROBE_TIMEOUT_MS) }
        true
    }.getOrDefault(false)

    private fun stop(reason: String) {
        if (!stoppedOnce.compareAndSet(false, true)) return
        Log.i(TAG, "relay stopped: $reason")
        shutDown()
        runCatching { onStopped(reason) }
    }

    private fun shutDown() {
        closed = true
        runCatching { client?.close() }
        client = null
        runCatching { decoder?.close() }
        decoder = null
        thread.shutdownNow()
    }

    /** Ends the relay without a word to anyone (the last viewer left). */
    override fun close() {
        stoppedOnce.set(true)
        shutDown()
    }

    companion object {
        private const val TAG = "CamRelay"
        private const val PROBE_TIMEOUT_MS = 1_500
        private const val DISCOVERY_WAIT_S = 8L
        private const val FIRST_PICTURE_WITHIN_S = 20L

        /** OrcaHandy's printer camera client needs Android 9. */
        val available: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
    }
}
