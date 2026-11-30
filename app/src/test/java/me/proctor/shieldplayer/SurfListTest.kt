package me.proctor.shieldplayer

import org.junit.Assert.assertEquals
import org.junit.Test

/** Living room review #7: surfing from a one-channel Favorites list. */
class SurfListTest {
    private fun ch(id: String, n: Int?, name: String = "Ch $id") = Channel(id, name, "c", n)
    private val news = CategoryGroup(Category("1", "News"), listOf(ch("a", 57), ch("b", 3), ch("c", null, "Zulu")))
    private val sport = CategoryGroup(Category("2", "Sports"), listOf(ch("d", 216), ch("b", 3)))

    @Test fun aListOfSeveralSurfsItself() {
        val favs = listOf(ch("a", 57), ch("d", 216), ch("b", 3))
        val s = SurfList.resolve("Favorite Channels", favs, 1) { error("lineup not needed") }
        assertEquals("Favorites", s.title); assertEquals(favs, s.channels); assertEquals(1, s.index)
    }

    @Test fun aOneChannelListFallsBackToTheFullLineupByNumber() {
        val s = SurfList.resolve("Favorite Channels", listOf(ch("a", 57)), 0) { SurfList.lineup(listOf(news, sport)) }
        assertEquals(SurfList.ALL, s.title)
        assertEquals(listOf("b", "a", "d", "c"), s.channels.map { it.streamId }) // by number, duplicates once, unnumbered last
        assertEquals("a", s.channels[s.index].streamId)
        // The banner then reads "All channels" with "2 of 4".
        assertEquals("2 of 4", "${s.index + 1} of ${s.channels.size}")
    }

    @Test fun aChannelOutsideTheLineupStaysPut() {
        val s = SurfList.resolve("Sports Now", listOf(ch("zz", 9)), 0) { SurfList.lineup(listOf(news)) }
        assertEquals("Sports Now", s.title); assertEquals(1, s.channels.size)
    }
}
