package io.github.naserelziadna.footprint.core.engines

import io.github.naserelziadna.footprint.core.CheckStatus
import io.github.naserelziadna.footprint.core.DataSource
import io.github.naserelziadna.footprint.core.ProbeRequest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.jsonArray

/**
 * social-analyzer (https://github.com/qeeqbox/social-analyzer). Ported from its "fast" mode
 * (app.py SocialAnalyzer.fetch_url): only "normal" detections count; each detection passes when
 * "string is in the page (case-insensitive)" equals its "return" value. 100% passing = found
 * (social-analyzer's default "good" filter), 0% = not found, anything between = unknown ("maybe").
 */
class SocialAnalyzerEngine : DatasetEngine() {
    override val info = EngineInfo(
        id = "social-analyzer",
        title = "social-analyzer",
        projectUrl = "https://github.com/qeeqbox/social-analyzer",
        license = "AGPL-3.0",
        description = "~1,000 sites with multi-signal detections; only 100% matches count as found. Also the list behind username_searcher.",
    )

    override val source = DataSource(
        "social-analyzer",
        "https://raw.githubusercontent.com/qeeqbox/social-analyzer/HEAD/data/sites.json",
        "social-analyzer-sites.json",
    )

    private class Detection(val expect: Boolean, val text: String)

    override fun parse(text: String): List<SiteDefinition> {
        val root = Json.parseToJsonElement(text)
        val shared = HashMap<String, List<Detection>>()
        for (g in (root.prop("shared_detections") as? JsonArray).orEmpty()) {
            shared[g.str("name") ?: continue] = normal(g.prop("detections") ?: continue, emptyMap())
        }
        return root.prop("websites_entries")!!.jsonArray.mapNotNull { site(it, shared) }
    }

    private fun site(e: JsonElement, shared: Map<String, List<Detection>>): SiteDefinition? {
        val url = e.str("url")?.takeIf { USER in it } ?: return null
        val detections = normal(e.prop("detections"), shared)
        if (detections.isEmpty()) return null // nothing to decide with (special JS checks only)
        val nsfw = e.str("nsfw") == "true"
        return SiteDefinition(
            engine = info.id,
            name = siteHost(url.replace(USER, "x")) ?: url,
            category = if (nsfw) "nsfw" else category(e.str("type")),
            nsfw = nsfw,
            rank = e.int("global_rank")?.takeIf { it > 0 },
            profileUrl = { u -> url.replace(USER, u) },
            buildRequest = { u -> ProbeRequest(url.replace(USER, u), followRedirects = true) },
            evaluate = { r, u -> check(detections, r.body, u) },
        )
    }

    private fun check(detections: List<Detection>, body: String, username: String): CheckStatus {
        val lower = body.lowercase()
        return when (detections.count { (it.text.replace(USER, username).lowercase() in lower) == it.expect }) {
            detections.size -> CheckStatus.Found
            0 -> CheckStatus.NotFound
            else -> CheckStatus.Unknown
        }
    }

    private fun normal(detections: JsonElement?, shared: Map<String, List<Detection>>): List<Detection> =
        (detections as? JsonArray).orEmpty().flatMap { d ->
            when (d.str("type")) {
                "normal" -> d.str("string")?.takeIf { it.isNotEmpty() }?.let { listOf(Detection(d.str("return") == "true", it)) }
                "shared" -> shared[d.str("name")]
                else -> null
            }.orEmpty()
        }

    private fun category(type: String?): String {
        val t = type?.lowercase().orEmpty()
        return categories.firstOrNull { (words, _) -> words.any { it in t } }?.second ?: "misc"
    }

    private companion object {
        const val USER = "{username}"
        val categories = listOf(
            listOf("social network") to "social",
            listOf("programming", "developer") to "coding",
            listOf("games", "gaming") to "gaming",
            listOf("music") to "music",
            listOf("video", "tv ", "movies") to "video",
            listOf("news") to "news",
            listOf("art", "design", "photo") to "art",
            listOf("finance", "crypto") to "finance",
            listOf("shopping", "marketplace") to "shopping",
            listOf("adult") to "nsfw",
            listOf("computers", "technology") to "tech",
            listOf("forum", "community") to "social",
        )
    }
}
