package io.github.naserelziadna.footprint.core.engines

import io.github.naserelziadna.footprint.core.CheckStatus
import io.github.naserelziadna.footprint.core.DataSource
import io.github.naserelziadna.footprint.core.ProbeRequest
import io.github.naserelziadna.footprint.core.ProbeResponse
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * nexfil (https://github.com/thewhiteh4t/nexfil). Ported from cli.py and its test modules:
 * default/url/subdomain: status in {200,301,302,405,418} after redirects (url: not the site root;
 * subdomain: no redirect away); method: not 404; string: data absent from the body (no redirects);
 * redirect: no Location header, or Location equals the profile URL; api: JSON with results/users/username;
 * alt: alternative URL answers 200. "headless" (Selenium) checks are skipped.
 */
class NexfilEngine : DatasetEngine() {
    override val info = EngineInfo(
        id = "nexfil",
        title = "nexfil",
        projectUrl = "https://github.com/thewhiteh4t/nexfil",
        license = "MIT",
        description = "~310 sites with lightweight status, redirect and API checks.",
        defaultEnabled = false,
    )

    override val source = DataSource(
        "nexfil",
        "https://raw.githubusercontent.com/thewhiteh4t/nexfil/HEAD/src/nexfil/url_store.json",
        "nexfil-url_store.json",
    )

    override fun parse(text: String) = Json.parseToJsonElement(text).jsonArray.mapNotNull(::site)

    private fun site(e: JsonElement): SiteDefinition? {
        val url = e.str("url") ?: return null
        val test = e.str("test")
        if (test == "headless") return null
        val data = e.str("data")
        val profile = { u: String -> url.replace("{}", u) }
        return SiteDefinition(
            engine = info.id,
            name = siteHost(url.replace("{}", "x")) ?: url,
            profileUrl = profile,
            buildRequest = { u ->
                when {
                    test == "string" || test == "redirect" -> ProbeRequest(profile(u))
                    (test == "api" || test == "alt") && data != null ->
                        ProbeRequest(data.replace("{}", u), followRedirects = test == "api")
                    test == "method" -> ProbeRequest(profile(u), followRedirects = true)
                    else -> ProbeRequest(profile(u), method = "HEAD", followRedirects = true)
                }
            },
            evaluate = { r, u -> check(test, data, profile(u), r) },
        )
    }

    private fun check(test: String?, data: String?, profile: String, r: ProbeResponse): CheckStatus {
        val found = when (test) {
            "string" -> when {
                r.status == 404 -> false
                r.status !in stringCodes -> return CheckStatus.Unknown
                else -> data == null || data !in r.body
            }
            "redirect" -> r.location == null || r.location == profile
            "api" -> if (r.status == 404) false else return apiHasUser(r.body)
            "alt" -> r.status == 200
            "method" -> r.status != 404
            "url" -> when {
                r.status == 404 || isSiteRoot(r.finalUrl) -> false
                r.status in codes -> true
                else -> return CheckStatus.Unknown
            }
            "subdomain" -> r.status in codes && r.finalUrl.trimEnd('/') == profile.trimEnd('/')
            else -> when (r.status) {
                in codes -> true
                404 -> false
                else -> return CheckStatus.Unknown
            }
        }
        return if (found) CheckStatus.Found else CheckStatus.NotFound
    }

    private fun isSiteRoot(url: String): Boolean {
        val u = url.toHttpUrlOrNull() ?: return false
        return u.encodedPath == "/" && u.query.isNullOrEmpty()
    }

    private fun apiHasUser(body: String): CheckStatus {
        val root = parseOrNull(body) ?: return CheckStatus.Unknown
        val present = listOf("results", "users", "username").any { key ->
            when (val v = root.prop(key)) {
                null, JsonNull -> false
                is JsonArray -> v.isNotEmpty()
                is JsonObject -> v.isNotEmpty()
                is JsonPrimitive -> if (v.isString) v.content.isNotEmpty() else v.content != "false"
            }
        }
        return if (present) CheckStatus.Found else CheckStatus.NotFound
    }

    private companion object {
        val codes = setOf(200, 301, 302, 405, 418)
        val stringCodes = setOf(200, 400, 405, 410, 418, 500, 503)
    }
}
