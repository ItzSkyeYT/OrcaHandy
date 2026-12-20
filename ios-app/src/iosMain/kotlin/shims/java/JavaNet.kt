@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class)

// java.net.URL and HttpURLConnection on NSURLSession, blocking as Java's are (call them off the main thread), for
// the shared files that download (Bambu's HMS texts). GET only, with a timeout and request headers.
package java.net

import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import platform.Foundation.NSData
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSMutableURLRequest
import platform.Foundation.NSURL
import platform.Foundation.NSURLSession
import platform.Foundation.dataTaskWithRequest
import platform.Foundation.setHTTPMethod
import platform.Foundation.setValue
import platform.darwin.DISPATCH_TIME_FOREVER
import platform.darwin.dispatch_semaphore_create
import platform.darwin.dispatch_semaphore_signal
import platform.darwin.dispatch_semaphore_wait
import platform.posix.memcpy

class URL(private val spec: String) {
    fun openConnection(): URLConnection = HttpURLConnection(spec)
    override fun toString(): String = spec
}

open class URLConnection

class HttpURLConnection internal constructor(private val spec: String) : URLConnection() {
    var connectTimeout: Int = 15_000
    var readTimeout: Int = 30_000
    var requestMethod: String = "GET"
    private val headers = LinkedHashMap<String, String>()
    private var code = -1
    private var body = ByteArray(0)
    private var done = false

    fun setRequestProperty(name: String, value: String) {
        headers[name] = value
    }

    val responseCode: Int
        get() {
            fetch()
            return code
        }

    val inputStream: java.io.InputStream
        get() {
            fetch()
            if (code !in 200..299) throw java.io.IOException("HTTP $code")
            return java.io.ByteArrayInputStream(body)
        }

    fun disconnect() = Unit

    private fun fetch() {
        if (done) return
        done = true
        val url = NSURL.URLWithString(spec) ?: throw java.io.IOException("bad URL")
        val request = NSMutableURLRequest.requestWithURL(url)
        request.setHTTPMethod(requestMethod)
        request.setTimeoutInterval((connectTimeout + readTimeout) / 1000.0)
        headers.forEach { (name, value) -> request.setValue(value, forHTTPHeaderField = name) }
        val signal = dispatch_semaphore_create(0)
        var failure: String? = null
        NSURLSession.sharedSession.dataTaskWithRequest(request) { data: NSData?, response, error ->
            if (error != null) failure = error.localizedDescription
            code = (response as? NSHTTPURLResponse)?.statusCode?.toInt() ?: -1
            if (data != null) {
                val bytes = ByteArray(data.length.toInt())
                if (bytes.isNotEmpty()) bytes.usePinned { memcpy(it.addressOf(0), data.bytes, data.length) }
                body = bytes
            }
            dispatch_semaphore_signal(signal)
        }.resume()
        dispatch_semaphore_wait(signal, DISPATCH_TIME_FOREVER)
        failure?.let { throw java.io.IOException(it) }
    }
}
