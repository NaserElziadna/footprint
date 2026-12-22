package io.github.naserelziadna.footprint.core.engines

import io.github.naserelziadna.footprint.core.CheckStatus
import io.github.naserelziadna.footprint.core.DataSource
import io.github.naserelziadna.footprint.core.ProbeRequest
import io.github.naserelziadna.footprint.core.ProbeResponse
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import java.util.TreeMap

/**
 * Maigret (https://github.com/soxoj/maigret), the largest open database (7,000+ active sites).
 * Ported from maigret/checking.py and error_detection.py:
 *  - sites may inherit defaults from an "engine" template (lists concatenated, the site's scalars win,
 *    dicts merged with the engine winning);
 *  - site-specific "errors" markers and 403 (unless ignore403), 401, 429, 999 and 5xx mean "unknown";
 *  - message: found when a presence string (or none are defined) appears and no absence string does;
 *    status_code: found on 2xx; response_url: found on 2xx (redirects off) plus presence.
 */
class MaigretEngine : DatasetEngine() {
    override val info = EngineInfo(
        id = "maigret",
        title = "Maigret",
        projectUrl = "https://github.com/soxoj/maigret",
        license = "MIT",
        description = "The largest open site database (7,000+ active sites), many via forum/wiki engine templates.",
    )

    override val source = DataSource(
        "maigret",
        "https://raw.githubusercontent.com/soxoj/maigret/HEAD/maigret/resources/data.json",
        "maigret-data.json",
    )

    /** A site entry after applying its engine template. */
    private class Site(val name: String, site: JsonElement, defaults: JsonElement?) {
        val url = scalar(site, defaults, "url")
        val urlProbe = scalar(site, defaults, "urlProbe")
        val urlMain = scalar(site, defaults, "urlMain").orEmpty()
        val urlSubpath = scalar(site, defaults, "urlSubpath").orEmpty()
        val checkType = scalar(site, defaults, "checkType")
        val regexCheck = scalar(site, defaults, "regexCheck")
        val method = scalar(site, defaults, "requestMethod")?.uppercase() ?: "GET"
        val type = scalar(site, defaults, "type")
        val protocol = scalar(site, defaults, "protocol")
        val payload = site.prop("requestPayload") as? JsonObject ?: defaults?.prop("requestPayload") as? JsonObject
        val disabled = flag(site, defaults, "disabled")
        val ignore403 = flag(site, defaults, "ignore403")
        val rank = site.int("alexaRank")
        val presence = list(site, defaults, "presenseStrs") // sic
        val absence = list(site, defaults, "absenceStrs")
        val tags = list(site, defaults, "tags")
        val protection = site.strList("protection")
        val errors = dict(site, defaults, "errors").keys.toList()
        val headers = dict(site, defaults, "headers")

        fun format(template: String, username: String) = duplicateSlashes.replace(
            template.replace("{urlMain}", urlMain).replace("{urlSubpath}", urlSubpath).replace("{username}", percentEncode(username)),
            "/",
        )

        fun check(r: ProbeResponse): CheckStatus {
            if (errors.any { it in r.body }) return CheckStatus.Unknown
            if (r.status == 403 && !ignore403 || r.status == 401 || r.status == 429 || r.status >= 500) return CheckStatus.Unknown
            val present = presence.isEmpty() || presence.any { it in r.body }
            val found = when (checkType) {
                "message" -> present && absence.none { it in r.body }
                "status_code" -> is2xx(r.status)
                "response_url" -> is2xx(r.status) && present
                else -> return CheckStatus.Unknown
            }
            return if (found) CheckStatus.Found else CheckStatus.NotFound
        }
    }

    override fun parse(text: String): List<SiteDefinition> {
        val root = Json.parseToJsonElement(text).jsonObject
        val engines = root["engines"] as? JsonObject
        return root.getValue("sites").jsonObject.mapNotNull { (name, raw) ->
            compile(Site(name, raw, raw.str("engine")?.let { engines?.get(it) }?.prop("site")))
        }
    }

    private fun compile(s: Site): SiteDefinition? {
        val url = s.url
        if (s.disabled || url == null || s.checkType == null) return null
        if (!s.type.isNullOrEmpty() && s.type != "username") return null // other identifier kinds
        if (!s.protocol.isNullOrEmpty()) return null                     // tor / i2p / dns gateways
        val form = s.headers["Content-Type"]?.contains("x-www-form-urlencoded") == true
        return SiteDefinition(
            engine = info.id,
            name = s.name,
            category = categoryFor(s.tags),
            nsfw = s.tags.any { it in nsfwTags },
            protection = s.protection,
            rank = s.rank,
            acceptsUsername = accepting(compile(s.regexCheck)),
            profileUrl = { u -> s.format(url, u) },
            buildRequest = { u ->
                ProbeRequest(
                    url = s.format(s.urlProbe ?: url, u),
                    method = s.method,
                    headers = s.headers,
                    body = s.payload?.let { if (form) formBody(it, u) else it.replacing("{username}", u).toString() },
                    bodyContentType = if (form) "application/x-www-form-urlencoded" else "application/json",
                    followRedirects = s.checkType != "response_url",
                )
            },
            evaluate = { r, _ -> s.check(r) },
        )
    }

    private fun formBody(payload: JsonObject, username: String) = payload.entries.joinToString("&") { (key, v) ->
        val value = if (v is JsonPrimitive) v.content else v.toString()
        percentEncode(key) + "=" + percentEncode(if (v.isString()) value.replace("{username}", username) else value)
    }

    /** Two-letter tags are countries (ru, de, us...); the first real tag is the category. */
    private fun categoryFor(tags: List<String>): String {
        val topics = tags.filter { it.length > 2 }
        return topics.firstOrNull { it != "forum" && it != "discussion" } ?: topics.firstOrNull() ?: "misc"
    }

    private companion object {
        val nsfwTags = setOf("porn", "erotic", "webcam")
        val duplicateSlashes = Regex("(?<!:)/+")

        // Merging an entry with its template. Not Site members, so a Site does not keep the parsed JSON alive.
        fun scalar(site: JsonElement, defaults: JsonElement?, key: String) = site.str(key) ?: defaults?.str(key)
        fun flag(site: JsonElement, defaults: JsonElement?, key: String) = site.prop(key).isTrue() || defaults?.prop(key).isTrue()
        fun list(site: JsonElement, defaults: JsonElement?, key: String) = site.strList(key) + defaults?.strList(key).orEmpty()
        fun dict(site: JsonElement, defaults: JsonElement?, key: String): Map<String, String> {
            val own = site.strDict(key).orEmpty()
            val shared = defaults?.strDict(key).orEmpty()
            if (own.isEmpty()) return shared
            return TreeMap<String, String>(String.CASE_INSENSITIVE_ORDER).apply { putAll(own); putAll(shared) }
        }
    }
}
