package io.github.naserelziadna.footprint

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.naserelziadna.footprint.core.CatalogEntry
import io.github.naserelziadna.footprint.core.HistoryStore
import io.github.naserelziadna.footprint.core.SearchRunner
import io.github.naserelziadna.footprint.core.parseProxy
import io.github.naserelziadna.footprint.core.engines.SiteDefinition
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

private val dateTime = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
private fun format(time: Instant) = dateTime.withZone(ZoneId.systemDefault()).format(time)

@Composable
private fun Title(text: String) =
    Text(text, Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 8.dp), style = MaterialTheme.typography.headlineSmall)

@Composable
private fun Muted(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
fun HistoryScreen(state: AppState, onOpened: (String) -> Unit) {
    val context = LocalContext.current
    val entries by state.history.collectAsState()
    fun open(entry: HistoryStore.Entry) {
        if (state.search.value.running) return context.toast("Stop the running search first.")
        state.openHistory(entry) { ok -> if (ok) onOpened(entry.username) else context.toast("This search could not be opened.") }
    }
    Column(Modifier.fillMaxSize()) {
        Title("History")
        if (entries.isEmpty()) Muted("Finished searches are saved here, on this device only.", Modifier.padding(horizontal = 16.dp))
        LazyColumn {
            items(entries, key = { it.file.name }) { entry ->
                Row(
                    Modifier.fillMaxWidth().clickable { open(entry) }.padding(start = 16.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Avatar(null, entry.username, 44.dp)
                    Column(Modifier.weight(1f)) {
                        Text(shownName(entry.username), style = MaterialTheme.typography.titleMedium)
                        Muted("${entry.found} found · ${format(entry.started)}")
                    }
                    IconButton(onClick = { state.deleteHistory(entry) }) {
                        Icon(Icons.Default.Delete, contentDescription = "Delete search for ${entry.username}")
                    }
                }
                HorizontalDivider()
            }
        }
    }
}

@Composable
fun EnginesScreen(state: AppState) {
    val engines by state.engines.collectAsState()
    val busy by state.enginesBusy.collectAsState()
    LaunchedEffect(Unit) { if (engines.any { it.sites == null }) state.refreshEngines() }
    var opened by rememberSaveable { mutableStateOf<String?>(null) }
    val listState = rememberLazyListState()
    engines.firstOrNull { it.info.id == opened }?.let { return RulesScreen(state, it) { opened = null } }
    LazyColumn(state = listState, contentPadding = PaddingValues(bottom = 16.dp)) {
        item {
            Title("Engines")
            Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Muted("${engines.size} engines · %,d site rules. Tap an engine to see its rules.".format(engines.sumOf { it.sites ?: 0 }))
                Button(onClick = { state.refreshEngines(download = true) }, enabled = !busy) { Text("Update all databases") }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        }
        items(engines, key = { it.info.id }) { row ->
            Column(Modifier.fillMaxWidth().clickable { opened = row.info.id }.padding(16.dp)) {
                Row {
                    Text(row.info.title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    row.sites?.let { Text("%,d sites".format(it), style = MaterialTheme.typography.bodyMedium) }
                }
                Text(row.info.description, style = MaterialTheme.typography.bodyMedium)
                val updated = row.updated?.let { "updated ${format(Instant.ofEpochMilli(it))}" } ?: "built in".takeIf { row.sites != null }
                Muted(listOfNotNull(if (row.info.defaultEnabled) "On by default" else "Opt-in", row.info.license, updated).joinToString(" · "))
                if (row.status.isNotEmpty()) Muted(row.status)
            }
            HorizontalDivider()
        }
    }
}

/** Every site rule of one engine. */
@Composable
private fun RulesScreen(state: AppState, engine: EngineRow, onBack: () -> Unit) {
    val context = LocalContext.current
    val sites by state.sites.collectAsState()
    var query by rememberSaveable { mutableStateOf("") }
    val all = sites[engine.info.id].orEmpty()
    val rules = remember(all, query) {
        val text = query.trim()
        if (text.isEmpty()) all else all.filter { it.name.contains(text, true) || it.category.contains(text, true) || address(it).contains(text, true) }
    }
    BackHandler(onBack = onBack)
    LazyColumn(contentPadding = PaddingValues(bottom = 16.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back to engines") }
                Text(engine.info.title, style = MaterialTheme.typography.headlineSmall)
            }
            Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(engine.info.description, style = MaterialTheme.typography.bodyMedium)
                TextButton(onClick = { context.openUrl(engine.info.projectUrl) }) { Text("Project page") }
                if (engine.status.isNotEmpty()) Muted(engine.status)
                OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), placeholder = { Text("Search rules") }, singleLine = true)
                Muted("%,d of %,d rules".format(rules.size, all.size))
            }
        }
        items(rules) { rule ->
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                Text(rule.name, style = MaterialTheme.typography.titleSmall)
                Text(address(rule), style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Muted(
                    listOfNotNull(
                        rule.category, "adult".takeIf { rule.nsfw }, rule.rank?.takeIf { it < Int.MAX_VALUE }?.let { "popularity rank %,d".format(it) },
                        rule.protection.takeIf { it.isNotEmpty() }?.joinToString(", ", "protected by "),
                    ).joinToString(" · "),
                )
            }
            HorizontalDivider()
        }
    }
}

