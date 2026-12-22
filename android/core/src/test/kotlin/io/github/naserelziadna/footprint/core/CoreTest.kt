package io.github.naserelziadna.footprint.core

import io.github.naserelziadna.footprint.core.engines.*
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlin.test.*

private class StaticEngine(private val inner: DatasetEngine, private val json: String) : SiteEngine {
    override val info get() = inner.info
    override suspend fun load(store: DataStore) = inner.parse(json)
}

private val noStore = DataStore(File("unused")) { Settings() }

private fun run(
    engine: DatasetEngine, json: String, username: String, control: Boolean = true,
    options: SearchOptions = SearchOptions(), prober: Prober,
): Map<String, SiteResult> = runBlocking {
    SearchRunner(EngineRegistry(listOf(StaticEngine(engine, json))), noStore, Settings(verifyWithControl = control, concurrency = 4), prober)
        .run(username, options).filterIsInstance<SearchEvent.Checked>().toList().associate { it.result.site to it.result }
}

private fun page(request: ProbeRequest, status: Int, body: String) = ProbeResponse(status, body, request.url, 1)

private fun result(
    engine: String, site: String, status: CheckStatus,
    url: String = "https://${site.lowercase()}.test/u", profile: Map<String, String> = emptyMap(),
) = SiteResult(engine, site, url, status, profile = profile)

class UsernameTest {
    @Test fun `validation blocks url injection`() {
        assertTrue(Username.isValid("john.doe_99-x"))
        for (bad in listOf("", "a/b", "evil.com/?", "a b", "a#b", "a@b", "a:b", "a\n", "x".repeat(65))) assertFalse(Username.isValid(bad), bad)
        assertEquals("john", Username.normalize("  @john "))
        assertTrue(Username.isValid(Username.randomControl()))
    }

    @Test fun `site keys merge engine spellings`() {
        assertEquals("picuki", SiteKey.of("Picuki [TikTok]"))
        assertEquals(SiteKey.of("GitHub"), SiteKey.of("Github"))
        assertNotEquals(SiteKey.of("Discord (Invite)"), SiteKey.of("Discord"))
    }

    @Test fun `variations are valid and distinct`() {
        val v = Variations.of("john.doe")
        assertTrue(v.containsAll(listOf("johndoe", "john_doe", "doe.john", "jdoe")))
        assertFalse("john.doe" in v)
        assertTrue(v.all(Username::isValid))
        assertEquals(v.size, v.distinctBy { it.lowercase() }.size)
        assertEquals(emptyList(), Variations.of("..."))
    }
}

class SearchTest {
    private val wmn = """
    {"sites":[
      {"name":"Alpha","uri_check":"https://alpha.test/u/{account}","e_code":200,"e_string":"profile-card","m_code":404,"m_string":"Not Found","cat":"social"},
      {"name":"Beta","uri_check":"https://beta.test/api","uri_pretty":"https://beta.test/{account}","post_body":"{\"name\":\"{account}\"}",
       "headers":{"Content-Type":"application/json"},"e_code":200,"e_string":"\"id\":","m_code":200,"m_string":"null","cat":"coding"},
      {"name":"Gamma","uri_check":"https://{account}.gamma.test/","strip_bad_char":".","e_code":200,"e_string":"welcome","m_code":404,"m_string":"gone","cat":"social"},
      {"name":"Adult","uri_check":"https://adult.test/{account}","e_code":200,"e_string":"x","m_code":404,"m_string":"y","cat":"xx NSFW xx"},
      {"name":"Retired","uri_check":"https://old.test/{account}","e_code":200,"e_string":"x","m_code":404,"m_string":"y","cat":"misc","valid":false}
    ]}"""

