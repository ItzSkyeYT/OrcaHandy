package dev.skye.orcahandy.app.guest

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.view.View
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import dev.skye.orcahandy.core.guest.SignIn
import dev.skye.orcahandy.core.log.OrcaLog
import dev.skye.orcahandy.core.log.logFailure
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.json.JSONObject

/**
 * Gate G4, debug builds only: sign in through Bambu's own
 * sign-in page (OrcaSlicer-style), connect to
 * Bambu Cloud through the official plugin, find the printer, read its status,
 * install the plugin's app certificate on it, then send one signed no-op
 * (M140 S0 while idle with the bed target already 0) when the button is tapped.
 *
 * Secrets (password, ticket, tokens, access codes, certificates) never reach
 * the screen, logcat or the result file; printer serials appear only as their
 * last four characters.
 */
class G4Activity : ComponentActivity(), G4Session.Ui {
    private lateinit var logView: TextView
    private lateinit var scroll: ScrollView
    private lateinit var webView: WebView
    private lateinit var sendButton: Button
    private var session: G4Session? = null
    @Volatile private var pageHost: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!G3Runner.isDebuggable(this)) {
            finish()
            return
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        logView = TextView(this).apply { setTextIsSelectable(true); setPadding(24, 24, 24, 24) }
        scroll = ScrollView(this).apply { addView(logView) }
        webView = WebView(this).apply { visibility = View.GONE }
        sendButton = Button(this).apply {
            text = "Send signed no-op: M140 S0 (bed already off)"
            isEnabled = false
            setOnClickListener { isEnabled = false; session?.sendNoOp() }
        }
        val finishButton = Button(this).apply {
            text = "Finish G4"
            setOnClickListener { session?.close(); finish() }
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
            addView(webView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 2f))
            addView(sendButton)
            addView(finishButton)
        })
        val plugin = intent.getStringExtra("orca.g4.plugin") ?: "libbambu_networking_02.03.00.62.so"
        session = G4Session(applicationContext, this).also { it.start(plugin) }
    }

    override fun onResume() {
        super.onResume()
        session?.setForeground(true)
    }

    override fun onPause() {
        session?.setForeground(false)
        super.onPause()
    }

    override fun onDestroy() {
        session?.close()
        if (::webView.isInitialized) webView.destroy()
        super.onDestroy()
    }

    // ---- G4Session.Ui (called from background threads)

    override fun log(line: String) = runOnUiThread {
        logView.append(line + "\n")
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }

    override fun enableSend(enabled: Boolean) = runOnUiThread { sendButton.isEnabled = enabled }

    override fun hideSignIn() = runOnUiThread { webView.visibility = View.GONE }

    override fun postToPage(message: JSONObject) = runOnUiThread {
        // As OrcaSlicer does: hand the page a message through window.postMessage.
        webView.evaluateJavascript("window.postMessage(${message}, '*')", null)
    }

    override fun openExternally(url: String) = runOnUiThread {
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }.logFailure("OrcaG4", "opening the sign-in page in the browser (${Uri.parse(url).host})")
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun showSignIn(pluginVersion: String) = runOnUiThread {
        val settings = webView.settings
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        // OrcaSlicer's embedded-browser identity (BBL-Slicer/…), which Bambu's
        // page needs to hand over a ticket.
        settings.userAgentString = WebSettings.getDefaultUserAgent(this) +
            " BBL-Slicer/v$pluginVersion (light) BBL-Language/en"
        webView.addJavascriptInterface(PageBridge(), "orcaMobileBridge")
        // OrcaSlicer's page bridge is window.wx.postMessage (wxWebView's "wx" handler).
        val shim = "(function(){if(!window.wx){window.wx={postMessage:function(m){" +
            "orcaMobileBridge.postMessage(typeof m==='string'?m:JSON.stringify(m));}};}})();"
        val earlyInjection = WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
        if (earlyInjection) {
            WebViewCompat.addDocumentStartJavaScript(webView, shim, setOf("https://bambulab.com", "https://*.bambulab.com"))
        }
        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val url = request.url
                if (!request.isForMainFrame) return false
                if (url.scheme == "https" && isBambuHost(url.host)) return false
                openExternally(url.toString()) // anything else leaves the embedded page
                return true
            }

            override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                pageHost = Uri.parse(url).host
                if (!earlyInjection) view.evaluateJavascript(shim, null)
            }

            override fun onPageFinished(view: WebView, url: String) {
                pageHost = Uri.parse(url).host
                if (!earlyInjection) view.evaluateJavascript(shim, null)
            }
        }
        webView.visibility = View.VISIBLE
        webView.loadUrl("https://bambulab.com/en/sign-in")
    }

    private fun isBambuHost(host: String?): Boolean {
        val h = host?.lowercase() ?: return false
        return h == "bambulab.com" || h.endsWith(".bambulab.com")
    }

    /** Receives window.wx.postMessage(...) from the sign-in page. */
    private inner class PageBridge {
        @JavascriptInterface
        fun postMessage(message: String) {
            if (!isBambuHost(pageHost)) return // only Bambu's own pages may talk to us
            session?.onPageMessage(message)
        }
    }
}

