package io.github.naserelziadna.footprint.core

import io.github.naserelziadna.footprint.core.engines.SiteDefinition
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import java.io.InterruptedIOException
import java.util.concurrent.atomic.AtomicInteger

class SearchOptions(
    /** Engine ids to use. Empty = every engine that is on by default. */
    val engines: Set<String> = emptySet(),
    /** Lower-case categories to include. Empty = all. */
    val categories: Set<String> = emptySet(),
    val includeNsfw: Boolean = false,
)

sealed interface SearchEvent {
    data class Started(val username: String, val sitesPerEngine: Map<String, Int>) : SearchEvent
    data class Checked(val result: SiteResult) : SearchEvent
    data class EngineFailed(val engine: String, val error: String) : SearchEvent
}

/** Runs every selected engine's site checks concurrently and streams the results. */
class SearchRunner(
    private val registry: EngineRegistry,
    private val store: DataStore,
    private val settings: Settings,
    private val prober: Prober,
) {
    /** A cold flow: collecting it runs the search, cancelling the collector stops it. */
    fun run(input: String, options: SearchOptions = SearchOptions()): Flow<SearchEvent> = channelFlow {
        val username = Username.normalize(input)
        require(Username.isValid(username)) { INVALID_USERNAME }

        val failures = mutableListOf<SearchEvent.EngineFailed>()
        val sites = mutableListOf<SiteDefinition>()
        val perEngine = LinkedHashMap<String, Int>()
        registry.prepare(store)
        for (engine in registry.select(options.engines)) {
            try {
                val loaded = top(filter(engine.load(store), options), settings.maxSitesPerEngine)
                perEngine[engine.info.id] = loaded.size
                sites += loaded
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failures += SearchEvent.EngineFailed(engine.info.id, e.message ?: e.toString())
            }
        }
        send(SearchEvent.Started(username, perEngine))
        failures.forEach { send(it) }

        // Interleave engines so early results come from every engine.
        val queue = sites.withIndex().sortedBy { it.index % 7 }.map { it.value }
        val next = AtomicInteger()
        repeat(settings.concurrency.coerceIn(1, MAX_CONCURRENCY)) {
            launch {
                while (true) {
                    val site = queue.getOrNull(next.getAndIncrement()) ?: break
                    send(SearchEvent.Checked(check(site, username)))
                }
            }
        }
    }.flowOn(Dispatchers.Default)

    /** Checks one site, including the control check for hits. */
    suspend fun check(site: SiteDefinition, username: String): SiteResult {
        val account = site.mapUsername?.invoke(username) ?: username
        val base = SiteResult(
            engine = site.engine,
            site = site.name,
            url = site.profileUrl(account),
            category = site.category,
            protection = site.protection,
        )
        if (!accepts(site, account)) {
            return base.copy(status = CheckStatus.Invalid, detail = "username format not accepted by this site")
        }

        val response = try {
            prober.send(site.buildRequest(account))
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive() // a real cancellation, not a failed request
            return base.copy(detail = if (e is InterruptedIOException) "timeout" else short(e))
        }

        var status = try {
            site.evaluate(response, account)
        } catch (e: Exception) {
            return base.copy(httpStatus = response.status, detail = "rule error: " + short(e))
        } catch (_: StackOverflowError) { // a regex from a site database backtracked too deeply
            return base.copy(httpStatus = response.status, detail = "rule error: pattern too complex")
        }
        val blocked = if (status == CheckStatus.NotFound || status == CheckStatus.Found || status == CheckStatus.Unknown)
            BotProtection.detect(response) else null
        if (blocked != null) status = CheckStatus.Unknown
        val result = base.copy(
            status = status,
            httpStatus = response.status,
            elapsedMs = response.elapsedMs,
            detail = blocked.orEmpty(),
        )
        if (status != CheckStatus.Found) return result

        if (settings.verifyWithControl && isCatchAll(site)) {
            return result.copy(status = CheckStatus.Unknown, detail = "site also reports a random username as existing")
        }
        return result.copy(profile = ProfileExtractor.fromHtml(response.body))
    }

    /** True when the site claims that a random username exists too. */
    private suspend fun isCatchAll(site: SiteDefinition): Boolean {
        val control = Username.randomControl()
        if (!accepts(site, control)) return false
        return try {
            site.evaluate(prober.send(site.buildRequest(control)), control) == CheckStatus.Found
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            false
        } catch (_: StackOverflowError) {
            false
        }
    }

    private fun accepts(site: SiteDefinition, account: String) = try {
        site.acceptsUsername?.invoke(account) ?: true
    } catch (_: StackOverflowError) {
        true
    }

    companion object {
        const val MAX_CONCURRENCY = 100
        const val INVALID_USERNAME = "Usernames may contain only letters, digits, '.', '_' and '-' (max 64 characters)."

        fun filter(sites: List<SiteDefinition>, options: SearchOptions) = sites.filter {
            (!it.nsfw || options.includeNsfw) && (options.categories.isEmpty() || it.category.lowercase() in options.categories)
        }

        /** Keeps the [max] most popular sites (ranked first, then in database order). */
        fun top(sites: List<SiteDefinition>, max: Int): List<SiteDefinition> =
            if (max <= 0 || sites.size <= max) sites else sites.sortedBy { it.rank ?: Int.MAX_VALUE }.take(max)

        private fun short(e: Throwable) =
            (generateSequence(e) { it.cause }.take(10).last().message ?: e.javaClass.simpleName).take(80)
    }
}