    private val wmnProber = Prober { r ->
        when {
            r.url == "https://alpha.test/u/johndoe" -> page(r, 200, "<div class='profile-card'>")
            r.url.startsWith("https://alpha.test/u/") -> page(r, 404, "Not Found")
            r.url == "https://beta.test/api" -> page(r, 200, if ("johndoe" in r.body!!) "{\"id\": 1}" else "null")
            r.url == "https://johndoe.gamma.test/" -> page(r, 200, "welcome")
            else -> throw IOException("unreachable")
        }
    }

    @Test fun `detects found, post and stripped usernames`() {
        val r = run(WhatsMyNameEngine(), wmn, "johndoe", prober = wmnProber)
        assertEquals(setOf("Alpha", "Beta", "Gamma"), r.keys)
        assertTrue(r.values.all { it.status == CheckStatus.Found })
        assertEquals("https://beta.test/johndoe", r["Beta"]!!.url)
        val dotted = run(WhatsMyNameEngine(), wmn, "john.doe", prober = wmnProber)
        assertEquals(CheckStatus.Found, dotted["Gamma"]!!.status) // "." stripped
        assertEquals(CheckStatus.NotFound, dotted["Alpha"]!!.status)
    }

    @Test fun `filters nsfw and categories`() {
        assertEquals(setOf("Beta"), run(WhatsMyNameEngine(), wmn, "johndoe", options = SearchOptions(categories = setOf("coding")), prober = wmnProber).keys)
        val all = WhatsMyNameEngine().parse(wmn)
        assertEquals(4, SearchRunner.filter(all, SearchOptions(includeNsfw = true)).size)
        assertEquals(3, SearchRunner.filter(all, SearchOptions()).size)
    }

    @Test fun `network errors are reported, not thrown`() {
        val r = run(WhatsMyNameEngine(), wmn, "nobody") { throw IOException("unreachable") }
        assertEquals(3, r.size)
        assertTrue(r.values.all { it.status == CheckStatus.Error && it.detail == "unreachable" })
    }

    private val sherlock = """
    {"${'$'}schema":"data.schema.json",
     "Alpha":{"errorType":"status_code","url":"https://alpha.test/u/{}"},
     "Delta":{"errorType":"message","errorMsg":["No such user"],"url":"https://delta.test/{}"},
     "Epsilon":{"errorType":"status_code","regexCheck":"^[a-z]{2,5}$","url":"https://eps.test/{}"},
     "Zeta":{"errorType":"status_code","url":"https://zeta.test/{}","urlProbe":"https://api.zeta.test/","request_method":"POST","request_payload":{"variables":{"name":"{}"}}},
     "Omega":{"errorType":"message","errorMsg":"nope","url":"https://omega.test/{}"},
     "Codes":{"errorType":"status_code","errorCode":[200],"url":"https://codes.test/{}"}}"""

    private val sherlockProber = Prober { r ->
        when {
            r.url == "https://alpha.test/u/johndoe" -> page(r, 200, "hi")
            r.url.startsWith("https://alpha.test/") -> page(r, 404, "")
            r.url.startsWith("https://delta.test/") -> page(r, 200, "Sorry, No such user here")
            r.url == "https://api.zeta.test/" -> page(r, if ("\"johndoe\"" in r.body!!) 200 else 404, "{}")
            r.url.startsWith("https://omega.test/") -> page(r, 200, "anyone exists here")
            else -> page(r, 200, "")
        }
    }

    @Test fun `implements sherlock rules`() {
        val r = run(SherlockEngine(), sherlock, "johndoe", prober = sherlockProber)
        assertEquals(CheckStatus.Found, r["Alpha"]!!.status)
        assertEquals(CheckStatus.NotFound, r["Delta"]!!.status)
        assertEquals(CheckStatus.Invalid, r["Epsilon"]!!.status)
        assertEquals(CheckStatus.Found, r["Zeta"]!!.status)
        assertEquals("https://zeta.test/johndoe", r["Zeta"]!!.url)
        assertEquals(CheckStatus.NotFound, r["Codes"]!!.status)
    }

