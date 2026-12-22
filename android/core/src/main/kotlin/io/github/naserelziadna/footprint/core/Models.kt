package io.github.naserelziadna.footprint.core

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import kotlin.random.Random

/** Ordered from most to least positive; [MergedSite] relies on this order. */
@Serializable
enum class CheckStatus {
    @SerialName("found") Found,

    /** The response matched neither the "exists" nor the "missing" signature (blocked, captcha, changed layout). */
    @SerialName("unknown") Unknown,
    @SerialName("not_found") NotFound,

    /** The username is not valid on this site, so it was not checked. */
    @SerialName("invalid") Invalid,

    /** Network error or timeout. */
    @SerialName("error") Error,
}

@Serializable
data class SiteResult(
    val engine: String,
    val site: String,
    val url: String,
    val status: CheckStatus = CheckStatus.Error,
    val category: String = "",
    val httpStatus: Int? = null,
    val elapsedMs: Long? = null,
    val detail: String = "",
    val protection: List<String> = emptyList(),
    /** Profile fields extracted from the page (e.g. name, bio). */
    val profile: Map<String, String> = emptyMap(),
    /** Address of the profile picture. */
    val picture: String? = null,
    /** The checked username, when one search covers several. */
    val username: String? = null,
)

object Username {
    // Usernames are interpolated into URLs, including hostnames such as "{account}.blogspot.com",
    // so only characters that cannot change the target host or path structure are allowed.
    private val valid = Regex("[A-Za-z0-9._-]{1,64}")

    fun isValid(username: String): Boolean = valid.matches(username)

    fun normalize(input: String): String = input.trim().trimStart('@')

    /** A random username that almost certainly does not exist anywhere (used for control checks). */
    fun randomControl(): String = buildString {
        repeat(8) { append('a' + Random.nextInt(26)) }
        append('0' + Random.nextInt(1, 10))
        append('0' + Random.nextInt(10))
    }
}

object SiteKey {
    private val bracketed = Regex("""\s*\[.*?\]\s*""")
    private val nonAlnum = Regex("[^a-z0-9]")
    internal val interfaces = setOf("api", "public-api")
    private val genericLabels = setOf("www", "m", "en", "mobile")

    /** Normalises a site name so results from different engines can be merged. */
    fun of(name: String): String = nonAlnum.replace(bracketed.replace(name, "").lowercase(), "")

    /**
     * Merge key for a result: the profile URL's host without "www." and without the username
     * (for "{user}.example.com" sites), so "Codewars" and "codewars.com" from different engines meet.
     * Falls back to the site name when the URL has no usable host.
     */
    fun of(r: SiteResult, username: String?): String {
        val url = r.url.toHttpUrlOrNull() ?: return of(r.site)
        val labels = url.host.split('.').toMutableList()
        if (labels.size > 2 && labels[0] in genericLabels) labels.removeAt(0)
        if (!username.isNullOrEmpty() && labels.size > 2 && labels[0] == username.lowercase()) labels.removeAt(0)
        // Some checks ask a well-known network's interface; that is still the same network.
        if (labels.size > 2 && labels[0] in interfaces && KnownSites.isHost(labels.drop(1).joinToString("."))) labels.removeAt(0)
        return if (labels.size >= 2) KnownSites.currentHost(labels.joinToString(".")) else of(r.site)
    }
}

/** Generates likely alternative spellings of a username (as Aliens Eye and username_searcher do). */
object Variations {
    private val separators = listOf('.', '_', '-')

    fun of(input: String, max: Int = 24, year: Int = java.time.LocalDate.now().year): List<String> {
        val username = Username.normalize(input)
        val parts = username.split('.', '_', '-').filter { it.isNotEmpty() }
        if (parts.isEmpty()) return emptyList()
        val set = mutableListOf<String>()
        fun add(s: String) {
            if (s != username && Username.isValid(s) && set.none { it.equals(s, ignoreCase = true) }) set += s
        }

        if (parts.size > 1) {
            add(parts.joinToString(""))
            separators.forEach { add(parts.joinToString(it.toString())) }
            val reversed = parts.reversed()
            add(reversed.joinToString(""))
            separators.forEach { add(reversed.joinToString(it.toString())) }
            add(parts[0].take(1) + parts.drop(1).joinToString(""))              // jdoe
            add(parts[0] + parts.last().take(1))                                // johnd
            add(parts[0].take(1) + "." + parts.drop(1).joinToString("."))       // j.doe
        }
        val core = parts.joinToString("")
        add(core.lowercase())
        add("the$core")
        add("${core}official")
        add("real$core")
        add("${core}_")
        add("_$core")
        for (n in listOf("1", "01", "123", "$year", "${year % 100}")) add(core + n)
        // Trimmed digits: "john99" -> "john"
        val noDigits = core.trimEnd { it in '0'..'9' }
        if (noDigits.length >= 2) add(noDigits)
        return set.take(max)
    }
}
