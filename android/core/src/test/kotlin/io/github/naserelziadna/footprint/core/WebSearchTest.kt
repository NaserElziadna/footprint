package io.github.naserelziadna.footprint.core

import kotlinx.coroutines.runBlocking
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WebSearchTest {
    @Test
    fun `keeps pages that mention the name and joins the engines`() {
        val asked = mutableListOf<String>()
        val pages = runBlocking {
            WebSearch { r ->
                synchronized(asked) { asked += r.url }
                val body = when {
                    "duckduckgo" in r.url -> """<a rel="nofollow" class="result__a" href="//duckduckgo.com/l/?uddg=https%3A%2F%2Fwww.a.example%2Fteam&amp;rut=1">Our <b>team</b></a>
                        <a class="result__snippet" href="x">With <b>Jane</b> <b>Doe</b> &amp; others, a longer text</a>"""
                    "bing.com/search" in r.url -> """<rss><item><title>Team: Jane Doe</title><link>https://a.example/team/</link><description>Short</description></item>
                        <item><title>YouTube</title><link>https://www.youtube.com/</link><description>Share your videos</description></item></rss>"""
                    "news.google" in r.url -> """<rss><item><title>Jane Doe wins - The Paper</title><link>https://news.google.com/rss/articles/1</link><pubDate>Mon, 21 Dec 2026 09:59:00 GMT</pubDate><description>&lt;a href="x"&gt;Jane Doe wins&lt;/a&gt;</description><source url="https://p.example">The Paper</source></item></rss>"""
                    "bing.com/news" in r.url -> """<rss><item><title>Jane Doe</title><link>http://www.bing.com/news/apiclick.aspx?ref=1&amp;url=https%3a%2f%2fn.example%2fx&amp;c=1</link><description>d</description></item></rss>"""
                    else -> throw IOException("down")
                }
                ProbeResponse(200, body, r.url, 1)
            }.search("Jane Doe")
        }
        assertEquals(listOf("https://www.a.example/team", "https://news.google.com/rss/articles/1", "https://n.example/x"), pages.found.map { it.url })
        assertEquals(WebPage("Our team", "https://www.a.example/team", "a.example", "With Jane Doe & others, a longer text", "", listOf("DuckDuckGo", "Bing")), pages.found[0])
        assertEquals(WebPage("Jane Doe wins", "https://news.google.com/rss/articles/1", "The Paper", "", "21 Dec 2026", listOf("Google News")), pages.found[1])
        assertEquals(listOf("Wikipedia"), pages.failed)
        assertTrue(asked.all { "%22Jane+Doe%22" in it })
        assertNull(WebSearch.duckDuckGo("<title>DuckDuckGo</title> Select all squares"))
    }

    @Test
    fun `recognises a name in its different writings`() {
        assertTrue(NameSearch.mentions("مقال عن محمود درويش", "محمود درويش"))
        assertTrue(NameSearch.mentions("By Naser Al-Ziadna, staff", "naser alziadna"))
        assertFalse(NameSearch.mentions("Jane and a deer", "Jane Doe"))
        assertEquals(listOf("نصر الزيادنه", "nasr alziadna", "naser elziadna"), NameSearch.writings("نصر الزيادنه"))
        assertEquals(listOf("Jane Doe"), NameSearch.writings("Jane Doe"))
    }
}
