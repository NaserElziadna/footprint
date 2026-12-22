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
import io.github.naserelziadna.footprint.core.MergedSite
import io.github.naserelziadna.footprint.core.Reports
import io.github.naserelziadna.footprint.core.ResultSet
import io.github.naserelziadna.footprint.core.SearchEvent
import io.github.naserelziadna.footprint.core.SearchOptions
import io.github.naserelziadna.footprint.core.SearchReport
import io.github.naserelziadna.footprint.core.SearchRunner
import io.github.naserelziadna.footprint.core.Settings
import io.github.naserelziadna.footprint.core.SettingsStore
import io.github.naserelziadna.footprint.core.Username
import io.github.naserelziadna.footprint.core.engines.DatasetEngine
import io.github.naserelziadna.footprint.core.engines.EngineInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
)

@Immutable
data class SearchState(
    val username: String = "",
    val running: Boolean = false,
    val checks: Int = 0,
    val total: Int = 0,
    val message: String = "Enter a username to see where it is in use.",
    val rows: Map<CheckStatus, List<SiteRow>> = emptyMap(),
) {
    fun count(status: CheckStatus) = rows[status]?.size ?: 0
    val hasResults get() = rows.isNotEmpty()
}

@Immutable
data class EngineRow(val info: EngineInfo, val sites: Int? = null, val updated: Long? = null, val status: String = "")

/** What the next search will use. */
@Immutable
data class Selection(
    val engines: Set<String>,
    val categories: Set<String> = emptySet(),
    val includeNsfw: Boolean = false,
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
    val selection = MutableStateFlow(Selection(defaultEngines))

    private val _categories = MutableStateFlow<List<String>>(emptyList())
    val categories: StateFlow<List<String>> = _categories.asStateFlow()

    private val _history = MutableStateFlow<List<HistoryStore.Entry>>(emptyList())
    val history: StateFlow<List<HistoryStore.Entry>> = _history.asStateFlow()

    private val _engines = MutableStateFlow(registry.engines.map { EngineRow(it.info) })
    val engines: StateFlow<List<EngineRow>> = _engines.asStateFlow()
    private val _enginesBusy = MutableStateFlow(false)
    val enginesBusy: StateFlow<Boolean> = _enginesBusy.asStateFlow()

    val catalog: List<CatalogEntry> by lazy { Catalog.load(registry) }

    init {
        scope.launch(Dispatchers.IO) { _history.value = historyStore.list() }
    }

    // ---- search ----

    /** Starts a search; returns an error message when the input is not usable. Call from the main thread. */
    fun startSearch(input: String): String? {
        if (_search.value.running) return null
        val username = Username.normalize(input)
        if (!Username.isValid(username)) return SearchRunner.INVALID_USERNAME
        val chosen = selection.value
        if (chosen.engines.isEmpty()) return "Select at least one engine."
        _search.value = SearchState(username, running = true, message = "Loading site databases…")
        // A foreground service keeps the process (and its network access) alive while the user looks at other apps.
        ContextCompat.startForegroundService(context, Intent(context, SearchService::class.java))
        searchJob = scope.launch(resultsDispatcher) { runSearch(username, chosen) }
        return null
    }

    fun stopSearch() {
        searchJob?.cancel()
    }

    private suspend fun runSearch(username: String, chosen: Selection) {
        val set = ResultSet(username).also { results = it }
        report = null
        val started = Instant.now()
        val startedNanos = System.nanoTime()
        var total = 0
        val failed = mutableListOf<String>()
        var outcome = "Stopped"

        fun publish(running: Boolean, message: String) {
            _search.value = SearchState(username, running, set.raw.size, total, message, snapshot(set))
        }

        val ticker = scope.launch(resultsDispatcher) {
            var shown = -1
            while (true) {
                delay(400)
                if (total > 0 && set.raw.size != shown) {
                    shown = set.raw.size
                    publish(true, "%,d of %,d checks".format(Locale.getDefault(), shown, total))
                }
            }
        }
        try {
            HttpProber(_settings.value).use { prober ->
                val options = SearchOptions(chosen.engines, chosen.categories, chosen.includeNsfw)
                SearchRunner(registry, store, _settings.value, prober).run(username, options).collect { event ->
                    when (event) {
                        is SearchEvent.Started -> total = event.sitesPerEngine.values.sum()
                        is SearchEvent.Checked -> set.add(event.result)
                        is SearchEvent.EngineFailed -> failed += event.engine
                    }
                }
            }
            outcome = "Done"
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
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
                publish(false, message)
            }
        }
    }

    private suspend fun record(finished: SearchReport) = withContext(Dispatchers.IO) {
        try {
            val entry = historyStore.save(finished)
            _history.update { listOf(entry) + it }
        } catch (_: IOException) {
            // History is a convenience; a failed save must not hide the results.
        }
    }

    private fun snapshot(set: ResultSet): Map<CheckStatus, List<SiteRow>> = set.sites.map(::row)
        .sortedWith(compareByDescending<SiteRow> { it.confidence }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.site })
        .groupBy { it.status }

    private fun row(s: MergedSite) = SiteRow(
        key = s.key,
        site = s.site,
        url = s.url,
        category = s.category,
        status = s.status,
        confidence = s.confidence,
        profile = s.profile.map { it.key to it.value },
        protection = s.byEngine.values.flatMap { it.protection }.distinct(),
        badges = s.byEngine.values.map { Badge(it.engine, it.status, it.httpStatus, it.detail) },
    )

    /** Loads the category names of the default engines (the opt-in ones have none). */
    fun loadCategories() {
        if (_categories.value.isNotEmpty()) return
        scope.launch {
            val found = sortedSetOf(String.CASE_INSENSITIVE_ORDER)
            for (engine in registry.select(defaultEngines)) {
                try {
                    registry.prepare(store)
                    engine.load(store).filter { !it.nsfw }.mapTo(found) { it.category.lowercase() }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Offline or a broken database: show what is available.
                }
            }
            _categories.value = found.toList()
        }
    }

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
                for (engine in registry.engines) {
                    val id = engine.info.id
                    setEngine(id) { it.copy(status = if (download) "Downloading…" else "Loading…") }
                    try {
                        if (download && engine is DatasetEngine) {
                            store.get(engine.source, force = true)
                            engine.invalidate()
                        }
                        val sites = engine.load(store).size
                        val updated = (engine as? DatasetEngine)?.let { store.lastUpdated(it.source) }
                        setEngine(id) { it.copy(sites = sites, updated = updated, status = "") }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) { // offline, or an upstream database changed its format
                        setEngine(id) { it.copy(status = e.message ?: "Unavailable") }
                    }
                }
            } finally {
                _enginesBusy.value = false
            }
        }
    }

    // ---- settings ----

    fun saveSettings(new: Settings) {
        _settings.value = new
        scope.launch(Dispatchers.IO) {
            try {
                settingsStore.save(new)
            } catch (_: IOException) {
                // Still applies until the app is closed.
            }
        }
    }
}
