package io.github.naserelziadna.footprint.core.engines

import io.github.naserelziadna.footprint.core.CheckStatus
import io.github.naserelziadna.footprint.core.DataSource
import io.github.naserelziadna.footprint.core.ProbeRequest
import io.github.naserelziadna.footprint.core.ProbeResponse
import io.github.naserelziadna.footprint.core.SiteKey
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonObject

/**
 * Sherlock (https://github.com/sherlock-project/sherlock). Also the dataset behind Investigo, vesper and sherlock-go.
 * Implements Sherlock's detection methods:
 *  - status_code: 2xx means the account exists (errorCode lists extra "missing" codes)
 *  - message: missing if any errorMsg appears in the body (redirects are followed)
 *  - response_url: redirects are not followed; 2xx means the account exists
 *
 * @param categoryLookup Sherlock has no categories; this maps a site key to a category from another dataset.
 */
class SherlockEngine(private val categoryLookup: (String) -> String? = { null }) : DatasetEngine() {
    override val info = EngineInfo(
        id = "sherlock",
        title = "Sherlock",
        projectUrl = "https://github.com/sherlock-project/sherlock",
        license = "MIT",
        description = "The original username hunter. Also the dataset behind Investigo, vesper and sherlock-go.",
    )

    override val source = DataSource(
        "sherlock",
        "https://raw.githubusercontent.com/sherlock-project/sherlock/HEAD/sherlock_project/resources/data.json",
        "sherlock-data.json",
    )

    override fun parse(text: String) = Json.parseToJsonElement(text).jsonObject.mapNotNull { (name, site) ->
        val types = site.strList("errorType")
        val payload = site.payload("request_payload")
        sherlockSite(
            engine = info.id,
            name = name,
            site = site,
            category = { categoryLookup(SiteKey.of(name)) ?: "misc" },
            method = site.str("request_method") ?: if (payload != null) "POST" else "GET",
            follow = "response_url" !in types,
            evaluate = rule(site),
        )
    }

    internal companion object {
        fun rule(site: JsonElement): (ProbeResponse) -> CheckStatus {
            val types = site.strList("errorType")
            val messages = site.strList("errorMsg")
            val codes = site.intList("errorCode")
            return fun(r: ProbeResponse): CheckStatus {
                if (types.isEmpty()) return CheckStatus.Unknown
                if ("message" in types) {
                    if (messages.any { it in r.body }) return CheckStatus.NotFound
                    // Error pages and bot challenges (e.g. AWS WAF answers 202) are not profiles.
                    if (!is2xx(r.status) || r.status == 202) return CheckStatus.Unknown
                }
                if ("status_code" in types && (r.status in codes || !is2xx(r.status))) return CheckStatus.NotFound
                if ("response_url" in types && !is2xx(r.status)) return CheckStatus.NotFound
                return CheckStatus.Found
            }
        }
    }
}

/**
 * Enola (https://github.com/TheYahya/enola), a Go hunter with its own Sherlock-format snapshot. Ported from
 * enola.go: redirects are followed; status_code: errorCode = missing, else found iff 200; message: found iff no
 * errorMsg in the body; response_url: found iff the final URL does not start with errorUrl (or status 200).
 */
class EnolaEngine : DatasetEngine() {
    override val info = EngineInfo(
        id = "enola",
        title = "Enola",
        projectUrl = "https://github.com/TheYahya/enola",
        license = "MIT",
        description = "Sherlock-format database with Enola's own rule variations (redirect-aware).",
        defaultEnabled = false,
    )

    override val source =
        DataSource("enola", "https://raw.githubusercontent.com/TheYahya/enola/HEAD/data.json", "enola-data.json")

    override fun parse(text: String) = Json.parseToJsonElement(text).jsonObject.mapNotNull { (name, site) ->
        sherlockSite(
            engine = info.id,
            name = name,
            site = site,
            category = { "misc" },
            method = site.str("request_method") ?: "GET",
            follow = true,
            evaluate = rule(site),
        )
    }

    internal companion object {
        fun rule(site: JsonElement): (ProbeResponse) -> CheckStatus {
            val messages = site.strList("errorMsg")
            val codes = site.intList("errorCode")
            val errorUrl = site.str("errorUrl")
            return when (site.strList("errorType").firstOrNull()) {
                "status_code" -> { r -> if (r.status == 200 && 200 !in codes) CheckStatus.Found else CheckStatus.NotFound }
                "message" -> { r ->
                    when {
                        messages.any { it in r.body } -> CheckStatus.NotFound
                        is2xx(r.status) -> CheckStatus.Found
                        else -> CheckStatus.Unknown
                    }
                }
                "response_url" -> { r ->
                    val found = if (errorUrl.isNullOrEmpty()) r.status == 200 else !r.finalUrl.startsWith(errorUrl)
                    if (found) CheckStatus.Found else CheckStatus.NotFound
                }
                else -> { _ -> CheckStatus.Unknown }
            }
        }
    }
}

internal fun JsonElement.payload(name: String): JsonElement? = prop(name)?.takeIf { it !is JsonNull }

/** Compiles an entry in Sherlock's data.json format; null for entries that are not sites ("$schema"). */
private fun sherlockSite(
    engine: String,
    name: String,
    site: JsonElement,
    category: () -> String,
    method: String,
    follow: Boolean,
    evaluate: (ProbeResponse) -> CheckStatus,
): SiteDefinition? {
    val url = site.str("url") ?: return null
    val probe = site.str("urlProbe") ?: url
    val payload = site.payload("request_payload")
    val headers = site.strDict("headers").orEmpty()
    val nsfw = site.bool("isNSFW")
    return SiteDefinition(
        engine = engine,
        name = name,
        category = if (nsfw) "nsfw" else category(),
        nsfw = nsfw,
        acceptsUsername = accepting(compile(site.str("regexCheck"))),
        profileUrl = { u -> url.replace("{}", u) },
        buildRequest = { u ->
            ProbeRequest(
                url = probe.replace("{}", u),
                method = method.uppercase(),
                body = payload?.replacing("{}", u)?.toString(),
                headers = headers,
                followRedirects = follow,
            )
        },
        evaluate = { r, _ -> evaluate(r) },
    )
}
