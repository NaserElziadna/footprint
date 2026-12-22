package io.github.naserelziadna.footprint

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import io.github.naserelziadna.footprint.core.CheckStatus
import io.github.naserelziadna.footprint.core.Username
import io.github.naserelziadna.footprint.core.Variations
import java.io.IOException

private val filters = listOf(CheckStatus.Found, CheckStatus.Unknown, CheckStatus.NotFound, CheckStatus.Error)

@Composable
fun SearchScreen(state: AppState, username: String, onUsername: (String) -> Unit) {
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val search by state.search.collectAsState()
    val selection by state.selection.collectAsState()
    var filter by rememberSaveable { mutableStateOf(CheckStatus.Found) }
    var filterText by rememberSaveable { mutableStateOf("") }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    var showOptions by rememberSaveable { mutableStateOf(false) }
    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}

    fun start(name: String) {
        if (search.running || name.isBlank()) return
        focus.clearFocus()
        error = state.startSearch(name)
        if (error != null) return
        filter = CheckStatus.Found
        filterText = ""
        // Only affects the progress notification; the search runs either way.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    val listState = rememberLazyListState()
    LaunchedEffect(filter, search.username) { listState.scrollToItem(0) }

    val rows = remember(search.rows, filter, filterText) {
        search.rows[filter].orEmpty().filter {
            filterText.isBlank() || listOf(it.site, it.category, it.url).any { s -> s.contains(filterText.trim(), ignoreCase = true) }
        }
    }

    // A lazy list stays anchored to its first item, which would hide better matches that arrive above it.
    // Someone who has not scrolled wants to see the top.
    SideEffect {
        Snapshot.withoutReadObservation {
            if (listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset == 0) listState.requestScrollToItem(0)
        }
    }

    Column(Modifier.fillMaxSize()) {
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = username,
                onValueChange = {
                    onUsername(it)
                    error = null
                },
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                label = { Text("Username") },
                prefix = { Text("@") },
                singleLine = true,
                isError = error != null,
                supportingText = error?.let { { Text(it) } },
                trailingIcon = {
                    if (username.isNotEmpty()) IconButton(onClick = { onUsername("") }) {
                        Icon(Icons.Default.Clear, contentDescription = "Clear username")
                    }
                },
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false,
                    keyboardType = KeyboardType.Ascii, imeAction = ImeAction.Search,
                ),
                keyboardActions = KeyboardActions(onSearch = { start(username) }),
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (search.running) Button(onClick = state::stopSearch, Modifier.weight(1f)) { Text("Stop") }
                else Button(onClick = { start(username) }, Modifier.weight(1f), enabled = username.isNotBlank()) { Text("Search") }
                OutlinedButton(onClick = { showOptions = true }) { Text("Engines (${selection.engines.size})") }
                if (search.hasResults && !search.running) ExportMenu(state, search.username)
            }
            if (search.running) {
                if (search.total == 0) LinearProgressIndicator(Modifier.fillMaxWidth())
                else LinearProgressIndicator({ search.checks.toFloat() / search.total }, Modifier.fillMaxWidth())
            }
            Text(search.message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        if (search.hasResults) {
            Row(
                Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                filters.forEach {
                    FilterChip(selected = filter == it, onClick = { filter = it }, label = { Text("${it.label} ${search.count(it)}") })
                }
            }
        }

        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = listState, contentPadding = PaddingValues(bottom = 16.dp)) {
            if (search.hasResults) {
                if (search.count(filter) > 10 || filterText.isNotEmpty()) item(key = "filter") {
                    OutlinedTextField(
                        filterText, { filterText = it },
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                        placeholder = { Text("Filter by site, category or link") },
                        singleLine = true,
                    )
                }
                if (rows.isEmpty()) item(key = "empty") {
                    Text(
                        when {
                            filterText.isNotBlank() -> "Nothing matches this filter."
                            search.running -> "Nothing here yet."
                            else -> "Nothing here."
                        },
                        Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                items(rows, key = { "site:" + it.key }) { SiteItem(it) }
            }
            if (!search.running) item(key = "variations") { VariationChips(username) { onUsername(it); start(it) } }
        }
    }
    if (showOptions) OptionsSheet(state, selection) { showOptions = false }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VariationChips(username: String, onPick: (String) -> Unit) {
    val names = remember(username) {
        Username.normalize(username).takeIf(Username::isValid)?.let { Variations.of(it, 12) }.orEmpty()
    }
    if (names.isEmpty()) return
    Column(Modifier.padding(16.dp)) {
        Text("Also try", style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            names.forEach { SuggestionChip(onClick = { onPick(it) }, label = { Text(it) }) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SiteItem(row: SiteRow) {
    val context = LocalContext.current
    var expanded by rememberSaveable(row.key) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().clickable { expanded = !expanded }.padding(horizontal = 16.dp, vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                row.site, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            if (row.status == CheckStatus.Found) Text(
                "${row.confidence}%", color = statusColor(CheckStatus.Found),
                style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold,
            )
        }
        Text(
            row.url, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = if (expanded) Int.MAX_VALUE else 1, overflow = TextOverflow.Ellipsis,
        )
        row.profile.take(if (expanded) Int.MAX_VALUE else 1).forEach { (key, value) ->
            Text(
                "$key: $value", style = MaterialTheme.typography.bodyMedium,
                maxLines = if (expanded) Int.MAX_VALUE else 1, overflow = TextOverflow.Ellipsis,
            )
        }
        if (expanded) {
            Text(
                "Category: ${row.category}" + if (row.protection.isEmpty()) "" else " · Protected by ${row.protection.joinToString(", ")}",
                style = MaterialTheme.typography.bodySmall,
            )
            row.badges.forEach {
                Text(
                    "${it.engine}: ${it.status.label}" + (it.httpStatus?.let { code -> " · HTTP $code" } ?: "") +
                        if (it.detail.isEmpty()) "" else " · ${it.detail}",
                    style = MaterialTheme.typography.bodySmall, color = statusColor(it.status),
                )
            }
            Row {
                TextButton(onClick = { context.openUrl(row.url) }) { Text("Open") }
                TextButton(onClick = { context.copyText(row.url) }) { Text("Copy link") }
            }
        } else {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                row.badges.forEach { Text(it.engine, style = MaterialTheme.typography.labelMedium, color = statusColor(it.status)) }
            }
        }
    }
    HorizontalDivider()
}

@Composable
private fun ExportMenu(state: AppState, username: String) {
    val context = LocalContext.current
    var open by remember { mutableStateOf(false) }

    fun save(uri: Uri?, format: String) {
        if (uri == null) return
        val app = context.applicationContext
        state.export(format) { bytes ->
            val saved = try {
                bytes != null && app.contentResolver.openOutputStream(uri)?.use { it.write(bytes) } != null
            } catch (_: IOException) {
                false
            } catch (_: SecurityException) {
                false
            }
            ContextCompat.getMainExecutor(app).execute { app.toast(if (saved) "Report saved" else "Could not save the report") }
        }
    }

    val html = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/html")) { save(it, "html") }
    val csv = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { save(it, "csv") }
    val json = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { save(it, "json") }
    val choices = listOf(Triple("HTML report", "html", html), Triple("CSV table", "csv", csv), Triple("JSON data", "json", json))
    Box {
        IconButton(onClick = { open = true }) { Icon(Icons.Default.MoreVert, contentDescription = "Export results") }
        DropdownMenu(open, onDismissRequest = { open = false }) {
            choices.forEach { (label, extension, launcher) ->
                DropdownMenuItem(text = { Text("Export $label") }, onClick = {
                    open = false
                    launcher.launch("footprint-$username.$extension")
                })
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun OptionsSheet(state: AppState, selection: Selection, onDismiss: () -> Unit) {
    val categories by state.categories.collectAsState()
    fun set(new: Selection) { state.selection.value = new }
    fun Set<String>.toggle(x: String) = if (x in this) this - x else this + x

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 24.dp)) {
            Row {
                TextButton(onClick = { set(selection.copy(engines = state.defaultEngines)) }) { Text("Default") }
                TextButton(onClick = { set(selection.copy(engines = state.registry.engines.map { it.info.id }.toSet())) }) { Text("All") }
                TextButton(onClick = { set(selection.copy(engines = emptySet())) }) { Text("None") }
            }
            for ((title, isDefault) in listOf("Precise engines" to true, "Extra engines (older or cruder rules)" to false)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    state.registry.engines.map { it.info }.filter { it.defaultEnabled == isDefault }.forEach { info ->
                        FilterChip(
                            selected = info.id in selection.engines,
                            onClick = { set(selection.copy(engines = selection.engines.toggle(info.id))) },
                            label = { Text(info.title) },
                        )
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Include adult sites", Modifier.weight(1f))
                Switch(selection.includeNsfw, onCheckedChange = { set(selection.copy(includeNsfw = it)) })
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (selection.categories.isEmpty()) "Categories: all" else "Categories: ${selection.categories.size} selected",
                    Modifier.weight(1f), style = MaterialTheme.typography.titleSmall,
                )
                TextButton(onClick = { set(selection.copy(categories = emptySet())) }, enabled = selection.categories.isNotEmpty()) { Text("Clear") }
            }
            if (categories.isEmpty()) Text("Categories appear once the site databases are downloaded.", style = MaterialTheme.typography.bodySmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                categories.forEach { c ->
                    FilterChip(
                        selected = c in selection.categories,
                        onClick = { set(selection.copy(categories = selection.categories.toggle(c))) },
                        label = { Text(c) },
                    )
                }
            }
        }
    }
}
