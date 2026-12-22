package io.github.naserelziadna.footprint.core

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

class ImageSearchTest {
    private val jpeg = byteArrayOf(-1, -40, 0, 13, 10, 127)

    private val yandexPage = "<div data-state=\"" + Html.encode(
        """{"initialState":{"cbirTags":{"tags":[{"text":"mona lisa"}]},
        "cbirOtherSizes":{"items":{"large_dups":[{"text":"3355×5000","url":"https://a.example/big.jpg"}]}},
        "cbirSites":{"sites":[{"title":"A page","description":"About it","url":"https://b.example/p?id=1&utm_source=yandexsmartcamera","thumb":{"url":"//t.example/i?id=2"}},
        {"title":"bad","url":"javascript:alert(1)"}]}}}""",
    ) + "\"></div>"

    @Test
    fun `yandex uploads the picture and lists pages and copies`() = MockWebServer().use { server ->
        server.enqueue(MockResponse().setBody("""{"image_shard":175,"image_id":"AbC"}"""))
        server.enqueue(MockResponse().setBody(yandexPage))
        val found = runBlocking { ImageSearcher(Settings(), server.url("/")).search(ImageEngine.Yandex, jpeg) }
        assertContentEquals(jpeg, server.takeRequest().body.readByteArray())
        assertEquals("175/AbC", server.takeRequest().requestUrl!!.queryParameter("cbir_id"))
        assertEquals(listOf("mona lisa"), found.labels)
        assertEquals(listOf("https://b.example/p?id=1", "https://a.example/big.jpg"), found.matches.map { it.url })
        assertEquals("https://t.example/i?id=2", found.matches[0].thumbnail)
        assertTrue(found.matches[1].exact)
    }

    @Test
    fun `unusable answers are errors`() = MockWebServer().use { server ->
        val searcher = ImageSearcher(Settings(), server.url("/"))
        for (engine in ImageEngine.entries.filterNot { it.inBrowser }) for (body in listOf("", "<html>oops</html>", "{}", "[]")) {
            server.enqueue(MockResponse().setBody(body))
            assertFailsWith<IOException>("$engine $body") { runBlocking { searcher.search(engine, jpeg) } }
        }
        server.enqueue(MockResponse().setBody("<title>Just a moment...</title>"))
        assertFailsWith<RobotCheckException> { runBlocking { searcher.search(ImageEngine.Iqdb, jpeg) } }
        server.enqueue(MockResponse().setResponseCode(429))
        assertTrue("limit" in assertFailsWith<IOException> { runBlocking { searcher.search(ImageEngine.TraceMoe, jpeg) } }.message!!)
    }

    @Test
    fun `saucenao skips weak matches`() {
        fun result(cls: String, id: Int) = """<div class="result$cls"><img title="x" src="https://img.example/$id.jpg?a=1&amp;b=2"/>
            <div class="resultmatchinfo"><div class="resultsimilarityinfo">95.7%</div></div><div class="resulttitle"><strong>Art &amp; $id</strong><br /></div>
            <div class="resultcontentcolumn"><strong>Author: </strong><a href="https://art.example/$id">Ann</a><br /></div></div>"""
        val found = ImageParsers.sauceNao("<title>SauceNAO</title>" + result("", 1) + result(" hidden", 2)).matches.single()
        assertEquals("https://art.example/1", found.url)
        assertEquals("Art & 1", found.title)
        assertEquals("https://img.example/1.jpg?a=1&b=2", found.thumbnail)
        assertEquals("95.7% similar · Author: Ann", found.detail)
    }

    @Test
    fun `iqdb keeps close and safe matches`() {
        fun match(kind: String, id: Int, rating: String, percent: Int) = """<div><table><tr><th>$kind</th></tr><tr><td><a href="//b.example/$id">
            <img src='/d/$id.jpg' alt="Rating: s Tags: red_eyes hat"></a></td></tr><tr><td>10×10 [$rating]</td></tr><tr><td>$percent% similarity</td></tr></table></div>"""
        val page = "<div id='pages' class='pages'>" + match("Best match", 1, "Safe", 95) + match("Additional match", 2, "Explicit", 94) + match("Possible match", 3, "Safe", 40)
        assertEquals(listOf("https://b.example/1"), ImageParsers.iqdb(page, false).matches.map { it.url })
        assertEquals("red eyes hat", ImageParsers.iqdb(page, false).matches[0].title)
        assertEquals(2, ImageParsers.iqdb(page, true).matches.size)
        assertEquals(0, ImageParsers.iqdb("$page No relevant matches", true).matches.size)
    }

    @Test
    fun `trace moe drops unlikely and adult results`() {
        fun row(similarity: Double, id: Int, adult: Boolean) =
            """{"similarity":$similarity,"from":851.0,"episode":13,"image":"https://i.example/$id","anilist":{"id":$id,"isAdult":$adult,"title":{"english":null,"romaji":"Show $id"}}}"""
        val body = """{"result":[${row(0.97, 1, false)},${row(0.96, 2, true)},${row(0.7, 3, false)}]}"""
        val found = ImageParsers.traceMoe(body, false).matches.single()
        assertEquals("Show 1", found.title)
        assertEquals("Episode 13 · at 14:11 · 97% similar", found.detail)
        assertEquals("https://anilist.co/anime/1", found.url)
    }

    @Test
    fun `matches from several services are merged and come first`() {
        fun m(e: ImageEngine, url: String, title: String = "") = ImageMatch(e, url, title, "https://t.example/1")
        val merged = mergeMatches(
            listOf(
                ImageFindings(listOf(m(ImageEngine.Yandex, "https://a.example/1"), m(ImageEngine.Yandex, "https://www.b.example/x/"))),
                ImageFindings(listOf(m(ImageEngine.Google, "https://c.example/"), m(ImageEngine.Google, "http://b.example/x", "Title"))),
            ),
        )
        assertEquals(listOf("b.example", "c.example", "a.example"), merged.map { it.best.site })
        assertEquals(listOf(ImageEngine.Google, ImageEngine.Yandex), merged[0].engines)
        assertEquals("Title", merged[0].best.title)
    }

    @Test
    fun `browser answers`() {
        fun read(e: ImageEngine, s: String?) = BrowserScripts.read(e, s)
        assertIs<BrowserScripts.Answer.Waiting>(read(ImageEngine.Google, null))
        assertIs<BrowserScripts.Answer.Waiting>(read(ImageEngine.Google, "null"))
        assertIs<BrowserScripts.Answer.Waiting>(read(ImageEngine.Google, """{"links":[]}"""))
        assertIs<BrowserScripts.Answer.Check>(read(ImageEngine.Google, """{"check":true}"""))
        assertIs<BrowserScripts.Answer.Ready>(read(ImageEngine.TinEye, """{"ready":true}"""))
        assertIs<BrowserScripts.Answer.Failed>(read(ImageEngine.TinEye, """{"error":"no"}"""))
        val tineye = read(
            ImageEngine.TinEye,
            """{"answer":{"matches":[{"image_url":"https://img.tineye.com/1","width":5,"height":6,"domain":"a.example","backlinks":[{"url":"https://a.example/i.jpg","backlink":"https://a.example/p","crawl_date":"2020-01-02"}]}]}}""",
        )
        val match = assertIs<BrowserScripts.Answer.Found>(tineye).findings.matches.single()
        assertEquals("https://a.example/p", match.url)
        assertEquals("5×6 · seen 2020-01-02", match.detail)
        assertTrue("/9gADQp/" in BrowserScripts.send(jpeg) && "/9gADQp/" in BrowserScripts.startPage(jpeg))
    }
}
