package io.github.naserelziadna.footprint.core

import kotlinx.coroutines.runBlocking
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class NameSearchTest {
    @Test
    fun `tells names from usernames`() {
        assertTrue(NameSearch.isName(" Zoë  Müller "))
        assertFalse(NameSearch.isName("zoe_mueller "))
        assertEquals(listOf("zoemuller", "zoe.muller"), NameSearch.usernames("Zoë Müller").take(2))
        assertTrue(NameSearch.isName("نصر"))
        assertEquals(listOf("jose"), NameSearch.usernames("José"))
        assertEquals(emptyList(), NameSearch.usernames("王小明")) // needs the transliterator of Android
    }

    @Test
    fun `writes names from other alphabets in Latin letters`() {
        fun check(name: String, vararg expected: String) {
            val made = NameSearch.usernames(name)
            println("$name $made")
            for (e in expected) assertTrue(e in made, "$e is missing for $name: $made")
            assertTrue(made.size <= 20)
        }
        check("نصر الزيادنه", "nasralziadna", "nasrelziadna", "naserelziadna", "naser.elziadna", "nasser.alziadna")
        check("نصر الزيادنة", "naserelziadna")
        check("נסר אלזיאדנה", "nasralziadna", "naserelziadna", "naser.elziadna")
        check("محمد علي", "mohammadali", "mohammed.ali")
        check("عبد الله خلدون", "abdullahkhaldun")
        check("عبد الرحمن حسن", "abdulrahmanhasan")
        check("محمود درويش", "mahmouddarwish", "mahmoud.darwish")
        check("سامي طويل", "samitawil", "samitaweel")
        check("דוד כהן", "davidcohen", "david.kohen")
        check("Сергей Иванов", "sergeyivanov", "sergeiivanov")
        check("نصر", "nasr", "naser", "nasser")
        check("Łukasz Größe", "lukaszgrosse")
    }

    @Test
    fun `makes every usual username from a name`() {
        val made = NameSearch.usernames("Jane van Doe")
        for (u in listOf("janedoe", "jane.doe", "jane_doe", "jane-doe", "janevandoe", "doejane", "doe_jane", "jdoe", "j.doe", "janed", "doej")) assertTrue(u in made, u)
        assertEquals(made.distinct(), made)
    }

    @Test
    fun `checks all usernames without crowding a network`() {
        fun site(id: String, host: String, map: ((String) -> String)? = null) = io.github.naserelziadna.footprint.core.engines.SiteDefinition(
            engine = id, name = id, mapUsername = map, profileUrl = { "https://$host/$it" }, buildRequest = { ProbeRequest("https://$host/$it") }, evaluate = { _, _ -> CheckStatus.Found },
        )
        val sites = listOf(site("a", "instagram.com"), site("b", "instagram.com"), site("c", "instagram.com"), site("d", "reddit.com") { it.replace(".", "") }, site("e", "other.example"))
        val plan = SearchRunner.plan(sites, listOf("janedoe", "jane.doe")).map { it.first.engine + ":" + it.second }
        assertEquals(listOf("a:janedoe", "d:janedoe", "a:jane.doe", "b:janedoe", "b:jane.doe"), plan)

        val set = ResultSet("Jane Doe")
        for (u in listOf("janedoe", "jane.doe")) for (e in listOf("a", "b")) set.add(SiteResult(e, "Instagram", "https://instagram.com/$u", CheckStatus.Found, username = u))
        assertEquals(listOf("janedoe", "jane.doe"), set.sites.map { it.username })
    }

    @Test
    fun `a search by name is saved and opened again`() {
        val store = HistoryStore(kotlin.io.path.createTempDirectory().toFile())
        val saved = store.save(SearchReport("Jane / Doe_x", results = listOf(SiteResult("a", "X", "https://x.com/jd", CheckStatus.Found, username = "jd"))))
        assertEquals(saved.file, store.list().single().file)
        assertEquals("Jane / Doe_x", store.load(store.list().single())?.username)
    }

    @Test
    fun `keeps accounts whose name matches and reports sources that failed`() {
        val people = runBlocking {
            NameSearch { r ->
                val body = when {
                    "bsky" in r.url -> """{"actors":[{"handle":"a.example","displayName":"Dr. Zoe Muller","avatar":"https://p.example/1"},{"handle":"b.example","displayName":"Zoe"},{"displayName":"Zoe Muller"}]}"""
                    "github" in r.url -> """{"items":[{"login":"zm","html_url":"https://github.com/zm","avatar_url":null}]}"""
                    else -> throw IOException("down")
                }
                ProbeResponse(200, body, r.url, 1)
            }.search("Zoë Müller")
        }
        assertEquals(listOf("a.example", "zm"), people.found.map { it.username })
        assertEquals(listOf("Mastodon"), people.failed)
    }
}
