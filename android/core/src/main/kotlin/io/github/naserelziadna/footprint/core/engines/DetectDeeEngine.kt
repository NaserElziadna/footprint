package io.github.naserelziadna.footprint.core.engines

import io.github.naserelziadna.footprint.core.CheckStatus
import io.github.naserelziadna.footprint.core.DataSource
import io.github.naserelziadna.footprint.core.ProbeRequest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.jsonObject

/**
 * DetectDee (https://github.com/piaolin/DetectDee). Ported from cmd/detect.go: the first "username" detect
 * entry decides; found when the status matches statusCode (if set), existRegex matches (if set) and
 * nonExistRegex does not. A body means POST. Redirects are followed. Placeholder is %s.
 */
class DetectDeeEngine : DatasetEngine() {
    override val info = EngineInfo(
        id = "detectdee",
        title = "DetectDee",
        projectUrl = "https://github.com/piaolin/DetectDee",
        license = "MIT",
        description = "~380 sites (social, security, developer) with status and regex rules.",
    )

    override val source = DataSource(
        "detectdee",
        "https://raw.githubusercontent.com/piaolin/DetectDee/HEAD/data.json",
        "detectdee-data.json",
        repair = ::repair,
    )

    override fun parse(text: String) =
        Json.parseToJsonElement(repair(text)).jsonObject.mapNotNull { (name, site) -> site(name, site) }

    private fun site(name: String, site: JsonElement): SiteDefinition? {
        val detect = (site.prop("detect") as? JsonArray)?.firstOrNull() ?: return null
        if (detect.prop("status").isFalse()) return null // disabled
        if ("username" !in detect.str("type").orEmpty() || detect.str("search") != null) return null
        val url = detect.str("url") ?: return null
        val userPage = detect.str("userPage") ?: url
        val statusCode = detect.str("statusCode")
        val exist = compile(detect.str("existRegex"))
        val nonExist = compile(detect.str("nonExistRegex"))
        val body = detect.str("body")
        val headers = (detect.strDict("header") ?: detect.strDict("headers")).orEmpty()
        val nsfw = site.bool("isNSFW")
        return SiteDefinition(
            engine = info.id,
            name = name,
            category = if (nsfw) "nsfw" else when (val type = (site.str("type") ?: "misc").lowercase()) {
                "social", "socail" -> "social"
                "programmer" -> "coding"
                "cybersecurity" -> "tech"
                else -> type
            },
            nsfw = nsfw,
            acceptsUsername = accepting(compile(site.str("nameCheck"))),
            profileUrl = { u -> userPage.replace("%s", u) },
            buildRequest = { u ->
                ProbeRequest(
                    url = url.replace("%s", u),
                    method = if (body == null) "GET" else "POST",
                    body = body?.replace("%s", u),
                    bodyContentType = headers["Content-Type"] ?: "application/x-www-form-urlencoded",
                    headers = headers,
                    followRedirects = true,
                )
            },
            evaluate = { r, _ ->
                val found = (statusCode == null || "${r.status}" == statusCode) &&
                    (exist == null || exist.containsMatchIn(r.body)) &&
                    (nonExist == null || !nonExist.containsMatchIn(r.body))
                if (found) CheckStatus.Found else CheckStatus.NotFound
            },
        )
    }

    private companion object {
        val escapes = Regex("""\\(["\\/bfnrtu])|\\(.)""")

        /** data.json contains escapes such as "\%" that strict JSON parsers reject; doubles those backslashes. */
        fun repair(json: String) = escapes.replace(json) { m ->
            if (m.groups[1] != null) m.value else "\\\\" + m.groupValues[2]
        }
    }
}
