package io.github.naserelziadna.footprint.core.engines

import io.github.naserelziadna.footprint.core.CheckStatus
import io.github.naserelziadna.footprint.core.DataSource
import io.github.naserelziadna.footprint.core.ProbeRequest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/**
 * Linkook (https://github.com/JackJuly/linkook). Ported from scanner/site_scanner.py: request queryUrl (or
 * profileUrl), follow redirects; status outside 200-399 = not found; if notMatch strings exist, any of them
 * means not found (Match is then ignored); otherwise any Match string means found. Placeholder ^USER^.
 */
class LinkookEngine : DatasetEngine() {
    override val info = EngineInfo(
        id = "linkook",
        title = "Linkook",
        projectUrl = "https://github.com/JackJuly/linkook",
        license = "MIT",
        description = "64 well-known platforms with keyword rules.",
    )

    override val source = DataSource(
        "linkook",
        "https://raw.githubusercontent.com/JackJuly/linkook/HEAD/linkook/provider/provider.json",
        "linkook-provider.json",
    )

    override fun parse(text: String) =
        Json.parseToJsonElement(text).jsonObject.mapNotNull { (name, site) -> site(name, site) }

    private fun site(name: String, p: JsonElement): SiteDefinition? {
        val profile = p.str("profileUrl") ?: return null
        if (p.bool("isUserId")) return null
        val query = p.str("queryUrl") ?: profile
        val match = p.prop("keyword")?.strList("Match").orEmpty()
        val notMatch = p.prop("keyword")?.strList("notMatch").orEmpty()
        if (match.isEmpty() && notMatch.isEmpty()) return null
        val payload = p.prop("request_payload")?.takeIf { it !is JsonPrimitive }
        val method = (p.str("request_method") ?: if (payload != null) "POST" else "GET").uppercase()
        val headers = p.strDict("headers").orEmpty()
        return SiteDefinition(
            engine = info.id,
            name = name,
            category = "social",
            profileUrl = { u -> profile.replace(USER, u) },
            buildRequest = { u ->
                ProbeRequest(
                    url = query.replace(USER, u),
                    method = method,
                    body = payload?.replacing(USER, u)?.toString(),
                    headers = headers,
                    followRedirects = true,
                )
            },
            evaluate = { r, _ -> check(r.status, r.body, match, notMatch) },
        )
    }

    internal companion object {
        private const val USER = "^USER^"

        fun check(status: Int, body: String, match: List<String>, notMatch: List<String>): CheckStatus {
            val found = when {
                status !in 200..399 -> false
                notMatch.isNotEmpty() -> notMatch.none { it in body }
                match.isNotEmpty() -> match.any { it in body }
                else -> return CheckStatus.Unknown
            }
            return if (found) CheckStatus.Found else CheckStatus.NotFound
        }
    }
}
