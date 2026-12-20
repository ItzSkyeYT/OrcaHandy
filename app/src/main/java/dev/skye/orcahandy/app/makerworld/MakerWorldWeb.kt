package dev.skye.orcahandy.app.makerworld

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Message
import android.util.Base64
import android.util.Log
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.URLUtil
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import dev.skye.orcahandy.app.ui.makerworld.SiteState
import dev.skye.orcahandy.core.log.OrcaLog
import dev.skye.orcahandy.core.log.Redact
import dev.skye.orcahandy.core.log.logFailure
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONObject

/**
 * The MakerWorld site, one WebView that outlives the tab: switching tabs and coming back finds the page as it was.
 * A plain browser, with its own honest user agent: MakerWorld's and Bambu's pages (signing in)
 * stay in it, anything else goes to the phone's browser. What the site hands over to download, as a link, as
 * "Open in Bambu Studio" or as bytes made in the page, goes to [onTake] / [onTakeBytes].
 */
class MakerWorldWeb(
    /** tweaks.js: the small changes to the site's pages, used while the pause switch's `pageTweaks` allows. */
    private val tweaksScript: String,
    /** Asks the app's Bambu account for an address that opens MakerWorld signed in; answers null when it can't. */
    private val signIn: ((String?) -> Unit) -> Unit,
    private val onTake: (url: String, name: String?, page: String?) -> Unit,
    private val onTakeBytes: (name: String, bytes: ByteArray, page: String?) -> Unit,
    private val onExternal: (String) -> Unit,
    /** Where the 24-hour rest after a refusal is kept, so a restart doesn't end it. */
    private val rest: android.content.SharedPreferences? = null,
) {
    private val _state = MutableStateFlow(SiteState(title = "MakerWorld", canBack = false))
    val state: StateFlow<SiteState> = _state

    /** The page couldn't load: no internet, most likely. */
    private val _offline = MutableStateFlow(false)
    val offline: StateFlow<Boolean> = _offline

    private var web: WebView? = null

    /** Goes up each time the page's own process died and the view was made anew: the screen shows the new one. */
    private val _generation = MutableStateFlow(0)
    val generation: StateFlow<Int> = _generation

    /** Why the last file asked for from our own screens didn't come; null while none failed. */
    enum class TakeProblem { SIGNED_OUT, ROBOT_CHECK, TOO_MANY, FAILED, PAUSED }
    private val _takeProblem = MutableStateFlow<TakeProblem?>(null)
    val takeProblem: StateFlow<TakeProblem?> = _takeProblem
    /** A file asked for from our own screens is on its way (until the take sheet has it, or it failed). */
    private val _taking = MutableStateFlow(false)
    val taking: StateFlow<Boolean> = _taking
    private var pendingTake: Long? = null
    private var signingIn = false

    /**
     * The run's first sign-in is being decided (the account starting, up to 30 s, then MakerWorld's ticket): signed-in
     * calls wait for it. Sent before, they went into the home page just before the sign-in left it, and came back with
     * nothing after 25 s (the bell's count and the preferences, at four app starts).
     */
    private var signInDeciding = false

    /**
     * When the first page started after the sign-in's ticket was asked for (0 before one does): the ticket redirects, so
     * the WebView never reports it, only the MakerWorld page it lands on. Only a page finished after that start is the
     * way back: the page the sign-in leaves reports itself finished a few milliseconds after the sign-in starts, and
     * taken for the way back it let the waiting calls into a page about to be replaced.
     */
    private var ticketStartedAt = 0L
    /** The agreed limits and the pause switch's word, tested apart: [TakeLimits]. */
    private val limits = TakeLimits(
        readRest = { rest?.getLong(KEY_REST, 0L) ?: 0L },
        writeRest = { until -> rest?.edit()?.putLong(KEY_REST, until)?.apply() },
    )

    /** The pause switch's word, kept current by the app: off, no signed-in call is made and no file is taken. */
    var allowSignedIn: Boolean
        get() = limits.allowSignedIn
        set(value) { limits.allowSignedIn = value }
    var allowDownloads: Boolean
        get() = limits.allowDownloads
        set(value) { limits.allowDownloads = value }

    private fun startRest(status: Int) {
        if (limits.refused(status)) {
            Log.w(TAG, "MakerWorld refused a signed-in call ($status): none for 24 hours")
            OrcaLog.w(TAG, "MakerWorld refused a signed-in call ($status): none for 24 hours")
        }
    }
    private fun signedInAllowed(): Boolean = limits.signedInAllowed()
    private fun countTake(): Boolean = limits.takeAllowedNow()

    /** Whether a write (a like, a comment, a report…) may go now, and if not, why. */
    enum class WriteGate { OPEN, PAUSED, RESTING }
    fun writeGate(): WriteGate = when {
        !allowSignedIn -> WriteGate.PAUSED
        !limits.signedInAllowed() -> WriteGate.RESTING
        else -> WriteGate.OPEN
    }

    /** A write's turn (at most one every 3 seconds, 30 an hour): how long to wait first, or null when the hour's are used up. */
    fun writeSlot(): Long? = limits.writeSlot()

    /** A file from the website's own buttons (not our screen's, counted when asked): the same switch and limits. */
    private fun siteTakeAllowed(): Boolean = when {
        !allowDownloads -> { _takeProblem.value = TakeProblem.PAUSED; OrcaLog.i(TAG, "a file from the site not taken: downloads paused by the pause switch"); false }
        !countTake() -> { _takeProblem.value = TakeProblem.TOO_MANY; OrcaLog.i(TAG, "a file from the site not taken: too many in the hour"); false }
        else -> true
    }

    private fun siteTake(url: String, name: String?, page: String?) {
        if (siteTakeAllowed()) onTake(url, name, page)
    }

    /**
     * A profile's 3MF for our own screens (route B): asked by the signed-in site's own page, the way it
     * was seen to work, at most one every 10 seconds and 20 an hour (§0.1). The file then comes to [onTake].
     */
    fun takeProfile(profileId: Long) {
        if (!allowDownloads || !signedInAllowed()) {
            _takeProblem.value = TakeProblem.PAUSED
            OrcaLog.i(TAG, "profile $profileId's 3MF not asked for: downloads ${if (allowDownloads) "on" else "paused"}, signed-in calls ${if (signedInAllowed()) "on" else "paused or resting"}")
            return
        }
        if (!countTake()) { _takeProblem.value = TakeProblem.TOO_MANY; OrcaLog.i(TAG, "profile $profileId's 3MF not asked for: too many in the hour"); return }
        val now = limits.lastTake() ?: System.currentTimeMillis()
        _takeProblem.value = null
        _taking.value = true
        pendingTake = profileId
        runPendingTake()
        // Never a button stuck on "Getting the file…": no answer in 30 seconds is a failure.
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            if (_taking.value && limits.lastTake() == now) {
                OrcaLog.w(TAG, "profile $profileId's 3MF: no answer in 30 s")
                takeDone(); _takeProblem.value = TakeProblem.FAILED
            }
        }, 30_000L)
    }

    fun clearTakeProblem() { _takeProblem.value = null }

    /** Signed-in calls waiting for the page, and who wants each answer. */
    /** Between writes sent together once the page is ready (the write guard's own spacing). */
    private val WRITE_GAP_MS = 3_000L
    private val pendingCalls = ArrayDeque<Triple<Int, String, String>>()
    private val answers = HashMap<Int, (Int, String?) -> Unit>()
    private var nextCall = 1
    /** What each waiting call is, for the line saying how it went: its method, its address without a query, when it was asked. */
    private val callInfo = HashMap<Int, Triple<String, String, Long>>()

    /**
     * One call to MakerWorld as the signed-in site itself makes it (same page, same session), for
     * things you tapped: like, save, your saved list. [path] is under `/api/v1/design-service`, or a whole `/api/...` path.
     * [done] gets the status (0: no answer) and the body.
     */
    fun signedIn(method: String, path: String, body: String?, done: (Int, String?) -> Unit) {
        if (!callAllowed(method, path, done)) return
        val full = if (path.startsWith("/api/")) path else "/api/v1/design-service$path"
        queue(method, Redact.path(full), done) { n ->
            "(function(n){fetch(${JSONObject.quote(full)},{method:${JSONObject.quote(method)},credentials:'include'" +
                (if (body != null) ",headers:{'Content-Type':'application/json'},body:${JSONObject.quote(body)}" else "") + "})" +
                ".then(function(r){return r.text().then(function(t){$BRIDGE.postMessage(JSON.stringify({call:n,status:r.status,body:t.length>2000000?null:t}))})})" +
                ".catch(function(){$BRIDGE.postMessage(JSON.stringify({call:n,status:0,body:null}))})})($n)"
        }
    }

    /**
     * A page's own data on makerworld.com, read the way the site reads it when you move between its pages
     * (`/_next/data/<build>/en/…json?…`), or from the page itself when the site's build has moved on since this page loaded
     * (its `__NEXT_DATA__`): what MakerWorld builds on its server only, such as someone's collections. Only [keys] of its
     * `pageProps` come back (`"userInfo.isFollowed"` for one field of one), as `{"pageProps":{…}}`, so the page's
     * translations and the session never cross. Always a GET, through the same page and switch as [signedIn].
     */
    fun pageData(page: String, query: String, keys: List<String>, done: (Int, String?) -> Unit) {
        if (!callAllowed("GET", page, done)) return
        val wanted = org.json.JSONArray(keys).toString()
        queue("GET", Redact.path("/_next/data$page.json"), done) { n ->
            "(function(n,p,q,k){" +
                "function send(s,b){$BRIDGE.postMessage(JSON.stringify({call:n,status:s,body:b}))}" +
                "function pick(pp){var o={};if(pp)k.forEach(function(x){var s=x.split('.');var v=pp[s[0]];if(v===undefined||v===null&&s.length>1)return;" +
                "if(s.length===1){o[s[0]]=v;return}if(typeof v==='object'&&s[1] in v){o[s[0]]=o[s[0]]||{};o[s[0]][s[1]]=v[s[1]]}});" +
                "return JSON.stringify({pageProps:o})}" +
                "function whole(){return fetch(p+(q?'?'+q:''),{credentials:'include'}).then(function(r){return r.text().then(function(t){" +
                "if(r.status!==200){send(r.status,null);return}" +
                "var m=/<script[^>]*id=\"__NEXT_DATA__\"[^>]*>([\\s\\S]*?)<\\/script>/.exec(t);if(!m){send(0,null);return}" +
                "var d=JSON.parse(m[1]);send(200,pick(d.props&&d.props.pageProps))})})}" +
                "var b=(window.__NEXT_DATA__||{}).buildId;" +
                "(b?fetch('/_next/data/'+b+p+'.json'+(q?'?'+q:''),{credentials:'include'}).then(function(r){" +
                "if(r.status!==200)return whole();return r.json().then(function(d){if(!d||!d.pageProps)return whole();send(200,pick(d.pageProps))})})" +
                ":whole()).catch(function(){send(0,null)})" +
                "})($n,${JSONObject.quote(page)},${JSONObject.quote(query)},$wanted)"
        }
    }

    /** Signed-in calls (and page reads) only while the pause switch allows and MakerWorld isn't being rested; else [done] says no at once. */
    private fun callAllowed(method: String, path: String, done: (Int, String?) -> Unit): Boolean {
        if (signedInAllowed()) return true
        Log.i(TAG, "a signed-in call not made: " + if (allowSignedIn) "resting after a refusal" else "paused by the pause switch")
        OrcaLog.i(TAG, "$method ${Redact.path(path)} not sent: " + if (allowSignedIn) "resting after a refusal" else "paused by the pause switch")
        done(0, null)
        return false
    }

    /** A call for the page, made as soon as a MakerWorld page is ready; [js] gets the call's number for its answer. */
    private fun queue(method: String, logPath: String, done: (Int, String?) -> Unit, js: (Int) -> String) {
        val n = nextCall++
        answers[n] = done
        callInfo[n] = Triple(method, logPath, System.currentTimeMillis())
        pendingCalls.addLast(Triple(n, method, js(n)))
        runPendingTake()
        // No page to make it at all within 90 seconds (offline, signed out of everything): said so, never left hanging, and
        // taken out of the queue, so it can't go later after being called failed (a retry then posted twice). One sent by
        // now has its own 25 s from the sending.
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            if (pendingCalls.removeAll { it.first == n }) {
                logCall(n, 0, null, "no page to make it at in 90 s")
                answers.remove(n)?.invoke(0, null)
            }
        }, 90_000L)
    }

    /** One line for a finished signed-in call: method, address without its query, status (0: none), time, size. */
    private fun logCall(n: Int, status: Int, bytes: Int?, note: String? = null) {
        val (method, path, asked) = callInfo.remove(n) ?: return
        val line = "$method $path: ${if (status == 0) "no answer" else status} in ${System.currentTimeMillis() - asked} ms" +
            (bytes?.let { ", $it bytes" } ?: "") + (note?.let { " ($it)" } ?: "")
        if (status in 200..299) OrcaLog.i(TAG, line) else OrcaLog.w(TAG, line)
        if (status == 401) OrcaLog.w(TAG, "sign-in: MakerWorld says not signed in (or the sign-in ran out)")
    }

    private fun runPendingCalls(view: WebView) {
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        var later = 0L
        while (pendingCalls.isNotEmpty()) {
            val (n, method, js) = pendingCalls.removeFirst()
            if (!answers.containsKey(n)) continue
            val send = send@{
                if (!answers.containsKey(n)) return@send
                // Paused or resting since it was asked for: not sent after all.
                if (!signedInAllowed()) {
                    logCall(n, 0, null, "paused or resting by the time it could go")
                    answers.remove(n)?.invoke(0, null)
                    return@send
                }
                // A write held back a few seconds goes only into a page still ready (a sign-in or the site opened in the
                // meantime would have taken it with the page): else it waits in the queue for the page again, its 90 s
                // from the asking still running.
                val now = web
                if (now == null || !pageReady(now)) {
                    // Back in its place among the waiting ones, by when it was asked: two held back together still go in
                    // the order they were asked (each put first, they came out reversed).
                    val at = pendingCalls.indexOfFirst { it.first > n }.let { if (it < 0) pendingCalls.size else it }
                    pendingCalls.add(at, Triple(n, method, js))
                    return@send
                }
                Log.i(TAG, "a signed-in $method to MakerWorld (a tap)")
                now.evaluateJavascript(js, null)
                // 25 seconds from when it's sent, not from when it was asked for (asked while the sign-in was on its way,
                // the bell's count gave up before it went).
                main.postDelayed({
                    if (answers.containsKey(n)) logCall(n, 0, null, "gave up after 25 s")
                    answers.remove(n)?.invoke(0, null)
                }, 25_000L)
            }
            // Writes that waited together for the page still go a few seconds apart, as when they were asked.
            if (later == 0L) send() else main.postDelayed({ send() }, later)
            if (method != "GET") later += WRITE_GAP_MS
        }
    }

    /**
     * Likes ([want]) or unlikes a model on MakerWorld, as its site does: POST to like, DELETE to unlike (not a toggle). [done]:
     * the state now, or null when it didn't work (signed out, refused).
     */
    fun like(designId: Long, want: Boolean, done: (Boolean?) -> Unit) {
        signedIn(if (want) "POST" else "DELETE", "/design/$designId/like", "{\"id\":$designId}") { status, _ ->
            if (status !in 200..299) { Log.i(TAG, "MakerWorld didn't take the like: $status"); OrcaLog.w(TAG, "MakerWorld didn't take the like of model $designId: $status") }
            done(if (status in 200..299) want else null)
        }
    }

    /** The file's address came (or the take sheet took over): nothing is pending any more. */
    private fun takeDone() { _taking.value = false; pendingTake = null }

    /** A MakerWorld page loaded, the sign-in not on its way back to it: calls can be made in it. */
    private fun pageReady(view: WebView): Boolean =
        view.url?.let { Uri.parse(it).host } == "makerworld.com" && !signingIn && !signInDeciding && (_state.value.loading ?: 1f) >= 1f

    private fun runPendingTake() {
        val view = web ?: return
        // Only once a MakerWorld page has loaded, and not while the sign-in is still on its way back to it.
        if (!pageReady(view)) return
        runPendingCalls(view)
        val id = pendingTake ?: return
        pendingTake = null
        // Paused or resting since it was asked for (the switches are read again while the tab is open, and the page may
        // have waited for the sign-in): not asked after all, as a queued write isn't.
        if (!allowDownloads || !signedInAllowed()) {
            OrcaLog.i(TAG, "profile $id's 3MF not asked for after all: downloads ${if (allowDownloads) "on" else "paused"}, signed-in calls ${if (signedInAllowed()) "on" else "paused or resting"} by the time the page was ready")
            takeDone(); _takeProblem.value = TakeProblem.PAUSED
            return
        }
        Log.i(TAG, "asking MakerWorld for profile $id's 3MF (our own screens)")
        OrcaLog.i(TAG, "GET profile $id's 3MF address (our own screens)")
        val js = "(function(id){fetch('/api/v1/design-service/instance/'+id+'/f3mf?type=download',{credentials:'include'})" +
            ".then(function(r){return r.text().then(function(t){var b=null;try{b=JSON.parse(t)}catch(e){};return {s:r.status,b:b}})})" +
            ".then(function(a){if(a.s===200&&a.b&&a.b.url){$BRIDGE.postMessage(JSON.stringify({take:a.b.url,name:a.b.name||null}))}" +
            "else{$BRIDGE.postMessage(JSON.stringify({takeFailed:a.s,code:(a.b&&a.b.code!==undefined)?a.b.code:null}))}}," +
            "function(){$BRIDGE.postMessage(JSON.stringify({takeFailed:0}))})})($id)"
        view.evaluateJavascript(js, null)
    }

    /** Where the site's history stands, so our own screens know when Back has gone past the page they opened. */
    fun historyIndex(): Int = web?.copyBackForwardList()?.currentIndex ?: -1

    /** The view, made the first time; afterwards the same one, taken off wherever it was shown before. */
    fun viewFor(context: Context): WebView {
        web?.let { v -> (v.parent as? ViewGroup)?.removeView(v); return v }
        val view = make(context)
        web = view
        tweaks = null
        applyTweaks(view)
        val first = pendingUrl ?: HOME
        pendingUrl = null
        view.loadUrl(first)
        if (signedInOnce) return view
        // The first time in this run: signed in with the app's Bambu account when there is one. The site shows at once;
        // the sign-in, which may wait for the account to finish starting with the app, then goes through MakerWorld's
        // ticket page and back to its home page, unless the owner has moved on.
        signedInOnce = true
        signInDeciding = true
        view.postDelayed({
            if (!signInDeciding) return@postDelayed
            signInDeciding = false
            OrcaLog.w(TAG, "sign-in: no word in ${SIGN_IN_DECIDE_MS / 1000} s, signed-in calls go ahead")
            runPendingTake()
        }, SIGN_IN_DECIDE_MS)
        signIn { url ->
            view.post {
                // Late (past the 40 s above) it still signs in, as it always did; only the waiting is over.
                signInDeciding = false
                if (url == null || web !== view || view.canGoBack()) {
                    runPendingTake()
                    return@post
                }
                Log.i(TAG, "signing MakerWorld in with the app's Bambu account")
                OrcaLog.i(TAG, "sign-in: MakerWorld signs in with the app's Bambu account")
                signingIn = true
                ticketStartedAt = 0L
                view.loadUrl(url)
                // Never back (the ticket page failed, or no page finished after it): the calls go ahead all the same.
                view.postDelayed({
                    if (!signingIn) return@postDelayed
                    signingIn = false
                    OrcaLog.w(TAG, "sign-in: not back on MakerWorld in ${SIGN_IN_BACK_MS / 1000} s, signed-in calls go ahead")
                    runPendingTake()
                }, SIGN_IN_BACK_MS)
            }
        }
        return view
    }

    private var tweaksOn = false
    private var tweaks: androidx.webkit.ScriptHandler? = null

    /** The page changes on or off (the pause switch); a page already shown is loaded again to show or drop them. */
    fun setTweaks(on: Boolean) {
        if (on == tweaksOn) return
        tweaksOn = on
        val view = web ?: return
        applyTweaks(view)
        view.reload()
    }

    private fun applyTweaks(view: WebView) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return
        if (tweaksOn && tweaks == null) tweaks = WebViewCompat.addDocumentStartJavaScript(view, tweaksScript, SITE_ORIGINS)
        if (!tweaksOn) { tweaks?.remove(); tweaks = null }
    }

    fun back() { web?.takeIf { it.canGoBack() }?.goBack() }
    fun forward() { web?.takeIf { it.canGoForward() }?.goForward() }
    fun retry() { _offline.value = false; web?.reload() }
    /** A MakerWorld page, from a link elsewhere: shown now, or as soon as the view is made. */
    fun open(url: String) {
        if (!isSite(Uri.parse(url))) return
        val view = web
        if (view != null) view.loadUrl(url) else pendingUrl = url
    }

    private var pendingUrl: String? = null
    private var signedInOnce = false
    private var pageStarted = 0L

    @SuppressLint("SetJavaScriptEnabled")
    private fun make(context: Context): WebView = WebView(context).apply {
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        settings.mediaPlaybackRequiresUserGesture = true
        settings.setSupportMultipleWindows(true)
        // The sign-in goes through bambulab.com inside MakerWorld's page.
        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)

        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            WebViewCompat.addWebMessageListener(this, BRIDGE, SITE_ORIGINS) { _, message, origin, isMainFrame, _ ->
                if (isMainFrame && isSite(origin)) message.data?.let(::chunk)
            }
        }

        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = route(request.url, request.isForMainFrame, view.url)

            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                pageStarted = System.currentTimeMillis()
                if (signingIn && ticketStartedAt == 0L) {
                    ticketStartedAt = pageStarted
                    OrcaLog.i(TAG, "sign-in: the first page after the ticket (${Redact.path(url)})")
                }
                _offline.value = false
                _state.update { it.copy(loading = 0.1f) }
            }

            override fun onPageFinished(view: WebView, url: String) {
                OrcaLog.i(TAG, "page loaded: ${Redact.path(url)} in ${System.currentTimeMillis() - pageStarted} ms")
                _state.update { it.copy(loading = null, canBack = view.canGoBack(), canForward = view.canGoForward()) }
                val u = Uri.parse(url)
                // Back on MakerWorld from the sign-in's ticket page: signed in now (or it didn't work, and a take says so).
                if (u.host == "makerworld.com" && u.path?.startsWith("/api/sign-in") != true && signingIn) {
                    if (ticketStartedAt > 0 && System.currentTimeMillis() - ticketStartedAt >= TICKET_MIN_MS) {
                        OrcaLog.i(TAG, "sign-in: back on MakerWorld, its page loaded in ${System.currentTimeMillis() - ticketStartedAt} ms")
                        signingIn = false
                        ticketStartedAt = 0L
                    } else {
                        OrcaLog.i(TAG, "sign-in: the page it leaves finished (${Redact.path(url)}), not the way back yet")
                    }
                }
                runPendingTake()
            }

            override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
                _state.update { it.copy(canBack = view.canGoBack(), canForward = view.canGoForward()) }
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) OrcaLog.w(TAG, "page error ${error.errorCode} (${error.description}) for ${Redact.path(request.url.toString())}")
                else if (error.errorCode !in OFFLINE_ERRORS) OrcaLog.d(TAG, "page part error ${error.errorCode} for ${Redact.path(request.url.toString())}")
                if (request.isForMainFrame && error.errorCode in OFFLINE_ERRORS) _offline.value = true
            }

            // The page's process was killed (for memory, often on a small phone) or crashed. Unhandled, Android closes the
            // whole app with it (seen on the emulator): instead the view goes, and a new one loads the same page.
            override fun onRenderProcessGone(view: WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean {
                Log.w(TAG, "MakerWorld's page stopped (${if (detail.didCrash()) "crashed" else "killed for memory"}); made again")
                OrcaLog.e(TAG, "MakerWorld's page stopped (${if (detail.didCrash()) "crashed" else "killed for memory"}); made again")
                if (web === view) {
                    pendingUrl = view.url
                    web = null
                    _generation.update { it + 1 }
                }
                (view.parent as? ViewGroup)?.removeView(view)
                view.destroy()
                return true
            }
        }

        webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, newProgress: Int) {
                _state.update { it.copy(loading = if (newProgress >= 100) null else newProgress / 100f) }
            }

            override fun onReceivedTitle(view: WebView, title: String?) {
                _state.update { it.copy(title = title?.substringBefore(" - MakerWorld")?.trim()?.ifEmpty { null } ?: "MakerWorld") }
            }

            // A link or a button that opens a new window ("Open in Bambu Studio" may): its first address decides where it goes.
            // Opened without a tap too: the site's "Download 3MF" opens the file in a new window only after asking MakerWorld for
            // it, when the tap no longer counts. Such a window may only bring a file from MakerWorld's own hosts.
            override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message): Boolean {
                val page = view.url
                val catcher = WebView(view.context)
                catcher.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(v: WebView, request: WebResourceRequest): Boolean {
                        val url = request.url
                        when {
                            Taker.trusted(url.host) && !isSite(url) -> siteTake(url.toString(), url.lastPathSegment, page)
                            !isUserGesture -> { Log.i(TAG, "a window the page opened by itself was not followed"); OrcaLog.i(TAG, "a window the page opened by itself was not followed: ${Redact.path(url.toString())}") }
                            !route(url, true, page) -> view.loadUrl(url.toString())
                        }
                        v.post { v.destroy() }
                        return true
                    }
                }
                catcher.setDownloadListener { url, _, contentDisposition, mimeType, _ ->
                    if (Taker.trusted(Uri.parse(url).host)) siteTake(url, URLUtil.guessFileName(url, contentDisposition, mimeType), page)
                    catcher.post { catcher.destroy() }
                }
                (resultMsg.obj as WebView.WebViewTransport).webView = catcher
                resultMsg.sendToTarget()
                return true
            }
        }

        setDownloadListener { url, _, contentDisposition, mimeType, _ ->
            val name = URLUtil.guessFileName(url, contentDisposition, mimeType)
            if (url.startsWith("blob:")) { if (siteTakeAllowed()) fetchBlob(this, url, name) } else siteTake(url, name, this.url)
        }
    }

    /** True when it's taken care of here (taken, or sent out); false to let the page go there. */
    private fun route(url: Uri, mainFrame: Boolean, page: String?): Boolean {
        when (url.scheme?.lowercase()) {
            "bambustudio" -> {
                url.getQueryParameter("file")?.let { siteTake(it, url.getQueryParameter("name"), page) }
                return true
            }
            "bambustudioopen" -> {
                siteTake(url.toString().substringAfter("://"), null, page)
                return true
            }
            "https" -> {
                // A file on MakerWorld's own file hosts: the site's download, into the app (never out to the browser).
                if (Taker.trusted(url.host) && !isSite(url)) { siteTake(url.toString(), url.lastPathSegment, page); return true }
                if (isSite(url) || !mainFrame) return false
            }
            "http" -> if (!mainFrame) return false
            else -> return true
        }
        onExternal(url.toString())
        return true
    }

    // --- Downloads the page makes itself (blob: addresses), passed over in pieces --------------------------------

    private var expecting: String? = null
    private var pieces = ArrayList<String>()

    private fun fetchBlob(view: WebView, url: String, name: String) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) return
        expecting = name
        pieces = ArrayList()
        val js = "(async function(u,n){try{const b=await(await fetch(u)).blob();" +
            "if(b.size>$MAX_BLOB){$BRIDGE.postMessage(JSON.stringify({error:'too big'}));return}" +
            "const r=new FileReader();r.onload=function(){const d=String(r.result);const s=d.substring(d.indexOf(',')+1);" +
            "const k=Math.max(1,Math.ceil(s.length/$PIECE));for(let i=0;i<k;i++){$BRIDGE.postMessage(JSON.stringify(" +
            "{name:n,i:i,of:k,data:s.substr(i*$PIECE,$PIECE)}))}};r.readAsDataURL(b)}catch(e){$BRIDGE.postMessage(JSON.stringify({error:'failed'}))}})" +
            "(${JSONObject.quote(url)},${JSONObject.quote(name)})"
        view.evaluateJavascript(js, null)
    }

    private fun chunk(message: String) {
        val o = runCatching { JSONObject(message) }.logFailure(TAG, "reading a message from the page").getOrNull() ?: return
        // tweaks.js: what it's doing, for the log; and a file's address MakerWorld gave it, after a tap on our button.
        if (o.has("log")) { Log.i(TAG, "page: " + Redact.text(o.optString("log").take(1500))); return }
        if (o.has("take")) {
            // Our screen's file was counted when asked; the website's own button (tweaks.js) counts now.
            val ours = _taking.value
            takeDone()
            val url = o.optString("take")
            val name = o.optString("name").takeIf { it.isNotBlank() && it != "null" }
            if (ours) onTake(url, name, web?.url) else siteTake(url, name, web?.url)
            return
        }
        if (o.has("call")) {
            val status = o.optInt("status")
            if (status == 418 || status == 429) startRest(status)
            logCall(o.optInt("call"), status, if (o.isNull("body")) null else o.optString("body").length)
            answers.remove(o.optInt("call"))?.invoke(status, if (o.isNull("body")) null else o.optString("body"))
            return
        }
        if (o.has("takeFailed")) {
            val status = o.optInt("takeFailed")
            val code = if (o.isNull("code")) null else o.optInt("code")
            Log.i(TAG, "MakerWorld didn't give the 3MF: $status code $code")
            OrcaLog.w(TAG, "profile 3MF address: MakerWorld answered $status (code $code)")
            if (status == 401 || status == 403 && code == 1) OrcaLog.w(TAG, "sign-in: MakerWorld says not signed in (or the sign-in ran out)")
            takeDone()
            _takeProblem.value = when {
                status == 403 && code == 1 -> TakeProblem.SIGNED_OUT
                status == 401 -> TakeProblem.SIGNED_OUT
                status == 418 || status == 429 -> TakeProblem.ROBOT_CHECK.also { startRest(status) }
                else -> TakeProblem.FAILED
            }
            return
        }
        // Only what was asked for: the page can't hand over files on its own.
        val name = expecting ?: return
        if (o.has("error")) { Log.i(TAG, "a page download didn't come: ${o.optString("error")}"); OrcaLog.w(TAG, "a page's own download didn't come (${o.optString("error")}): $name"); expecting = null; return }
        pieces += o.optString("data")
        if (pieces.size >= o.optInt("of", 1)) {
            expecting = null
            val bytes = runCatching { Base64.decode(pieces.joinToString(""), Base64.DEFAULT) }.logFailure(TAG, "decoding a page's own download ($name)").getOrNull() ?: return
            pieces = ArrayList()
            OrcaLog.i(TAG, "a page's own download came: $name, ${bytes.size} bytes")
            onTakeBytes(name, bytes, web?.url)
        }
    }

    companion object {
        private const val TAG = "OrcaMakerWorld"
        private const val KEY_REST = "signed_in_rest_until"

        /** The longest signed-in calls wait for the first sign-in to be decided: the account's 30 s, and its ticket. */
        private const val SIGN_IN_DECIDE_MS = 40_000L

        /** The longest they wait for the sign-in to come back to MakerWorld once its ticket page is asked for. */
        private const val SIGN_IN_BACK_MS = 30_000L

        /** The ticket's round trip takes longer than this; the finish of the page the sign-in left comes within a few ms. */
        private const val TICKET_MIN_MS = 150L
        const val HOME = "https://makerworld.com/"
        private const val BRIDGE = "orcaTake"
        private const val PIECE = 512 * 1024
        private const val MAX_BLOB = 300 * 1024 * 1024
        private val SITE_ORIGINS = setOf("https://makerworld.com", "https://*.makerworld.com")
        private val OFFLINE_ERRORS = setOf(WebViewClient.ERROR_HOST_LOOKUP, WebViewClient.ERROR_CONNECT, WebViewClient.ERROR_TIMEOUT)

        /** MakerWorld's pages, and Bambu's for signing in to it. */
        fun isSite(url: Uri): Boolean {
            if (url.scheme != "https") return false
            val h = url.host?.lowercase() ?: return false
            return h == "makerworld.com" || h.endsWith(".makerworld.com") || h == "bambulab.com" || h.endsWith(".bambulab.com")
        }
    }
}
