package io.github.naserelziadna.footprint

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import io.github.naserelziadna.footprint.core.Reports

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent {
            FootprintTheme {
                val accepted by appState.termsAccepted.collectAsState()
                if (accepted) App(appState) else TermsScreen(onAgree = appState::acceptTerms, onDecline = ::finish)
            }
        }
    }
}

private enum class Tab(val title: String, val icon: ImageVector) {
    Search("Search", Icons.Default.Search),
    History("History", Icons.Default.DateRange),
    Engines("Engines", Icons.Default.Build),
    Tools("Tools", Icons.Default.Info),
    Settings("Settings", Icons.Default.Settings),
}

@Composable
private fun App(state: AppState) {
    var tab by rememberSaveable { mutableStateOf(Tab.Search) }
    // Held here so the text survives switching tabs, and history can fill it in.
    var username by rememberSaveable { mutableStateOf(state.search.value.username) }
    var images by rememberSaveable { mutableStateOf(false) }
    val screens = rememberSaveableStateHolder()

    val context = LocalContext.current
    var crashed by remember { mutableStateOf(AppLog.crashedLastTime) }
    LaunchedEffect(Unit) { state.loadCategories() }
    LaunchedEffect(tab) { AppLog.i("screen ${tab.name}") }
    if (crashed) {
        fun dismiss() {
            crashed = false
            AppLog.crashSeen()
        }
        AlertDialog(
            onDismissRequest = ::dismiss,
            title = { Text("Footprint crashed last time") },
            text = { Text("The log shows what went wrong. Searched usernames are masked in it.") },
            confirmButton = {
                TextButton(onClick = {
                    dismiss()
                    context.shareLog(state)
                }) { Text("Share log") }
            },
            dismissButton = { TextButton(onClick = ::dismiss) { Text("Not now") } },
        )
    }

    BrowserSearches(state)
    AiScreen(state)
    BackHandler(enabled = tab != Tab.Search) { tab = Tab.Search }
    Scaffold(
        bottomBar = {
            NavigationBar {
                Tab.entries.forEach {
                    NavigationBarItem(
                        selected = tab == it,
                        onClick = { tab = it },
                        icon = { Icon(it.icon, contentDescription = null) },
                        label = { Text(it.title, maxLines = 1) },
                    )
                }
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
            screens.SaveableStateProvider(tab.name) {
                when (tab) {
                    Tab.Search -> Column {
                        ModePicker(images) { images = it }
                        if (images) ImageScreen(state) else SearchScreen(state, username, onUsername = { username = it }) { picture ->
                            images = true
                            state.images.searchLink(picture)
                        }
                    }
                    Tab.History -> HistoryScreen(state) {
                        username = it
                        images = false
                        tab = Tab.Search
                    }
                    Tab.Engines -> EnginesScreen(state)
                    Tab.Tools -> CatalogScreen(state)
                    Tab.Settings -> SettingsScreen(state)
                }
            }
        }
    }
}

@Composable
private fun ModePicker(images: Boolean, onChange: (Boolean) -> Unit) =
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp)) {
        listOf("Username", "Image").forEachIndexed { i, label ->
            SegmentedButton(images == (i == 1), onClick = { onChange(i == 1) }, SegmentedButtonDefaults.itemShape(i, 2)) { Text(label) }
        }
    }

fun Context.openUrl(url: String) {
    if (!Reports.isWebUrl(url)) return toast("This is not a web link.")
    try {
        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE))
    } catch (_: ActivityNotFoundException) {
        toast("No app can open this link.")
    }
}

/** Opens the share sheet with the log as a text file. */
fun Context.shareLog(state: AppState) = state.logReport { file ->
    if (file == null) return@logReport toast("Could not prepare the log.")
    val uri = FileProvider.getUriForFile(this, "$packageName.files", file)
    val send = Intent(Intent.ACTION_SEND).setType("text/plain")
        .putExtra(Intent.EXTRA_STREAM, uri)
        .putExtra(Intent.EXTRA_SUBJECT, "Footprint log")
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    send.clipData = ClipData.newRawUri(file.name, uri) // lets the share sheet itself read the file
    startActivity(Intent.createChooser(send, "Share log"))
}

fun Context.copyText(text: String) {
    getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Footprint", text))
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) toast("Copied") // newer versions show their own message
}

fun Context.toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
