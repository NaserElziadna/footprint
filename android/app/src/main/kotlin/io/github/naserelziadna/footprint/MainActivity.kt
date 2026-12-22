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
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import io.github.naserelziadna.footprint.core.Reports

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        appState.loadCategories()
        setContent { FootprintTheme { App(appState) } }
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
    val screens = rememberSaveableStateHolder()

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
                    Tab.Search -> SearchScreen(state, username) { username = it }
                    Tab.History -> HistoryScreen(state) {
                        username = it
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

fun Context.openUrl(url: String) {
    if (!Reports.isWebUrl(url)) return toast("This is not a web link.")
    try {
        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE))
    } catch (_: ActivityNotFoundException) {
        toast("No app can open this link.")
    }
}

fun Context.copyText(text: String) {
    getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Footprint", text))
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) toast("Copied") // newer versions show their own message
}

fun Context.toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
