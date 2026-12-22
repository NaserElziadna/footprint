package io.github.naserelziadna.footprint.core

import java.io.IOException

data class CatalogEntry(
    val name: String,
    val url: String,
    val section: String,
    val summary: String,
    val details: List<String>,
    val sites: Int?,
    val install: String?,
    val maintained: Boolean,
    /** Strengths noted in the list. */
    val pros: Int = 0,
    /** How Footprint uses this tool, or null when it is not an open-source tool. */
    val integration: String? = null,
) {
    val isIntegrated get() = EngineRegistry.isIntegrated(integration)
    val isExcluded get() = integration != null && !isIntegrated
}

/** Parses the bundled snapshot of https://github.com/soxoj/osint-namecheckers-list (MIT, (c) soxoj). */
object Catalog {
    private val sections = setOf("Open source tools", "OSINT online tools", "Branding", "Toolkits", "Useful links")
    private val item = Regex("""^- \[([^\]]+)\]\(([^)]+)\)\s*(?:[—–-]\s*(.*))?$""")
    private val siteCount = Regex("""~?(\d[\d,]*)\+?\s+(?:sites|networks|platforms|social sites)""")
    private val installCmd = Regex("""`((?:pip|pipx|go|cargo|node|npm|docker)\b[^`]*)`""")
    private val unmaintained = Regex("no longer maintained|archived|no longer supported", RegexOption.IGNORE_CASE)
    private val mdLink = Regex("""\[([^\]]+)\]\([^)]+\)""")
    private val subItem = Regex("""^\s+- """)

    fun embedded(): String = resourceText("namecheckers.md")

    val source = DataSource(
        "namecheckers", "https://raw.githubusercontent.com/soxoj/osint-namecheckers-list/HEAD/README.md", "namecheckers-README.md",
    )

    /** The bundled list, or a fresher copy that was downloaded earlier. [refresh] downloads it now and throws when that fails. */
    suspend fun load(registry: EngineRegistry, store: DataStore, refresh: Boolean = false): List<CatalogEntry> {
        val text = if (refresh || store.lastUpdated(source) != null) {
            try {
                store.get(source, refresh)
            } catch (e: IOException) {
                if (refresh) throw e
                embedded()
            }
        } else embedded()
        return annotate(parse(text).ifEmpty { parse(embedded()) }, registry)
    }

    fun annotate(entries: List<CatalogEntry>, registry: EngineRegistry) = entries.map {
        if (it.section == "Open source tools") it.copy(integration = registry.integrationFor(it.name)) else it
    }

    fun parse(markdown: String): List<CatalogEntry> {
        class Raw(val name: String, val url: String, val section: String, val summary: String) {
            val details = mutableListOf<String>()
        }

        val raw = mutableListOf<Raw>()
        var section: String? = null
        for (line0 in markdown.lineSequence()) {
            val line = line0.trimEnd()
            if (line.startsWith("## ")) { section = line.drop(3).trim(); continue }
            val current = section?.takeIf { it in sections } ?: continue
            val m = item.find(line)
            if (m != null) raw += Raw(m.groupValues[1].trim(), m.groupValues[2].trim(), current, plain(m.groupValues[3]))
            else if (subItem.containsMatchIn(line)) raw.lastOrNull()?.details?.add(plain(line.trim().drop(2)))
        }
        return raw.map { e ->
            val text = (listOf(e.summary) + e.details).joinToString(" ")
            CatalogEntry(
                name = e.name,
                url = e.url,
                section = e.section,
                summary = e.summary,
                details = e.details,
                sites = siteCount.findAll(text).mapNotNull { it.groupValues[1].replace(",", "").toIntOrNull() }.maxOrNull(),
                install = installCmd.find(text)?.groupValues?.get(1),
                maintained = !unmaintained.containsMatchIn(text),
                pros = text.split("👍").size - 1,
            )
        }
    }

    private fun plain(s: String) = mdLink.replace(s, "$1").replace("**", "").trim()
}
