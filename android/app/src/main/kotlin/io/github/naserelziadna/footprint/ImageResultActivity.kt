package io.github.naserelziadna.footprint

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewFeature
import io.github.naserelziadna.footprint.core.ImageEngine
import io.github.naserelziadna.footprint.core.ImageSearch
import io.github.naserelziadna.footprint.core.parseProxy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy

/** What [ImageResultActivity] shows. */
sealed interface ImageQuery {
    val engine: ImageEngine

    class Photo(override val engine: ImageEngine, val jpeg: ByteArray) : ImageQuery
    class Link(override val engine: ImageEngine, val url: String) : ImageQuery
}

/** Shows the result page of an image search site, so that its own layout, consent and robot checks all work. */
class ImageResultActivity : ComponentActivity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var web: WebView? = null
    private var loading by mutableStateOf(true)
    private var canGoBack by mutableStateOf(false)
    private var error by mutableStateOf<String?>(null)

    /** Set until the first page of the site is shown; "back" must not return to the page that sends the picture. */
    private var sending = true

    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // The picture only lives in memory, so there is nothing to show after Android restarted the app.
        val query = appState.imageQuery ?: return finish()
        val view = try {
            createWebView()
        } catch (e: RuntimeException) { // Android System WebView is disabled or being updated
            AppLog.w("no WebView", e)
            toast("Android System WebView is not available.")
            return finish()
        }
        web = view
        setContent {
            FootprintTheme {
                BackHandler(enabled = canGoBack) { view.goBack() }
                Scaffold(
                    topBar = {
                        TopAppBar(
                            title = { Text(query.engine.title) },
                            navigationIcon = { IconButton(onClick = ::finish) { Icon(Icons.Default.Close, contentDescription = "Close") } },
                            actions = {
                                TextButton(onClick = { view.url?.let(::openUrl) }, enabled = !loading && error == null) { Text("Open in browser") }
                            },
                        )
                    },
                ) { padding ->
                    Column(Modifier.fillMaxSize().padding(padding).imePadding()) {
                        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                        error?.let { Text(it, Modifier.padding(16.dp)) }
                        if (error == null) AndroidView({ view }, Modifier.weight(1f).fillMaxWidth())
                    }
                }
            }
        }
        useProxy { open(view, query) }
    }

    private fun open(view: WebView, query: ImageQuery) {
        val size = (query as? ImageQuery.Photo)?.jpeg?.size
        AppLog.i("image search: ${query.engine.name}, ${if (size == null) "link" else "photo of $size bytes"}")
        when (query) {
            is ImageQuery.Link -> view.loadUrl(ImageSearch.urlFor(query.engine, query.url))
            is ImageQuery.Photo -> {
                val page = ImageSearch.uploadPage(query.engine, query.jpeg)
                if (page != null) view.loadDataWithBaseURL(null, page, "text/html", "utf-8", null)
                else scope.launch {
                    try {
                        view.loadUrl(ImageSearch.uploadToYandex(query.jpeg, appState.settings.value))
                    } catch (e: IOException) {
                        AppLog.w("image upload failed", e)
                        fail("The picture could not be sent: ${e.message}")
                    }
                }
            }
        }
    }

    private fun fail(message: String) {
        loading = false
        error = message
    }

    /** Sends the browser view through the proxy from the settings, or refuses to load: never silently a direct connection. */
    private fun useProxy(ready: () -> Unit) {
        val proxy = parseProxy(appState.settings.value.proxy)
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) {
            return if (proxy == null) ready() else fail("This phone's WebView cannot use the proxy from the settings. Update Android System WebView.")
        }
        val done = { if (!isDestroyed) ready() }
        if (proxy == null) return ProxyController.getInstance().clearProxyOverride(mainExecutor, done)
        val address = proxy.address() as InetSocketAddress
        val scheme = if (proxy.type() == Proxy.Type.SOCKS) "socks" else "http"
        try {
            val config = ProxyConfig.Builder().addProxyRule("$scheme://${address.hostString}:${address.port}").build()
            ProxyController.getInstance().setProxyOverride(config, mainExecutor, done)
        } catch (e: IllegalArgumentException) {
            AppLog.w("WebView refused the proxy", e)
            fail("The proxy from the settings cannot be used for image search.")
        }
    }

    @SuppressLint("SetJavaScriptEnabled") // the result pages do not work without it, and no app code is exposed to them
    private fun createWebView() = WebView(this).apply {
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        webViewClient = Client()
    }

    private inner class Client : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
            request.url.scheme !in setOf("http", "https") // e.g. links that would open another app

        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
            loading = true
        }

        override fun onPageFinished(view: WebView, url: String) {
            if (!url.startsWith("http")) return // still sending
            if (sending) {
                sending = false
                view.clearHistory()
            }
            loading = false
            AppLog.i("image page ${place(Uri.parse(url))}")
        }

        override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
            canGoBack = !sending && view.canGoBack()
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (!request.isForMainFrame) return
            AppLog.w("image page ${place(request.url)}: ${error.errorCode} ${error.description}")
        }

        override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
            if (request.isForMainFrame) AppLog.w("image page ${place(request.url)}: HTTP ${response.statusCode}")
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            AppLog.w("browser view ended, crashed=${detail.didCrash()}")
            toast("The result page stopped working.")
            finish()
            return true // otherwise Android would end the whole app
        }

        /** The query is left out of the log because it can hold the link of the picture. */
        private fun place(url: Uri) = "${url.host}${url.path}"
    }

    override fun onDestroy() {
        scope.cancel()
        web?.destroy()
        super.onDestroy()
    }
}
