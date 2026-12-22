package io.github.naserelziadna.footprint.core

import io.github.naserelziadna.footprint.core.engines.SiteDefinition
import kotlinx.coroutines.runBlocking
import kotlin.system.measureTimeMillis
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ProfilePictureTest {
    private fun find(body: String, url: String = "https://site.example/u") = ProfilePicture.find(body, url)

    @Test
    fun `reads preview images in any attribute order`() {
        assertEquals("https://a.example/1.jpg?x=1&y=2", find("""<html><meta property="og:image" content="https://a.example/1.jpg?x=1&amp;y=2">"""))
        assertEquals("https://site.example/p/1.jpg", find("""<html><meta data-x="" content='/p/1.jpg' name="twitter:image"/>"""))
        assertEquals("https://a.example/me.png", find("""<p>og:image</p><meta property="og:image" content="https://a.example/site-logo.png"><meta name="twitter:image" content="https://a.example/me.png">"""))
    }

    @Test
    fun `ignores the size and type of the preview image`() {
        val tags = """<meta property="og:image:width" content="400"><meta property="og:image:type" content="image/png">"""
        assertNull(find(tags))
        assertEquals("https://a.example/1.jpg", find(tags + """<meta property="og:image" content="https://a.example/1.jpg">"""))
    }

    @Test
    fun `skips pictures of the site itself`() {
        for (u in listOf("https://s.example/images/default_open_graph_1200.png", "https://telegram.org/img/t_logo_2x.png", "javascript:alert(1)", "https://a.example/a.svg", ""))
            assertNull(find("""<meta property="og:image" content="$u">"""), u)
    }

    @Test
    fun `reads the picture out of page data and interfaces`() {
        assertEquals("https://p16.example/a~1080.jpeg?d=9&t=4", find("""<script>{"avatarLarger":"https:\u002F\u002Fp16.example\u002Fa~1080.jpeg?d=9\u0026t=4"}""", "https://www.tiktok.com/@nasa"))
        assertEquals("https://live.example/b/1_r.jpg?13#1", find("""<div class="avatar no-menu person large no-edit" style="background-image: url(//live.example/b/1_r.jpg?13#1);">""", "https://www.flickr.com/people/x"))
        assertEquals("https://c.example/a.png", find("""{"id":1,"avatar":null,"avatar_url":"https:\/\/c.example\/a.png"}"""))
        assertNull(find("""{"avatar":null,"url":"https://c.example/page"}"""))
    }

    @Test
    fun `hostile pages do not slow it down`() {
        val page = "<meta og:image avatarLarger ".repeat(70_000)
        assertTrue(measureTimeMillis { find(page, "https://www.tiktok.com/@x") } < 2000)
    }

    private fun site(name: String, url: String, answer: (ProbeResponse, String) -> CheckStatus = { _, _ -> CheckStatus.Found }, ask: String = url) = SiteDefinition(
        engine = name, name = name, profileUrl = { url.replace("{}", it) }, buildRequest = { ProbeRequest(ask.replace("{}", it)) }, evaluate = answer,
    )

    @Test
    fun `well-known networks come first and in rounds`() {
        val sites = listOf(
            site("a", "https://other.example/{}"), site("b", "https://www.reddit.com/user/{}"), site("c", "https://www.instagram.com/{}"),
            site("d", "https://instagram.com/{}"), site("e", "https://{}.tumblr.com/"),
        )
        assertEquals(listOf("c", "b", "e", "d", "a"), SearchRunner.order(sites).map { it.engine })
        assertEquals(setOf("c", "d"), SearchRunner.top(sites.filter { it.engine in "acd" }, 2).map { it.engine }.toSet())
        assertEquals(4, SearchRunner.filter(sites, SearchOptions(knownOnly = true)).size)
        assertEquals("Spotify", KnownSites.of("https://open.spotify.com/user/x")?.name)
        assertNull(KnownSites.of("https://notinstagram.com/x"))
    }

    @Test
    fun `twitter and x are one site`() {
        val set = ResultSet("bob")
        set.add(SiteResult("a", "Twitter", "https://twitter.com/bob", CheckStatus.Found, picture = "https://p.example/1"))
        set.add(SiteResult("b", "X", "https://x.com/bob", CheckStatus.Found))
        assertEquals("https://p.example/1", set.sites.single().picture)
        val chess = ResultSet("bob")
        chess.add(SiteResult("a", "Chess", "https://api.chess.com/pub/player/bob", CheckStatus.Found))
        chess.add(SiteResult("b", "Chess.com", "https://www.chess.com/member/bob", CheckStatus.Found))
        assertEquals("https://www.chess.com/member/bob", chess.sites.single().url)
    }

    @Test
    fun `pictures are fetched once per site and compared with a random user`() {
        val asked = mutableListOf<String>()
        val prober = Prober { r ->
            synchronized(asked) { asked += r.url }
            val picture = if ("same" in r.url) "same" else r.url.substringAfterLast('/')
            ProbeResponse(200, if ("/api/" in r.url) "ok" else """<html><meta property="og:image" content="https://p.example/$picture.jpg">""", r.url, 1)
        }
        val runner = SearchRunner(EngineRegistry(), DataStore(kotlin.io.path.createTempDirectory().toFile()) { Settings() }, Settings(), prober)
        val onlyBob = { _: ProbeResponse, user: String -> if (user == "bob") CheckStatus.Found else CheckStatus.NotFound }
        runBlocking {
            assertEquals("https://p.example/bob.jpg", runner.check(site("a", "https://a.example/{}", onlyBob), "bob").picture)
            assertNull(runner.check(site("b", "https://same.example/{}", onlyBob), "bob").picture)
            val api = site("c", "https://c.example/{}", onlyBob, ask = "https://c.example/api/{}")
            assertEquals("https://p.example/bob.jpg", runner.check(api, "bob").picture)
            assertNull(runner.check(api, "bob").picture)
        }
        assertEquals(1, asked.count { it == "https://c.example/bob" })
    }
}
