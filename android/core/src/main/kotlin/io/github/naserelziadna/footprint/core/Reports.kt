package io.github.naserelziadna.footprint.core

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File
import java.io.IOException
import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

internal object InstantSerializer : KSerializer<Instant> {
    override val descriptor = PrimitiveSerialDescriptor("Instant", PrimitiveKind.STRING)
    override fun serialize(encoder: Encoder, value: Instant) = encoder.encodeString(value.toString())
    override fun deserialize(decoder: Decoder): Instant = try {
        Instant.parse(decoder.decodeString())
    } catch (e: DateTimeException) {
        throw SerializationException("bad date", e)
    }
}

/** A finished (or stopped) search, as saved to history. The JSON format is the desktop app's. */
@Serializable
data class SearchReport(
    val username: String,
    @Serializable(InstantSerializer::class) val startedUtc: Instant = Instant.now(),
    val elapsedSeconds: Double = 0.0,
    val engines: List<String> = emptyList(),
    val results: List<SiteResult> = emptyList(),
) {
    fun toResultSet() = ResultSet(username).also { set -> results.forEach(set::add) }
}

object Reports {
    private const val CSS = """
:root{--bg:#fff;--fg:#1c1d1f;--mu:#6b6f76;--bd:#e3e3df;--ok:#2b8a3e;--okb:#e6f4ea;--ac:#3b5bdb}
@media (prefers-color-scheme:dark){:root{--bg:#131416;--fg:#e8e8e6;--mu:#9a9ea6;--bd:#2d2f33;--ok:#69db7c;--okb:#1d2f22;--ac:#748ffc}}
body{margin:0;background:var(--bg);color:var(--fg);font:15px/1.5 system-ui,sans-serif}
main{max-width:960px;margin:0 auto;padding:24px 16px}h1{margin:0 0 4px}a{color:var(--ac)}
.mu{color:var(--mu)}table{width:100%;border-collapse:collapse;margin-top:16px}
th,td{text-align:left;padding:8px;border-bottom:1px solid var(--bd);vertical-align:top}
th{font-size:12px;text-transform:uppercase;color:var(--mu)}td.u{word-break:break-all}
.b{display:inline-block;font-size:12px;border-radius:99px;padding:0 8px;background:var(--okb);color:var(--ok);margin:1px}
.p{font-size:13px;color:var(--mu)}
"""

    @Serializable
    private class FoundSite(
        val site: String, val url: String, val category: String, val confidence: Int,
        val engines: List<String>, val profile: Map<String, String>,
    )

    @Serializable
    private class JsonReport(
        val username: String,
        @Serializable(InstantSerializer::class) val startedUtc: Instant,
        val elapsedSeconds: Double,
        val engines: List<String>,
        val found: List<FoundSite>,
        val results: List<SiteResult>,
    )

    private fun foundBy(s: MergedSite) = s.byEngine.filterValues { it.status == CheckStatus.Found }.keys.toList()

    fun toJson(report: SearchReport): String {
        val found = report.toResultSet().found.map { FoundSite(it.site, it.url, it.category, it.confidence, foundBy(it), it.profile) }
        return AppJson.encodeToString(
            JsonReport.serializer(),
            JsonReport(report.username, report.startedUtc, report.elapsedSeconds, report.engines, found, report.results),
        )
    }

    fun toCsv(report: SearchReport): String {
        fun esc(value: String): String {
            val v = if (value.isNotEmpty() && value[0] in "=+-@\t\r") "'$value" else value // spreadsheet formula injection
            return "\"" + v.replace("\"", "\"\"") + "\""
        }
        val order = compareBy<MergedSite> { it.status }.thenByDescending { it.confidence }.thenBy { it.site }
        return buildString {
            append("site,url,category,status,confidence,engines\n")
            for (s in report.toResultSet().sites.sortedWith(order)) {
                val engines = s.byEngine.entries.joinToString(" ") { "${it.key}:${it.value.status.name.lowercase()}" }
                listOf(esc(s.site), esc(s.url), esc(s.category), esc(s.status.name), "${s.confidence}", esc(engines)).joinTo(this, ",", postfix = "\n")
            }
        }
    }

