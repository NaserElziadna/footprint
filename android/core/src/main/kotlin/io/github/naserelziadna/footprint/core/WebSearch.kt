package io.github.naserelziadna.footprint.core

import io.github.naserelziadna.footprint.core.engines.parseOrNull
import io.github.naserelziadna.footprint.core.engines.prop
import io.github.naserelziadna.footprint.core.engines.str
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonArray
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException
import java.net.URLEncoder

/** A page or news article that mentions a name. [summary] is the search engine's own extract. */
data class WebPage(val title: String, val url: String, val site: String, val summary: String, val date: String, val sources: List<String>)

data class WebPages(val found: List<WebPage>, val failed: List<String>)

/** Asks search engines which pages mention a person's name. */
class WebSearch(private val prober: Prober) {
    private class Source(val name: String, val url: (query: String, language: String) -> String, val read: (body: String, language: String) -> List<WebPage>?)

    private val sources = listOf(
        Source("DuckDuckGo", { q, _ -> "https://html.duckduckgo.com/html/?q=$q" }, { body, _ -> duckDuckGo(body) }),
        Source("Bing", { q, _ -> "https://www.bing.com/search?format=rss&count=30&q=$q" }, { body, _ -> rss(body, "Bing") }),
        Source("Wikipedia", { q, l -> "https://${if (l == "iw") "he" else l}.wikipedia.org/w/api.php?action=query&list=search&format=json&srlimit=10&srsearch=$q" }, ::wikipedia),
        Source("Google News", { q, l -> "https://news.google.com/rss/search?q=$q&hl=$l" + (regions[l]?.let { "&gl=$it&ceid=$it:$l" }.orEmpty()) }, { body, _ -> rss(body, "Google News") }),
        Source("Bing News", { q, _ -> "https://www.bing.com/news/search?format=rss&q=$q" }, { body, _ -> rss(body, "Bing News") }),
    )

    /** Searches for the name as typed and for its usual Latin spellings, and keeps only pages that show the name. */
    suspend fun search(name: String): WebPages = coroutineScope {
        val names = NameSearch.writings(name)
        val answers = sources.map { source ->
            async {
                source.name to names.map { written ->
                    val language = language(written)
                    val query = URLEncoder.encode("\"" + written.trim().replace("\"", "") + "\"", "UTF-8")
                    val request = ProbeRequest(source.url(query, language), followRedirects = true)
                    val response = ask(request) ?: run {
                        delay(1500)
                        ask(request)
                    }
                    response?.takeIf { it.status == 200 }?.let { source.read(it.body, language) }
                }
            }
        }.awaitAll()
        val pages = answers.flatMap { (_, lists) -> lists.filterNotNull() }.flatMap { list ->
            list.filter { page -> Reports.isWebUrl(page.url) && names.any { NameSearch.mentions(page.title + " " + page.summary, it) } }.withIndex()
        }
        WebPages(
            pages.groupBy { (_, page) -> page.url.substringAfter("://").removePrefix("www.").trimEnd('/') }.values.map(::merge)
                // Google News hides the address, so the same article is recognised by its headline.
                .groupBy { (_, page) -> if (page.title.length >= 25) page.title.lowercase() else page.url }.values.map(::merge)
                .map { it.index to it.value }
                .sortedWith(compareByDescending<Pair<Int, WebPage>> { it.second.sources.size }.thenBy { it.first }).map { it.second },
            answers.filter { (_, lists) -> lists.all { it == null } }.map { it.first },
        )
    }

    /** Null when the engine could not answer right now. */
    private suspend fun ask(request: ProbeRequest): ProbeResponse? = try {
        prober.send(request).takeIf { it.status != 429 && it.status < 500 }
    } catch (_: IOException) {
        null
    }