/** The G4 sequence; runs off the UI thread and drives plugin-host. */
class G4Session(private val context: android.content.Context, private val ui: Ui) : AutoCloseable {
    interface Ui {
        fun log(line: String)
        fun showSignIn(pluginVersion: String)
        fun hideSignIn()
        fun enableSend(enabled: Boolean)
        fun postToPage(message: JSONObject)
        fun openExternally(url: String)
    }

    private val worker = Executors.newSingleThreadExecutor()
    private val pageWorker = Executors.newSingleThreadExecutor()
    private val events = mutableListOf<JSONObject>()
    private val loggedIn = CountDownLatch(1)
    private val result = JSONObject().put("gate", "G4")
    private val steps = JSONArray()
    private var client: PluginHostClient? = null
    private var loopback: LoopbackServer? = null
    private var devId: String? = null
    private var lastState: String? = null
    private var closed = false
    private val started = System.currentTimeMillis()
    private lateinit var pluginFile: File
    private lateinit var pluginSha: String

    fun start(pluginName: String) = worker.execute {
        try {
            run(pluginName)
        } catch (e: Throwable) {
            say("G4 stopped: ${e.javaClass.simpleName}: ${e.message}")
            Log.e(TAG, "G4 crashed", e)
            writeResult()
        }
    }

