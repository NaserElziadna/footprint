package io.github.naserelziadna.footprint

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Immutable
import androidx.core.content.ContextCompat
import io.github.naserelziadna.footprint.core.Catalog
import io.github.naserelziadna.footprint.core.CatalogEntry
import io.github.naserelziadna.footprint.core.CheckStatus
import io.github.naserelziadna.footprint.core.DataStore
import io.github.naserelziadna.footprint.core.EngineRegistry
import io.github.naserelziadna.footprint.core.HistoryStore
import io.github.naserelziadna.footprint.core.HttpProber
import io.github.naserelziadna.footprint.core.KnownSites
import io.github.naserelziadna.footprint.core.MergedSite
import io.github.naserelziadna.footprint.core.NameSearch
import io.github.naserelziadna.footprint.core.People
import io.github.naserelziadna.footprint.core.Person
import io.github.naserelziadna.footprint.core.Reports
import io.github.naserelziadna.footprint.core.ResultSet
import io.github.naserelziadna.footprint.core.SearchEvent
import io.github.naserelziadna.footprint.core.SearchOptions
import io.github.naserelziadna.footprint.core.SearchReport
import io.github.naserelziadna.footprint.core.SearchRunner
import io.github.naserelziadna.footprint.core.Settings
import io.github.naserelziadna.footprint.core.SettingsStore
import io.github.naserelziadna.footprint.core.SiteResult
import io.github.naserelziadna.footprint.core.Username
import io.github.naserelziadna.footprint.core.WebPage
import io.github.naserelziadna.footprint.core.WebPages
import io.github.naserelziadna.footprint.core.WebSearch
import io.github.naserelziadna.footprint.core.engines.DatasetEngine
import io.github.naserelziadna.footprint.core.engines.EngineInfo
import io.github.naserelziadna.footprint.core.engines.SiteDefinition
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

@Immutable
data class Badge(val engine: String, val status: CheckStatus, val httpStatus: Int?, val detail: String)

/** One site in the results list (all engines' results for it, merged). */
@Immutable
data class SiteRow(
    val key: String,
    val site: String,
    val url: String,
    val category: String,
    val status: CheckStatus,
    val confidence: Int,
    val profile: List<Pair<String, String>>,
    val protection: List<String>,
    val badges: List<Badge>,
    val picture: String? = null,
    /** Position in the list of well-known networks; null for other sites. */
    val knownRank: Int? = null,
    /** Set when the search covers several usernames. */
    val username: String? = null,
)

@Immutable
data class SearchState(
    val username: String = "",
    val running: Boolean = false,
    val checks: Int = 0,
    val total: Int = 0,
    val message: String = "Enter a username to see where it is in use.",
    val rows: Map<CheckStatus, List<SiteRow>> = emptyMap(),
    /** How many of the [total] checks are for well-known networks. They run first. */
    val known: Int = 0,
) {
    fun count(status: CheckStatus) = rows[status]?.size ?: 0
    val hasResults get() = rows.isNotEmpty()
}

/** Pages that mention a person's name. */
@Immutable
data class WebState(val name: String = "", val running: Boolean = false, val pages: List<WebPage> = emptyList(), val failed: List<String> = emptyList())

/** Accounts found by a person's name. */
@Immutable
data class PeopleState(
    val name: String = "",
    val running: Boolean = false,
    val found: List<Person> = emptyList(),
    val failed: List<String> = emptyList(),
)

@Immutable
data class EngineRow(val info: EngineInfo, val sites: Int? = null, val updated: Long? = null, val status: String = "")

/** What the next search will use. */
@Immutable
data class Selection(
    val engines: Set<String>,
    val categories: Set<String> = emptySet(),
    val includeNsfw: Boolean = false,
    /** Only the well-known networks. */
    val knownOnly: Boolean = false,
)

@OptIn(ExperimentalCoroutinesApi::class)
class AppState(private val context: Context) {
    private val dataDir = context.filesDir
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Everything that touches [results] runs here, one step at a time. */
    private val resultsDispatcher = Dispatchers.Default.limitedParallelism(1)

