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
        assertEquals(emptyList(), NameSearch.usernames("محمد علي"))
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
