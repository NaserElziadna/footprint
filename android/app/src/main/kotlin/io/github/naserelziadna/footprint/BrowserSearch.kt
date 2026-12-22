package io.github.naserelziadna.footprint

import android.annotation.SuppressLint
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewFeature
import io.github.naserelziadna.footprint.core.BrowserScripts
import io.github.naserelziadna.footprint.core.BrowserScripts.Answer
import io.github.naserelziadna.footprint.core.ImageEngine
import io.github.naserelziadna.footprint.core.parseProxy
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import java.net.InetSocketAddress
import java.net.Proxy
import kotlin.coroutines.resume

/**
 * Runs the image services that only answer to a real browser. Their pages stay hidden behind the app and only their
 * results are read. When a service asks for a robot check, the person can open its page here and complete it.
 */
@Composable
fun BrowserSearches(state: AppState) {
    val search by state.images.state.collectAsState()
    val open by state.images.openCheck.collectAsState()
    val picture = search.picture ?: return
    for ((engine, status) in search.services) {
        if (!engine.inBrowser || status is ServiceStatus.Done || status is ServiceStatus.Failed) continue
        key(search.id, engine) { BrowserSearch(state, search.id, engine, picture, visible = open == engine) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BrowserSearch(state: AppState, id: Int, engine: ImageEngine, picture: Picture, visible: Boolean) {
    val images = state.images
    val context = LocalContext.current
    var problem by remember { mutableStateOf<String?>(null) }
    val web = remember {
        try {
            createWebView(context) { problem = it }
        } catch (e: RuntimeException) { // Android System WebView is disabled or being updated
            AppLog.w("no WebView", e)
            null
        }
    }
    fun fail(reason: String) {
        AppLog.w("image search ${engine.name} failed: $reason")
        if (images.openCheck.value == engine) images.openCheck.value = null
        images.failed(id, engine, reason)
    }

    if (web == null) {
        LaunchedEffect(Unit) { fail("needs Android System WebView, which is not available") }
        return
    }
    DisposableEffect(Unit) {
        onDispose {
            (web.parent as? ViewGroup)?.removeView(web)
            web.destroy()
        }
    }
    LaunchedEffect(problem) { problem?.let(::fail) }
    LaunchedEffect(Unit) {
        useProxy(state)?.let { return@LaunchedEffect fail(it) }
        val start = BrowserScripts.startUrl(engine)
        if (start != null) web.loadUrl(start) else web.loadDataWithBaseURL(null, BrowserScripts.startPage(picture.jpeg), "text/html", "utf-8", null)

        var waited = 0 // seconds, not counting the time a robot check is shown
        var checks = 0
        var sent = 0
        var lastCount = -1
        while (true) {
            delay(1000)
            when (val answer = BrowserScripts.read(engine, web.evaluate(BrowserScripts.poll(engine)))) {
                Answer.Check -> {
                    checks++
                    // Some checks pass by themselves within seconds.
                    if (checks == 8 || checks == 2 && engine == ImageEngine.Google) {
                        AppLog.i("image search ${engine.name}: robot check")
                        images.status(id, engine, ServiceStatus.NeedsCheck)
                    }
                    continue
                }
                Answer.Ready -> {
                    checks = 0
                    if (sent++ < 3) web.evaluate(BrowserScripts.send(picture.jpeg)) else return@LaunchedEffect fail("did not accept the picture")
                }
                Answer.Waiting -> {
                    if (checks > 0) images.status(id, engine, ServiceStatus.Searching)
                    checks = 0
                }
                is Answer.Failed -> return@LaunchedEffect fail(answer.reason.removePrefix(engine.title).trim())
                is Answer.Found -> {
                    // Results keep arriving for a moment: take them once their number stops growing.
                    val count = answer.findings.matches.size
                    if (count == lastCount || engine == ImageEngine.TinEye) {
                        if (images.openCheck.value == engine) images.openCheck.value = null
                        return@LaunchedEffect images.found(id, engine, answer.findings)
                    }
                    lastCount = count
                }
            }
            if (++waited > 45) return@LaunchedEffect fail("showed no results that could be read")
        }
    }

    BackHandler(enabled = visible) { images.openCheck.value = null }
    // Below the app's opaque screens unless a check is open. The view has to stay on the screen, or the page would be paused.
    val hidden = if (visible) Modifier else Modifier.clearAndSetSemantics {} // keeps screen readers out
    Surface(Modifier.fillMaxSize().zIndex(if (visible) 1f else -1f).then(hidden)) {
        Column(Modifier.navigationBarsPadding().imePadding()) {
            TopAppBar(
                title = { Text(engine.title) },
                navigationIcon = {
                    IconButton(onClick = { images.openCheck.value = null }) { Icon(Icons.Default.Close, contentDescription = "Close") }
                },
            )
            Text(
                "Complete the check below. This closes by itself when the results are in.",
                Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.bodyMedium,
            )
            AndroidView(
                { web }, Modifier.weight(1f).fillMaxWidth(),
                update = {
                    it.isFocusable = visible
                    it.isFocusableInTouchMode = visible
                    it.importantForAccessibility =
                        if (visible) View.IMPORTANT_FOR_ACCESSIBILITY_AUTO else View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                },
            )
        }
    }
}

private suspend fun WebView.evaluate(script: String): String? = suspendCancellableCoroutine { waiting ->
    evaluateJavascript(script) { if (waiting.isActive) waiting.resume(it) }
}

/** Sends browser views through the proxy from the settings. Returns why that is not possible: never silently a direct connection. */
private suspend fun useProxy(state: AppState): String? {
    val proxy = parseProxy(state.settings.value.proxy)
    if (!WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) {
        return if (proxy == null) null else "cannot use the proxy from the settings: update Android System WebView"
    }
    return suspendCancellableCoroutine { waiting ->
        val done = Runnable { if (waiting.isActive) waiting.resume(null) }
        if (proxy == null) {
            ProxyController.getInstance().clearProxyOverride({ it.run() }, done)
            return@suspendCancellableCoroutine
        }
        val address = proxy.address() as InetSocketAddress
        val scheme = if (proxy.type() == Proxy.Type.SOCKS) "socks" else "http"
        try {
            val config = ProxyConfig.Builder().addProxyRule("$scheme://${address.hostString}:${address.port}").build()
            ProxyController.getInstance().setProxyOverride(config, { it.run() }, done)
        } catch (e: IllegalArgumentException) {
            AppLog.w("WebView refused the proxy", e)
            waiting.resume("cannot use the proxy from the settings")
        }
    }
}

@SuppressLint("SetJavaScriptEnabled") // the services do not work without it, and no app code is exposed to them
private fun createWebView(context: android.content.Context, onProblem: (String) -> Unit) = WebView(context).apply {
    settings.javaScriptEnabled = true
    settings.domStorageEnabled = true
    settings.allowFileAccess = false
    settings.allowContentAccess = false
    webViewClient = object : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
            request.url.scheme !in setOf("http", "https") // e.g. links that would open another app

        override fun onPageFinished(view: WebView, url: String) = AppLog.i("image page ${place(Uri.parse(url))}")

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (!request.isForMainFrame) return
            AppLog.w("image page ${place(request.url)}: ${error.errorCode} ${error.description}")
            onProblem("could not be reached")
        }

        override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
            if (request.isForMainFrame) AppLog.w("image page ${place(request.url)}: HTTP ${response.statusCode}")
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            AppLog.w("browser view ended, crashed=${detail.didCrash()}")
            onProblem("stopped working")
            return true // otherwise Android would end the whole app
        }

        /** The query is left out of the log because it identifies the picture. */
        private fun place(url: Uri) = "${url.host}${url.path}"
    }
}
