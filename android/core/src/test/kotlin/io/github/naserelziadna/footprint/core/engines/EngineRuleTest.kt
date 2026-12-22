package io.github.naserelziadna.footprint.core.engines

import io.github.naserelziadna.footprint.core.CheckStatus
import io.github.naserelziadna.footprint.core.ProbeResponse
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class EngineRuleTest {
    private fun page(status: Int, body: String = "", finalUrl: String = "https://example.test/john", location: String? = null) =
        ProbeResponse(status, body, finalUrl, 1, location)

    private fun only(sites: List<SiteDefinition>, name: String) = sites.single { it.name == name }

    @Test fun `Maigret merges engine templates and applies rules`() {
        val data = """
        {"engines":{"Forum":{"name":"Forum","site":{"checkType":"message","url":"{urlMain}{urlSubpath}/members/?username={username}",
            "absenceStrs":["No members found"],"presenseStrs":["profile-page"],"errors":{"Too many requests":"Rate limited"}}}},
         "sites":{
          "BoardA":{"engine":"Forum","urlMain":"https://a.test","urlSubpath":"/forum","tags":["forum","gaming","us"],"alexaRank":5,"absenceStrs":["Nobody here"]},
          "Api":{"checkType":"status_code","url":"https://api.test/u/{username}","urlProbe":"https://api.test/v1/{username}","regexCheck":"^[a-z]+${'$'}","tags":["coding"]},
          "Redir":{"checkType":"response_url","url":"https://r.test/{username}","presenseStrs":["hi"]},
          "Post":{"checkType":"message","url":"https://p.test","urlProbe":"https://p.test/api","requestMethod":"POST",
                  "requestPayload":{"username":"{username}"},"headers":{"Content-Type":"application/json"},"absenceStrs":["{\"taken\":false}"]},
          "Off":{"checkType":"status_code","url":"https://off.test/{username}","disabled":true},
          "Steam":{"checkType":"status_code","url":"https://s.test/{username}","type":"steam_id"},
          "Onion":{"checkType":"status_code","url":"http://x.onion/{username}","protocol":"tor"},
          "Adult":{"checkType":"status_code","url":"https://adult.test/{username}","tags":["porn"]}}}
        """
        val sites = MaigretEngine().parse(data)
        assertTrue(sites.none { it.name in setOf("Off", "Steam", "Onion") })

        val board = only(sites, "BoardA")
        assertEquals("gaming", board.category)
        assertEquals(5, board.rank)
        assertEquals("https://a.test/forum/members/?username=john", board.buildRequest("john").url)
        assertEquals(CheckStatus.Found, board.evaluate(page(200, "<div class=profile-page>"), "john"))
        assertEquals(CheckStatus.NotFound, board.evaluate(page(200, "profile-page No members found"), "john")) // engine list
        assertEquals(CheckStatus.NotFound, board.evaluate(page(200, "profile-page Nobody here"), "john"))       // site list
        assertEquals(CheckStatus.Unknown, board.evaluate(page(200, "Too many requests"), "john"))               // engine errors
        assertEquals(CheckStatus.Unknown, board.evaluate(page(403, "profile-page"), "john"))

        val api = only(sites, "Api")
        assertEquals("https://api.test/v1/john", api.buildRequest("john").url)
        assertEquals("https://api.test/u/john", api.profileUrl("john"))
        assertFalse(api.acceptsUsername!!("John1"))
        assertEquals(CheckStatus.Found, api.evaluate(page(200), "john"))
        assertEquals(CheckStatus.NotFound, api.evaluate(page(404), "john"))

        val redir = only(sites, "Redir")
        assertFalse(redir.buildRequest("john").followRedirects)
        assertEquals(CheckStatus.NotFound, redir.evaluate(page(302), "john"))
        assertEquals(CheckStatus.Found, redir.evaluate(page(200, "hi"), "john"))

        val post = only(sites, "Post").buildRequest("john")
        assertEquals("POST", post.method)
        assertEquals("{\"username\":\"john\"}", post.body)

        assertTrue(only(sites, "Adult").nsfw)
    }

    @Test fun `SocialAnalyzer requires every detection`() {
        val data = """
        {"websites_entries":[
          {"url":"https://gh.test/{username}","detections":[{"return":"false","string":"Not the web page","type":"normal"},
            {"return":"true","string":"profile:username","type":"normal"},{"return":"true","string":"ignored","type":"advanced"}],
           "type":"Computers > Programming and Developer Software","global_rank":89,"nsfw":"false"},
          {"url":"https://masto.test/@{username}","detections":[{"type":"shared","name":"mastodon"}],"nsfw":"false"},
          {"url":"https://empty.test/{username}","detections":[],"nsfw":"false"}],
         "shared_detections":[{"name":"mastodon","detections":[{"return":"true","string":"/@{username}","type":"normal"}]}]}
        """
        val sites = SocialAnalyzerEngine().parse(data)
        assertEquals(2, sites.size)
        val gh = only(sites, "gh.test")
        assertEquals("coding", gh.category)
        assertEquals(CheckStatus.Found, gh.evaluate(page(200, "<meta PROFILE:USERNAME>"), "john"))
        assertEquals(CheckStatus.Unknown, gh.evaluate(page(200, "profile:username Not the web page"), "john")) // 50% = maybe
        assertEquals(CheckStatus.NotFound, gh.evaluate(page(404, "Not the web page"), "john"))
        assertEquals(CheckStatus.Found, only(sites, "masto.test").evaluate(page(200, "href=/@john"), "john"))
    }

    @Test fun `DetectDee repairs json and applies rules`() {
        val data = """
        {"gitlab":{"nameCheck":"^[a-z]+${'$'}","type":"Programmer","isNSFW":false,"detect":[{"statusCode":"200","url":"https://gl.test/api?names=\%5B%s\%5D",
           "existRegex":"web_url","nonExistRegex":"\\[\\]","userPage":"https://gl.test/%s","type":"username","header":{"X-A":"1"}}]},
         "off":{"type":"Social","detect":[{"status":false,"url":"https://off.test/%s","type":"username"}]},
         "phone":{"type":"Social","detect":[{"url":"https://p.test/%s","type":"phone"}]}}
        """
        val sites = DetectDeeEngine().parse(data)
        val gl = sites.single()
        assertEquals("coding", gl.category)
        assertEquals("https://gl.test/api?names=\\%5Bjohn\\%5D", gl.buildRequest("john").url)
        assertEquals("https://gl.test/john", gl.profileUrl("john"))
        assertEquals(CheckStatus.Found, gl.evaluate(page(200, "[{\"web_url\":1}]"), "john"))
        assertEquals(CheckStatus.NotFound, gl.evaluate(page(200, "[]"), "john"))
        assertEquals(CheckStatus.NotFound, gl.evaluate(page(404, "web_url"), "john"))
    }

    @Test fun `Linkook not match takes precedence`() {
        assertEquals(CheckStatus.NotFound, LinkookEngine.check(200, "missing followers", listOf("followers"), listOf("missing")))
        assertEquals(CheckStatus.Found, LinkookEngine.check(200, "hello", listOf("followers"), listOf("missing")))
        assertEquals(CheckStatus.Found, LinkookEngine.check(301, "followers", listOf("followers"), emptyList()))
        assertEquals(CheckStatus.NotFound, LinkookEngine.check(404, "followers", listOf("followers"), emptyList()))
        val sites = LinkookEngine().parse("""{"GitHub":{"profileUrl":"https://gh.test/^USER^","queryUrl":"https://api.gh.test/users/^USER^","keyword":{"Match":["followers"]}},"Ids":{"profileUrl":"https://x.test/^USER^","isUserId":true,"keyword":{"Match":["a"]}}}""")
        val gh = sites.single()
        assertEquals("https://api.gh.test/users/john", gh.buildRequest("john").url)
        assertEquals("https://gh.test/john", gh.profileUrl("john"))
    }

    @Test fun `Nexfil test types`() {
        val data = """
        [{"url":"https://a.test/{}","test":null,"data":null},
         {"url":"https://b.test/@{}","test":"string","data":"cannot find account"},
         {"url":"https://c.test/{}","test":"redirect","data":null},
         {"url":"https://d.test/u/{}/","test":"api","data":"https://d.test/v2/users/{}/"},
         {"url":"https://e.test/{}","test":"headless","data":{"found":"x"}}]
        """
        val sites = NexfilEngine().parse(data)
        assertEquals(4, sites.size)
        val a = only(sites, "a.test")
        assertEquals("HEAD", a.buildRequest("j").method)
        assertEquals(CheckStatus.Found, a.evaluate(page(405), "j"))
        assertEquals(CheckStatus.NotFound, a.evaluate(page(404), "j"))
        assertEquals(CheckStatus.Unknown, a.evaluate(page(403), "j"))
        val b = only(sites, "b.test")
        assertEquals(CheckStatus.NotFound, b.evaluate(page(200, "We cannot find account"), "j"))
        assertEquals(CheckStatus.Found, b.evaluate(page(200, "hello"), "j"))
        val c = only(sites, "c.test")
        assertEquals(CheckStatus.Found, c.evaluate(page(200), "j"))
        assertEquals(CheckStatus.NotFound, c.evaluate(page(302, location = "https://c.test/login"), "j"))
        val d = only(sites, "d.test")
        assertEquals("https://d.test/v2/users/j/", d.buildRequest("j").url)
        assertEquals(CheckStatus.Found, d.evaluate(page(200, "{\"username\":\"j\"}"), "j"))
        assertEquals(CheckStatus.NotFound, d.evaluate(page(200, "{\"users\":[]}"), "j"))
    }

    @Test fun `Tookie requires username in final url`() {
        assertEquals(CheckStatus.Found, TookieEngine.check(page(200, "hi", "https://t.test/John"), "john", "none"))
        assertEquals(CheckStatus.NotFound, TookieEngine.check(page(200, "hi", "https://t.test/login"), "john", "none"))
        assertEquals(CheckStatus.NotFound, TookieEngine.check(page(200, "SORRY, gone", "https://t.test/john"), "john", "sorry, gone"))
        assertEquals(CheckStatus.NotFound, TookieEngine.check(page(404, "", "https://t.test/john"), "john", null))
    }

    @Test fun `Stalkie scores signals`() {
        val doc = Json.parseToJsonElement("""
            {"name":"Reddit","url":"https://r.test/{}","errorType":"message","errorMsg":"Sorry, nobody on Reddit goes by that name.","titleContains":"u/{} -","weight":9}
            """)
        val site = doc
        assertEquals(CheckStatus.Found, StalkieEngine.check(site, page(200, "<title>u/john - Reddit</title> john"), "john"))
        assertEquals(CheckStatus.NotFound, StalkieEngine.check(site, page(200, "Sorry, nobody on Reddit goes by that name."), "john"))
        assertEquals(CheckStatus.NotFound, StalkieEngine.check(site, page(200, "Sorry, nobody on Reddit goes by that&nbsp;name."), "john"))
        assertEquals(CheckStatus.Unknown, StalkieEngine.check(site, page(200, "You must be logged in"), "john"))
    }

    @Test fun `Enola response url uses error url prefix`() {
        val doc = Json.parseToJsonElement("""{"errorType":"response_url","errorUrl":"https://e.test/404"}""")
        assertEquals(CheckStatus.NotFound, EnolaEngine.rule(doc)(page(200, "", "https://e.test/404?u=x")))
        assertEquals(CheckStatus.Found, EnolaEngine.rule(doc)(page(200, "", "https://e.test/john")))
    }

    @Test fun `Url list rules`() {
        val absent = ListSite("WP", "https://{u}.wp.test", ListRule.Absent, markers = listOf("url:subdomain={u}"))
        assertEquals(CheckStatus.NotFound, UrlLists.evaluate(absent, page(200, "", "https://signup.wp.test/?subdomain=john"), "john"))
        assertEquals(CheckStatus.Found, UrlLists.evaluate(absent, page(200, "", "https://john.wp.test/"), "john"))

        val present = ListSite("PP", "https://pp.test/{u}", ListRule.Present, markers = listOf("PayPal.me/{u}"))
        assertEquals(CheckStatus.Found, UrlLists.evaluate(present, page(200, "x PayPal.me/john y"), "john"))

        val soft = ListSite("S", "https://s.test/{u}", ListRule.Soft404)
        assertEquals(CheckStatus.Found, UrlLists.evaluate(soft, page(200, "<title>John</title> profile of john"), "john"))
        assertEquals(CheckStatus.NotFound, UrlLists.evaluate(soft, page(200, "john: User not found."), "john"))
        assertEquals(CheckStatus.NotFound, UrlLists.evaluate(soft, page(200, "nothing"), "john"))

        val heuristic = ListSite("H", "https://h.test/{u}", ListRule.Heuristic)
        val profilePage = "<title>john (John Doe)</title><meta property=\"og:type\" content=\"profile\"> john followers following joined"
        assertEquals(CheckStatus.Found, UrlLists.evaluate(heuristic, page(200, profilePage, "https://h.test/john"), "john"))
        assertEquals(CheckStatus.NotFound, UrlLists.evaluate(heuristic, page(404), "john"))
        assertEquals(CheckStatus.NotFound, UrlLists.evaluate(heuristic, page(200, "<title>Page not found</title> 404", "https://h.test/"), "john"))
    }

    @Test fun `embedded lists are complete`() {
        val expected = mapOf("userrecon" to 76, "arina" to 46, "nicknamefinder" to 46, "gideon" to 44, "netizenship" to 35, "ghosttrack" to 23)
        for ((key, count) in expected) {
            val sites = UrlLists.embedded(key)
            assertEquals(count, sites.size, key)
            assertTrue(sites.all { "{u}" in it.url })
        }
    }

    @Test fun `Python dict lists parse`() {
        val engine = DownloadedListEngine.sagemode()
        val sites = engine.parse("""
            sites = {
                # comment
                "GitHub": "https://github.com/{}",
                "Home": "https://example.com",
                "GitHub": "https://github.com/{}",
            }
            """)
        val gh = sites.single()
        assertEquals("https://github.com/john", gh.profileUrl("john"))
        val s4 = DownloadedListEngine.search4().parse("---\nsites:\n  \"About Me\": https://about.me/{{ username }}\n  Github: https://github.com/{{ username }}   \n")
        assertEquals(listOf("About Me", "Github"), s4.map { it.name })
        assertEquals("https://github.com/john", s4[1].buildRequest("john").url)
    }

    @Test fun `Socialscan parses signup answers`() {
        assertEquals(CheckStatus.Found, SocialscanEngine.gitLab(page(200, "{\"exists\":true}")))
        assertEquals(CheckStatus.NotFound, SocialscanEngine.gitLab(page(200, "{\"exists\":false}")))
        assertEquals(CheckStatus.Unknown, SocialscanEngine.gitLab(page(200, "<html>blocked</html>")))
        assertEquals(CheckStatus.NotFound, SocialscanEngine.reddit(page(200, "{}")))
        assertEquals(CheckStatus.Found, SocialscanEngine.reddit(page(200, "{\"json\":{\"errors\":[[\"USERNAME_TAKEN\",\"that username is already taken\",\"user\"]]}}")))
        assertEquals(CheckStatus.Unknown, SocialscanEngine.reddit(page(200, "{\"error\":429}")))
    }
}
