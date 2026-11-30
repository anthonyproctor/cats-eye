package me.proctor.shieldplayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PublicDemoTest {
    @Test fun aDemoLoginFromTheHubStillPlays() { // release check M11: `catseye logins add` saves "http://demo-public"
        for (s in listOf("demo-public", "http://demo-public", "HTTP://Demo-Public/", "https://demo-public")) {
            assertTrue(s, DemoMode.isDemo(s)); assertTrue(s, DemoMode.isPublic(s))
            assertEquals("demo-public", DemoMode.credentials(s, "u").server)
        }
        assertTrue(DemoMode.isStress("http://stress"))
        assertTrue(!DemoMode.isDemo("http://demo-public.example.com"))
    }

    @Test fun loadsMadeUpCatalogWithThePublicDomainTitle() {
        val d = PublicDemo.data()
        // 24 originals plus 9 in made-up country-prefixed sections (1.14 previews); the What's new flag adds a section of 2.
        assertEquals(33, d.live.sumOf { it.channels.size })
        assertEquals(35, PublicDemo.data(newSection = true).live.sumOf { it.channels.size })
        assertTrue(d.movies.any { it.id == PublicDemo.PD_ID && it.year == 1968 })
        assertEquals("10331", PublicDemo.movieInfo(d.movies.first { it.id == PublicDemo.PD_ID })!!.tmdbId)
    }
}
