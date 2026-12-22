package io.github.naserelziadna.footprint.core

import io.github.naserelziadna.footprint.core.engines.*
import java.io.IOException

/** All engines Footprint knows about, plus how each tool in the namecheckers list maps onto them. */
class EngineRegistry(engines: List<SiteEngine>? = null) {
    private val whatsMyName = WhatsMyNameEngine()

    /** Site key -> category from WhatsMyName, borrowed by engines without categories. */
    @Volatile private var categories: Map<String, String> = emptyMap()

    val engines: List<SiteEngine> = engines ?: listOf(
        // On by default: maintained databases with precise per-site rules.
        whatsMyName,
        SherlockEngine { categories[it] },
        MaigretEngine(),
        SocialAnalyzerEngine(),
        DetectDeeEngine(),
        LinkookEngine(),
        TookieEngine(),
        StalkieEngine(),
        SocialscanEngine(),
        // Opt-in: older snapshots and tools with one generic rule for every site.
        EnolaEngine(),
        NexfilEngine(),
        DownloadedListEngine.aliensEye(),
        DownloadedListEngine.sagemode(),
        DownloadedListEngine.thorndyke(),
        DownloadedListEngine.search4(),
        hardcoded("userrecon", "Userrecon", "https://github.com/wishihab/userrecon",
            "76 sites from the userrecon.sh bash script (not-found phrases and 404s)."),
        hardcoded("arina", "Arina-OSINT", "https://github.com/AlexC-ux/Arina-OSINT",
            "46 checks (strong on Russian services) ported from its checker registry."),
        hardcoded("nicknamefinder", "NicknameFinder", "https://github.com/restanse/NicknameFinder",
            "46 sites in social, video, games, forums and payments; found on HTTP 200."),
        hardcoded("gideon", "Gideon", "https://github.com/YouVBeenHacked/gideon",
            "44 sites from Gideon's nickname module; found on HTTP 200."),
        hardcoded("netizenship", "netizenship", "https://github.com/rahulrajpl/netizenship",
            "35 sites; found on a successful response, with a few page-text exceptions."),
        hardcoded("ghosttrack", "GhostTrack", "https://github.com/HunxByts/GhostTrack",
            "23 major platforms from GhostTrack's username tracker; found on HTTP 200."),
    )

    private fun hardcoded(id: String, title: String, url: String, description: String) =
        HardcodedListEngine(EngineInfo(id, title, url, "MIT", description, defaultEnabled = false))

    operator fun get(id: String): SiteEngine? = engines.firstOrNull { it.info.id == id }

    fun select(ids: Set<String>): List<SiteEngine> =
        if (ids.isEmpty()) engines.filter { it.info.defaultEnabled } else engines.filter { it.info.id in ids }

    /** Makes sure site categories are available before other engines borrow them. */
    suspend fun prepare(store: DataStore) {
        if (categories.isNotEmpty() || whatsMyName !in engines) return
        try {
            val map = HashMap<String, String>()
            for (s in whatsMyName.load(store)) map.putIfAbsent(SiteKey.of(s.name), s.category)
            categories = map
        } catch (_: IOException) {
            // No category data offline; engines fall back to "misc".
        }
    }

    fun integrationFor(tool: String): String? = toolIntegrations[tool.lowercase()]

    companion object {
        /**
         * Maps the tools from osint-namecheckers-list (by name) to the engine that reimplements them.
         * Tools that only reuse another tool's site database map to that engine.
         */
        private val toolIntegrations = mapOf(
            "Maigret" to "engine:maigret",
            "Sherlock" to "engine:sherlock",
            "Enola" to "engine:enola",
            "Snoop" to "not integrated: its database license forbids use without the author's consent",
            "Aliens Eye" to "engine:aliens-eye",
            "Blackbird" to "dataset:whatsmyname",
            "WhatsMyName" to "engine:whatsmyname",
            "Naminter" to "dataset:whatsmyname",
            "Linkook" to "engine:linkook",
            "social-analyzer" to "engine:social-analyzer",
            "nexfil" to "engine:nexfil",
            "DetectDee" to "engine:detectdee",
            "vesper" to "dataset:sherlock",
            "tookie-osint" to "engine:tookie",
            "Investigo" to "dataset:sherlock",
            "sagemode" to "engine:sagemode",
            "username_searcher" to "dataset:social-analyzer",
            "Arina-OSINT" to "engine:arina",
            "GhostTrack" to "engine:ghosttrack",
            "Userrecon" to "engine:userrecon",
            "NicknameFinder" to "engine:nicknamefinder",
            "netizenship" to "engine:netizenship",
            "Search4" to "engine:search4",
            "Stalkie" to "engine:stalkie",
            "Socialscan" to "engine:socialscan",
            "recon-ng" to "dataset:whatsmyname",
            "SocialPath" to "not integrated: needs personal API keys for its few platforms",
            "thorndyke" to "engine:thorndyke",
            "sherlock-go" to "dataset:sherlock",
            "Gideon" to "engine:gideon",
        ).mapKeys { it.key.lowercase() }

        /** True when the integration string means Footprint actually runs the tool's checks or data. */
        fun isIntegrated(integration: String?) = integration != null && !integration.startsWith("not integrated")
    }
}

internal fun resourceText(name: String): String =
    EngineRegistry::class.java.getResourceAsStream("/footprint/$name")!!.use { it.readBytes().decodeToString() }
