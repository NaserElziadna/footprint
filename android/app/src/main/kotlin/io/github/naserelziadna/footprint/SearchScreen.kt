package io.github.naserelziadna.footprint

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import io.github.naserelziadna.footprint.core.CheckStatus
import io.github.naserelziadna.footprint.core.KnownSites
import io.github.naserelziadna.footprint.core.NameSearch
import io.github.naserelziadna.footprint.core.Username
import io.github.naserelziadna.footprint.core.Variations
import java.io.IOException

private val filters = listOf(CheckStatus.Found, CheckStatus.Unknown, CheckStatus.NotFound, CheckStatus.Error)

private enum class Panel { People, Web }

@Composable
fun SearchScreen(state: AppState, username: String, onUsername: (String) -> Unit, onSearchPicture: (String) -> Unit) {
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val search by state.search.collectAsState()
    val people by state.people.collectAsState()
    val webState by state.web.collectAsState()
    val selection by state.selection.collectAsState()
    var filter by rememberSaveable { mutableStateOf(CheckStatus.Found) }
    var photos by rememberSaveable { mutableStateOf(false) }
    /** What the list shows instead of accounts. */
    var panel by rememberSaveable { mutableStateOf<Panel?>(null) }
    var closed by rememberSaveable { mutableStateOf(emptyList<String>()) }
    val sections = Sections(closed) { closed = it }
    var filterText by rememberSaveable { mutableStateOf("") }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    var showOptions by rememberSaveable { mutableStateOf(false) }
    var opened by rememberSaveable { mutableStateOf<String?>(null) }
    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    val isName = NameSearch.isName(username)
    val formats = remember(username) { if (isName) NameSearch.usernames(username) else emptyList() }
    /** The people found for the name in the field, if it was searched. */
    val namesakes = people.takeIf { isName && it.name == username.trim() }
    val web = webState.takeIf { isName && it.name == username.trim() }
    /** While a new name is typed, the results of the last search would only confuse. */
    val visible = !isName || search.username == username.trim()

    fun start(name: String) {
        if (search.running || name.isBlank()) return
        focus.clearFocus()
        error = state.startSearch(name)
        if (error != null) return
        filter = CheckStatus.Found
        photos = false
        panel = null
        filterText = ""
        // Only affects the progress notification; the search runs either way.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
    fun pick(name: String) {
        onUsername(name)
        start(name)
    }

    val listState = rememberLazyListState()
    LaunchedEffect(filter, photos, panel, search.username) { listState.scrollToItem(0) }

    val rows = remember(search.rows, filter, photos, filterText) {
        search.rows[filter].orEmpty().filter {
            (!photos || it.picture != null) &&
                (filterText.isBlank() || listOf(it.site, it.category, it.url).any { s -> s.contains(filterText.trim(), ignoreCase = true) })
        }
    }
    val withPicture = remember(search.rows) { search.rows[CheckStatus.Found].orEmpty().filter { it.picture != null } }

    // A lazy list stays anchored to its first item, which would hide better matches that arrive above it.
    // Someone who has not scrolled wants to see the top.
    SideEffect {
        Snapshot.withoutReadObservation {
            if (listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset == 0) listState.requestScrollToItem(0)
        }
    }

    Column(Modifier.fillMaxSize()) {
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            TextField(
                value = username,
                onValueChange = {
                    onUsername(it)
                    error = null
                },
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                placeholder = { Text("Username or name, any language") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                singleLine = true,
                isError = error != null,
                supportingText = error?.let { { Text(it) } },
                trailingIcon = {
                    if (username.isNotEmpty()) IconButton(onClick = { onUsername("") }) {
                        Icon(Icons.Default.Clear, contentDescription = "Clear")
                    }
                },
                shape = CircleShape,
                colors = TextFieldDefaults.colors(
                    focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent, errorIndicatorColor = Color.Transparent,
                    focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                ),
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false,
                    keyboardType = KeyboardType.Text, imeAction = ImeAction.Search,
                ),
                keyboardActions = KeyboardActions(onSearch = { start(username) }),
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (search.running) Button(onClick = state::stopSearch, Modifier.weight(1f).height(48.dp)) { Text("Stop") }
                else Button(onClick = { start(username) }, Modifier.weight(1f).height(48.dp), enabled = username.isNotBlank()) {
                    Text(if (isName) "Search this name" else "Search")
                }
                FilledTonalButton(onClick = { showOptions = true }, Modifier.height(48.dp)) { Text("Options") }
                if (search.hasResults && !search.running) ExportMenu(state, search.username)
            }
        }

        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(), state = listState,
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (!visible) {
                nameFormats(sections, formats, searched = false, ::pick)
                if (namesakes != null) peopleResults(sections, namesakes)
                if (web != null) webResults(sections, web) { state.ai.value = AiQuestion(it, web.name) }
                return@LazyColumn
            }
            if (search.hasResults || search.running) item(key = "summary") { Summary(search, withPicture.size) }
            if (search.hasResults) {
                if (withPicture.isNotEmpty() && !photos && panel == null) item(key = "pictures") { PictureStrip(withPicture) { opened = it.key } }
                item(key = "tabs") {
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        filters.forEach {
                            FilterChip(selected = filter == it && !photos && panel == null, onClick = { filter = it; photos = false; panel = null }, label = { Text("${it.label} ${search.count(it)}") })
                            if (it == CheckStatus.Found && withPicture.isNotEmpty()) {
                                FilterChip(
                                    photos && panel == null, onClick = { filter = CheckStatus.Found; photos = true; panel = null },
                                    label = { Text("Photos ${withPicture.size}") },
                                )
                            }
                            if (it == CheckStatus.Found && namesakes != null && namesakes.found.isNotEmpty()) {
                                FilterChip(panel == Panel.People, onClick = { panel = Panel.People }, label = { Text("People ${namesakes.found.size}") })
                            }
                            if (it == CheckStatus.Found && web != null) {
                                FilterChip(panel == Panel.Web, onClick = { panel = Panel.Web }, label = { Text(if (web.running) "Web…" else "Web ${web.pages.size}") })
                            }
                        }
                    }
                }
                if (panel == Panel.Web && web != null) {
                    webResults(sections, web) { state.ai.value = AiQuestion(it, web.name) }
                    return@LazyColumn
                }
                if (panel == Panel.People && namesakes != null) {
                    peopleResults(sections, namesakes)
                    return@LazyColumn
                }
                if (search.count(filter) > 10 || filterText.isNotEmpty()) item(key = "filter") {
                    OutlinedTextField(
                        filterText, { filterText = it }, Modifier.fillMaxWidth(),
                        placeholder = { Text("Filter by site, category or link") }, singleLine = true, shape = RoundedCornerShape(14.dp),
                    )
                }
                if (rows.isEmpty()) item(key = "empty") {
                    Text(
                        when {
                            filterText.isNotBlank() -> "Nothing matches this filter."
                            search.running -> "Nothing here yet."
                            else -> "Nothing here."
                        },
                        Modifier.padding(vertical = 16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (photos) items(rows.chunked(3), key = { "photos:" + it[0].key }) { PhotoRow(it) { row -> opened = row.key } }
                else {
                    val (known, others) = rows.partition { it.knownRank != null }
                    if (known.isNotEmpty()) section(sections, "known", "Social networks", known.size) {
                        items(known, key = { "site:" + it.key }) { SiteCard(it) { opened = it.key } }
                    }
                    if (others.isNotEmpty()) section(sections, "others", "Other sites", others.size) {
                        items(others, key = { "site:" + it.key }) { SiteCard(it) { opened = it.key } }
                    }
                }
            }
            if (!search.running) {
                if (!search.hasResults) item(key = "welcome") { Welcome(state, ::pick) }
                if (isName) nameFormats(sections, formats, searched = true, ::pick) else item(key = "variations") { VariationChips(username, ::pick) }
            }
        }
    }
    if (showOptions) OptionsSheet(state, selection) { showOptions = false }
    val row = remember(search.rows, opened) { opened?.let { key -> search.rows.values.firstNotNullOfOrNull { rows -> rows.find { it.key == key } } } }
    if (row != null) SiteSheet(row, onSearchPicture = {
        opened = null
        onSearchPicture(it)
    }) { opened = null }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VariationChips(username: String, onPick: (String) -> Unit) {
    val names = remember(username) {
        Username.normalize(username).takeIf(Username::isValid)?.let { Variations.of(it, 12) }.orEmpty()
    }
    if (names.isEmpty()) return
    Column(Modifier.padding(top = 8.dp)) {
        Text("Also try", style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            names.forEach { SuggestionChip(onClick = { onPick(it) }, label = { Text(it) }) }
        }
    }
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
    val rows by state.engines.collectAsState()
    val settings by state.settings.collectAsState()
    val planned by state.plannedChecks.collectAsState()
    fun set(new: Selection) = state.select(new)
    LaunchedEffect(Unit) { state.loadCategories() }
    fun Set<String>.toggle(x: String) = if (x in this) this - x else this + x

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 24.dp)) {
            Text(
                planned?.let { "This search uses %,d site rules".format(it) } ?: "Counting site rules…",
                style = MaterialTheme.typography.titleMedium,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Only big networks")
                    Text(
                        "Checks ${KnownSites.count} well-known networks and stops. When off, they still come first.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(selection.knownOnly, onCheckedChange = { set(selection.copy(knownOnly = it)) })
            }
            Text(
                "Sites per engine, most popular first. All of them take much longer.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                (listOf(200, 500, 1500) + settings.maxSitesPerEngine).filter { it > 0 }.distinct().sorted().plus(0).forEach { limit ->
                    FilterChip(
                        settings.maxSitesPerEngine == limit, onClick = { state.saveSettings(settings.copy(maxSitesPerEngine = limit)) },
                        label = { Text(if (limit == 0) "All" else "%,d".format(limit)) },
                    )
                }
            }
            Row {
                TextButton(onClick = { set(selection.copy(engines = state.defaultEngines)) }) { Text("Default") }
                TextButton(onClick = { set(selection.copy(engines = state.registry.engines.map { it.info.id }.toSet())) }) { Text("All") }
                TextButton(onClick = { set(selection.copy(engines = emptySet())) }) { Text("None") }
            }
            for ((title, isDefault) in listOf("Precise engines" to true, "Extra engines (older or cruder rules)" to false)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    rows.filter { it.info.defaultEnabled == isDefault }.forEach { row ->
                        val info = row.info
                        FilterChip(
                            selected = info.id in selection.engines,
                            onClick = { set(selection.copy(engines = selection.engines.toggle(info.id))) },
                            label = {
                                Text(info.title + (row.sites?.let { " · %,d".format(it) } ?: if (row.status.startsWith("Not available")) " · not available" else ""))
                            },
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
