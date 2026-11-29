package me.proctor.shieldplayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PublicDemoTest {
    @Test fun loadsMadeUpCatalogWithThePublicDomainTitle() {
        val d = PublicDemo.data()
        assertEquals(24, d.live.sumOf { it.channels.size })
        assertTrue(d.movies.any { it.id == PublicDemo.PD_ID && it.year == 1968 })
        assertEquals("10331", PublicDemo.movieInfo(d.movies.first { it.id == PublicDemo.PD_ID })!!.tmdbId)
    }
}