    private fun run(pluginName: String) {
        result.put("steps", steps)
        val runtime = GuestRuntime(context)
        pluginFile = File(context.filesDir, "plugin/$pluginName")
        check(runtime.isBundled()) { "this build has no emulator" }
        check(pluginFile.isFile) { "no plugin at ${pluginFile.absolutePath}" }
        pluginSha = sha256(pluginFile)
        result.put("plugin", pluginName).put("plugin_sha256", pluginSha)
        runtime.install()
        val g4 = File(context.filesDir, "g4")
        val config = File(g4, "config").apply { mkdirs() } // persistent: the plugin keeps its session here
        val logDir = File(g4, "log").apply { mkdirs() }

        say("Starting the emulator and Bambu's plugin…")
        val c = PluginHostClient(runtime.start(), AndroidDns::resolve, onEvent = { onEvent(it) })
        client = c
        val hello = step("hello")
        result.put("emulator_pid", hello.optInt("pid"))
        val version = step("load", JSONObject().put("plugin_path", pluginFile.absolutePath)).optString("version")
        say("Plugin $version loaded.")
        step(
            "init",
            JSONObject().put("config_dir", config.absolutePath).put("log_dir", logDir.absolutePath)
                .put("cert_dir", runtime.certDir.absolutePath).put("cert_file", "slicer_base64.cer")
                .put("country_code", "US"),
        )
        step("start")
        val t0 = System.currentTimeMillis()
        while (step("update_cert", allowRc = true).optInt("rc") != 0 && System.currentTimeMillis() - t0 < 60_000) {
            Thread.sleep(1_000)
        }

        if (step("user_status").optBoolean("logged_in")) {
            result.put("login", "restored session")
            say("Already signed in (session restored by the plugin).")
        } else {
            say("Sign in with Bambu's own page below. Google/Apple sign-in opens your browser; come back here after.")
            ui.showSignIn(version)
            if (!loggedIn.await(15, TimeUnit.MINUTES)) error("no sign-in within 15 minutes")
            ui.hideSignIn()
        }
        say("Signed in as ${step("user_status").optString("nickname", "?")}.")

        val serverMark = mark()
        step("connect_server")
        val connected = awaitEvent(serverMark, 30_000) { it.optString("event") == "server_connected" }
        result.put("server_connected", connected?.let { JSONObject().put("return_code", it.optInt("return_code")).put("reason_code", it.optInt("reason_code")) } ?: JSONObject.NULL)
        say("Cloud MQTT: ${connected?.let { "return_code=${it.optInt("return_code")}" } ?: "no answer in 30 s"}")

        val devices = step("bind_list").optJSONArray("devices") ?: JSONArray()
        val list = (0 until devices.length()).map { devices.getJSONObject(it) }
        result.put("printers", list.size)
        list.forEach { say("Printer: ${it.optString("name")} (${it.optString("product")}, ${SignIn.redact(it.optString("dev_id"))}, ${if (it.optBoolean("online")) "online" else "offline"})") }
        val chosen = list.singleOrNull()
            ?: list.firstOrNull { it.optBoolean("online") && it.optString("product").contains("P2S") }
            ?: list.firstOrNull { it.optBoolean("online") }
            ?: error("no online printer on this account")
        val dev = chosen.optString("dev_id")
        devId = dev
        result.put("printer", JSONObject().put("product", chosen.optString("product")).put("model", chosen.optString("model")).put("id", SignIn.redact(dev)))

        val subMark = mark()
        step("subscribe", JSONObject().put("dev_id", dev))
        val subscribed = awaitEvent(subMark, 30_000) { it.optString("event") in setOf("printer_connected", "subscribe_failure") }
        say("Printer subscription: ${subscribed?.optString("event") ?: "no answer in 30 s"}")

        val statusMark = mark()
        step("request_status", JSONObject().put("dev_id", dev))
        val status = awaitEvent(statusMark, 30_000) { it.optString("event") == "status" && it.has("gcode_state") }
        result.put("status", status?.let { s ->
            JSONObject().put("gcode_state", s.opt("gcode_state")).put("bed_temper", s.opt("bed_temper"))
                .put("bed_target_temper", s.opt("bed_target_temper")).put("nozzle_temper", s.opt("nozzle_temper"))
        } ?: JSONObject.NULL)
        if (status == null) error("no status from the printer in 30 s")

        val certMark = mark()
        step("install_device_cert", JSONObject().put("dev_id", dev))
        val security = awaitEvent(certMark, 30_000) { it.optString("event") == "security" }
        result.put("cert_install", security?.let { JSONObject().put("command", it.opt("command")).put("result", it.opt("result")).put("reason", it.opt("reason")) } ?: JSONObject.NULL)
        say("App certificate install: ${security?.optString("result") ?: "no answer in 30 s"}")

        val idle = status.optString("gcode_state") in setOf("IDLE", "FINISH", "FAILED")
        val bedOff = status.optDouble("bed_target_temper", -1.0) == 0.0
        if (idle && bedOff) {
            say("Ready. Tap the button to send the signed no-op (M140 S0: bed heater off, already off).")
            ui.enableSend(true)
        } else {
            say("Not sending: the printer is ${status.optString("gcode_state")} with bed target ${status.opt("bed_target_temper")}. G4 needs it idle with the bed off.")
        }
        writeResult()
    }