    @Test fun `control check downgrades catch-all sites`() {
        val r = run(SherlockEngine(), sherlock, "johndoe", prober = sherlockProber)["Omega"]!!
        assertEquals(CheckStatus.Unknown, r.status)
        assertContains(r.detail, "random username")
        assertEquals(CheckStatus.Found, run(SherlockEngine(), sherlock, "johndoe", control = false, prober = sherlockProber)["Omega"]!!.status)
    }

    @Test fun `top keeps the most popular sites`() {
        fun def(name: String, rank: Int?) = SiteDefinition("e", name, rank = rank, profileUrl = { it }, buildRequest = { ProbeRequest(it) }, evaluate = { _, _ -> CheckStatus.Found })
        val sites = listOf(def("a", null), def("b", 50), def("c", 3), def("d", null))
        assertEquals(listOf("c", "b", "a"), SearchRunner.top(sites, 3).map { it.name })
        assertEquals(4, SearchRunner.top(sites, 0).size)
    }

    @Test fun `bot protection pages are detected`() {
        assertNotNull(BotProtection.detect(ProbeResponse(200, "<title>Just a moment...</title>", "", 1)))
        assertNotNull(BotProtection.detect(ProbeResponse(429, "", "", 1)))
        assertNull(BotProtection.detect(ProbeResponse(200, "<title>John</title>", "", 1)))
    }

    @Test fun `profile extractor reads meta tags`() {
        val p = ProfileExtractor.fromHtml("""<meta property="og:title" content="John Doe (@john)"><meta content="Builder &amp; writer &#128512;" property="og:description">""")
        assertEquals(mapOf("name" to "John Doe (@john)", "bio" to "Builder & writer 😀"), p)
        assertTrue(ProfileExtractor.fromHtml("{\"json\":true}").isEmpty())
    }
}

class MergeAndReportTest {
    @Test fun `merges engines and scores confidence`() {
        val set = ResultSet()
        listOf(
            result("whatsmyname", "GitHub", CheckStatus.Found), result("sherlock", "Github", CheckStatus.Found),
            result("whatsmyname", "Lonely", CheckStatus.Found),
            result("whatsmyname", "Disputed", CheckStatus.Found), result("sherlock", "Disputed", CheckStatus.NotFound),
            result("sherlock", "Nope", CheckStatus.NotFound),
            result("maigret", "Rich", CheckStatus.Found, profile = mapOf("fullname" to "John")),
        ).forEach(set::add)
        assertEquals(4, set.count(CheckStatus.Found))
        assertEquals("GitHub", set.found[0].site)
        assertEquals(2, set.found[0].byEngine.size)
        val conf = set.found.associate { it.site to it.confidence }
        assertTrue(conf["GitHub"]!! > conf["Lonely"]!! && conf["Rich"]!! > conf["Lonely"]!! && conf["Disputed"]!! < conf["Lonely"]!!)
    }

    @Test fun `results merge by profile host`() {
        val set = ResultSet("john")
        set.add(result("whatsmyname", "Codewars", CheckStatus.Found, "https://www.codewars.com/users/john"))
        set.add(result("social-analyzer", "codewars.com", CheckStatus.Found, "https://codewars.com/users/john"))
        set.add(result("tookie", "john.tumblr.com", CheckStatus.Found, "https://john.tumblr.com/"))
        set.add(result("maigret", "tumblr", CheckStatus.Found, "https://www.tumblr.com/john"))
        assertEquals(listOf("codewars.com" to 2, "tumblr.com" to 2), set.sites.map { it.key to it.byEngine.size })
        assertEquals("Codewars", set.sites.first().site)
    }

    @Test fun `exports escape dangerous content`() {
        val report = SearchReport("john", results = listOf(
            result("x", "=cmd()", CheckStatus.Found), result("x", "<script>", CheckStatus.Found, "javascript:alert(1)")))
        assertContains(Reports.toCsv(report), "\"'=cmd()\"")
        val html = Reports.toHtml(report)
        assertFalse("<script>" in html || "href=\"javascript:" in html)
        assertContains(html, "&lt;script&gt;")
        assertContains(Reports.toJson(report), "\"found\"")
    }

