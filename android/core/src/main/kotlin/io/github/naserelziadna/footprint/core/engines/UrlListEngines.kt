package io.github.naserelziadna.footprint.core.engines

import io.github.naserelziadna.footprint.core.CheckStatus
import io.github.naserelziadna.footprint.core.DataSource
import io.github.naserelziadna.footprint.core.DataStore
import io.github.naserelziadna.footprint.core.ProbeRequest
import io.github.naserelziadna.footprint.core.ProbeResponse
import io.github.naserelziadna.footprint.core.resourceText
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** How a simple URL-list tool decides that an account exists. */
enum class ListRule {
    /** Final status is exactly 200. */
    Status200,

    /** Final status is below 400 (requests' raise_for_status). */
    Ok,

    /** Anything but 404. */
    Not404,

    /** None of the markers appear (a "url:" marker is matched against the final URL). */
    Absent,

    /** A marker appears. */
    Present,

    /** sagemode: status 200, the username is on the page, and no soft-404 phrase is. */
    Soft404,

    /** Aliens Eye style profile-page heuristic. */
    Heuristic,
}

data class ListSite(
    val name: String,
    val url: String,
    val rule: ListRule,
    val markers: List<String> = emptyList(),
    val profile: String? = null,
    val noRedirects: Boolean = false,
    /** For marker rules: a final 404 also means "missing". */
    val missingOn404: Boolean = false,
    val nsfw: Boolean = false,
)

private val titleTag = Regex("""<title[^>]*>([\s\S]*?)</title>""", RegexOption.IGNORE_CASE)

internal fun titleOf(html: String) = titleTag.find(html)?.groupValues?.get(1).orEmpty()

/**
 * Shared machinery for the tools whose sites are plain URL lists with one global rule
 * (sagemode, thorndyke, Search4, GhostTrack, NicknameFinder, Gideon, netizenship, Userrecon, Arina, Aliens Eye).
 * These rules are crude, so these engines are opt-in; Footprint's control check removes most false positives.
 */
internal object UrlLists {
    /** sagemode's soft-404 indicators (sagemode.py). */
    private val soft404Indicators = listOf(
        "This profile could not be found", "Sorry, this user was not found", "Page Not Found",
        "the profile was either removed ", "The specified profile could not be found", "doesn&apos;t&nbsp;exist",
        "This page doesn't exist", "404 Not Found", "Sorry, nobody on Reddit goes by that name",
        "The person may have been banned or the username is incorrect.",
        "Some error occured while loading page for you. Please try again", "No longer a registered user",
        "No user ID specified or user does not exist!", "user does not exist", "User not found.",
        "An error was encountered while processing your request", "Sorry, the page you were looking for doesn’t exist",
        "Wikipedia does not have a",
        "We could not find the page you were looking for, so we found something to make you laugh to make up for it",
        "Not Found!", "\"statusMsg\":\"\",\"needFix\"",
    )

    private val errorWords = listOf(
        "not found", "doesn't exist", "does not exist", "no such user", "page unavailable", "isn't available",
        "couldn't find", "could not be found", "404",
    )

    private val profileWords = listOf(
        "followers", "following", "joined", "member since", "posts", "profile", "about me", "subscribers",
    )

    private val nsfwNames = setOf("RedTube", "Xvideos", "Badoo", "OkCupid", "Mamba")

