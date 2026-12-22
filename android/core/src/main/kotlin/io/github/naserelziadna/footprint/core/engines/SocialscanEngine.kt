package io.github.naserelziadna.footprint.core.engines

import io.github.naserelziadna.footprint.core.CheckStatus
import io.github.naserelziadna.footprint.core.DataStore
import io.github.naserelziadna.footprint.core.ProbeRequest
import io.github.naserelziadna.footprint.core.ProbeResponse
import kotlinx.serialization.json.JsonObject

/**
 * Socialscan (https://github.com/iojw/socialscan) asks sign-up APIs whether a username is taken, which avoids
 * profile-page guessing entirely. Ported from socialscan/platforms.py for the endpoints that need no session
 * token: GitLab (users/{u}/exists) and Reddit (api/check_username.json). Non-JSON answers (blocks) are "unknown".
 */
class SocialscanEngine : SiteEngine {
    override val info = EngineInfo(
        id = "socialscan",
        title = "Socialscan",
        projectUrl = "https://github.com/iojw/socialscan",
        license = "MPL-2.0",
        description = "Asks sign-up APIs (GitLab, Reddit) whether the username is taken: exact answers, no page guessing.",
    )

    private val gitLabName = Regex("""[a-zA-Z0-9_.][a-zA-Z0-9_\-.]*[a-zA-Z0-9_\-]|[a-zA-Z0-9_]""")

    private val sites = listOf(
        SiteDefinition(
            engine = info.id,
            name = "GitLab",
            category = "coding",
            acceptsUsername = gitLabName::matches,
            profileUrl = { "https://gitlab.com/$it" },
            buildRequest = {
                ProbeRequest(
                    "https://gitlab.com/users/${percentEncode(it)}/exists",
                    headers = mapOf("X-Requested-With" to "XMLHttpRequest", "Accept" to "application/json"),
                )
            },
            evaluate = { r, _ -> gitLab(r) },
        ),
        SiteDefinition(
            engine = info.id,
            name = "Reddit",
            category = "social",
            profileUrl = { "https://www.reddit.com/user/$it" },
            buildRequest = {
                ProbeRequest(
                    "https://www.reddit.com/api/check_username.json",
                    method = "POST",
                    body = "user=" + percentEncode(it),
                    bodyContentType = "application/x-www-form-urlencoded",
                )
            },
            evaluate = { r, _ -> reddit(r) },
        ),
    )

    override suspend fun load(store: DataStore) = sites

    internal companion object {
        private fun json(r: ProbeResponse) = parseOrNull(r.body) as? JsonObject

        fun gitLab(r: ProbeResponse): CheckStatus {
            if (r.status == 401) return CheckStatus.Found
            val exists = json(r)?.get("exists") ?: return CheckStatus.Unknown
            return if (exists.isTrue()) CheckStatus.Found else CheckStatus.NotFound
        }

        fun reddit(r: ProbeResponse): CheckStatus {
            val json = json(r) ?: return CheckStatus.Unknown
            if ("error" in json) return CheckStatus.Unknown
            val answer = json["json"]?.toString()?.lowercase() ?: return CheckStatus.NotFound // {} = available
            val taken = "already taken" in answer || "taken by a deleted account" in answer
            return if (taken) CheckStatus.Found else CheckStatus.Invalid
        }
    }
}