private fun address(rule: SiteDefinition) = rule.profileUrl("username")

@Composable
fun CatalogScreen(state: AppState) {
    val context = LocalContext.current
    val all by state.catalog.collectAsState()
    var query by rememberSaveable { mutableStateOf("") }
    var section by rememberSaveable { mutableStateOf<String?>(null) }
    var maintained by rememberSaveable { mutableStateOf(false) }
    var builtIn by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val entries = remember(all, query, section, maintained, builtIn) {
        all.filter {
            (section == null || it.section == section) && (!maintained || it.maintained) && (!builtIn || it.isIntegrated) &&
                "${it.name} ${it.summary} ${it.details.joinToString(" ")}".contains(query.trim(), ignoreCase = true)
        }.groupBy { it.section }
    }
    LazyColumn(contentPadding = PaddingValues(bottom = 16.dp)) {
        item {
            Title("Username tools")
            Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val open = all.filter { it.section == "Open source tools" }
                Muted("From soxoj/osint-namecheckers-list. ${all.size} entries · ${open.count { it.isIntegrated }} of ${open.size} open-source tools built into Footprint.")
                OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), placeholder = { Text("Search tools") }, singleLine = true)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(builtIn, onClick = { builtIn = !builtIn }, label = { Text("Built in") })
                    FilterChip(maintained, onClick = { maintained = !maintained }, label = { Text("Maintained") })
                    all.map { it.section }.distinct().forEach {
                        FilterChip(section == it, onClick = { section = if (section == it) null else it }, label = { Text(it) })
                    }
                }
                TextButton(
                    onClick = {
                        busy = true
                        state.loadCatalog(refresh = true) { ok ->
                            busy = false
                            context.toast(if (ok) "Tool list updated" else "Could not update the tool list")
                        }
                    },
                    enabled = !busy,
                ) { Text("Refresh from GitHub") }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (entries.isEmpty()) Muted("No tool matches.")
            }
        }
        entries.forEach { (name, tools) ->
            item(key = "section:$name") {
                Text(
                    "$name ${tools.size}", Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
                )
            }
            items(tools) { Tool(it) }
        }
    }
}

@Composable
private fun Tool(entry: CatalogEntry) {
    val context = LocalContext.current
    var expanded by rememberSaveable(entry.url) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().clickable { expanded = !expanded }.padding(horizontal = 16.dp, vertical = 10.dp)) {
        Text(entry.name, style = MaterialTheme.typography.titleMedium)
        if (entry.summary.isNotEmpty()) Text(entry.summary, style = MaterialTheme.typography.bodyMedium)
        val use = when {
            entry.isIntegrated -> entry.integration!!.let { (if (it.startsWith("engine:")) "Built in as engine " else "Covered by ") + it.substringAfter(':') }
            else -> entry.integration?.replaceFirstChar(Char::uppercase)
        }
        val facts = listOfNotNull(
            use, entry.sites?.let { "%,d sites".format(it) }, "no longer maintained".takeUnless { entry.maintained },
            "${entry.pros} 👍".takeIf { entry.pros > 0 },
        )
        if (facts.isNotEmpty()) Muted(facts.joinToString(" · "))
        if (expanded) {
            entry.details.forEach { Text("• $it", Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodySmall) }
            entry.install?.let { Text(it, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace) }
            Row {
                TextButton(onClick = { context.openUrl(entry.url) }) { Text("Open page") }
                entry.install?.let { TextButton(onClick = { context.copyText(it) }) { Text("Copy install command") } }
            }
        }
    }
    HorizontalDivider()
}

