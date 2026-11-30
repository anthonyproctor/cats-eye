package me.proctor.shieldplayer

import me.proctor.shieldplayer.sync.CatalogView
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 1.17 (CLAUDE.md rule 11, the 1.16.3 launch ANR): the large synthetic catalog (debug only, generated names) at the
 * size of a big real account, and the matching work a launch does on it, under a time budget. A regex built per
 * call, or any other per-title heavy work, makes this fail.
 */
class LargeCatalogTest {
    private fun timed(block: () -> Unit): Long { val t0 = System.nanoTime(); block(); return (System.nanoTime() - t0) / 1_000_000 }

    @Test fun theCatalogIsBigAndMadeUp() {
        val d = LargeDemo.data()
        val channels = d.live.sumOf { it.channels.size }
        assertTrue(channels >= 3_400); assertTrue(d.movies.size >= 7_900); assertTrue(d.shows.size >= 2_900)
        // IPTV-style names, generated (no logos, posters or URLs from anywhere).
        assertTrue(d.live.first().category.name.contains("| "))
        assertTrue(d.movies.all { it.poster == null } && d.shows.all { it.cover == null })
    }

    @Test fun catalogViewAndTitleWorkFitTheBudget() {
        val d = LargeDemo.data()
        val channels = d.live.flatMap { it.channels }
        CatalogView(channels.take(50), d.movies.take(50), d.shows.take(50)) // warm the JVM up a little
        val ms = timed {
            val v = CatalogView(channels, d.movies, d.shows)
            // What a launch asks of it: every title and year, and a lookup per saved item.
            d.movies.forEach { it.title; it.year }
            d.shows.forEach { it.title; it.year }
            repeat(500) { i -> v.mv.find(null, null, d.movies[i * 7 % d.movies.size].title, d.movies[i * 7 % d.movies.size].year) }
        }
        assertTrue("CatalogView and titles on the large catalog took $ms ms (budget 1000)", ms < 1_000)
    }
}
