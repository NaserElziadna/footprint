package io.github.naserelziadna.footprint.core.engines

import io.github.naserelziadna.footprint.core.CheckStatus
import io.github.naserelziadna.footprint.core.DataSource
import io.github.naserelziadna.footprint.core.Html
import io.github.naserelziadna.footprint.core.ProbeRequest
import io.github.naserelziadna.footprint.core.ProbeResponse
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.jsonArray

/**
 * Stalkie (https://github.com/ashendilantha/stalkie). Ported from checker/checker.go: login walls are errors;
 * scripts are stripped and text normalised; status_code: 200 scores 40 (errorCode = not found); message:
 * errorMsg absent scores 40 (present = not found); titleContains in the title +35; username at least twice +15;
 * plus the site's weight. Found when the score reaches 50.
 */
class StalkieEngine : DatasetEngine() {
    override val info = EngineInfo(
        id = "stalkie",
        title = "Stalkie",
        projectUrl = "https://github.com/ashendilantha/stalkie",
        license = "MIT",
        description = "13 major platforms with multi-signal confidence scoring.",
    )

    override val source = DataSource(
        "stalkie",
        "https://raw.githubusercontent.com/ashendilantha/stalkie/HEAD/sites.json",
        "stalkie-sites.json",
    )

    override fun parse(text: String) = Json.parseToJsonElement(text).jsonArray.mapNotNull { site ->
        val url = site.str("url") ?: return@mapNotNull null
        SiteDefinition(
            engine = info.id,
            name = site.str("name") ?: url,
            category = "social",
            profileUrl = { u -> url.replace("{}", u) },
            buildRequest = { u ->
                ProbeRequest(
                    url.replace("{}", u),
                    headers = mapOf("Accept" to "text/html,application/xhtml+xml"),
                    followRedirects = true,
                )
            },
            evaluate = { r, u -> check(site, r, u) },
        )
    }

    internal companion object {
        private val loginWalls =
            listOf("log in to instagram", "authwall", "you must be logged in", "sign in to continue", "login to continue")
        private val genericMissing =
            listOf("page not found", "profile not found", "this page doesn't exist", "account doesn't exist", "user not found")
        private val scripts = Regex("""<script\b[^>]*>[\s\S]*?</script>""", RegexOption.IGNORE_CASE)
        private val spaces = Regex("""\s+""")

        private fun normalize(s: String) = spaces.replace(
            Html.decode(s).lowercase()
                .replace('’', '\'').replace('‘', '\'').replace('“', '"').replace('”', '"').replace('\u00A0', ' '),
            " ",
        )

        fun check(site: JsonElement, r: ProbeResponse, username: String): CheckStatus {
            val body = r.body.take(65536)
            val clean = normalize(scripts.replace(body, " "))
            if (loginWalls.any { it in clean }) return CheckStatus.Unknown
            val errorMsg = site.str("errorMsg").orEmpty()
            val missing = if (errorMsg.isEmpty()) genericMissing.any { it in clean } else normalize(errorMsg) in clean
            if (missing) return CheckStatus.NotFound

            var score = site.int("weight") ?: 0
            if (site.str("errorType") == "status_code") {
                if (site.int("errorCode") == r.status) return CheckStatus.NotFound
                if (r.status == 200) score += 40
            } else if (errorMsg.isNotEmpty()) {
                score += 40
            }
            val expectedTitle = site.str("titleContains").orEmpty()
            if (expectedTitle.isNotEmpty() && normalize(expectedTitle.replace("{}", username)) in normalize(titleOf(body))) score += 35
            val user = username.lowercase()
            val first = clean.indexOf(user)
            if (first >= 0 && clean.indexOf(user, first + 1) >= 0) score += 15
            return if (score >= 50) CheckStatus.Found else CheckStatus.NotFound
        }
    }
}
