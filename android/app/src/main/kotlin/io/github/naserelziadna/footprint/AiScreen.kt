package io.github.naserelziadna.footprint

import android.net.Uri
import android.view.ViewGroup
import android.webkit.WebView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
import kotlinx.coroutines.delay

/** AI assistants that answer a question given in their address. */
enum class AiService(val title: String, private val address: String) {
    Google("Google AI Mode", "https://www.google.com/search?udm=50&q="),
    Bing("Bing AI Mode", "https://www.bing.com/copilotsearch?q="),
    Brave("Ask Brave", "https://search.brave.com/ask?q="),
    Duck("Duck.ai", "https://duck.ai/chat?ia=chat&q="),
    ;

    fun url(name: String) = address + Uri.encode("\"" + name.replace("\"", "") + "\"")
}

data class AiQuestion(val service: AiService, val name: String)

/** The page of an AI assistant, shown over the rest of the app. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AiScreen(state: AppState) {
    val question = state.ai.collectAsState().value ?: return
    fun close() {
        state.ai.value = null
    }
    BackHandler(onBack = ::close)
    Surface(Modifier.fillMaxSize().zIndex(2f)) {
        key(question) { AiPage(state, question, ::close) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AiPage(state: AppState, question: AiQuestion, onClose: () -> Unit) {
    val context = LocalContext.current
    var problem by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    val web: WebView? = remember {
        try {
            createWebView(context) { problem = it }
        } catch (e: RuntimeException) { // Android System WebView is disabled or being updated
            AppLog.w("no WebView", e)
            null
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            (web?.parent as? ViewGroup)?.removeView(web)
            web?.destroy()
        }
    }
    LaunchedEffect(Unit) {
        AppLog.i("ask ${question.service.name}")
        problem = if (web == null) "needs Android System WebView, which is not available" else useProxy(state)
        if (problem != null || web == null) return@LaunchedEffect
        web.loadUrl(question.service.url(question.name))
        while (true) {
            delay(300)
            loading = web.progress < 100
        }
    }
    // Back first goes through the pages that were opened here.
    BackHandler { if (problem == null && web?.canGoBack() == true) web.goBack() else onClose() }

    Column(Modifier.navigationBarsPadding().imePadding()) {
        TopAppBar(
            title = { Text(question.name, maxLines = 1) },
            navigationIcon = { IconButton(onClick = onClose) { Icon(Icons.Default.Close, contentDescription = "Close") } },
            actions = {
                TextButton(onClick = { context.openUrl(question.service.url(question.name)) }) { Text("Browser") }
                IconButton(onClick = {
                    problem = null
                    web?.loadUrl(question.service.url(question.name))
                }) { Icon(Icons.Default.Refresh, contentDescription = "Ask again") }
            },
        )
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AiService.entries.forEach { FilterChip(it == question.service, onClick = { state.ai.value = question.copy(service = it) }, label = { Text(it.title) }) }
        }
        if (loading && problem == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (problem != null || web == null) Text("${question.service.title} $problem.", Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error)
        else AndroidView({ web }, Modifier.weight(1f).fillMaxWidth())
    }
}
