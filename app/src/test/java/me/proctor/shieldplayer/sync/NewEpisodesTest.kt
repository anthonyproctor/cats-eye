package me.proctor.shieldplayer.sync

import me.proctor.shieldplayer.Channel
import me.proctor.shieldplayer.Episode
import me.proctor.shieldplayer.Movie
import me.proctor.shieldplayer.SearchIndex
import me.proctor.shieldplayer.SeriesInfo
import me.proctor.shieldplayer.Show
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NewEpisodesTest {
    private fun c(s: Int, e: Int) = NewEpisodes.code(s, e)

    @Test fun diffSeasonRolloverAndSpecials() {
        val seen = (1..10).map { c(1, it) }.toSet()
        // Season 2 starts: two new. A special (season 0) added later never counts.
        val latest = seen.toList() + listOf(c(2, 1), c(2, 2), c(0, 1))
        assertEquals(listOf(c(2, 1), c(2, 2)), NewEpisodes.newCodes(latest, seen))
        // Order is by season then episode, even when the provider lists them out of order.
        assertEquals(listOf(c(1, 11), c(2, 1)), NewEpisodes.newCodes(listOf(c(2, 1), c(1, 11)) + seen, seen))
        // Just followed (no baseline): nothing is new.
        assertTrue(NewEpisodes.newCodes(latest, null).isEmpty())
        // Episodes the provider removed don't matter; renumbered ones show as new once.
        assertEquals(listOf(c(1, 12)), NewEpisodes.newCodes((1..9).map { c(1, it) } + c(1, 12), seen))
        assertEquals(c(2, 2), NewEpisodes.latest(latest))
    }

    @Test fun codesFromSeriesInfo() {
        fun ep(s: Int, n: Int) = Episode("$s-$n", s, n, "E$n", "mp4", null, null, null)
        val info = SeriesInfo(listOf(0, 1, 2), mapOf(2 to listOf(ep(2, 1)), 0 to listOf(ep(0, 1)), 1 to listOf(ep(1, 2), ep(1, 1))), null, null)
        assertEquals(listOf(c(0, 1), c(1, 1), c(1, 2), c(2, 1)), NewEpisodes.codes(info))
    }

    @Test fun checksAreSpreadAndEvery6Hours() {
        val now = 100_000_000L
        val shows = mapOf("a" to null, "b" to now - 7 * 3_600_000L, "c" to now - 3_600_000L, "d" to now - 6 * 3_600_000L)
        assertEquals(listOf("a", "b", "d"), NewEpisodes.plan(shows, now))       // c was checked an hour ago
        assertEquals(1, NewEpisodes.plan(shows, now, max = 1).size)
    }

    @Test fun profilesSeeTheirOwnNewEpisodes() {
        val store = RecordStore("dev")
        val show = Show("8", "Comet Season (2024)", null, null, null, null, null, "c", 0, tmdb = "77")
        val cat = CatalogView(emptyList(), emptyList(), listOf(show))
        val a = ProfileLibrary(store, Profiles(store).add("A").id, cat, "p")
        val b = ProfileLibrary(store, Profiles(store).add("B").id, cat, "p")
        a.toggleShow(show); b.toggleShow(show)
        val s1 = (1..6).map { c(1, it) }
        a.saveLatest(show, s1, 0); b.saveLatest(show, s1, 0)               // first check: baseline
        assertTrue(a.newCodes(show).isEmpty())
        a.saveLatest(show, s1 + c(1, 7) + c(1, 8), 0)
        assertEquals(2, a.newCodes(show).size); assertEquals(2, b.newCodes(show).size)
        a.markSeen(show, listOf(c(1, 7)))                                      // A played one
        assertEquals(listOf(c(1, 8)), a.newCodes(show)); assertEquals(2, b.newCodes(show).size)
    }
}

class SearchIndexTest {
    @Test fun rankingAccentsAndCap() {
        val movies = listOf(Movie("1", "Amélie (2001)", null, null, "c", 0, "mp4"), Movie("2", "The Last Amelia", null, null, "c", 0, "mp4"),
            Movie("3", "Kamelia", null, null, "c", 0, "mp4"), Movie("4", "Other", null, null, "c", 0, "mp4"))
        val idx = SearchIndex(emptyList(), movies, emptyList())
        assertEquals(listOf("1", "2", "3"), idx.search("ameli").movies.map { it.id })      // starts, word start, anywhere
        assertEquals(listOf("1"), idx.search("AMÉLIE").movies.map { it.id })
        assertTrue(idx.search("   ").total == 0)
        val many = SearchIndex((1..500).map { Channel("$it", "Channel $it", "c", it) }, emptyList(), emptyList())
        assertEquals(SearchIndex.CAP, many.search("channel").channels.size)
    }

    @Test fun fullSizeCatalogIsFast() {
        val ch = (1..3374).map { Channel("$it", "US: Sports Network $it HD", "c", it) }
        val mv = (1..7947).map { Movie("$it", "Movie Title Number $it (2020)", null, null, "c", 0, "mp4") }
        val sh = (1..2753).map { Show("$it", "Series Name $it", null, null, null, null, null, "c", 0) }
        val built = System.nanoTime(); val idx = SearchIndex(ch, mv, sh); val buildMs = (System.nanoTime() - built) / 1_000_000
        idx.search("warm up")
        val t = System.nanoTime(); repeat(20) { idx.search("title num") }; val perQuery = (System.nanoTime() - t) / 20 / 1_000_000.0
        println("SearchIndex: build ${buildMs} ms, query ${"%.2f".format(perQuery)} ms over ${ch.size + mv.size + sh.size} titles (JVM)")
        assertTrue("query took $perQuery ms", perQuery < 50)
    }
}
