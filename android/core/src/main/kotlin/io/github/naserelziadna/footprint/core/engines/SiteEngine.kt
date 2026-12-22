package io.github.naserelziadna.footprint.core.engines

import io.github.naserelziadna.footprint.core.CheckStatus
import io.github.naserelziadna.footprint.core.DataSource
import io.github.naserelziadna.footprint.core.DataStore
import io.github.naserelziadna.footprint.core.KnownSites
import io.github.naserelziadna.footprint.core.ProbeRequest
import io.github.naserelziadna.footprint.core.ProbeResponse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.regex.PatternSyntaxException

/** Describes an engine: one of the open-source tools whose checking logic Footprint reimplements. */
data class EngineInfo(
    val id: String,
    val title: String,
    val projectUrl: String,
    val license: String,
    val description: String,
    /** Whether the engine is selected by default in a new search. */
    val defaultEnabled: Boolean = true,
)

/** One site check, compiled from an engine's site database into a uniform shape. */
class SiteDefinition(
    val engine: String,
    val name: String,
    val category: String = "misc",
    val nsfw: Boolean = false,
    val protection: List<String> = emptyList(),
    /** Popularity rank (lower = more popular), used to pick the top sites of very large databases. */
    val rank: Int? = null,
    /** Optional username rewrite for this site (e.g. stripping characters it does not allow). */
    val mapUsername: ((String) -> String)? = null,
    /** Optional validity check; when it fails the site reports [CheckStatus.Invalid]. */
    val acceptsUsername: ((String) -> Boolean)? = null,
    val profileUrl: (String) -> String,
    val buildRequest: (String) -> ProbeRequest,
    /** Decides the status from the response. The second argument is the (mapped) username. */
    val evaluate: (ProbeResponse, String) -> CheckStatus,
) {
    /** The well-known network this rule is about, if any. */
    val known: KnownSites.Site? by lazy(LazyThreadSafetyMode.PUBLICATION) { KnownSites.of(profileUrl("username")) }
}

interface SiteEngine {
    val info: EngineInfo

    /** Downloads (or reads from cache) the engine's site database and compiles it. */
    suspend fun load(store: DataStore): List<SiteDefinition>
}

/** Base class for engines backed by one downloadable site database. */
abstract class DatasetEngine : SiteEngine {
    private val lock = Mutex()
    @Volatile private var sites: List<SiteDefinition>? = null

    abstract val source: DataSource

    /** Compiles the raw database text into site definitions. */
    abstract fun parse(text: String): List<SiteDefinition>

    override suspend fun load(store: DataStore): List<SiteDefinition> = sites ?: lock.withLock {
        sites ?: store.get(source).let { text -> withContext(Dispatchers.Default) { parse(text) } }.also { sites = it }
    }

    /** Drops the compiled sites so the next search re-reads the (possibly updated) database. */
    fun invalidate() {
        sites = null
    }
}

/** Python accepts "{,n}" for "{0,n}"; Java does not. */
private val openQuantifier = Regex("""(?<!\\)\{(?=,\d+\})""")

/** Compiles a pattern from a site database; null when missing or not supported by this platform's regex engine. */
internal fun compile(pattern: String?): Regex? {
    if (pattern.isNullOrEmpty()) return null
    return try {
        Regex(openQuantifier.replace(pattern, Regex.escapeReplacement("{") + "0"))
    } catch (_: PatternSyntaxException) {
        null
    }
}

internal fun accepting(regex: Regex?): ((String) -> Boolean)? = regex?.let { r -> { u -> r.containsMatchIn(u) } }

internal fun is2xx(status: Int) = status in 200..299
