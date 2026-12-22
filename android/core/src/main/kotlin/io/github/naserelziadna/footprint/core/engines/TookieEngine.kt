package io.github.naserelziadna.footprint.core.engines

import io.github.naserelziadna.footprint.core.CheckStatus
import io.github.naserelziadna.footprint.core.DataSource
import io.github.naserelziadna.footprint.core.ProbeRequest
import io.github.naserelziadna.footprint.core.ProbeResponse
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray

/**
 * tookie-osint (https://github.com/Alfredredbird/tookie-osint). Ported from modules/modules.py: GET site+username,
 * follow redirects; found when the status is 200-399, the username survives in the final URL and the site's
 * errorMessage is absent (case-insensitive). tookie's dummy-username comparison is covered by Footprint's
 * control check.
 */
class TookieEngine : DatasetEngine() {
    override val info = EngineInfo(
        id = "tookie",
        title = "tookie-osint",
        projectUrl = "https://github.com/Alfredredbird/tookie-osint",
        license = "GPL-3.0",
        description = "~260 sites with not-found messages and redirect checks.",
    )

    override val source = DataSource(
        "tookie",
        "https://raw.githubusercontent.com/Alfredredbird/tookie-osint/HEAD/sites/sites.json",
        "tookie-sites.json",
    )

    override fun parse(text: String) = Json.parseToJsonElement(text).jsonArray.mapNotNull { e ->
        val prefix = e.str("site") ?: return@mapNotNull null
        val error = e.str("errorMessage")
        val nsfw = e.bool("nsfw")
        SiteDefinition(
            engine = info.id,
            name = siteHost(prefix) ?: prefix,
            category = if (nsfw) "nsfw" else "misc",
            nsfw = nsfw,
            profileUrl = { u -> prefix + u },
            buildRequest = { u -> ProbeRequest(prefix + u, followRedirects = true) },
            evaluate = { r, u -> check(r, u, error) },
        )
    }

    internal companion object {
        fun check(r: ProbeResponse, username: String, error: String?): CheckStatus {
            val hasError = !error.isNullOrBlank() && error != "none" && error != "no error message defined"
            val found = r.status in 200..399 &&
                r.finalUrl.substringBefore('#').contains(username, ignoreCase = true) &&
                !(hasError && r.body.contains(error!!, ignoreCase = true))
            return if (found) CheckStatus.Found else CheckStatus.NotFound
        }
    }
}
