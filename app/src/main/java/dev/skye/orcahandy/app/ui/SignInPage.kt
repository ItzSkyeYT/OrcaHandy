package dev.skye.orcahandy.app.ui

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.net.Uri
import android.webkit.JavascriptInterface
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import dev.skye.orcahandy.app.cloud.BambuCloud
import dev.skye.orcahandy.core.log.OrcaLog
import dev.skye.orcahandy.core.log.Redact
import java.util.concurrent.atomic.AtomicReference

private const val SIGN_IN_URL = "https://bambulab.com/en/sign-in"
private const val BRIDGE = "orcaMobileBridge"
private const val TAG = "OrcaCloud"
private val BAMBU_ORIGINS = setOf("https://bambulab.com", "https://*.bambulab.com")

// OrcaSlicer's sign-in page talks to the app through window.wx.postMessage (wxWebView's handler).
private const val SHIM =
    "(function(){if(!window.wx){window.wx={postMessage:function(m){" +
        "window.$BRIDGE.postMessage(typeof m==='string'?m:JSON.stringify(m));}};}})();"

private fun isBambuHost(host: String?): Boolean {
    val h = host?.lowercase() ?: return false
    return h == "bambulab.com" || h.endsWith(".bambulab.com")
}

/**
 * Bambu's own sign-in page, embedded the way OrcaSlicer embeds it: Bambu's
 * page, Bambu's form, and Google or Apple in the real browser. The page
 * hands the app a ticket or a session, which goes straight to plugin-host;
 * the app never sees a password.
 *
 * Only Bambu's pages, in the main frame, can reach the bridge. Any other
 * link opens in the browser.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun BambuSignInPage(
    pluginVersion: String,
    onPageMessage: (String) -> Unit,
    onAttach: (BambuCloud.Page?) -> Unit,
    onOpenExternally: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var loading by remember { mutableStateOf(true) }
    var webView by remember { mutableStateOf<WebView?>(null) }
    val messages by rememberUpdatedState(onPageMessage)
    val external by rememberUpdatedState(onOpenExternally)

    Box(modifier) {
        AndroidView(
            factory = { context ->
                WebView(context).apply {
                    val mainFrameHost = AtomicReference<String?>(null)
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    // OrcaSlicer's embedded-browser identity, which Bambu's page needs to hand over a ticket.
                    settings.userAgentString = WebSettings.getDefaultUserAgent(context) +
                        " BBL-Slicer/v$pluginVersion (light) BBL-Language/en"

                    if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
                        WebViewCompat.addWebMessageListener(this, BRIDGE, BAMBU_ORIGINS) { _, message, origin, isMainFrame, _ ->
                            if (isMainFrame && isBambuHost(origin.host)) message.data?.let { messages(it) }
                            else OrcaLog.w(TAG, "sign-in page: ignored a message from ${origin.host} (main frame: $isMainFrame)")
                        }
                    } else {
                        addJavascriptInterface(
                            object {
                                @JavascriptInterface
                                fun postMessage(message: String) {
                                    if (isBambuHost(mainFrameHost.get())) post { messages(message) }
                                    else OrcaLog.w(TAG, "sign-in page: ignored a message from ${mainFrameHost.get()}")
                                }
                            },
                            BRIDGE,
                        )
                    }
                    val early = WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
                    if (early) WebViewCompat.addDocumentStartJavaScript(this, SHIM, BAMBU_ORIGINS)

                    webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                            if (!request.isForMainFrame) return false
                            val url = request.url
                            if (url.scheme == "https" && isBambuHost(url.host)) return false
                            OrcaLog.i(TAG, "sign-in page: a link to ${url.host} (${url.scheme}) opens outside the app")
                            external(url.toString())
                            return true
                        }

                        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                            OrcaLog.i(TAG, "sign-in page: loading ${Redact.path(url)}")
                            loading = true
                            mainFrameHost.set(Uri.parse(url).host)
                            if (!early) view.evaluateJavascript(SHIM, null)
                        }

                        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                            if (request.isForMainFrame) {
                                OrcaLog.w(TAG, "sign-in page: ${Redact.path(request.url.toString())} failed: ${error.description} (code ${error.errorCode})")
                            }
                            super.onReceivedError(view, request, error)
                        }

                        override fun onPageFinished(view: WebView, url: String) {
                            OrcaLog.i(TAG, "sign-in page: loaded ${Redact.path(url)}")
                            loading = false
                            mainFrameHost.set(Uri.parse(url).host)
                            if (!early) view.evaluateJavascript(SHIM, null)
                        }
                    }
                    loadUrl(SIGN_IN_URL)
                    webView = this
                }
            },
            onRelease = { it.destroy() },
            modifier = Modifier.matchParentSize(),
        )
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth().align(Alignment.TopCenter))
    }

    DisposableEffect(webView) {
        val view = webView
        if (view != null) {
            onAttach(object : BambuCloud.Page {
                // As OrcaSlicer does: answer the page through window.postMessage. The JSON is ours.
                override fun post(messageJson: String) {
                    view.post { view.evaluateJavascript("window.postMessage($messageJson, '*')", null) }
                }
            })
        }
        onDispose { onAttach(null) }
    }
}