    private val ogProfile = Regex("""<meta[^>]+property=["']og:type["'][^>]+content=["']profile""", RegexOption.IGNORE_CASE)
    private val jsonLdPerson = Regex(""""@type"\s*:\s*"(Person|ProfilePage)"""", RegexOption.IGNORE_CASE)

    private fun fill(template: String, u: String) = template.replace("{u}", u)

    fun evaluate(site: ListSite, r: ProbeResponse, username: String): CheckStatus {
        val found = when (site.rule) {
            ListRule.Status200 -> r.status == 200
            ListRule.Ok -> r.status < 400
            ListRule.Not404 -> r.status != 404
            ListRule.Absent, ListRule.Present ->
                !(site.missingOn404 && r.status == 404) &&
                    (site.rule == ListRule.Present) == site.markers.any { matches(fill(it, username), r) }
            ListRule.Soft404 -> r.status == 200 && r.body.contains(username, ignoreCase = true) && !isSoft404(r.body)
            ListRule.Heuristic -> return heuristic(r, username)
        }
        return if (found) CheckStatus.Found else CheckStatus.NotFound
    }

    private fun matches(marker: String, r: ProbeResponse): Boolean {
        if (!marker.startsWith("url:")) return marker in r.body
        val part = marker.removePrefix("url:")
        return r.finalUrl.contains(part, ignoreCase = true) || r.location?.contains(part, ignoreCase = true) == true
    }

    private fun isSoft404(body: String): Boolean {
        val title = titleOf(body).trim().lowercase()
        return title == "instagram" || title == "patreon logo" || "sign in" in title ||
            soft404Indicators.any { body.contains(it, ignoreCase = true) }
    }

    /** A small port of Aliens Eye's heuristic score (core/features.py _heuristic_score), without its ML model. */
    private fun heuristic(r: ProbeResponse, username: String): CheckStatus {
        if (r.status == 404 || r.status == 410) return CheckStatus.NotFound
        if (r.status != 200) return CheckStatus.Unknown
        val body = r.body.take(300_000)
        val lower = body.lowercase()
        val user = username.lowercase()
        val title = titleOf(body).lowercase()
        var score = 5.0
        score -= 2 * errorWords.count { it in title }
        score -= 0.5 * errorWords.count { it in lower }
        score += 1.5 * profileWords.count { it in lower }
        if (ogProfile.containsMatchIn(body)) score += 6
        if (jsonLdPerson.containsMatchIn(body)) score += 5
        if (user in title) score += 5
        val finalPath = r.finalUrl.toHttpUrlOrNull()?.let { (it.host + it.encodedPath).lowercase() }.orEmpty()
        if (user !in finalPath) score -= 4 // redirected away from the profile
        if (user !in lower) score -= 4
        return if (score >= 12) CheckStatus.Found else if (score <= 4) CheckStatus.NotFound else CheckStatus.Unknown
    }

    fun toDefinition(engine: String, s: ListSite) = SiteDefinition(
        engine = engine,
        name = s.name,
        category = if (s.nsfw) "nsfw" else "misc",
        nsfw = s.nsfw,
        profileUrl = { u -> fill(s.profile ?: s.url, u) },
        buildRequest = { u -> ProbeRequest(fill(s.url, u), followRedirects = !s.noRedirects) },
        evaluate = { r, u -> evaluate(s, r, u) },
    )

    /** Hardcoded lists ported from tools with no data file (see resources/footprint/hardcoded-lists.json). */
    fun embedded(key: String): List<ListSite> =
        Json.parseToJsonElement(resourceText("hardcoded-lists.json")).jsonObject.getValue(key).jsonArray.map { e ->
            val name = e.str("name").orEmpty()
            ListSite(
                name = name,
                url = e.str("url")!!,
                rule = when (e.str("rule")) {
                    "ok" -> ListRule.Ok
                    "not404" -> ListRule.Not404
                    "absent" -> ListRule.Absent
                    "present" -> ListRule.Present
                    else -> ListRule.Status200
                },
                markers = e.strList("markers") + listOfNotNull(e.str("marker")),
                profile = e.str("profile"),
                noRedirects = e.bool("noRedirects"),
                missingOn404 = e.bool("missingOn404"),
                nsfw = name.contains("porn", ignoreCase = true) || name in nsfwNames,
            )
        }
}

/** An engine for a tool whose sites are hardcoded in its source (ported into Footprint). */
class HardcodedListEngine(override val info: EngineInfo) : SiteEngine {
    private val sites by lazy { UrlLists.embedded(info.id).map { UrlLists.toDefinition(info.id, it) } }