@Composable
fun SettingsScreen(state: AppState) {
    val context = LocalContext.current
    val saved by state.settings.collectAsState()
    var timeout by rememberSaveable { mutableStateOf("${saved.timeoutSeconds}") }
    var concurrency by rememberSaveable { mutableStateOf("${saved.concurrency}") }
    var maxSites by rememberSaveable(saved.maxSitesPerEngine) { mutableStateOf("${saved.maxSitesPerEngine}") }
    var maxAge by rememberSaveable { mutableStateOf("${saved.dataMaxAgeHours}") }
    var proxy by rememberSaveable { mutableStateOf(saved.proxy) }
    var verify by rememberSaveable { mutableStateOf(saved.verifyWithControl) }

    val proxyError = remember(proxy) {
        try {
            parseProxy(proxy)
            null
        } catch (e: IllegalArgumentException) {
            e.message
        }
    }
    val new = run {
        saved.copy(
            timeoutSeconds = timeout.toIntOrNull()?.takeIf { it in 1..120 } ?: return@run null,
            concurrency = concurrency.toIntOrNull()?.takeIf { it in 1..SearchRunner.MAX_CONCURRENCY } ?: return@run null,
            maxSitesPerEngine = maxSites.toIntOrNull()?.takeIf { it >= 0 } ?: return@run null,
            dataMaxAgeHours = maxAge.toIntOrNull()?.takeIf { it >= 0 } ?: return@run null,
            proxy = proxy.trim().takeIf { proxyError == null } ?: return@run null,
            verifyWithControl = verify,
        )
    }

    Column(Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState())) {
        Title("Settings")
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            NumberField("Request timeout (seconds)", timeout, "1 to 120.", 1..120) { timeout = it }
            NumberField(
                "Parallel requests", concurrency, "1 to 100. Higher is faster but uses more memory and may trigger rate limits.",
                1..SearchRunner.MAX_CONCURRENCY,
            ) { concurrency = it }
            NumberField(
                "Sites per engine", maxSites, "Most popular first, 0 = all. Maigret alone has over 25,000 sites; a limit keeps searches short.",
                0..Int.MAX_VALUE,
            ) { maxSites = it }
            NumberField("Re-download databases older than (hours)", maxAge, "168 hours is one week.", 0..Int.MAX_VALUE) { maxAge = it }
            OutlinedTextField(
                proxy, { proxy = it }, Modifier.fillMaxWidth(), label = { Text("Proxy") }, singleLine = true, isError = proxyError != null,
                supportingText = { Text(proxyError ?: "http://host:port or socks5://host:port (e.g. Tor). Empty = direct connection.") },
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Uri),
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f)) {
                    Text("Verify hits with a random username")
                    Muted("If a site says a random name exists too, the hit is marked unclear. This removes most false positives.")
                }
                Switch(verify, onCheckedChange = { verify = it })
            }
            Button(
                onClick = {
                    state.saveSettings(new!!)
                    context.toast("Settings saved")
                },
                enabled = new != null && new != saved,
            ) { Text("Save") }
        }
        HorizontalDivider(Modifier.padding(top = 16.dp))
        Title("Log")
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Muted(
                "Records searches, every site check, errors and crashes, on this device only until you share it. " +
                    "The searched username is masked.",
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { context.shareLog(state) }) { Text("Share log") }
                TextButton(onClick = {
                    AppLog.clear()
                    context.toast("Log cleared")
                }) { Text("Clear") }
            }
        }
        HorizontalDivider(Modifier.padding(top = 16.dp))
        About()
    }
}

@Composable
private fun NumberField(label: String, value: String, help: String, range: IntRange, onChange: (String) -> Unit) = OutlinedTextField(
    value, onChange, Modifier.fillMaxWidth(), label = { Text(label) }, supportingText = { Text(help) }, singleLine = true,
    isError = value.toIntOrNull()?.let { it in range } != true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
)

@Composable
private fun About() {
    val context = LocalContext.current
    Title("About")
    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val body = MaterialTheme.typography.bodyMedium
        Text("Footprint ${BuildConfig.VERSION_NAME} checks where a username is in use, with the rules of 21 open-source tools.", style = body)
        Text("Found: the site answered as it does for an existing account.", style = body)
        Text("Not found: the site answered as it does for a missing account.", style = body)
        Text("Unclear: the site may block automated checks, show a captcha, or have changed its layout.", style = body)
        Text("Confidence rises when several engines agree or profile data was found, and falls when they disagree.", style = body)
        Text(
            "Use it lawfully and ethically, for example to check your own exposure or run an authorised investigation. " +
                "A match does not prove that two accounts belong to the same person.",
            style = body,
        )
        Muted(
            "Tool list: soxoj/osint-namecheckers-list (MIT). Site databases are downloaded from each project and stay under " +
                "their own licenses (see Engines). Footprint is MIT licensed.",
        )
        var showTerms by rememberSaveable { mutableStateOf(false) }
        TextButton(onClick = { showTerms = true }) { Text("Terms and privacy") }
        if (showTerms) TermsDialog { showTerms = false }
        TextButton(onClick = { context.openUrl("https://github.com/NaserElziadna/footprint") }) { Text("Source code") }
        Spacer(Modifier.height(16.dp))
    }
}