    @Test fun `history round trips and reads desktop files`() {
        val dir = Files.createTempDirectory("fp-test").toFile()
        try {
            val store = HistoryStore(dir)
            val report = SearchReport("john_doe", results = listOf(result("x", "Site", CheckStatus.NotFound)))
            store.save(report)
            val entry = store.list().single()
            assertEquals("john_doe" to 0, entry.username to entry.found)
            assertEquals(report, store.load(entry))
            entry.file.writeText("""{"username":"john","startedUtc":"2026-01-02T03:04:05.1234567Z","elapsedSeconds":1.5,"engines":["x"],
                "results":[{"engine":"x","site":"S","url":"https://s.test","status":"not_found","httpStatus":404,"elapsedMs":null,"profile":{}}]}""")
            assertEquals(CheckStatus.NotFound, store.load(entry)!!.results.single().status)
            entry.file.writeText("broken")
            assertNull(store.load(entry))
            store.delete(entry)
            assertTrue(store.list().isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun `settings round trip and survive a broken file`() {
        val dir = Files.createTempDirectory("fp-test").toFile()
        try {
            val store = SettingsStore(dir)
            assertEquals(Settings(), store.load())
            store.save(Settings(concurrency = 7, proxy = "socks5://127.0.0.1:9050"))
            assertEquals(7, store.load().concurrency)
            File(dir, "settings.json").writeText("{oops")
            assertEquals(Settings(), store.load())
        } finally {
            dir.deleteRecursively()
        }
    }
}

class DataStoreTest {
    @Test fun `falls back to the old copy, never caches broken files`() = runBlocking {
        val dir = Files.createTempDirectory("fp-test").toFile()
        try {
            var answer: () -> String = { "{\"v\":1}" }
            val store = object : DataStore(dir, { Settings(dataMaxAgeHours = 0) }) {
                override fun download(url: String) = answer()
            }
            val source = DataSource("t", "https://t.test", "t.json")
            assertEquals("{\"v\":1}", store.get(source))
            answer = { "<html>" }
            assertEquals("{\"v\":1}", store.get(source))
            answer = { throw IOException("offline") }
            assertEquals("{\"v\":1}", store.get(source))
            assertFailsWith<IOException> { store.get(source, force = true) }
            assertEquals("{\"v\":1}", store.fileFor(source).readText())
        } finally {
            dir.deleteRecursively()
        }
    }
}

class CatalogTest {
    @Test fun `parses the embedded list`() {
        val entries = Catalog.annotate(Catalog.parse(Catalog.embedded()), EngineRegistry()).associateBy { it.name }
        assertTrue(entries.size > 40)
        val maigret = entries["Maigret"]!!
        assertEquals("Open source tools", maigret.section)
        assertEquals("pip install maigret", maigret.install)
        assertTrue(maigret.sites!! > 1000 && maigret.maintained)
        assertFalse(entries["nexfil"]!!.maintained)
        assertEquals("dataset:whatsmyname", entries["Blackbird"]!!.integration)
        assertNull(entries["Namechk"]!!.integration)
        assertTrue(entries["Snoop"]!!.isExcluded)
    }

    @Test fun `every open source tool is mapped to an existing engine`() {
        val registry = EngineRegistry()
        val tools = Catalog.annotate(Catalog.parse(Catalog.embedded()), registry).filter { it.section == "Open source tools" }
        for (t in tools) {
            val integration = assertNotNull(t.integration, t.name)
            if (EngineRegistry.isIntegrated(integration)) assertNotNull(registry[integration.substringAfter(':')], t.name)
        }
        assertEquals(tools.size - 2, tools.count { it.isIntegrated })
    }
}