    fun sendNoOp() = worker.execute {
        val dev = devId ?: return@execute
        try {
            val mark = mark()
            val reply = step("bed_heater_off", JSONObject().put("dev_id", dev), allowFailure = true)
            if (!reply.optBoolean("ok")) {
                say("Refused by plugin-host: ${reply.optString("error")} ${reply.optString("detail")}")
                result.put("signed_command", JSONObject().put("sent", false).put("error", reply.optString("error")))
                return@execute
            }
            val seq = reply.optString("sequence_id")
            say("Sent (sequence $seq). Waiting for the printer's answer…")
            val answer = awaitEvent(mark, 30_000) { it.optString("event") == "command_result" && it.optString("sequence_id") == seq }
            result.put("signed_command", JSONObject().put("sent", true).put("command", "gcode_line M140 S0")
                .put("rc", reply.optInt("rc")).put("result", answer?.opt("result") ?: JSONObject.NULL)
                .put("reason", answer?.opt("reason") ?: JSONObject.NULL).put("err_code", answer?.opt("err_code") ?: JSONObject.NULL))
            say("Printer answer: ${answer?.let { "result=${it.optString("result")} reason=${it.optString("reason")}" } ?: "none in 30 s"}")
            // The printer answers "SUCCESS" in capitals (seen in G4, 2026-12-06).
            val accepted = answer?.optString("result").equals("success", ignoreCase = true)
            say("G4 ${if (accepted) "PASSED" else "did not pass"}. Check the printer's screen too.")
        } finally {
            writeResult()
        }
    }

    // ---- sign-in page and loopback

    fun onPageMessage(message: String) = pageWorker.execute {
        val j = runCatching { JSONObject(message) }
            .onFailure { OrcaLog.w(TAG, "sign-in page: a message that isn't JSON (${it::class.simpleName}, ${message.length} chars)") }
            .getOrNull() ?: return@execute
        val data = j.optJSONObject("data")
        when (val command = j.optString("command")) {
            "user_ticket_login" -> loginWithTicket(data?.optString("ticket").orEmpty(), "page")
            "user_login" -> if (data != null) loginWithUserInfo(data)
            "get_localhost_url" -> ui.postToPage(
                JSONObject().put("command", "get_localhost_url")
                    .put("response", JSONObject().put("base_url", "http://localhost:${loopbackPort()}").put("result", "success"))
                    .put("sequence_id", j.opt("sequence_id") ?: JSONObject.NULL),
            )
            "thirdparty_login" -> data?.optString("url")?.takeIf { it.startsWith("https://") }?.let {
                say("Opening third-party sign-in in your browser…")
                ui.openExternally(SignIn.rewriteLoopbackPort(it, loopbackPort()))
            }
            "new_webpage" -> data?.optString("url")?.takeIf { it.startsWith("https://") }?.let { ui.openExternally(it) }
            else -> say("Sign-in page message: ${command.ifEmpty { "?" }}")
        }
    }

    @Synchronized
    private fun loopbackPort(): Int {
        val server = loopback ?: LoopbackServer({ ticket -> onBrowserTicket(ticket) }, { say(it) }).also { loopback = it }
        return server.port
    }

    // Android blocks network for an app in the background (G4, 2026-12-06:
    // the first exchange failed with curl error 6 while the browser was in
    // front). A ticket from the browser therefore waits until the app is in
    // front again. A foreground service will replace this.
    @Volatile private var foreground = false
    @Volatile private var pendingTicket: String? = null

    fun setForeground(value: Boolean) {
        foreground = value
        if (value) {
            val ticket = synchronized(this) { pendingTicket.also { pendingTicket = null } } ?: return
            say("Back in the app: finishing sign-in…")
            pageWorker.execute { loginWithTicket(ticket, "browser") }
        }
    }

    private fun onBrowserTicket(ticket: String): String? {
        if (foreground) return loginWithTicket(ticket, "browser")
        synchronized(this) { pendingTicket = ticket }
        say("Sign-in ticket received. Switch back to this app to finish.")
        return LoopbackServer.PENDING
    }

    private fun loginWithTicket(ticket: String, via: String): String? {
        val reply = request("login_ticket", JSONObject().put("ticket", ticket))
        return loginResult(reply, "ticket from the $via")
    }

    private fun loginWithUserInfo(data: JSONObject): String? =
        loginResult(request("login_user_info", JSONObject().put("data", data)), "page session")

    private fun loginResult(reply: JSONObject, via: String): String? {
        val ok = reply.optBoolean("ok") && reply.optBoolean("logged_in")
        result.put("login", via).put("login_http", JSONObject().put("token", reply.opt("token_http") ?: JSONObject.NULL).put("profile", reply.opt("profile_http") ?: JSONObject.NULL))
        if (ok) loggedIn.countDown()
        else say("Sign-in failed: ${reply.optString("error")} ${reply.optString("detail")}")
        return if (ok) null else reply.optString("error", "login_failed")
    }

