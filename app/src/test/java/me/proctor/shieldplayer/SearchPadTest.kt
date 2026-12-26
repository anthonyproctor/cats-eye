package me.proctor.shieldplayer

import me.proctor.shieldplayer.ui.SearchCounts
import me.proctor.shieldplayer.ui.SearchPad
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Living room review #14: the compact search pad and result order. */
class SearchPadTest {
    @Test fun padHasLettersDigitsSpaceBackspaceAndNoUrlKeys() {
        val keys = SearchPad.ROWS.flatten()
        for (c in 'a'..'z') assertTrue("$c", c.toString() in keys)
        for (c in '0'..'9') assertTrue("$c", c.toString() in keys)
        assertTrue(SearchPad.SPACE in keys && SearchPad.BACK in keys)
        for (bad in listOf("http://", ".com", ".net", ":8080", "@", "/", ":")) assertFalse(bad, bad in keys)
        assertTrue(SearchPad.ROWS.all { it.size <= SearchPad.COLS })
    }

    @Test fun keysEditTheQuery() {
        assertEquals("a", SearchPad.apply("", "a"))
        assertEquals("ab ", SearchPad.apply("ab", SearchPad.SPACE))
        assertEquals("ab ", SearchPad.apply("ab ", SearchPad.SPACE)) // no double spaces
        assertEquals("", SearchPad.apply("", SearchPad.SPACE))
        assertEquals("a", SearchPad.apply("ab", SearchPad.BACK))
        assertEquals("", SearchPad.apply("abc", SearchPad.CLEAR))
        assertEquals("x", SearchPad.typed('X')); assertEquals("7", SearchPad.typed('7')); assertNull(SearchPad.typed('.'))
    }

    @Test fun alienTakesFewerPressesThanTheLoginKeyboard() {
        val n = SearchPad.presses("alien")
        assertTrue("alien took $n presses (target at most 22; 27 before)", n <= 22)
    }

    @Test fun moviesAndShowsComeBeforeChannelsAndChannelsAreListedOnce() {
        val m = Movie("1", "Alien", null, null, "c", 0, "mp4")
        val chans = listOf(Channel("a", "24/7 Predator/Alien", "x", 1), Channel("b", "24/7 Predator/Alien ", "y", 2), Channel("c", "Alien TV", "x", 3, logo = "https://example.org/l.png"))
        val rows = SearchOrder.rows(listOf(m), emptyList(), SearchOrder.channels(chans), { Tile.Film(it) }) { BrowseRow("search:live", "Channels", it.map { c -> Tile.Live(c) }, RowStyle.LIVE) }
        assertEquals(listOf("search:movies", "search:live"), rows.map { it.id })
        assertEquals(listOf("c", "a"), rows[1].tiles.map { (it as Tile.Live).channel.streamId }) // logo first, duplicate name once
        assertEquals("1 movie  ·  2 channels", SearchCounts.line(rows))
    }
}
