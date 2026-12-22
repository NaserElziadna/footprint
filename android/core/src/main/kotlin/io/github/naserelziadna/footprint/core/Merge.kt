package io.github.naserelziadna.footprint.core

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import kotlin.math.min
import kotlin.math.roundToInt

/** All engines' results for one site, merged. */
class MergedSite(val key: String, first: SiteResult) {
    var site = first.site
        private set
    var url = first.url
        private set
    var category = first.category
        private set
    /** Set when the search covers several usernames. */
    val username = first.username
    val byEngine = LinkedHashMap<String, SiteResult>()
    val profile = LinkedHashMap<String, String>()
    var picture: String? = null
        private set

    /** The most positive status any engine reported (invalid counts as not found). */
    val status: CheckStatus
        get() = byEngine.values.minOfOrNull { if (it.status == CheckStatus.Invalid) CheckStatus.NotFound else it.status }
            ?: CheckStatus.Error

    /** 0-100: how much the "found" verdict can be trusted. */
    val confidence: Int
        get() {
            if (status != CheckStatus.Found) return 0
            val found = byEngine.values.count { it.status == CheckStatus.Found }
            val denied = byEngine.values.count { it.status == CheckStatus.NotFound }
            var score = found.toDouble() / (found + denied) * (50 + 15 * min(found, 4))
            if (profile.isNotEmpty()) score += 10
            if (byEngine.values.any { it.protection.isNotEmpty() }) score -= 5
            return score.roundToInt().coerceIn(5, 99)
        }

    fun add(r: SiteResult) {
        // Keep one result per engine; prefer the most positive one if an engine lists the site twice.
        val existing = byEngine[r.engine]
        if (existing == null || r.status < existing.status) byEngine[r.engine] = r
        if (r.status == CheckStatus.Found) {
            val current = url.toHttpUrlOrNull()
            if (current == null || current.encodedPath == "/" || current.host.substringBefore('.') in SiteKey.interfaces) url = r.url
            if (picture == null) picture = r.picture
            r.profile.forEach { (k, v) -> if (k !in profile) profile[k] = v }
        }
        if (niceness(r.site) > niceness(site)) site = r.site
        if (category.isEmpty() || category == "misc") category = r.category
    }

    /** Prefer a proper name ("Codewars") over a bare domain ("codewars.com") for display. */
    private fun niceness(s: String) =
        (if ('.' in s) 0 else 2) + (if (s.any(Char::isUpperCase)) 1 else 0) - (if ('(' in s) 1 else 0)
}

/** Merged results of one search. Not thread-safe. */
class ResultSet(private val username: String? = null) {
    private val merged = LinkedHashMap<String, MergedSite>()
    private val rawResults = ArrayList<SiteResult>()

    val raw: List<SiteResult> get() = rawResults
    val sites: Collection<MergedSite> get() = merged.values

    /** Adds a result and returns the merged site it belongs to. */
    fun add(r: SiteResult): MergedSite {
        rawResults += r
        val site = SiteKey.of(r, r.username ?: username)
        val key = if (r.username == null) site else "$site ${r.username}"
        return merged.getOrPut(key) { MergedSite(key, r) }.also { it.add(r) }
    }

    val found: List<MergedSite>
        get() = merged.values.filter { it.status == CheckStatus.Found }
            .sortedWith(compareByDescending<MergedSite> { it.confidence }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.site })

    fun count(status: CheckStatus) = merged.values.count { it.status == status }
}