    // ---- plumbing

    private fun onEvent(e: JSONObject) {
        synchronized(events) {
            events.add(e)
            (events as Object).notifyAll()
        }
        when (e.optString("event")) {
            "status" -> {
                val state = e.optString("gcode_state")
                if (state.isNotEmpty() && state != lastState) {
                    lastState = state
                    say("Printer: $state, bed ${e.opt("bed_temper")}°C (target ${e.opt("bed_target_temper")}), nozzle ${e.opt("nozzle_temper")}°C")
                }
            }
            "http_error" -> say("Plugin HTTP error ${e.optInt("code")}")
            "subscribe_failure" -> say("Printer subscription failed")
        }
    }

    private fun mark(): Int = synchronized(events) { events.size }

    private fun awaitEvent(since: Int, timeoutMs: Long, predicate: (JSONObject) -> Boolean): JSONObject? {
        val deadline = System.currentTimeMillis() + timeoutMs
        synchronized(events) {
            while (true) {
                events.drop(since).firstOrNull(predicate)?.let { return it }
                val left = deadline - System.currentTimeMillis()
                if (left <= 0) return null
                (events as Object).wait(left)
            }
        }
    }

    private fun request(op: String, params: JSONObject = JSONObject()): JSONObject {
        val c = client ?: return JSONObject().put("ok", false).put("error", "no_host")
        return try {
            c.request(op, params, 120_000)
        } catch (e: Exception) {
            OrcaLog.failed(TAG, "plugin-host request \"$op\"", e)
            JSONObject().put("ok", false).put("error", e.javaClass.simpleName)
        }
    }

    private fun step(op: String, params: JSONObject = JSONObject(), allowRc: Boolean = false, allowFailure: Boolean = false): JSONObject {
        val t0 = System.currentTimeMillis()
        val reply = request(op, params)
        val record = JSONObject().put("op", op).put("ms", System.currentTimeMillis() - t0).put("ok", reply.optBoolean("ok"))
        reply.opt("rc")?.let { record.put("rc", it) }
        reply.opt("error")?.let { record.put("error", it).put("detail", reply.opt("detail")) }
        synchronized(steps) { steps.put(record) }
        Log.i(TAG, "G4 step $op ok=${reply.optBoolean("ok")} rc=${reply.opt("rc")} error=${reply.optString("error", "-")}")
        if (!reply.optBoolean("ok") && !allowFailure) error("$op failed: ${reply.optString("error")} ${reply.optString("detail")}")
        if (!allowRc && reply.has("rc") && reply.optInt("rc") != 0) say("$op returned rc=${reply.optInt("rc")}")
        return reply
    }

    private fun say(line: String) = ui.log(line)

    @Synchronized
    private fun writeResult() {
        result.put("dns_queries", JSONArray((client?.dnsLog ?: emptyList()).map { JSONObject(it.toString()) }))
        result.put("events_seen", synchronized(events) { events.groupingBy { it.optString("event") }.eachCount() }.let { JSONObject(it) })
        if (::pluginFile.isInitialized && ::pluginSha.isInitialized) result.put("plugin_unchanged", sha256(pluginFile) == pluginSha)
        result.put("elapsed_ms", System.currentTimeMillis() - started)
        val out = File(context.filesDir, "g4").apply { mkdirs() }
        File(out, "result-$started.json").writeText(result.toString(2))
        Log.i(TAG, "G4 result written: login=${result.opt("login")} printers=${result.opt("printers")} cert=${result.optJSONObject("cert_install")?.opt("result")} command=${result.optJSONObject("signed_command")?.opt("result")}")
    }

    override fun close() {
        if (closed) return
        closed = true
        loopback?.close()
        Thread {
            val exit = client?.shutdown()
            result.put("exit_code", exit ?: JSONObject.NULL)
            writeResult()
        }.start()
        worker.shutdown()
        pageWorker.shutdown()
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private companion object {
        const val TAG = "OrcaG4"
    }
}
