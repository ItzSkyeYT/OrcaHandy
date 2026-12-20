package dev.skye.orcahandy.app.guest

import dev.skye.orcahandy.core.guest.SignIn
import dev.skye.orcahandy.core.log.OrcaLog
import dev.skye.orcahandy.core.log.logFailure
import java.io.Closeable
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException

/**
 * The loopback end of Google/Apple sign-in, like OrcaSlicer's HttpServer:
 * after third-party sign-in in the real browser, Bambu redirects to
 * http://localhost:<port>/…?ticket=…&redirect_url=…. The ticket goes straight
 * to [onTicket] (which hands it to plugin-host) and is never logged.
 */
class LoopbackServer(
    // Returns null on success, PENDING if the exchange waits for the app to be
    // in front again, or an error code.
    private val onTicket: (String) -> String?,
    private val log: (String) -> Unit,
    /** An app link that brings the app back to the front, shown on the browser's last page. */
    private val returnUrl: String? = null,
) : Closeable {
    companion object {
        const val PENDING = "pending"
        private const val TAG = "OrcaGuest"
    }

    private val loopback = InetAddress.getByName("127.0.0.1")
    private val server: ServerSocket = try {
        ServerSocket(SignIn.DEFAULT_LOOPBACK_PORT, 4, loopback)
    } catch (error: Exception) {
        OrcaLog.w(TAG, "sign-in loopback: port ${SignIn.DEFAULT_LOOPBACK_PORT} is taken (${OrcaLog.describe(error)}), using another")
        ServerSocket(0, 4, loopback) // port taken: use any free one and rewrite URLs
    }
    val port: Int get() = server.localPort

    init {
        OrcaLog.i(TAG, "sign-in loopback: listening on port ${server.localPort}")
        Thread({ acceptLoop() }, "orca-g4-loopback").apply { isDaemon = true }.start()
    }

    private fun acceptLoop() {
        while (!server.isClosed) {
            val socket = try {
                server.accept()
            } catch (_: SocketException) {
                return
            }
            runCatching { socket.use { handle(it) } }.logFailure(TAG, "sign-in loopback: answering a request")
        }
    }

    private fun handle(socket: Socket) {
        socket.soTimeout = 10_000
        val head = socket.getInputStream().bufferedReader(Charsets.ISO_8859_1)
        val requestLine = head.readLine() ?: return
        while (true) { // drain the headers
            val line = head.readLine() ?: break
            if (line.isEmpty()) break
        }
        val request = SignIn.parseRequestLine(requestLine)
        val out = socket.getOutputStream()
        fun respond(status: String, headers: String, body: String) {
            val bytes = body.toByteArray(Charsets.UTF_8)
            out.write(
                ("HTTP/1.1 $status\r\n$headers" +
                    "Content-Type: text/html; charset=utf-8\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n")
                    .toByteArray(Charsets.ISO_8859_1),
            )
            out.write(bytes)
            out.flush()
        }
        if (request == null) {
            respond("400 Bad Request", "", "Bad request")
            return
        }
        val ticket = request.params["ticket"]
        val redirect = request.params["redirect_url"]
        when {
            ticket != null && redirect != null -> {
                log("sign-in: ticket received on the loopback address")
                val error = onTicket(ticket)
                if (error == PENDING) {
                    // Android blocks network for apps in the background, so the
                    // exchange happens once the user is back in the app, which
                    // this page reopens.
                    respond("200 OK", "", page("Almost there!", "Hop back to OrcaHandy to finish signing in.", jump = true))
                } else if (SignIn.isAllowedRedirect(redirect)) {
                    respond("302 Found", "Location: ${SignIn.withResult(redirect, error)}\r\n", "")
                } else {
                    respond("200 OK", "", page(error))
                }
            }
            request.params.containsKey("access_token") -> {
                // OrcaSlicer's legacy path puts tokens in the URL; we only take tickets.
                log("sign-in: refused a token-in-URL redirect (only tickets are accepted)")
                respond("200 OK", "", page("unsupported_redirect"))
            }
            else -> respond("404 Not Found", "", "Not found")
        }
    }

    private fun page(error: String?): String =
        if (error == null) {
            page("Signed in!", "You can head back to OrcaHandy.", jump = true)
        } else {
            page("That didn't work", "Sign-in failed ($error). Head back to OrcaHandy and try again.", jump = false)
        }

    /** A small dark page in the app's colours; [jump] sends the browser straight back to the app. */
    private fun page(title: String, body: String, jump: Boolean): String {
        val link = returnUrl?.takeIf { it.all { c -> c.isLetterOrDigit() || c in ":/#;=._-" } }
        val button = link?.let { "<a id='back' href='$it'>Open OrcaHandy</a>" }.orEmpty()
        val script = if (jump && link != null) "<script>setTimeout(function(){location.href='$link'},150)</script>" else ""
        return "<!doctype html><html><head><meta charset='utf-8'>" +
            "<meta name='viewport' content='width=device-width,initial-scale=1'><title>OrcaHandy</title><style>" +
            "body{margin:0;min-height:100vh;display:flex;align-items:center;justify-content:center;text-align:center;" +
            "font-family:system-ui,sans-serif;background:#0f1416;color:#dee3e5;padding:24px;box-sizing:border-box}" +
            "h2{font-size:28px;margin:0 0 8px}p{margin:0;color:#bfc8ca;font-size:17px}" +
            "a{display:inline-block;margin-top:28px;padding:16px 32px;border-radius:32px;background:#4fd8eb;color:#00363d;" +
            "text-decoration:none;font-weight:600;font-size:17px}</style></head><body><div>" +
            "<h2>$title</h2><p>$body</p>$button</div>$script</body></html>"
    }

    override fun close() {
        OrcaLog.i(TAG, "sign-in loopback: closed")
        runCatching { server.close() }
    }
}
