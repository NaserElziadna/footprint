package io.github.naserelziadna.footprint.core

import io.github.naserelziadna.footprint.core.engines.SiteDefinition
import io.github.naserelziadna.footprint.core.engines.is2xx
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import java.io.InterruptedIOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

class SearchOptions(
    /** Engine ids to use. Empty = every engine that is on by default. */
    val engines: Set<String> = emptySet(),
    /** Lower-case categories to include. Empty = all. */
    val categories: Set<String> = emptySet(),
    val includeNsfw: Boolean = false,
    /** Check only the well-known networks. */
    val knownOnly: Boolean = false,
)

sealed interface SearchEvent {
    /** [known] is how many of the checks are for well-known networks; those come first. */
    data class Started(val username: String, val sitesPerEngine: Map<String, Int>, val total: Int, val known: Int) : SearchEvent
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
    fun run(input: String, options: SearchOptions = SearchOptions()): Flow<SearchEvent> = search(listOf(Username.normalize(input)), options)

    /** Checks several usernames of one person on the well-known networks, with the first [RULES_PER_NETWORK] rules for each. */
    fun runAll(usernames: List<String>, options: SearchOptions = SearchOptions()): Flow<SearchEvent> =
        search(usernames, SearchOptions(options.engines, options.categories, options.includeNsfw, knownOnly = true), several = true)

    private fun search(usernames: List<String>, options: SearchOptions, several: Boolean = false): Flow<SearchEvent> = channelFlow {
        require(usernames.isNotEmpty() && usernames.all(Username::isValid)) { INVALID_USERNAME }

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
        val queue = if (several) plan(sites, usernames) else order(sites).map { it to usernames[0] }
        send(SearchEvent.Started(usernames[0], perEngine, queue.size, queue.count { it.first.known != null }))
        failures.forEach { send(it) }

        val next = AtomicInteger()
        repeat(settings.concurrency.coerceIn(1, MAX_CONCURRENCY)) {
            launch {
                while (true) {
                    val (site, username) = queue.getOrNull(next.getAndIncrement()) ?: break
                    val result = check(site, username)
                    send(SearchEvent.Checked(if (several) result.copy(username = username) else result))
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

        val control = if (settings.verifyWithControl) control(site) else null
        if (control != null && control.second == CheckStatus.Found) {
            return result.copy(status = CheckStatus.Unknown, detail = "site also reports a random username as existing")
        }
        // A picture that a random username gets too belongs to the site, not to the person.
        val picture = ProfilePicture.find(response.body, response.finalUrl)
            ?.takeIf { it != control?.first?.let { page -> ProfilePicture.find(page.body, page.finalUrl) } }
        return result.copy(profile = ProfileExtractor.fromHtml(response.body), picture = picture ?: fetchPicture(site, account, result))
    }

    /** Sites whose profile page was already opened for its picture. */
    private val pictured = ConcurrentHashMap.newKeySet<String>()

    /** Many checks ask an interface instead of the profile page. Opens that page once per site to get the picture. */
    private suspend fun fetchPicture(site: SiteDefinition, account: String, result: SiteResult): String? {
        ProfilePicture.direct(result.url, account)?.let { return it }
        val page = ProfilePicture.pageFor(result.url, account)
        if (page == site.buildRequest(account).url || !pictured.add(SiteKey.of(result, account) + " " + account)) return null
        return try {
            val response = prober.send(ProbeRequest(page, followRedirects = true))
            if (is2xx(response.status)) ProfilePicture.find(response.body, response.finalUrl) else null
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            null
        }
    }

    /** What the site says about a random username, which should not exist; null when it could not be asked. */
    private suspend fun control(site: SiteDefinition): Pair<ProbeResponse, CheckStatus>? {
        val control = Username.randomControl()
        if (!accepts(site, control)) return null
        return try {
            val response = prober.send(site.buildRequest(control))
            response to site.evaluate(response, control)
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            null
        } catch (_: StackOverflowError) {
            null
        }
    }

    private fun accepts(site: SiteDefinition, account: String) = try {
        site.acceptsUsername?.invoke(account) ?: true
    } catch (_: StackOverflowError) {
        true
    }

    companion object {
        const val MAX_CONCURRENCY = 100
        const val RULES_PER_NETWORK = 2
        const val INVALID_USERNAME = "Usernames may contain only letters, digits, '.', '_' and '-' (max 64 characters)."

        fun filter(sites: List<SiteDefinition>, options: SearchOptions) = sites.filter {
            (!it.nsfw || options.includeNsfw) && (!options.knownOnly || it.known != null) && (options.categories.isEmpty() || it.category.lowercase() in options.categories)
        }

        /**
         * Well-known networks first, then the rest with the engines mixed. Several engines check the same network, so the
         * networks are visited in rounds: asking one of them ten times at once would only get the phone blocked there.
         */
        fun order(sites: List<SiteDefinition>): List<SiteDefinition> =
            rounds(sites).flatten() + sites.filter { it.known == null }.withIndex().sortedBy { it.index % 7 }.map { it.value }

        /** The rules for well-known networks, split so that each round visits a network once. */
        private fun rounds(sites: List<SiteDefinition>): List<List<SiteDefinition>> {
            val seen = HashMap<Int, Int>()
            return sites.filter { it.known != null }.groupBy { seen.merge(it.known!!.rank, 1, Int::plus)!! }
                .toSortedMap().values.map { round -> round.sortedBy { it.known!!.rank } }
        }

        /** Every username on every network, one username after the other so that no network gets them all at once. */
        internal fun plan(sites: List<SiteDefinition>, usernames: List<String>): List<Pair<SiteDefinition, String>> =
            rounds(sites).take(RULES_PER_NETWORK).flatMap { round ->
                usernames.flatMap { username ->
                    // A site that ignores dots would report the same account for "jane.doe" and "janedoe".
                    round.filter { site -> site.mapUsername?.invoke(username).let { it == null || it == username || it !in usernames } }.map { it to username }
                }
            }

        /** Keeps the [max] most popular sites: the well-known ones, then by rank, then in database order. */
        fun top(sites: List<SiteDefinition>, max: Int): List<SiteDefinition> =
            if (max <= 0 || sites.size <= max) sites else sites.sortedWith(compareBy({ it.known == null }, { it.rank ?: Int.MAX_VALUE })).take(max)

        private fun short(e: Throwable) =
            (generateSequence(e) { it.cause }.take(10).last().message ?: e.javaClass.simpleName).take(80)
    }
}