    private fun merge(same: List<IndexedValue<WebPage>>): IndexedValue<WebPage> {
        val best = same.map { it.value }.maxWith(compareBy({ "//news.google.com/" !in it.url }, { it.summary.length }))
        return IndexedValue(
            same.minOf { it.index },
            best.copy(date = best.date.ifEmpty { same.firstNotNullOfOrNull { s -> s.value.date.ifEmpty { null } }.orEmpty() }, sources = same.flatMap { it.value.sources }.distinct()),
        )
    }

    internal companion object {
        private val regions = mapOf("en" to "US", "ar" to "EG", "iw" to "IL", "ru" to "RU")
        private val item = Regex("<item>(.*?)</item>", RegexOption.DOT_MATCHES_ALL)
        private val tags = Regex("<[^>]+>")
        private val spaces = Regex("""\s+""")

        private fun language(name: String) = when {
            name.any { it in '\u0600'..'\u06FF' } -> "ar"
            name.any { it in '\u0590'..'\u05FF' } -> "iw"
            name.any { it in '\u0400'..'\u04FF' } -> "ru"
            else -> "en"
        }

        private fun text(html: String) = spaces.replace(Html.decode(tags.replace(html, "")), " ").trim()
        private fun site(url: String) = url.toHttpUrlOrNull()?.host?.removePrefix("www.") ?: url

        fun rss(body: String, source: String): List<WebPage>? {
            if ("<rss" !in body) return null
            return item.findAll(body).mapNotNull { match ->
                fun field(name: String) = match.groupValues[1].substringAfter("<$name", "").substringAfter('>', "").substringBefore("</$name>", "")
                    .removePrefix("<![CDATA[").removeSuffix("]]>").let(Html::decode)
                val link = field("link").trim()
                val url = link.toHttpUrlOrNull()?.takeIf { it.encodedPath == "/news/apiclick.aspx" }?.queryParameter("url") ?: link
                val publisher = text(field("source"))
                val title = text(field("title")).removeSuffix(" - $publisher")
                if (title.isEmpty()) return@mapNotNull null
                // Google News only repeats the title in the description.
                val summary = text(field("description")).takeUnless { it.startsWith(title) }.orEmpty()
                WebPage(title, url, publisher.ifEmpty { site(url) }, summary, date(field("pubDate")), listOf(source))
            }.toList()
        }

        /** "Mon, 21 Dec 2026 09:59:00 GMT" to "21 Dec 2026". */
        private fun date(text: String) = Regex("""\d{1,2} [A-Z][a-z]{2} \d{4}""").find(text)?.value.orEmpty()

        fun duckDuckGo(body: String): List<WebPage>? {
            val blocks = body.split("class=\"result__a\"").drop(1)
            if (blocks.isEmpty()) return if ("no-results" in body) emptyList() else null // a robot check
            return blocks.mapNotNull { block ->
                val link = Html.decode(block.substringAfter("href=\"", "").substringBefore('"')).let { if (it.startsWith("//")) "https:$it" else it }.toHttpUrlOrNull()
                val url = link?.queryParameter("uddg") ?: link?.toString() ?: return@mapNotNull null
                if ("duckduckgo.com/y.js" in url) return@mapNotNull null // an advert
                val summary = block.substringAfter("result__snippet", "").substringAfter('>', "").substringBefore("</a>")
                WebPage(text(block.substringAfter('>').substringBefore("</a>")), url, site(url), text(summary), "", listOf("DuckDuckGo"))
            }
        }

        fun wikipedia(body: String, language: String): List<WebPage>? {
            val list = parseOrNull(body)?.prop("query")?.prop("search") as? JsonArray ?: return null
            val host = "${if (language == "iw") "he" else language}.wikipedia.org"
            return list.mapNotNull {
                val title = it.str("title") ?: return@mapNotNull null
                val url = "https://$host/wiki/" + URLEncoder.encode(title.replace(' ', '_'), "UTF-8")
                WebPage(title, url, host, text(it.str("snippet").orEmpty()), "", listOf("Wikipedia"))
            }
        }
    }
}
