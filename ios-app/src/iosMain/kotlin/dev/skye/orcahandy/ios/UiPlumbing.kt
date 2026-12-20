package dev.skye.orcahandy.ios

import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import platform.Foundation.create
import platform.Foundation.NSData
import platform.Foundation.NSMutableURLRequest
import platform.Foundation.NSURL
import platform.Foundation.NSURLSession
import platform.Foundation.setHTTPMethod
import platform.Foundation.uploadTaskWithRequest

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow

/** Short messages for the snackbar (Toast's stand-in posts here; the iOS root shows them). */
object UiMessages {
    private val flow = MutableSharedFlow<String>(extraBufferCapacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val messages: SharedFlow<String> get() = flow

    fun post(text: String) {
        flow.tryEmit(text)
    }
}

/**
 * Back on iOS (no back button): the screens' BackHandlers, newest last. [back] runs the newest enabled one;
 * false when none wants it.
 */
object BackStack {
    class Entry(val onBack: () -> Unit) {
        var enabled = true
    }

    private val entries = ArrayList<Entry>()

    fun add(entry: Entry) {
        entries += entry
    }

    fun remove(entry: Entry) {
        entries -= entry
    }

    fun back(): Boolean {
        val entry = entries.lastOrNull { it.enabled } ?: return false
        entry.onBack()
        return true
    }
}

/** Test-only switches, from launch arguments (NSUserDefaults' argument domain, never written). */
object IosTesting {
    /**
     * `-reportTo http://10.0.2.2:8766`: where a test run sends its self-test and screen (an inbox on the VM host's
     * own 127.0.0.1, reached from the simulator as from the Mac). Off without the argument.
     */
    val reportTo: String? get() = platform.Foundation.NSUserDefaults.standardUserDefaults.stringForKey("reportTo")

    /** PUTs [bytes] as [name] to [reportTo], in the background; does nothing without it. */
    @OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class)
    fun upload(name: String, bytes: ByteArray) {
        val base = reportTo ?: return
        val url = NSURL.URLWithString("$base/$name") ?: return
        val request = NSMutableURLRequest.requestWithURL(url)
        request.setHTTPMethod("PUT")
        val data = if (bytes.isEmpty()) NSData() else bytes.usePinned { NSData.create(bytes = it.addressOf(0), length = bytes.size.toULong()) }
        NSURLSession.sharedSession.uploadTaskWithRequest(request, data) { _, _, _ -> }.resume()
    }

    /** `-cameraPort 8322`: the fake printer's camera, which can't use 322 without root. */
    val cameraPort: Int
        get() = platform.Foundation.NSUserDefaults.standardUserDefaults.integerForKey("cameraPort").toInt().takeIf { it > 0 }
            ?: dev.skye.orcahandy.core.lan.camera.RtspClient.PORT
}
