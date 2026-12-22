package io.github.naserelziadna.footprint.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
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

    /** Searches for the name as it was typed and, when it is in another alphabet, for its usual Latin spellings. */
    suspend fun search(name: String): People = coroutineScope {
        val answers = writings(name).map { async { searchOne(it) } }.awaitAll()
        People(answers.flatMap { it.found }.distinctBy { it.url }, answers.flatMap { it.failed }.distinct())
    }

    private suspend fun searchOne(name: String): People = coroutineScope {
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
            separators.split(Romanizer.fold(marks.replace(Normalizer.normalize(name, Normalizer.Form.NFD), "").lowercase())).filter { it.isNotEmpty() }

        /** Someone's name rather than a username: at least two words, or letters that usernames cannot have. */
        fun isName(input: String): Boolean {
            val words = words(input)
            return words.size >= 2 && input.trim().any { it.isWhitespace() } || words.isNotEmpty() && input.any { it.isLetter() && it.code > 127 }
        }

        /** The name as typed and, when it is in another alphabet, its most likely Latin spellings. */
        fun writings(name: String): List<String> = listOf(name) + latinNames(name)

        /** Whether [text] contains every word of the name, also when a part is split as in "Al-Ziadna". */
        fun mentions(text: String, name: String): Boolean {
            val there = words(text)
            val joined = there.zipWithNext { a, b -> a + b }
            return words(name).all { it in there || it in joined }
        }

        /** The most likely Latin spellings of a name in another alphabet. */
        private fun latinNames(name: String): List<String> {
            if (words(name).all { word -> word.all { it.code < 128 } }) return emptyList()
            val spelled = spelled(name)
            if (spelled.isEmpty()) return emptyList()
            return (0..1).map { i -> spelled.joinToString(" ") { it.getOrElse(i) { _ -> it[0] } } }.distinct()
        }

        /** The Latin spellings of each word. */
        private fun spelled(name: String) = Romanizer.join(words(name)).map(Romanizer::spellings).filter { it.isNotEmpty() }

        /** The usual ways to turn this name into a username; empty when it cannot be written in Latin letters. */
        fun usernames(name: String): List<String> {
            val spelled = spelled(name)
            if (spelled.isEmpty()) return emptyList()
            if (spelled.size == 1) return spelled[0].filter(Username::isValid)
            if (spelled.any { it.size > 1 }) return severalSpellings(spelled.first(), spelled.last())
            val latin = spelled.map { it[0] }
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

        /** Fewer formats for each spelling, so that a search stays about as long as for one spelling. */
        private fun severalSpellings(first: List<String>, last: List<String>): List<String> {
            val pairs = first.indices.flatMap { a -> last.indices.map { b -> a to b } }.sortedBy { (a, b) -> a + b }.map { (a, b) -> first[a] to last[b] }
            return buildList {
                pairs.take(8).forEach { (a, b) -> add(a + b) }
                pairs.take(5).forEach { (a, b) -> add("$a.$b") }
                pairs.take(4).forEach { (a, b) -> add("${a}_$b") }
                pairs.take(2).forEach { (a, b) -> add(b + a) }
                last.take(2).forEach { add(first[0].take(1) + it) }
            }.distinct().filter(Username::isValid).take(20)
        }
    }
}
