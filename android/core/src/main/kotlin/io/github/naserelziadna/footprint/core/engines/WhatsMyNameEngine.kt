package io.github.naserelziadna.footprint.core.engines

import io.github.naserelziadna.footprint.core.CheckStatus
import io.github.naserelziadna.footprint.core.DataSource
import io.github.naserelziadna.footprint.core.ProbeRequest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.jsonArray

/**
 * WhatsMyName (https://github.com/WebBreacher/WhatsMyName). Also the dataset behind Blackbird, Naminter,
 * recon-ng's profiler and others. Rules from the WhatsMyName format specification:
 * exists when status == e_code and e_string is in the body; missing when status == m_code and
 * m_string is in the body; anything else is unknown. Redirects are not followed.
 */
class WhatsMyNameEngine : DatasetEngine() {
    override val info = EngineInfo(
        id = "whatsmyname",
        title = "WhatsMyName",
        projectUrl = "https://github.com/WebBreacher/WhatsMyName",
        license = "CC BY-SA 4.0",
        description = "Community-maintained site checks with categories. Also powers Blackbird, Naminter and recon-ng.",
    )

    override val source = DataSource(
        "whatsmyname",
        "https://raw.githubusercontent.com/WebBreacher/WhatsMyName/HEAD/wmn-data.json",
        "wmn-data.json",
    )

    override fun parse(text: String): List<SiteDefinition> =
        Json.parseToJsonElement(text).prop("sites")!!.jsonArray.mapNotNull(::site)

    private fun site(site: JsonElement): SiteDefinition? {
        if (site.prop("valid").isFalse()) return null
        val check = site.str("uri_check") ?: return null
        val pretty = site.str("uri_pretty") ?: check
        val strip = site.str("strip_bad_char").orEmpty()
        val body = site.str("post_body")
        val headers = site.strDict("headers").orEmpty()
        val category = when (val cat = site.str("cat")) {
            "xx NSFW xx" -> "nsfw"
            null, "" -> "misc"
            else -> cat
        }
        val existsCode = site.int("e_code")
        val existsText = site.str("e_string").orEmpty()
        val missingCode = site.int("m_code")
        val missingText = site.str("m_string").orEmpty()
        return SiteDefinition(
            engine = info.id,
            name = site.str("name") ?: check,
            category = category,
            nsfw = category == "nsfw",
            protection = site.strList("protection"),
            mapUsername = if (strip.isEmpty()) null else { u -> u.filterNot { it in strip } },
            profileUrl = { u -> pretty.replace("{account}", u) },
            buildRequest = { u ->
                ProbeRequest(
                    url = check.replace("{account}", u),
                    method = if (body == null) "GET" else "POST",
                    body = body?.replace("{account}", u),
                    bodyContentType = headers["Content-Type"] ?: "application/x-www-form-urlencoded",
                    headers = headers,
                )
            },
            evaluate = { r, _ ->
                when {
                    r.status == existsCode && existsText in r.body -> CheckStatus.Found
                    r.status == missingCode && missingText in r.body -> CheckStatus.NotFound
                    else -> CheckStatus.Unknown
                }
            },
        )
    }
}