    private val settingsStore = SettingsStore(dataDir)
    private val _settings = MutableStateFlow(settingsStore.load())
    val settings: StateFlow<Settings> = _settings.asStateFlow()

    val registry = EngineRegistry()
    private val store = DataStore(dataDir) { _settings.value }
    private val historyStore = HistoryStore(dataDir)

    private var results = ResultSet()
    private var report: SearchReport? = null
    private var searchJob: Job? = null

    private val _search = MutableStateFlow(SearchState())
    val search: StateFlow<SearchState> = _search.asStateFlow()

    val defaultEngines = registry.engines.filter { it.info.defaultEnabled }.map { it.info.id }.toSet()

    private val terms = context.getSharedPreferences("terms", Context.MODE_PRIVATE)
    private val _termsAccepted = MutableStateFlow(terms.getInt("accepted", 0) >= TERMS_VERSION)
    val termsAccepted: StateFlow<Boolean> = _termsAccepted.asStateFlow()

    fun acceptTerms() {
        terms.edit().putInt("accepted", TERMS_VERSION).apply()
        _termsAccepted.value = true
        AppLog.i("terms $TERMS_VERSION accepted")
    }

    /** Remembers the choices of the last search. */
    private val preferences = context.getSharedPreferences("search", Context.MODE_PRIVATE)
    val selection = MutableStateFlow(
        Selection(
            preferences.getStringSet("engines", null)?.filter { registry[it] != null }?.toSet() ?: defaultEngines,
            preferences.getStringSet("categories", null)?.toSet().orEmpty(),
            preferences.getBoolean("adult", false),
            preferences.getBoolean("knownOnly", false),
        ),
    )

    /** The site rules of every engine that is loaded, by engine id. */
    private val _sites = MutableStateFlow<Map<String, List<SiteDefinition>>>(emptyMap())
    val sites: StateFlow<Map<String, List<SiteDefinition>>> = _sites.asStateFlow()

    /** How many checks a search with the current choices makes; null until every selected engine is loaded. */
    val plannedChecks: StateFlow<Int?> = combine(selection, _settings, _sites) { chosen, limits, loaded ->
        val options = SearchOptions(chosen.engines, chosen.categories, chosen.includeNsfw, chosen.knownOnly)
        if (!loaded.keys.containsAll(chosen.engines)) null
        else chosen.engines.sumOf { SearchRunner.top(SearchRunner.filter(loaded.getValue(it), options), limits.maxSitesPerEngine).size }
    }.stateIn(scope, SharingStarted.WhileSubscribed(5000), null)

    private val _categories = MutableStateFlow<List<String>>(emptyList())
    val categories: StateFlow<List<String>> = _categories.asStateFlow()

    private val _history = MutableStateFlow<List<HistoryStore.Entry>>(emptyList())
    val history: StateFlow<List<HistoryStore.Entry>> = _history.asStateFlow()

    private val _engines = MutableStateFlow(registry.engines.map { EngineRow(it.info) })
    val engines: StateFlow<List<EngineRow>> = _engines.asStateFlow()
    private val _enginesBusy = MutableStateFlow(false)
    val enginesBusy: StateFlow<Boolean> = _enginesBusy.asStateFlow()

    private val _catalog = MutableStateFlow<List<CatalogEntry>>(emptyList())
    val catalog: StateFlow<List<CatalogEntry>> = _catalog.asStateFlow()

    /** Loads the tool list; [done] gets false when a [refresh] from GitHub failed. */
    fun loadCatalog(refresh: Boolean = false, done: (Boolean) -> Unit = {}) {
        scope.launch {
            val ok = try {
                _catalog.value = Catalog.load(registry, store, refresh)
                true
            } catch (e: IOException) {
                AppLog.w("catalog refresh failed: $e")
                false
            }
            withContext(Dispatchers.Main) { done(ok) }
        }
    }

    init {
        scope.launch(Dispatchers.IO) { _history.value = historyStore.list() }
        loadCatalog()
    }

    // ---- search ----