    override suspend fun load(store: DataStore) = sites
}

/** An engine for a tool that publishes a plain list of URLs, parsed from its repository at runtime. */
class DownloadedListEngine private constructor(
    override val info: EngineInfo,
    override val source: DataSource,
    private val list: (String) -> List<ListSite>,
) : DatasetEngine() {
    override fun parse(text: String) = list(text).map { UrlLists.toDefinition(info.id, it) }

    companion object {
        private val pythonDictEntry = Regex(""""([^"]+)"\s*:\s*"([^"]+)"""")
        private val yamlUrlEntry = Regex("""^\s+"?([^":]+?)"?\s*:\s*(https?://\S.*)$""")

        private val aliensEyeNsfw = setOf(
            "xvideos", "chaturbate", "royalcams", "redtube", "youporn", "onlyfans", "bongacams", "xhamster", "pornhub",
            "myfreecams", "camsoda", "pornmd", "hentaifoundry", "literotica", "empornium", "pornbox", "porn.com",
            "cam4", "vporn", "gotporn",
        )

        private fun template(url: String) = url.trim().replace("{}", "{u}").replace("{{ username }}", "{u}")

        private fun pythonDict(text: String) = pythonDictEntry.findAll(text)
            .map { it.groupValues[1] to it.groupValues[2] }
            .filter { (_, url) -> "{}" in url }
            .distinctBy { (name, _) -> name }
            .toList()

        fun sagemode() = DownloadedListEngine(
            EngineInfo(
                "sagemode", "sagemode", "https://github.com/senran101604/sagemode", "MIT",
                "~130 sites; found when the page mentions the username and shows no soft-404 phrase.", defaultEnabled = false,
            ),
            DataSource("sagemode", "https://raw.githubusercontent.com/senran101604/sagemode/HEAD/sites.py", "sagemode-sites.py"),
        ) { text -> pythonDict(text).map { (name, url) -> ListSite(name, template(url), ListRule.Soft404) } }

        fun thorndyke() = DownloadedListEngine(
            EngineInfo(
                "thorndyke", "thorndyke", "https://github.com/rly0nheart/thorndyke", "MIT",
                "~230 sites (archived project); found on HTTP 200 without redirects.", defaultEnabled = false,
            ),
            DataSource("thorndyke", "https://raw.githubusercontent.com/rly0nheart/thorndyke/HEAD/.lib/sites.py", "thorndyke-sites.py"),
        ) { text -> pythonDict(text).map { (name, url) -> ListSite(name, template(url), ListRule.Status200, noRedirects = true) } }

        fun search4() = DownloadedListEngine(
            EngineInfo(
                "search4", "Search4", "https://github.com/0xknown/Search4", "MIT",
                "35 popular sites; found on HTTP 200.", defaultEnabled = false,
            ),
            DataSource("search4", "https://raw.githubusercontent.com/0xknown/Search4/HEAD/search4/search4.yml", "search4.yml"),
        ) { text ->
            text.lines().mapNotNull(yamlUrlEntry::find)
                .filter { "{{ username }}" in it.groupValues[2] }
                .map { ListSite(it.groupValues[1].trim(), template(it.groupValues[2]), ListRule.Status200) }
        }

        fun aliensEye() = DownloadedListEngine(
            EngineInfo(
                "aliens-eye", "Aliens Eye", "https://github.com/arxhr007/Aliens_eye", "MIT",
                "~840 sites scored by a profile-page heuristic adapted from Aliens Eye (without its ML model).", defaultEnabled = false,
            ),
            DataSource(
                "aliens-eye",
                "https://raw.githubusercontent.com/arxhr007/Aliens_eye/HEAD/src/aliens_eye/data/sites.json",
                "aliens-eye-sites.json",
            ),
        ) { text ->
            val sites = Json.parseToJsonElement(text).jsonObject
            sites.keys.mapNotNull { name ->
                val url = sites.str(name)?.takeIf { "{}" in it } ?: return@mapNotNull null
                ListSite(name, template(url), ListRule.Heuristic, nsfw = name.lowercase() in aliensEyeNsfw)
            }
        }
    }
}
