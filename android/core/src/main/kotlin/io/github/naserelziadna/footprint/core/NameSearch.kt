package io.github.naserelziadna.footprint.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.io.IOException
import java.net.URLEncoder
import java.text.Normalizer

/** An account whose shown name matches a person's name. */
data class Person(val source: String, val name: String, val username: String, val url: String, val picture: String?)

data class People(val found: List<Person>, val failed: List<String>)

/** Finds accounts by a person's real name, on networks that let anyone search their members. */
class NameSearch(private val prober: Prober) {
    private class Source(val name: String, val url: (String) -> String, val list: String, val read: (JsonObject) -> Person?)

    private val sources = listOf(
        Source("Bluesky", { "https://api.bsky.app/xrpc/app.bsky.actor.searchActors?q=$it&limit=50" }, "actors") {
            val handle = it.text("handle") ?: return@Source null
            Person("Bluesky", it.text("displayName").orEmpty(), handle, "https://bsky.app/profile/$handle", it.text("avatar"))
        },
        Source("Mastodon", { "https://mastodon.social/api/v2/search?q=$it&type=accounts&limit=40" }, "accounts") {
            Person("Mastodon", it.text("display_name").orEmpty(), it.text("acct") ?: return@Source null, it.text("url") ?: return@Source null, it.text("avatar"))
        },
        // GitHub's search does not return the shown names, but it only matches them.
        Source("GitHub", { "https://api.github.com/search/users?q=%22$it%22+in:name&per_page=30" }, "items") {
            Person("GitHub", "", it.text("login") ?: return@Source null, it.text("html_url") ?: return@Source null, it.text("avatar_url"))
        },
    )

    suspend fun search(name: String): People = coroutineScope {
        val words = words(name)
        val query = URLEncoder.encode(name.trim(), "UTF-8")
        val answers = sources.map { source ->
            source to async {
                try {
                    val response = prober.send(ProbeRequest(source.url(query), headers = mapOf("Accept" to "application/json")))
                    if (response.status != 200) return@async null
                    val list = (Json.parseToJsonElement(response.body) as? JsonObject)?.get(source.list) as? JsonArray ?: return@async null
                    list.mapNotNull { (it as? JsonObject)?.let(source.read) }
                        .filter { Reports.isWebUrl(it.url) && (it.name.isEmpty() || words(it.name).containsAll(words)) }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: IOException) {
                    null
                } catch (_: SerializationException) {
                    null
                }
            }
        }.map { (source, answer) -> source.name to answer.await() }
        People(answers.flatMap { it.second.orEmpty() }, answers.filter { it.second == null }.map { it.first })
    }

    private fun JsonObject.text(key: String): String? = (this[key] as JsonElement? as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

    companion object {
        private val marks = Regex("""\p{M}+""")
        private val separators = Regex("""[^\p{L}\p{N}]+""")

        private fun words(name: String) =
            separators.split(marks.replace(Normalizer.normalize(name, Normalizer.Form.NFD), "").lowercase()).filter { it.isNotEmpty() }

        /** Someone's name rather than a username: at least two words. */
        fun isName(input: String) = input.trim().any { it.isWhitespace() } && words(input).size >= 2

        /** The usual ways to turn this name into a username; empty when the name has no Latin letters. */
        fun usernames(name: String): List<String> {
            val latin = words(name).map { word -> word.filter { it in 'a'..'z' || it in '0'..'9' } }.filter { it.isNotEmpty() }
            if (latin.size < 2) return emptyList()
            val first = latin.first()
            val last = latin.last()
            val separators = listOf("", ".", "_", "-")
            return buildList {
                separators.forEach { add(first + it + last) }
                if (latin.size > 2) separators.forEach { add(latin.joinToString(it)) }
                separators.forEach { add(last + it + first) }
                separators.take(3).forEach { add(first.take(1) + it + last) }
                separators.take(3).forEach { add(first + it + last.take(1)) }
                add(last + first.take(1))
            }.distinct().filter(Username::isValid)
        }
    }
}