    /** Starts a search; returns an error message when the input is not usable. Call from the main thread. */
    fun startSearch(input: String): String? {
        if (_search.value.running) return null
        val isName = NameSearch.isName(input)
        val username = if (isName) input.trim() else Username.normalize(input)
        val usernames = if (isName) NameSearch.usernames(input) else listOf(username)
        AppLog.mask(usernames + username)
        if (isName) {
            searchName(input)
            if (usernames.isEmpty()) return null // not in Latin letters: only people searches can find it
        }
        if (!usernames.all(Username::isValid)) return SearchRunner.INVALID_USERNAME
        val chosen = selection.value
        if (chosen.engines.isEmpty()) return "Select at least one engine."
        AppLog.i("search: ${usernames.size} usernames, ${username.length} characters, engines=${chosen.engines}, categories=${chosen.categories}, adult=${chosen.includeNsfw}, ${AppLog.describe(settings.value)}")
        _search.value = SearchState(username, running = true, message = "Loading site databases…")
        // A foreground service keeps the process (and its network access) alive while the user looks at other apps.
        ContextCompat.startForegroundService(context, Intent(context, SearchService::class.java))
        searchJob = scope.launch(resultsDispatcher) { runSearch(username, usernames, chosen) }
        return null
    }

    fun stopSearch() {
        AppLog.i("stop requested")
        searchJob?.cancel()
    }

    private suspend fun runSearch(username: String, usernames: List<String>, chosen: Selection) {
        val set = ResultSet(usernames.singleOrNull() ?: username).also { results = it }
        report = null
        val started = Instant.now()
        val startedNanos = System.nanoTime()
        var total = 0
        var known = 0
        val failed = mutableListOf<String>()
        var outcome = "Stopped"

        fun publish(running: Boolean, message: String) {
            _search.value = SearchState(username, running, set.raw.size, total, message, snapshot(set), known)
        }

        val ticker = scope.launch(resultsDispatcher) {
            var shown = -1
            while (true) {
                delay(400)
                if (total > 0 && set.raw.size != shown) {
                    shown = set.raw.size
                    val message = if (usernames.size > 1) "%,d of %,d checks for %d usernames".format(Locale.getDefault(), shown, total, usernames.size)
                    else if (shown < known) "Big networks first: %,d of %,d checks".format(Locale.getDefault(), shown, known)
                    else "Other sites: %,d of %,d checks".format(Locale.getDefault(), shown - known, total - known)
                    publish(true, message)
                }
            }
        }
        try {
            HttpProber(_settings.value).use { prober ->
                val options = SearchOptions(chosen.engines, chosen.categories, chosen.includeNsfw, chosen.knownOnly)
                val runner = SearchRunner(registry, store, _settings.value, prober)
                (if (usernames.size > 1) runner.runAll(usernames, options) else runner.run(usernames[0], options)).collect { event ->
                    when (event) {
                        is SearchEvent.Started -> {
                            total = event.total
                            known = event.known
                            AppLog.i("databases ready after ${(System.nanoTime() - startedNanos) / 1_000_000} ms: ${event.sitesPerEngine}")
                        }
                        is SearchEvent.Checked -> {
                            set.add(event.result)
                            log(event.result)
                        }
                        is SearchEvent.EngineFailed -> {
                            failed += event.engine
                            AppLog.w("engine ${event.engine} failed: ${event.error}")
                        }
                    }
                }
            }
            outcome = "Done"
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLog.w("search failed", e)
            outcome = "Search failed: ${e.message ?: e.javaClass.simpleName}"
        } finally {
            withContext(NonCancellable) {
                ticker.cancel()
                val seconds = (System.nanoTime() - startedNanos) / 1e9
                val finished = SearchReport(username, started, seconds, chosen.engines.toList(), set.raw.toList())
                var message = outcome
                if (set.raw.isNotEmpty()) {
                    report = finished
                    message += " in %.0f s: %,d checks, %d accounts found.".format(
                        Locale.getDefault(), seconds, set.raw.size, set.count(CheckStatus.Found),
                    )
                }
                if (failed.isNotEmpty()) message += " Not available: ${failed.joinToString(", ")}."
                if (set.raw.isNotEmpty()) record(finished)
                AppLog.i("search ended: $message ${CheckStatus.entries.associateWith { set.count(it) }}, heap ${usedMemory()} MB")
                publish(false, message)
            }
        }
    }