    /** A self-contained, printable HTML report of the found accounts. */
    fun toHtml(report: SearchReport): String {
        val h = Html::encode
        val set = report.toResultSet()
        val time = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault()).format(report.startedUtc)
        return buildString {
            append("<!doctype html><html lang=\"en\"><head><meta charset=\"utf-8\">")
            append("<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">")
            append("<title>Footprint report: ${h(report.username)}</title><style>$CSS</style></head><body><main>")
            append("<h1>${h(if (NameSearch.isName(report.username)) report.username else "@" + report.username)}</h1>")
            append("<div class=\"mu\">${set.count(CheckStatus.Found)} accounts found · ${set.sites.size} sites checked · ")
            append("$time · engines: ${h(report.engines.joinToString(", "))}</div>")
            append("<table><thead><tr><th>Site</th><th>Profile</th><th>Category</th><th>Confidence</th><th>Engines</th></tr></thead><tbody>\n")
            for (s in set.found) {
                val href = if (isWebUrl(s.url)) h(s.url) else "#"
                val profile = s.profile.entries.take(6).joinToString(" · ") { "<b>${h(it.key)}</b> ${h(it.value)}" }
                append("<tr><td>${h(s.site)}</td><td class=\"u\"><a href=\"$href\" rel=\"noopener noreferrer\">${h(s.url)}</a>")
                if (profile.isNotEmpty()) append("<div class=\"p\">$profile</div>")
                append("</td><td>${h(s.category)}</td><td>${s.confidence}%</td><td>")
                foundBy(s).forEach { append("<span class=\"b\">${h(it)}</span>") }
                append("</td></tr>\n")
            }
            append("</tbody></table><p class=\"mu\">Generated by Footprint. A \"found\" result means the site's response matched ")
            append("the account-exists pattern; it does not prove identity.</p></main></body></html>")
        }
    }

    /** Links from site data are opened only when they are http(s). */
    fun isWebUrl(url: String) = url.toHttpUrlOrNull() != null
}

/** Saves searches as JSON files under the data directory. */
class HistoryStore(dataDir: File) {
    private val dir = File(dataDir, "history")

    data class Entry(val file: File, val username: String, val started: Instant, val found: Int)

    fun save(report: SearchReport): Entry {
        dir.mkdirs()
        val found = report.toResultSet().count(CheckStatus.Found)
        // The summary lives in the file name so listing history never has to parse the reports.
        val file = File(dir, "${stamp.format(report.startedUtc)}_${found}_${unsafe.replace(report.username, " ").take(50)}.json")
        file.writeText(AppJson.encodeToString(SearchReport.serializer(), report))
        return Entry(file, report.username, report.startedUtc, found)
    }

    fun list(): List<Entry> =
        dir.listFiles { f -> f.extension == "json" }.orEmpty().mapNotNull(::describe).sortedByDescending { it.started }

    private fun describe(file: File): Entry? {
        val parts = file.nameWithoutExtension.split('_', limit = 3)
        if (parts.size != 3) return null
        val found = parts[1].toIntOrNull() ?: return null
        val started = try {
            LocalDateTime.parse(parts[0], stamp).toInstant(ZoneOffset.UTC)
        } catch (_: DateTimeException) {
            return null
        }
        return Entry(file, parts[2], started, found)
    }

    fun load(entry: Entry): SearchReport? = try {
        AppJson.decodeFromString(SearchReport.serializer(), entry.file.readText())
    } catch (_: IOException) {
        null
    } catch (_: SerializationException) {
        null
    }

    fun delete(entry: Entry) {
        entry.file.delete()
    }

    private companion object {
        /** A person's name can contain anything, unlike a username. */
        val unsafe = Regex("""[/\\\\:*?"<>|\p{Cntrl}]""")
        val stamp: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneOffset.UTC)
    }
}