    private fun log(r: SiteResult) = AppLog.i(
        "check ${r.engine}/${r.site}: ${r.status} http=${r.httpStatus ?: "-"} ${r.elapsedMs ?: "-"}ms ${r.detail}",
    )

    private fun usedMemory() = Runtime.getRuntime().run { (totalMemory() - freeMemory()) / (1024 * 1024) }

    private suspend fun record(finished: SearchReport) = withContext(Dispatchers.IO) {
        try {
            val entry = historyStore.save(finished)
            _history.update { listOf(entry) + it }
        } catch (e: IOException) {
            AppLog.w("could not save history", e)
            // History is a convenience; a failed save must not hide the results.
        }
    }

    private fun snapshot(set: ResultSet): Map<CheckStatus, List<SiteRow>> = set.sites.map(::row)
        .sortedWith(compareBy<SiteRow> { it.knownRank ?: Int.MAX_VALUE }.thenByDescending { it.confidence }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.site })
        .groupBy { it.status }

    private fun row(s: MergedSite) = SiteRow(
        key = s.key,
        site = KnownSites.of(s.url)?.takeIf { it.host == s.key.substringBefore(' ') }?.name ?: s.site,
        username = s.username,
        picture = s.picture,
        knownRank = KnownSites.of(s.url)?.rank,
        url = s.url,
        category = s.category,
        status = s.status,
        confidence = s.confidence,
        profile = s.profile.map { it.key to it.value },
        protection = s.byEngine.values.flatMap { it.protection }.distinct(),
        badges = s.byEngine.values.map { Badge(it.engine, it.status, it.httpStatus, it.detail) },
    )

    /** Loads the databases of the selected engines to learn their categories and how many checks a search will make. */
    fun loadCategories() {
        val wanted = selection.value.engines + defaultEngines
        if (_sites.value.keys.containsAll(wanted)) return
        scope.launch {
            registry.prepare(store)
            for (engine in registry.select(wanted)) {
                if (engine.info.id in _sites.value) continue
                try {
                    remember(engine.info.id, engine.load(store))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) { // offline or a broken database: show what is available
                    AppLog.w("engine ${engine.info.id} not available: $e")
                    setEngine(engine.info.id) { it.copy(status = "Not available: ${e.message}") }
                }
            }
        }
    }

    private fun remember(id: String, sites: List<SiteDefinition>) {
        _sites.update { it + (id to sites) }
        val updated = (registry[id] as? DatasetEngine)?.let { store.lastUpdated(it.source) }
        setEngine(id) { it.copy(sites = sites.size, updated = updated, status = "") }
        val names = sites.filter { !it.nsfw }.map { it.category.lowercase() }.toSet()
        _categories.update { old -> (old + names).filter(String::isNotEmpty).toSortedSet().toList() }
    }

    fun select(new: Selection) {
        selection.value = new
        preferences.edit().putStringSet("engines", new.engines).putStringSet("categories", new.categories).putBoolean("adult", new.includeNsfw)
            .putBoolean("knownOnly", new.knownOnly).apply()
        loadCategories()
    }

    // ---- name search ----

    private val _people = MutableStateFlow(PeopleState())
    val people: StateFlow<PeopleState> = _people.asStateFlow()
    private var peopleJob: Job? = null

    private val _web = MutableStateFlow(WebState())
    val web: StateFlow<WebState> = _web.asStateFlow()
    private var webJob: Job? = null

    /** The question whose AI answer is on the screen. */
    val ai = MutableStateFlow<AiQuestion?>(null)

    private fun searchName(name: String) {
        peopleJob?.cancel()
        _people.value = PeopleState(name.trim(), running = true)
        webJob?.cancel()
        _web.value = WebState(name.trim(), running = true)
        webJob = scope.launch {
            val answer = try {
                HttpProber(_settings.value).use { WebSearch(it).search(name) }
            } catch (e: IllegalArgumentException) { // unusable proxy
                AppLog.w("web search failed", e)
                WebPages(emptyList(), listOf("Web search"))
            }
            AppLog.i("web search: ${answer.found.flatMap { it.sources }.groupingBy { it }.eachCount()}, failed=${answer.failed}")
            _web.update { it.copy(running = false, pages = answer.found, failed = answer.failed) }
        }
        peopleJob = scope.launch {
            val answer = try {
                HttpProber(_settings.value).use { NameSearch(it).search(name) }
            } catch (e: IllegalArgumentException) { // unusable proxy
                AppLog.w("name search failed", e)
                People(emptyList(), listOf("Name search"))
            }
            AppLog.i("name search: ${answer.found.groupingBy { it.source }.eachCount()}, failed=${answer.failed}")
            _people.update { it.copy(running = false, found = answer.found, failed = answer.failed) }
        }
    }

    // ---- image search ----

    val images = ImageStateHolder(context, scope, { _settings.value }, { selection.value.includeNsfw })

    // ---- export ----

    fun export(format: String, done: (ByteArray?) -> Unit) {
        scope.launch(resultsDispatcher) {
            val current = report ?: results.raw.takeIf { it.isNotEmpty() }?.let { SearchReport(_search.value.username, results = it.toList()) }
            val text = current?.let {
                when (format) {
                    "csv" -> Reports.toCsv(it)
                    "html" -> Reports.toHtml(it)
                    else -> Reports.toJson(it)
                }
            }
            withContext(Dispatchers.IO) { done(text?.toByteArray()) }
        }
    }

    // ---- history ----

    fun openHistory(entry: HistoryStore.Entry, done: (Boolean) -> Unit) {
        scope.launch(resultsDispatcher) {
            val loaded = if (_search.value.running) null else historyStore.load(entry)
            if (loaded != null) {
                results = loaded.toResultSet()
                report = loaded
                val time = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
                    .withZone(ZoneId.systemDefault()).format(loaded.startedUtc)
                _search.value = SearchState(
                    loaded.username, false, loaded.results.size, loaded.results.size,
                    "Saved search from $time: ${results.count(CheckStatus.Found)} accounts found.", snapshot(results),
                )
            }
            withContext(Dispatchers.Main) { done(loaded != null) }
        }
    }

    fun deleteHistory(entry: HistoryStore.Entry) {
        _history.update { it - entry }
        scope.launch(Dispatchers.IO) { historyStore.delete(entry) }
    }

    // ---- engines ----

    private fun setEngine(id: String, change: (EngineRow) -> EngineRow) =
        _engines.update { rows -> rows.map { if (it.info.id == id) change(it) else it } }

    /** Loads every engine's database (from the cache when possible) to show its site count. */
    fun refreshEngines(download: Boolean = false) {
        if (!_enginesBusy.compareAndSet(expect = false, update = true)) return
        scope.launch {
            try {
                registry.prepare(store)
                for (engine in registry.engines) {
                    val id = engine.info.id
                    setEngine(id) { it.copy(status = if (download) "Downloading…" else "Loading…") }
                    try {
                        if (download && engine is DatasetEngine) {
                            store.get(engine.source, force = true)
                            engine.invalidate()
                        }
                        remember(id, engine.load(store))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) { // offline, or an upstream database changed its format
                        AppLog.w("engine $id could not be loaded", e)
                        setEngine(id) { it.copy(status = "Not available: ${e.message}") }
                    }
                }
            } finally {
                _enginesBusy.value = false
            }
        }
    }

    // ---- log ----

    /** Prepares the log file on a background thread; null when it could not be written. */
    fun logReport(done: (File?) -> Unit) {
        scope.launch(Dispatchers.IO) {
            val file = try {
                AppLog.report(context, _settings.value)
            } catch (e: Exception) {
                AppLog.w("could not build the log report", e)
                null
            }
            withContext(Dispatchers.Main) { done(file) }
        }
    }

    // ---- settings ----

    fun saveSettings(new: Settings) {
        _settings.value = new
        AppLog.i("settings changed: ${AppLog.describe(new)}")
        scope.launch(Dispatchers.IO) {
            try {
                settingsStore.save(new)
            } catch (e: IOException) {
                AppLog.w("could not save settings", e)
                // Still applies until the app is closed.
            }
        }
    }
}
